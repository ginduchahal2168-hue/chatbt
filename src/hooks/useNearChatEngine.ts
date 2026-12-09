import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  computeSafetyFingerprint,
  decryptPayload,
  deriveSharedAesKey,
  encryptPayload,
  generateIdentityKeyPair,
  sha256Hex,
} from '../crypto/e2ee';
import { DEFAULT_SETTINGS, localDb } from '../db/localDb';
import { MAX_MESH_TTL, MeshRouter } from '../p2p/meshRouter';
import { BroadcastP2PTransport, WebRtcManualTransport } from '../p2p/transport';
import { CallSignalPayload, RingtonePlayer, WebRtcCallSession } from '../p2p/webrtcCall';
import {
  AppLanguage,
  AppSettings,
  AttachmentData,
  AvatarConfig,
  CallRecord,
  ChatMessage,
  Conversation,
  LocalProfile,
  MeshEnvelope,
  MeshPacketLog,
  MeshRouteEntry,
  MessageKind,
  NearbyRoom,
  PeerDevice,
  ReplyPreview,
} from '../types/nearchat';

const EVERYONE_ROOM_ID = 'room:everyone';

interface EncryptedWirePayload {
  encrypted: boolean;
  ciphertextB64?: string;
  ivB64?: string;
  plainJson?: string;
}

interface DecryptedMessageContent {
  kind: MessageKind;
  text: string;
  attachment?: AttachmentData;
  replyTo?: ReplyPreview;
  forwardedFrom?: string;
  expiresAt?: number;
}

export interface ActiveCallState {
  callId: string;
  peerId: string;
  peerName: string;
  peerAvatar: AvatarConfig;
  callType: 'voice' | 'video';
  direction: 'outgoing' | 'incoming';
  status: 'ringing' | 'connecting' | 'connected' | 'ended';
  startedAt: number;
  connectedAt?: number;
  micMuted: boolean;
  speakerOn: boolean;
  cameraOn: boolean;
  localStream: MediaStream | null;
  remoteStream: MediaStream | null;
  error?: string;
}

function makeId(prefix: string): string {
  if (typeof crypto !== 'undefined' && crypto.randomUUID) {
    return `${prefix}-${crypto.randomUUID()}`;
  }
  return `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

export function useNearChatEngine() {
  const [hydrated, setHydrated] = useState(false);
  const [profile, setProfile] = useState<LocalProfile | null>(null);
  const [settings, setSettings] = useState<AppSettings>(DEFAULT_SETTINGS);
  const [peers, setPeers] = useState<PeerDevice[]>([]);
  const [conversations, setConversations] = useState<Conversation[]>([]);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [rooms, setRooms] = useState<NearbyRoom[]>([]);
  const [calls, setCalls] = useState<CallRecord[]>([]);
  const [activeConvId, setActiveConvId] = useState<string | null>(null);
  const [meshRoutes, setMeshRoutes] = useState<MeshRouteEntry[]>([]);
  const [meshLogs, setMeshLogs] = useState<MeshPacketLog[]>([]);
  const [queuedCount, setQueuedCount] = useState(0);
  const [activeCall, setActiveCall] = useState<ActiveCallState | null>(null);
  const [webrtcManualState, setWebrtcManualState] = useState<string>('idle');
  const [toast, setToast] = useState<string | null>(null);

  const profileRef = useRef<LocalProfile | null>(null);
  const settingsRef = useRef<AppSettings>(DEFAULT_SETTINGS);
  const peersRef = useRef<PeerDevice[]>([]);
  const activeConvRef = useRef<string | null>(null);
  const sharedKeysRef = useRef<Map<string, CryptoKey>>(new Map());
  const rateLimitRef = useRef<Map<string, number[]>>(new Map());

  const meshRouterRef = useRef<MeshRouter>(new MeshRouter('uninitialized'));
  const bcTransportRef = useRef<BroadcastP2PTransport>(new BroadcastP2PTransport());
  const rtcManualRef = useRef<WebRtcManualTransport | null>(null);
  const callSessionRef = useRef<WebRtcCallSession | null>(null);
  const ringtoneRef = useRef<RingtonePlayer>(new RingtonePlayer());
  const activeCallRef = useRef<ActiveCallState | null>(null);
  const pendingOfferRef = useRef<{ callId: string; peerId: string; callType: 'voice' | 'video'; sdp: RTCSessionDescriptionInit } | null>(null);

  useEffect(() => {
    profileRef.current = profile;
    if (profile) meshRouterRef.current.setDeviceId(profile.deviceId);
  }, [profile]);

  useEffect(() => {
    settingsRef.current = settings;
    if (settings.theme === 'dark') {
      document.documentElement.classList.add('dark');
    } else {
      document.documentElement.classList.remove('dark');
    }
    document.documentElement.dir = settings.language === 'ur' ? 'rtl' : 'ltr';
    document.documentElement.lang = settings.language;
  }, [settings]);

  useEffect(() => {
    peersRef.current = peers;
  }, [peers]);

  useEffect(() => {
    activeConvRef.current = activeConvId;
  }, [activeConvId]);

  useEffect(() => {
    activeCallRef.current = activeCall;
  }, [activeCall]);

  const showToast = useCallback((msg: string) => {
    setToast(msg);
    setTimeout(() => {
      setToast((curr) => (curr === msg ? null : curr));
    }, 3500);
  }, []);

  const refreshMeshInspector = useCallback(() => {
    setMeshRoutes(meshRouterRef.current.getRoutes());
    setMeshLogs(meshRouterRef.current.getLogs());
    setQueuedCount(meshRouterRef.current.getQueuedCount());
  }, []);

  const broadcastEnvelope = useCallback((envelope: MeshEnvelope) => {
    meshRouterRef.current.markSeen(envelope.packetId);
    bcTransportRef.current.broadcast(envelope);
    rtcManualRef.current?.broadcast(envelope);
  }, []);

  const getOrDeriveKey = useCallback(async (peerId: string, peerPubKey?: JsonWebKey): Promise<CryptoKey | null> => {
    const cached = sharedKeysRef.current.get(peerId);
    if (cached) return cached;
    const me = profileRef.current;
    if (!me || !peerPubKey) return null;
    try {
      const derived = await deriveSharedAesKey(me.privateKeyJwk, peerPubKey);
      sharedKeysRef.current.set(peerId, derived);
      return derived;
    } catch {
      return null;
    }
  }, []);

  const effectiveDisplayName = useCallback((p: LocalProfile, s: AppSettings) => {
    return p.anonymousMode ? p.anonymousAlias : p.displayName;
  }, []);

  const ensureConversation = useCallback(
    async (conv: Conversation) => {
      setConversations((prev) => {
        const exists = prev.find((c) => c.id === conv.id);
        const next = exists
          ? prev.map((c) => (c.id === conv.id ? { ...c, ...conv, pinned: c.pinned, muted: c.muted } : c))
          : [conv, ...prev];
        return next;
      });
      await localDb.saveConversation(conv);
    },
    []
  );

  // Hydrate from IndexedDB on boot
  useEffect(() => {
    let mounted = true;
    (async () => {
      const [savedProfile, savedSettings, savedPeers, savedConvs, savedMsgs, savedRooms, savedCalls] =
        await Promise.all([
          localDb.getProfile(),
          localDb.getSettings(),
          localDb.getPeers(),
          localDb.getConversations(),
          localDb.getMessages(),
          localDb.getRooms(),
          localDb.getCalls(),
        ]);
      if (!mounted) return;
      setProfile(savedProfile);
      setSettings(savedSettings);
      setPeers(
        savedPeers.map((p) =>
          p.status === 'connected' ? { ...p, status: 'out_of_range' } : p
        )
      );

      // Ensure Everyone Nearby public room exists
      const hasEveryone = savedRooms.some((r) => r.id === EVERYONE_ROOM_ID);
      const initialRooms = hasEveryone
        ? savedRooms
        : [
            {
              id: EVERYONE_ROOM_ID,
              name: 'Everyone Nearby',
              creatorId: 'system',
              creatorName: 'Local Mesh',
              hasPassword: false,
              isPublicEveryone: true,
              memberIds: [],
              createdAt: Date.now(),
            },
            ...savedRooms,
          ];
      if (!hasEveryone) {
        await localDb.saveRoom(initialRooms[0]);
      }

      const hasEveryoneConv = savedConvs.some((c) => c.id === EVERYONE_ROOM_ID);
      const initialConvs = hasEveryoneConv
        ? savedConvs
        : [
            {
              id: EVERYONE_ROOM_ID,
              type: 'room' as const,
              title: 'Everyone Nearby',
              avatar: { color: '#0D9488', initials: 'EN' },
              roomId: EVERYONE_ROOM_ID,
              pinned: true,
              muted: false,
              unreadCount: 0,
              lastMessageText: 'Open local mesh channel (rate-limited)',
              lastMessageAt: Date.now(),
            },
            ...savedConvs,
          ];
      if (!hasEveryoneConv) {
        await localDb.saveConversation(initialConvs[0]);
      }

      setRooms(initialRooms);
      setConversations(initialConvs);
      // Filter expired disappearing messages on load
      const now = Date.now();
      setMessages(savedMsgs.filter((m) => !m.expiresAt || m.expiresAt > now));
      setCalls(savedCalls.sort((a, b) => b.startedAt - a.startedAt));
      setHydrated(true);
    })();
    return () => {
      mounted = false;
    };
  }, []);

  // Periodic cleanup for disappearing messages
  useEffect(() => {
    const timer = window.setInterval(() => {
      const now = Date.now();
      setMessages((prev) => {
        const expired = prev.filter((m) => m.expiresAt && m.expiresAt <= now);
        if (expired.length === 0) return prev;
        expired.forEach((m) => localDb.deleteMessage(m.id));
        return prev.filter((m) => !m.expiresAt || m.expiresAt > now);
      });
    }, 3000);
    return () => clearInterval(timer);
  }, []);

  const handleIncomingCallSignal = useCallback(
    async (env: MeshEnvelope) => {
      const me = profileRef.current;
      if (!me) return;
      const sig = env.payload as CallSignalPayload;
      if (!sig || !sig.callId) return;

      if (sig.action === 'offer' && sig.sdp) {
        if (activeCallRef.current && activeCallRef.current.status !== 'ended') {
          broadcastEnvelope({
            type: 'CALL_SIGNAL',
            packetId: makeId('pkt'),
            originId: me.deviceId,
            originName: effectiveDisplayName(me, settingsRef.current),
            originAvatar: me.avatar,
            targetId: env.originId,
            ttl: MAX_MESH_TTL,
            hopCount: 0,
            trail: [me.deviceId],
            timestamp: Date.now(),
            payload: { action: 'busy', callId: sig.callId, callType: sig.callType } satisfies CallSignalPayload,
          });
          return;
        }
        pendingOfferRef.current = {
          callId: sig.callId,
          peerId: env.originId,
          callType: sig.callType,
          sdp: sig.sdp,
        };
        ringtoneRef.current.start();
        setActiveCall({
          callId: sig.callId,
          peerId: env.originId,
          peerName: env.originName,
          peerAvatar: env.originAvatar,
          callType: sig.callType,
          direction: 'incoming',
          status: 'ringing',
          startedAt: Date.now(),
          micMuted: false,
          speakerOn: true,
          cameraOn: sig.callType === 'video',
          localStream: null,
          remoteStream: null,
        });
      } else if (sig.action === 'answer' && sig.sdp && callSessionRef.current) {
        await callSessionRef.current.handleAnswer(sig.sdp);
        setActiveCall((prev) =>
          prev && prev.callId === sig.callId
            ? { ...prev, status: 'connected', connectedAt: prev.connectedAt ?? Date.now() }
            : prev
        );
      } else if (sig.action === 'ice' && sig.candidate && callSessionRef.current) {
        await callSessionRef.current.addIceCandidate(sig.candidate);
      } else if (sig.action === 'hangup' || sig.action === 'reject' || sig.action === 'busy') {
        ringtoneRef.current.stop();
        const current = activeCallRef.current;
        if (current && current.callId === sig.callId) {
          callSessionRef.current?.close();
          callSessionRef.current = null;
          const duration = current.connectedAt ? Math.round((Date.now() - current.connectedAt) / 1000) : 0;
          const record: CallRecord = {
            id: current.callId,
            peerId: current.peerId,
            peerName: current.peerName,
            peerAvatar: current.peerAvatar,
            direction: current.direction,
            callType: current.callType,
            outcome:
              sig.action === 'reject'
                ? 'rejected'
                : current.connectedAt
                ? 'answered'
                : 'missed',
            startedAt: current.startedAt,
            durationSec: duration,
            transport: 'broadcast_p2p',
          };
          setCalls((prev) => [record, ...prev]);
          localDb.saveCall(record);
          setActiveCall(null);
          if (sig.action === 'reject') showToast('Call declined');
          if (sig.action === 'busy') showToast('Peer is on another call');
        }
      }
    },
    [broadcastEnvelope, effectiveDisplayName, showToast]
  );

  // Main incoming envelope handler
  const handleEnvelope = useCallback(
    async (env: MeshEnvelope, viaTransport: 'broadcast_p2p' | 'webrtc_lan') => {
      const me = profileRef.current;
      const curSettings = settingsRef.current;
      if (!me) return;
      if (env.originId === me.deviceId) return;

      if (meshRouterRef.current.hasSeen(env.packetId)) {
        return;
      }
      meshRouterRef.current.markSeen(env.packetId);

      // Blocked check
      const existingPeer = peersRef.current.find((p) => p.deviceId === env.originId);
      if (existingPeer?.blocked) return;

      // Record mesh route to origin
      const nextHopId = env.trail.length > 0 ? env.trail[env.trail.length - 1] : env.originId;
      meshRouterRef.current.recordRoute(
        env.originId,
        env.originName,
        nextHopId,
        env.originName,
        env.hopCount,
        env.ttl
      );

      // Update or add peer discovery info
      if (env.type === 'BEACON' || env.type === 'CONN_REQUEST' || env.type === 'CONN_ACCEPT') {
        const prev = peersRef.current.find((p) => p.deviceId === env.originId);
        let nextStatus = prev?.status ?? 'discovered';
        let nextTrusted = prev?.trusted ?? false;

        if (env.type === 'BEACON') {
          if (prev?.status === 'out_of_range') {
            nextStatus = prev.trusted && curSettings.autoConnectTrusted ? 'connected' : 'discovered';
          }
        } else if (env.type === 'CONN_REQUEST' && env.targetId === me.deviceId) {
          if (curSettings.whoCanConnect === 'trusted_only' && !prev?.trusted) {
            return;
          }
          if (prev?.trusted && curSettings.autoConnectTrusted) {
            nextStatus = 'connected';
            // Auto-accept trusted device
            broadcastEnvelope({
              type: 'CONN_ACCEPT',
              packetId: makeId('pkt'),
              originId: me.deviceId,
              originName: effectiveDisplayName(me, curSettings),
              originAvatar: me.avatar,
              originPublicKeyJwk: me.publicKeyJwk,
              targetId: env.originId,
              ttl: MAX_MESH_TTL,
              hopCount: 0,
              trail: [me.deviceId],
              timestamp: Date.now(),
              payload: {},
            });
          } else {
            nextStatus = 'request_received';
            showToast(`${env.originName} wants to connect`);
          }
        } else if (env.type === 'CONN_ACCEPT' && env.targetId === me.deviceId) {
          nextStatus = 'connected';
          nextTrusted = true;
          showToast(`Connected securely with ${env.originName}`);
        }

        const fingerprint = env.originPublicKeyJwk
          ? await computeSafetyFingerprint(me.publicKeyJwk, env.originPublicKeyJwk)
          : prev?.verifiedFingerprint;

        const updatedPeer: PeerDevice = {
          deviceId: env.originId,
          displayName: env.originName,
          avatar: env.originAvatar,
          publicKeyJwk: env.originPublicKeyJwk ?? prev?.publicKeyJwk,
          status: nextStatus,
          transport: env.hopCount > 0 ? 'mesh_relay' : viaTransport,
          signalStrength: env.hopCount === 0 ? 'strong' : env.hopCount === 1 ? 'medium' : 'weak',
          hopCount: env.hopCount,
          viaDeviceId: env.hopCount > 0 ? env.trail[env.trail.length - 1] : undefined,
          lastSeenAt: Date.now(),
          trusted: nextTrusted,
          blocked: prev?.blocked ?? false,
          verifiedFingerprint: fingerprint,
          isTyping: prev?.isTyping ?? false,
        };

        setPeers((curr) => {
          const idx = curr.findIndex((p) => p.deviceId === updatedPeer.deviceId);
          if (idx >= 0) {
            const copy = [...curr];
            copy[idx] = updatedPeer;
            return copy;
          }
          return [updatedPeer, ...curr];
        });
        await localDb.savePeer(updatedPeer);

        if (nextStatus === 'connected') {
          const conv: Conversation = {
            id: updatedPeer.deviceId,
            type: 'direct',
            title: updatedPeer.displayName,
            avatar: updatedPeer.avatar,
            peerDeviceId: updatedPeer.deviceId,
            pinned: false,
            muted: false,
            unreadCount: 0,
            lastMessageText: 'End-to-end encrypted P2P chat',
            lastMessageAt: Date.now(),
          };
          setConversations((curr) => {
            if (curr.some((c) => c.id === conv.id)) return curr;
            localDb.saveConversation(conv);
            return [conv, ...curr];
          });

          // Flush queued store-and-forward messages for this peer
          const queued = meshRouterRef.current.popQueuedForPeer(updatedPeer.deviceId);
          for (const q of queued) {
            broadcastEnvelope(q);
            setMessages((curr) =>
              curr.map((m) =>
                m.id === q.packetId ? { ...m, status: 'sent' } : m
              )
            );
          }
        }
      }

      if (env.type === 'BEACON_OFF') {
        setPeers((curr) =>
          curr.map((p) =>
            p.deviceId === env.originId ? { ...p, status: 'out_of_range' } : p
          )
        );
      }

      if (env.type === 'CONN_REJECT' && env.targetId === me.deviceId) {
        setPeers((curr) =>
          curr.map((p) =>
            p.deviceId === env.originId ? { ...p, status: 'rejected' } : p
          )
        );
        showToast(`${env.originName} declined the connection request`);
      }

      if (env.type === 'TYPING' && env.targetId === me.deviceId) {
        const isTyping = Boolean((env.payload as { typing?: boolean })?.typing);
        setPeers((curr) =>
          curr.map((p) => (p.deviceId === env.originId ? { ...p, isTyping } : p))
        );
      }

      if (env.type === 'ACK_DELIVERED' && env.targetId === me.deviceId) {
        const msgId = (env.payload as { messageId?: string })?.messageId;
        if (msgId) {
          setMessages((curr) =>
            curr.map((m) => {
              if (m.id === msgId && (m.status === 'sent' || m.status === 'pending')) {
                const updated = { ...m, status: 'delivered' as const };
                localDb.saveMessage(updated);
                return updated;
              }
              return m;
            })
          );
        }
      }

      if (env.type === 'ACK_READ' && env.targetId === me.deviceId) {
        const msgIds = (env.payload as { messageIds?: string[] })?.messageIds ?? [];
        if (msgIds.length > 0) {
          setMessages((curr) =>
            curr.map((m) => {
              if (msgIds.includes(m.id)) {
                const updated = { ...m, status: 'read' as const };
                localDb.saveMessage(updated);
                return updated;
              }
              return m;
            })
          );
        }
      }

      if (env.type === 'ROOM_ANNOUNCE') {
        const room = env.payload as NearbyRoom;
        if (room?.id) {
          setRooms((curr) => {
            if (curr.some((r) => r.id === room.id)) return curr;
            localDb.saveRoom(room);
            return [room, ...curr];
          });
        }
      }

      if (env.type === 'CHAT_PACKET' || env.type === 'SOS_ALERT') {
        const isDirectForMe = env.targetId === me.deviceId;
        const isRoomForMe = env.targetId.startsWith('room:');
        const isBroadcastAll = env.targetId === 'BROADCAST_ALL';

        if (isDirectForMe || isRoomForMe || isBroadcastAll) {
          // Rate limit public Everyone Nearby channel (max 5 msgs per 10s per sender)
          if (env.targetId === EVERYONE_ROOM_ID) {
            const now = Date.now();
            const history = (rateLimitRef.current.get(env.originId) ?? []).filter(
              (t) => now - t < 10_000
            );
            if (history.length >= 5) {
              return;
            }
            rateLimitRef.current.set(env.originId, [...history, now]);
          }

          const wire = env.payload as EncryptedWirePayload;
          let decoded: DecryptedMessageContent | null = null;

          if (wire.encrypted && wire.ciphertextB64 && wire.ivB64) {
            const pubKey =
              env.originPublicKeyJwk ??
              peersRef.current.find((p) => p.deviceId === env.originId)?.publicKeyJwk;
            const sharedKey = await getOrDeriveKey(env.originId, pubKey);
            if (sharedKey) {
              try {
                const plain = await decryptPayload(sharedKey, wire.ciphertextB64, wire.ivB64);
                decoded = JSON.parse(plain) as DecryptedMessageContent;
              } catch {
                decoded = { kind: 'text', text: '[Unable to decrypt packet — key mismatch]' };
              }
            }
          } else if (wire.plainJson) {
            decoded = JSON.parse(wire.plainJson) as DecryptedMessageContent;
          }

          if (decoded) {
            const convId = isDirectForMe
              ? env.originId
              : isRoomForMe
              ? env.targetId
              : EVERYONE_ROOM_ID;

            const newMsg: ChatMessage = {
              id: env.packetId,
              conversationId: convId,
              senderId: env.originId,
              senderName: env.originName,
              recipientId: env.targetId,
              kind: env.type === 'SOS_ALERT' ? 'sos' : decoded.kind,
              text: decoded.text,
              attachment: decoded.attachment,
              replyTo: decoded.replyTo,
              forwardedFrom: decoded.forwardedFrom,
              timestamp: env.timestamp,
              status: 'delivered',
              deliveryPath: env.hopCount > 0 ? 'relayed' : 'direct',
              hopCount: env.hopCount,
              relayTrail: env.trail,
              encrypted: Boolean(wire.encrypted),
              expiresAt: decoded.expiresAt,
            };

            setMessages((curr) => {
              if (curr.some((m) => m.id === newMsg.id)) return curr;
              localDb.saveMessage(newMsg);
              return [...curr, newMsg];
            });

            const isOpen = activeConvRef.current === convId;
            const convTitle = isDirectForMe
              ? env.originName
              : rooms.find((r) => r.id === convId)?.name ?? 'Everyone Nearby';

            setConversations((curr) => {
              const existing = curr.find((c) => c.id === convId);
              const updatedConv: Conversation = existing
                ? {
                    ...existing,
                    title: isDirectForMe ? env.originName : existing.title,
                    lastMessageText: newMsg.kind === 'sos' ? `SOS: ${newMsg.text}` : newMsg.text || `[${newMsg.kind}]`,
                    lastMessageAt: newMsg.timestamp,
                    unreadCount: isOpen ? 0 : existing.unreadCount + 1,
                  }
                : {
                    id: convId,
                    type: isDirectForMe ? 'direct' : 'room',
                    title: convTitle,
                    avatar: env.originAvatar,
                    peerDeviceId: isDirectForMe ? env.originId : undefined,
                    roomId: isRoomForMe ? convId : undefined,
                    pinned: false,
                    muted: false,
                    unreadCount: isOpen ? 0 : 1,
                    lastMessageText: newMsg.text || `[${newMsg.kind}]`,
                    lastMessageAt: newMsg.timestamp,
                  };
              localDb.saveConversation(updatedConv);
              return existing
                ? curr.map((c) => (c.id === convId ? updatedConv : c))
                : [updatedConv, ...curr];
            });

            meshRouterRef.current.addLog({
              packetId: env.packetId,
              fromName: env.originName,
              toName: effectiveDisplayName(me, curSettings),
              action: 'delivered',
              hopCount: env.hopCount,
              ttl: env.ttl,
              note: env.hopCount > 0 ? `Delivered via ${env.hopCount} mesh hop(s)` : 'Direct delivery',
            });

            if (isDirectForMe) {
              broadcastEnvelope({
                type: 'ACK_DELIVERED',
                packetId: makeId('ack'),
                originId: me.deviceId,
                originName: effectiveDisplayName(me, curSettings),
                originAvatar: me.avatar,
                targetId: env.originId,
                ttl: MAX_MESH_TTL,
                hopCount: 0,
                trail: [me.deviceId],
                timestamp: Date.now(),
                payload: { messageId: env.packetId },
              });
              if (isOpen) {
                broadcastEnvelope({
                  type: 'ACK_READ',
                  packetId: makeId('ackr'),
                  originId: me.deviceId,
                  originName: effectiveDisplayName(me, curSettings),
                  originAvatar: me.avatar,
                  targetId: env.originId,
                  ttl: MAX_MESH_TTL,
                  hopCount: 0,
                  trail: [me.deviceId],
                  timestamp: Date.now(),
                  payload: { messageIds: [env.packetId] },
                });
              }
            }

            if (env.type === 'SOS_ALERT') {
              showToast(`EMERGENCY SOS from ${env.originName}`);
            }

            if (curSettings.notificationsEnabled && !isOpen && typeof Notification !== 'undefined' && Notification.permission === 'granted') {
              new Notification(`${env.originName} (NearChat)`, {
                body: newMsg.text || `Sent a ${newMsg.kind.replace('_', ' ')}`,
              });
            }
          }
        }

        // Mesh forwarding if packet isn't exclusively for us (or is broadcast/room)
        if (env.targetId !== me.deviceId) {
          const { relay, nextEnvelope } = meshRouterRef.current.shouldRelay(env);
          if (relay && nextEnvelope) {
            bcTransportRef.current.broadcast(nextEnvelope);
            rtcManualRef.current?.broadcast(nextEnvelope);
            meshRouterRef.current.addLog({
              packetId: env.packetId,
              fromName: env.originName,
              toName: env.targetId,
              action: 'relayed',
              hopCount: nextEnvelope.hopCount,
              ttl: nextEnvelope.ttl,
              note: 'Relayed encrypted payload without decrypting',
            });
          }
        }
      }

      if (env.type === 'CALL_SIGNAL' && env.targetId === me.deviceId) {
        await handleIncomingCallSignal(env);
      }

      if (env.type === 'PTT_AUDIO') {
        const audioDataUrl = (env.payload as { dataUrl?: string })?.dataUrl;
        if (audioDataUrl) {
          const audio = new Audio(audioDataUrl);
          audio.play().catch(() => {});
          showToast(`Walkie-Talkie from ${env.originName}`);
        }
      }

      refreshMeshInspector();
    },
    [broadcastEnvelope, effectiveDisplayName, getOrDeriveKey, handleIncomingCallSignal, refreshMeshInspector, rooms, showToast]
  );

  // Start transports & periodic beacon
  useEffect(() => {
    if (!hydrated || !profile) return;
    const bc = bcTransportRef.current;
    bc.start((env, via) => {
      handleEnvelope(env, via);
    });

    if (!rtcManualRef.current) {
      rtcManualRef.current = new WebRtcManualTransport((state) => {
        setWebrtcManualState(state);
      });
    }
    rtcManualRef.current.start((env, via) => {
      handleEnvelope(env, via);
    });

    const emitBeacon = () => {
      const me = profileRef.current;
      const curSettings = settingsRef.current;
      if (!me || !curSettings.nearbyEnabled || !curSettings.discoverable) return;
      bc.broadcast({
        type: 'BEACON',
        packetId: makeId('bcn'),
        originId: me.deviceId,
        originName: effectiveDisplayName(me, curSettings),
        originAvatar: me.avatar,
        originPublicKeyJwk: me.publicKeyJwk,
        targetId: 'ALL',
        ttl: 3,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: Date.now(),
        payload: {},
      });
      rtcManualRef.current?.broadcast({
        type: 'BEACON',
        packetId: makeId('bcn'),
        originId: me.deviceId,
        originName: effectiveDisplayName(me, curSettings),
        originAvatar: me.avatar,
        originPublicKeyJwk: me.publicKeyJwk,
        targetId: 'ALL',
        ttl: 3,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: Date.now(),
        payload: {},
      });
    };

    emitBeacon();
    const intervalMs = settings.batterySaverMode ? 6000 : 2500;
    const beaconTimer = window.setInterval(emitBeacon, intervalMs);

    // Out of range detector
    const expiryTimer = window.setInterval(() => {
      const now = Date.now();
      setPeers((curr) => {
        let changed = false;
        const next = curr.map((p) => {
          if (p.status === 'connected' || p.status === 'discovered') {
            if (now - p.lastSeenAt > 9500) {
              changed = true;
              return { ...p, status: 'out_of_range' as const };
            }
          }
          return p;
        });
        return changed ? next : curr;
      });
    }, 3500);

    return () => {
      clearInterval(beaconTimer);
      clearInterval(expiryTimer);
      bc.stop();
    };
  }, [effectiveDisplayName, handleEnvelope, hydrated, profile, settings.batterySaverMode]);

  const createLocalProfile = useCallback(
    async (displayName: string, avatar: AvatarConfig, language: AppLanguage) => {
      const keys = await generateIdentityKeyPair();
      const newProfile: LocalProfile = {
        deviceId: makeId('dev'),
        displayName: displayName.trim() || 'NearChat User',
        anonymousMode: false,
        anonymousAlias: `Anon-${Math.floor(1000 + Math.random() * 9000)}`,
        avatar,
        publicKeyJwk: keys.publicKeyJwk,
        privateKeyJwk: keys.privateKeyJwk,
        createdAt: Date.now(),
      };
      const nextSettings: AppSettings = { ...settingsRef.current, language };
      await localDb.saveProfile(newProfile);
      await localDb.saveSettings(nextSettings);
      setProfile(newProfile);
      setSettings(nextSettings);
    },
    []
  );

  const updateProfile = useCallback(async (patch: Partial<LocalProfile>) => {
    const curr = profileRef.current;
    if (!curr) return;
    const next = { ...curr, ...patch };
    setProfile(next);
    await localDb.saveProfile(next);
  }, []);

  const updateSettings = useCallback(
    async (patch: Partial<AppSettings>) => {
      const next = { ...settingsRef.current, ...patch };
      setSettings(next);
      await localDb.saveSettings(next);
      if (patch.nearbyEnabled === false || patch.discoverable === false) {
        const me = profileRef.current;
        if (me) {
          bcTransportRef.current.broadcast({
            type: 'BEACON_OFF',
            packetId: makeId('off'),
            originId: me.deviceId,
            originName: effectiveDisplayName(me, next),
            originAvatar: me.avatar,
            targetId: 'ALL',
            ttl: 2,
            hopCount: 0,
            trail: [me.deviceId],
            timestamp: Date.now(),
            payload: {},
          });
        }
      }
    },
    [effectiveDisplayName]
  );

  const sendConnectionRequest = useCallback(
    async (peerId: string) => {
      const me = profileRef.current;
      if (!me) return;
      setPeers((curr) =>
        curr.map((p) => (p.deviceId === peerId ? { ...p, status: 'request_sent' } : p))
      );
      broadcastEnvelope({
        type: 'CONN_REQUEST',
        packetId: makeId('req'),
        originId: me.deviceId,
        originName: effectiveDisplayName(me, settingsRef.current),
        originAvatar: me.avatar,
        originPublicKeyJwk: me.publicKeyJwk,
        targetId: peerId,
        ttl: MAX_MESH_TTL,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: Date.now(),
        payload: {},
      });
    },
    [broadcastEnvelope, effectiveDisplayName]
  );

  const acceptConnectionRequest = useCallback(
    async (peerId: string) => {
      const me = profileRef.current;
      const peer = peersRef.current.find((p) => p.deviceId === peerId);
      if (!me || !peer) return;
      const updated: PeerDevice = { ...peer, status: 'connected', trusted: true };
      setPeers((curr) => curr.map((p) => (p.deviceId === peerId ? updated : p)));
      await localDb.savePeer(updated);
      await ensureConversation({
        id: peer.deviceId,
        type: 'direct',
        title: peer.displayName,
        avatar: peer.avatar,
        peerDeviceId: peer.deviceId,
        pinned: false,
        muted: false,
        unreadCount: 0,
        lastMessageText: 'End-to-end encrypted P2P chat',
        lastMessageAt: Date.now(),
      });
      broadcastEnvelope({
        type: 'CONN_ACCEPT',
        packetId: makeId('acc'),
        originId: me.deviceId,
        originName: effectiveDisplayName(me, settingsRef.current),
        originAvatar: me.avatar,
        originPublicKeyJwk: me.publicKeyJwk,
        targetId: peerId,
        ttl: MAX_MESH_TTL,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: Date.now(),
        payload: {},
      });
      setActiveConvId(peer.deviceId);
    },
    [broadcastEnvelope, effectiveDisplayName, ensureConversation]
  );

  const declineConnectionRequest = useCallback(
    async (peerId: string) => {
      const me = profileRef.current;
      if (!me) return;
      setPeers((curr) =>
        curr.map((p) => (p.deviceId === peerId ? { ...p, status: 'rejected' } : p))
      );
      broadcastEnvelope({
        type: 'CONN_REJECT',
        packetId: makeId('rej'),
        originId: me.deviceId,
        originName: effectiveDisplayName(me, settingsRef.current),
        originAvatar: me.avatar,
        targetId: peerId,
        ttl: MAX_MESH_TTL,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: Date.now(),
        payload: {},
      });
    },
    [broadcastEnvelope, effectiveDisplayName]
  );

  const sendMessage = useCallback(
    async (params: {
      conversationId: string;
      text: string;
      kind?: MessageKind;
      attachment?: AttachmentData;
      replyTo?: ReplyPreview;
      forwardedFrom?: string;
    }) => {
      const me = profileRef.current;
      const curSettings = settingsRef.current;
      if (!me) return;

      const isRoom = params.conversationId.startsWith('room:');
      const targetId = params.conversationId;
      const peer = !isRoom ? peersRef.current.find((p) => p.deviceId === targetId) : undefined;
      const msgId = makeId('msg');
      const now = Date.now();
      const expiresAt =
        curSettings.disappearingTimerSec > 0 ? now + curSettings.disappearingTimerSec * 1000 : undefined;

      const content: DecryptedMessageContent = {
        kind: params.kind ?? 'text',
        text: params.text,
        attachment: params.attachment,
        replyTo: params.replyTo,
        forwardedFrom: params.forwardedFrom,
        expiresAt,
      };

      let wirePayload: EncryptedWirePayload;
      let isEncrypted = false;
      if (!isRoom) {
        if (!peer?.publicKeyJwk) {
          showToast('Encryption failed: peer public key unavailable. Private message aborted.');
          return;
        }
        const sharedKey = await getOrDeriveKey(peer.deviceId, peer.publicKeyJwk);
        if (!sharedKey) {
          showToast('Encryption failed: unable to derive ECDH shared secret. Message aborted.');
          return;
        }
        const enc = await encryptPayload(sharedKey, JSON.stringify(content));
        wirePayload = {
          encrypted: true,
          ciphertextB64: enc.ciphertextB64,
          ivB64: enc.ivB64,
        };
        isEncrypted = true;
      } else {
        wirePayload = { encrypted: false, plainJson: JSON.stringify(content) };
      }

      const envelope: MeshEnvelope = {
        type: 'CHAT_PACKET',
        packetId: msgId,
        originId: me.deviceId,
        originName: effectiveDisplayName(me, curSettings),
        originAvatar: me.avatar,
        originPublicKeyJwk: me.publicKeyJwk,
        targetId,
        ttl: MAX_MESH_TTL,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: now,
        payload: wirePayload,
      };

      const isPeerOnline = isRoom || peer?.status === 'connected';
      const localMsg: ChatMessage = {
        id: msgId,
        conversationId: params.conversationId,
        senderId: me.deviceId,
        senderName: effectiveDisplayName(me, curSettings),
        recipientId: targetId,
        kind: content.kind,
        text: content.text,
        attachment: content.attachment,
        replyTo: content.replyTo,
        forwardedFrom: content.forwardedFrom,
        timestamp: now,
        status: isPeerOnline ? 'sent' : 'pending',
        deliveryPath: peer?.hopCount && peer.hopCount > 0 ? 'relayed' : 'direct',
        hopCount: peer?.hopCount ?? 0,
        relayTrail: [me.deviceId],
        encrypted: isEncrypted,
        expiresAt,
      };

      setMessages((curr) => [...curr, localMsg]);
      await localDb.saveMessage(localMsg);

      setConversations((curr) =>
        curr.map((c) => {
          if (c.id !== params.conversationId) return c;
          const updated: Conversation = {
            ...c,
            lastMessageText: content.text || `[${content.kind.replace('_', ' ')}]`,
            lastMessageAt: now,
            lastMessageStatus: localMsg.status,
          };
          localDb.saveConversation(updated);
          return updated;
        })
      );

      if (isPeerOnline) {
        broadcastEnvelope(envelope);
        meshRouterRef.current.addLog({
          packetId: msgId,
          fromName: effectiveDisplayName(me, curSettings),
          toName: peer?.displayName ?? params.conversationId,
          action: 'originated',
          hopCount: 0,
          ttl: MAX_MESH_TTL,
          note: isEncrypted ? 'E2EE AES-256-GCM packet transmitted' : 'Room broadcast transmitted',
        });
      } else {
        meshRouterRef.current.enqueueStoreAndForward(envelope, peer?.displayName ?? targetId);
      }
      refreshMeshInspector();
    },
    [broadcastEnvelope, effectiveDisplayName, getOrDeriveKey, refreshMeshInspector, showToast]
  );

  const sendTyping = useCallback(
    (peerId: string, typing: boolean) => {
      const me = profileRef.current;
      if (!me || peerId.startsWith('room:')) return;
      broadcastEnvelope({
        type: 'TYPING',
        packetId: makeId('typ'),
        originId: me.deviceId,
        originName: effectiveDisplayName(me, settingsRef.current),
        originAvatar: me.avatar,
        targetId: peerId,
        ttl: 2,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: Date.now(),
        payload: { typing },
      });
    },
    [broadcastEnvelope, effectiveDisplayName]
  );

  const openConversation = useCallback(
    async (convId: string) => {
      setActiveConvId(convId);
      setConversations((curr) =>
        curr.map((c) => {
          if (c.id !== convId) return c;
          const updated = { ...c, unreadCount: 0 };
          localDb.saveConversation(updated);
          return updated;
        })
      );

      const me = profileRef.current;
      if (!me || convId.startsWith('room:')) return;
      const unreadIncoming = messages.filter(
        (m) => m.conversationId === convId && m.senderId !== me.deviceId && m.status !== 'read'
      );
      if (unreadIncoming.length > 0) {
        const ids = unreadIncoming.map((m) => m.id);
        setMessages((curr) =>
          curr.map((m) => {
            if (ids.includes(m.id)) {
              const u = { ...m, status: 'read' as const };
              localDb.saveMessage(u);
              return u;
            }
            return m;
          })
        );
        broadcastEnvelope({
          type: 'ACK_READ',
          packetId: makeId('ackr'),
          originId: me.deviceId,
          originName: effectiveDisplayName(me, settingsRef.current),
          originAvatar: me.avatar,
          targetId: convId,
          ttl: MAX_MESH_TTL,
          hopCount: 0,
          trail: [me.deviceId],
          timestamp: Date.now(),
          payload: { messageIds: ids },
        });
      }
    },
    [broadcastEnvelope, effectiveDisplayName, messages]
  );

  const createRoom = useCallback(
    async (name: string, password?: string) => {
      const me = profileRef.current;
      if (!me) return;
      const roomId = `room:${makeId('rm')}`;
      const passwordHash = password ? await sha256Hex(password) : undefined;
      const room: NearbyRoom = {
        id: roomId,
        name: name.trim() || 'Local Group',
        creatorId: me.deviceId,
        creatorName: effectiveDisplayName(me, settingsRef.current),
        hasPassword: Boolean(password),
        passwordHash,
        memberIds: [me.deviceId],
        createdAt: Date.now(),
      };
      setRooms((curr) => [room, ...curr]);
      await localDb.saveRoom(room);
      await ensureConversation({
        id: room.id,
        type: 'room',
        title: room.name,
        avatar: { color: '#0F766E', initials: room.name.slice(0, 2).toUpperCase() },
        roomId: room.id,
        pinned: false,
        muted: false,
        unreadCount: 0,
        lastMessageText: `Created by ${room.creatorName}`,
        lastMessageAt: Date.now(),
      });
      broadcastEnvelope({
        type: 'ROOM_ANNOUNCE',
        packetId: makeId('rma'),
        originId: me.deviceId,
        originName: effectiveDisplayName(me, settingsRef.current),
        originAvatar: me.avatar,
        targetId: 'ALL',
        ttl: MAX_MESH_TTL,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: Date.now(),
        payload: room,
      });
      setActiveConvId(room.id);
    },
    [broadcastEnvelope, effectiveDisplayName, ensureConversation]
  );

  const joinRoom = useCallback(
    async (room: NearbyRoom, passwordAttempt?: string): Promise<boolean> => {
      if (room.hasPassword && room.passwordHash) {
        const hash = await sha256Hex(passwordAttempt ?? '');
        if (hash !== room.passwordHash) {
          return false;
        }
      }
      await ensureConversation({
        id: room.id,
        type: 'room',
        title: room.name,
        avatar: { color: '#0F766E', initials: room.name.slice(0, 2).toUpperCase() },
        roomId: room.id,
        pinned: false,
        muted: false,
        unreadCount: 0,
        lastMessageText: `Joined ${room.name}`,
        lastMessageAt: Date.now(),
      });
      setActiveConvId(room.id);
      return true;
    },
    [ensureConversation]
  );

  const sendSosBroadcast = useCallback(
    async (note: string) => {
      const me = profileRef.current;
      if (!me) return;

      let coordsText = '';
      if (navigator.geolocation) {
        try {
          const pos = await new Promise<GeolocationPosition>((resolve, reject) =>
            navigator.geolocation.getCurrentPosition(resolve, reject, { timeout: 2500 })
          );
          coordsText = ` (${pos.coords.latitude.toFixed(4)}, ${pos.coords.longitude.toFixed(4)})`;
        } catch {
          coordsText = '';
        }
      }

      const fullText = `${note || 'EMERGENCY SOS: Need immediate assistance nearby.'}${coordsText}`;
      const content: DecryptedMessageContent = {
        kind: 'sos',
        text: fullText,
      };
      const packetId = makeId('sos');
      const now = Date.now();
      broadcastEnvelope({
        type: 'SOS_ALERT',
        packetId,
        originId: me.deviceId,
        originName: effectiveDisplayName(me, settingsRef.current),
        originAvatar: me.avatar,
        originPublicKeyJwk: me.publicKeyJwk,
        targetId: 'BROADCAST_ALL',
        ttl: MAX_MESH_TTL,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: now,
        payload: { encrypted: false, plainJson: JSON.stringify(content) } satisfies EncryptedWirePayload,
      });

      const localMsg: ChatMessage = {
        id: packetId,
        conversationId: EVERYONE_ROOM_ID,
        senderId: me.deviceId,
        senderName: effectiveDisplayName(me, settingsRef.current),
        recipientId: 'BROADCAST_ALL',
        kind: 'sos',
        text: fullText,
        timestamp: now,
        status: 'sent',
        deliveryPath: 'direct',
        hopCount: 0,
        relayTrail: [me.deviceId],
        encrypted: false,
      };
      setMessages((curr) => [...curr, localMsg]);
      await localDb.saveMessage(localMsg);
      setActiveConvId(EVERYONE_ROOM_ID);
      showToast('SOS Emergency broadcast transmitted to nearby mesh');
    },
    [broadcastEnvelope, effectiveDisplayName, showToast]
  );

  // Calling controls
  const startCall = useCallback(
    async (peerId: string, callType: 'voice' | 'video') => {
      const me = profileRef.current;
      const peer = peersRef.current.find((p) => p.deviceId === peerId);
      if (!me || !peer) return;

      const callId = makeId('call');
      const session = new WebRtcCallSession(
        (candidate) => {
          broadcastEnvelope({
            type: 'CALL_SIGNAL',
            packetId: makeId('ice'),
            originId: me.deviceId,
            originName: effectiveDisplayName(me, settingsRef.current),
            originAvatar: me.avatar,
            targetId: peerId,
            ttl: MAX_MESH_TTL,
            hopCount: 0,
            trail: [me.deviceId],
            timestamp: Date.now(),
            payload: { action: 'ice', callId, callType, candidate } satisfies CallSignalPayload,
          });
        },
        (remoteStream) => {
          setActiveCall((prev) => (prev ? { ...prev, remoteStream, status: 'connected', connectedAt: prev.connectedAt ?? Date.now() } : prev));
        },
        (state) => {
          if (state === 'connected') {
            setActiveCall((prev) => (prev ? { ...prev, status: 'connected', connectedAt: prev.connectedAt ?? Date.now() } : prev));
          }
        }
      );

      callSessionRef.current = session;
      setActiveCall({
        callId,
        peerId,
        peerName: peer.displayName,
        peerAvatar: peer.avatar,
        callType,
        direction: 'outgoing',
        status: 'ringing',
        startedAt: Date.now(),
        micMuted: false,
        speakerOn: true,
        cameraOn: callType === 'video',
        localStream: null,
        remoteStream: null,
      });

      try {
        const localStream = await session.initLocalMedia(callType);
        setActiveCall((prev) => (prev ? { ...prev, localStream } : prev));
        const offer = await session.createOffer();
        broadcastEnvelope({
          type: 'CALL_SIGNAL',
          packetId: makeId('offr'),
          originId: me.deviceId,
          originName: effectiveDisplayName(me, settingsRef.current),
          originAvatar: me.avatar,
          targetId: peerId,
          ttl: MAX_MESH_TTL,
          hopCount: 0,
          trail: [me.deviceId],
          timestamp: Date.now(),
          payload: { action: 'offer', callId, callType, sdp: offer } satisfies CallSignalPayload,
        });
      } catch (err) {
        session.close();
        callSessionRef.current = null;
        setActiveCall(null);
        showToast(err instanceof Error ? err.message : 'Microphone/Camera permission denied');
      }
    },
    [broadcastEnvelope, effectiveDisplayName, showToast]
  );

  const acceptIncomingCall = useCallback(async () => {
    const me = profileRef.current;
    const pending = pendingOfferRef.current;
    const current = activeCallRef.current;
    if (!me || !pending || !current) return;

    ringtoneRef.current.stop();
    const session = new WebRtcCallSession(
      (candidate) => {
        broadcastEnvelope({
          type: 'CALL_SIGNAL',
          packetId: makeId('ice'),
          originId: me.deviceId,
          originName: effectiveDisplayName(me, settingsRef.current),
          originAvatar: me.avatar,
          targetId: pending.peerId,
          ttl: MAX_MESH_TTL,
          hopCount: 0,
          trail: [me.deviceId],
          timestamp: Date.now(),
          payload: { action: 'ice', callId: pending.callId, callType: pending.callType, candidate } satisfies CallSignalPayload,
        });
      },
      (remoteStream) => {
        setActiveCall((prev) => (prev ? { ...prev, remoteStream, status: 'connected', connectedAt: prev.connectedAt ?? Date.now() } : prev));
      },
      (state) => {
        if (state === 'connected') {
          setActiveCall((prev) => (prev ? { ...prev, status: 'connected', connectedAt: prev.connectedAt ?? Date.now() } : prev));
        }
      }
    );

    callSessionRef.current = session;
    try {
      const localStream = await session.initLocalMedia(pending.callType);
      const answer = await session.handleOfferCreateAnswer(pending.sdp);
      setActiveCall((prev) =>
        prev ? { ...prev, localStream, status: 'connecting' } : prev
      );
      broadcastEnvelope({
        type: 'CALL_SIGNAL',
        packetId: makeId('ans'),
        originId: me.deviceId,
        originName: effectiveDisplayName(me, settingsRef.current),
        originAvatar: me.avatar,
        targetId: pending.peerId,
        ttl: MAX_MESH_TTL,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: Date.now(),
        payload: { action: 'answer', callId: pending.callId, callType: pending.callType, sdp: answer } satisfies CallSignalPayload,
      });
      pendingOfferRef.current = null;
    } catch (err) {
      session.close();
      callSessionRef.current = null;
      setActiveCall(null);
      showToast(err instanceof Error ? err.message : 'Unable to access microphone/camera');
    }
  }, [broadcastEnvelope, effectiveDisplayName, showToast]);

  const endOrRejectCall = useCallback(() => {
    ringtoneRef.current.stop();
    const me = profileRef.current;
    const current = activeCallRef.current;
    if (!current) return;

    const action = current.direction === 'incoming' && current.status === 'ringing' ? 'reject' : 'hangup';
    if (me) {
      broadcastEnvelope({
        type: 'CALL_SIGNAL',
        packetId: makeId('hang'),
        originId: me.deviceId,
        originName: effectiveDisplayName(me, settingsRef.current),
        originAvatar: me.avatar,
        targetId: current.peerId,
        ttl: MAX_MESH_TTL,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: Date.now(),
        payload: { action, callId: current.callId, callType: current.callType } satisfies CallSignalPayload,
      });
    }

    callSessionRef.current?.close();
    callSessionRef.current = null;
    pendingOfferRef.current = null;

    const duration = current.connectedAt ? Math.round((Date.now() - current.connectedAt) / 1000) : 0;
    const record: CallRecord = {
      id: current.callId,
      peerId: current.peerId,
      peerName: current.peerName,
      peerAvatar: current.peerAvatar,
      direction: current.direction,
      callType: current.callType,
      outcome: action === 'reject' ? 'rejected' : current.connectedAt ? 'answered' : 'missed',
      startedAt: current.startedAt,
      durationSec: duration,
      transport: 'broadcast_p2p',
    };
    setCalls((prev) => [record, ...prev]);
    localDb.saveCall(record);
    setActiveCall(null);
  }, [broadcastEnvelope, effectiveDisplayName]);

  const toggleCallMic = useCallback(() => {
    setActiveCall((prev) => {
      if (!prev) return prev;
      const nextMuted = !prev.micMuted;
      callSessionRef.current?.setMicMuted(nextMuted);
      return { ...prev, micMuted: nextMuted };
    });
  }, []);

  const toggleCallCamera = useCallback(() => {
    setActiveCall((prev) => {
      if (!prev) return prev;
      const nextCam = !prev.cameraOn;
      callSessionRef.current?.setCameraEnabled(nextCam);
      return { ...prev, cameraOn: nextCam };
    });
  }, []);

  const toggleCallSpeaker = useCallback(() => {
    setActiveCall((prev) => (prev ? { ...prev, speakerOn: !prev.speakerOn } : prev));
  }, []);

  const switchCallCamera = useCallback(async () => {
    const updatedStream = await callSessionRef.current?.switchCamera();
    if (updatedStream) {
      setActiveCall((prev) => (prev ? { ...prev, localStream: updatedStream } : prev));
    }
  }, []);

  const broadcastWalkieTalkie = useCallback(
    (dataUrl: string, targetRoomId: string) => {
      const me = profileRef.current;
      if (!me) return;
      broadcastEnvelope({
        type: 'PTT_AUDIO',
        packetId: makeId('ptt'),
        originId: me.deviceId,
        originName: effectiveDisplayName(me, settingsRef.current),
        originAvatar: me.avatar,
        targetId: targetRoomId,
        ttl: 3,
        hopCount: 0,
        trail: [me.deviceId],
        timestamp: Date.now(),
        payload: { dataUrl },
      });
    },
    [broadcastEnvelope, effectiveDisplayName]
  );

  // Note: Simulated multi-hop mesh tests removed; mesh routes are populated solely by real peer packets.

  const togglePinConversation = useCallback(async (convId: string) => {
    setConversations((curr) =>
      curr.map((c) => {
        if (c.id !== convId) return c;
        const u = { ...c, pinned: !c.pinned };
        localDb.saveConversation(u);
        return u;
      })
    );
  }, []);

  const toggleMuteConversation = useCallback(async (convId: string) => {
    setConversations((curr) =>
      curr.map((c) => {
        if (c.id !== convId) return c;
        const u = { ...c, muted: !c.muted };
        localDb.saveConversation(u);
        return u;
      })
    );
  }, []);

  const deleteMessageLocally = useCallback(async (msgId: string) => {
    setMessages((curr) => curr.filter((m) => m.id !== msgId));
    await localDb.deleteMessage(msgId);
  }, []);

  const clearConversationHistory = useCallback(async (convId: string) => {
    setMessages((curr) => curr.filter((m) => m.conversationId !== convId));
    await localDb.clearConversationMessages(convId);
    setConversations((curr) =>
      curr.map((c) => {
        if (c.id !== convId) return c;
        const u = { ...c, lastMessageText: 'Chat cleared locally' };
        localDb.saveConversation(u);
        return u;
      })
    );
  }, []);

  const toggleBlockPeer = useCallback(async (peerId: string) => {
    setPeers((curr) =>
      curr.map((p) => {
        if (p.deviceId !== peerId) return p;
        const u = { ...p, blocked: !p.blocked, status: !p.blocked ? ('rejected' as const) : ('discovered' as const) };
        localDb.savePeer(u);
        return u;
      })
    );
  }, []);

  const removeTrustedPeer = useCallback(async (peerId: string) => {
    setPeers((curr) =>
      curr.map((p) => {
        if (p.deviceId !== peerId) return p;
        const u = { ...p, trusted: false };
        localDb.savePeer(u);
        return u;
      })
    );
  }, []);

  const exportChatHistoryText = useCallback(() => {
    const lines = messages
      .sort((a, b) => a.timestamp - b.timestamp)
      .map((m) => {
        const dt = new Date(m.timestamp).toLocaleString();
        return `[${dt}] ${m.senderName} -> ${m.recipientId}: ${m.text || `[${m.kind}]`}`;
      });
    const blob = new Blob([lines.join('\n') || 'No messages yet.'], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `nearchat-history-${new Date().toISOString().slice(0, 10)}.txt`;
    a.click();
    URL.revokeObjectURL(url);
  }, [messages]);

  const sortedConversations = useMemo(() => {
    return [...conversations].sort((a, b) => {
      if (a.pinned !== b.pinned) return a.pinned ? -1 : 1;
      return b.lastMessageAt - a.lastMessageAt;
    });
  }, [conversations]);

  return {
    hydrated,
    profile,
    settings,
    peers,
    conversations: sortedConversations,
    messages,
    rooms,
    calls,
    activeConvId,
    setActiveConvId,
    meshRoutes,
    meshLogs,
    queuedCount,
    activeCall,
    webrtcManualState,
    rtcManual: rtcManualRef.current,
    toast,
    showToast,
    createLocalProfile,
    updateProfile,
    updateSettings,
    sendConnectionRequest,
    acceptConnectionRequest,
    declineConnectionRequest,
    sendMessage,
    sendTyping,
    openConversation,
    createRoom,
    joinRoom,
    sendSosBroadcast,
    startCall,
    acceptIncomingCall,
    endOrRejectCall,
    toggleCallMic,
    toggleCallCamera,
    toggleCallSpeaker,
    switchCallCamera,
    broadcastWalkieTalkie,
    togglePinConversation,
    toggleMuteConversation,
    deleteMessageLocally,
    clearConversationHistory,
    toggleBlockPeer,
    removeTrustedPeer,
    exportChatHistoryText,
  };
}
