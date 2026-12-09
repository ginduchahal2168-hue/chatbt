import React, { useState } from 'react';
import {
  Check,
  ExternalLink,
  Lock,
  Plus,
  QrCode,
  Radio,
  Signal,
  Users,
  X,
} from 'lucide-react';
import { TRANSLATIONS } from '../i18n/translations';
import { WebRtcManualTransport } from '../p2p/transport';
import { AppLanguage, NearbyRoom, PeerDevice } from '../types/nearchat';
import { AvatarBadge } from './AvatarBadge';
import { QrCodeView } from './QrCodeView';

interface NearbyPaneProps {
  language: AppLanguage;
  nearbyEnabled: boolean;
  discoverable: boolean;
  peers: PeerDevice[];
  rooms: NearbyRoom[];
  rtcManual: WebRtcManualTransport | null;
  webrtcManualState: string;
  onToggleNearby: (enabled: boolean) => void;
  onToggleDiscoverable: (enabled: boolean) => void;
  onSendRequest: (peerId: string) => void;
  onAcceptRequest: (peerId: string) => void;
  onDeclineRequest: (peerId: string) => void;
  onOpenChat: (peerId: string) => void;
  onCreateRoom: (name: string, password?: string) => void;
  onJoinRoom: (room: NearbyRoom, password?: string) => Promise<boolean>;
}

export const NearbyPane: React.FC<NearbyPaneProps> = ({
  language,
  nearbyEnabled,
  discoverable,
  peers,
  rooms,
  rtcManual,
  webrtcManualState,
  onToggleNearby,
  onToggleDiscoverable,
  onSendRequest,
  onAcceptRequest,
  onDeclineRequest,
  onOpenChat,
  onCreateRoom,
  onJoinRoom,
}) => {
  const t = TRANSLATIONS[language];
  const [showCreateRoom, setShowCreateRoom] = useState(false);
  const [roomName, setRoomName] = useState('');
  const [roomPass, setRoomPass] = useState('');
  const [joinPromptRoom, setJoinPromptRoom] = useState<NearbyRoom | null>(null);
  const [joinPass, setJoinPass] = useState('');
  const [joinError, setJoinError] = useState('');

  // Serverless WebRTC Manual/QR Cross-Device Pairing state
  const [showPairModal, setShowPairModal] = useState(false);
  const [offerOut, setOfferOut] = useState('');
  const [offerIn, setOfferIn] = useState('');
  const [answerOut, setAnswerOut] = useState('');
  const [answerIn, setAnswerIn] = useState('');
  const [pairError, setPairError] = useState('');

  const visiblePeers = peers.filter((p) => !p.blocked);

  const handleGenerateOffer = async () => {
    if (!rtcManual) return;
    setPairError('');
    try {
      const code = await rtcManual.createOfferCode();
      setOfferOut(code);
    } catch (e) {
      setPairError(e instanceof Error ? e.message : 'Failed to create offer');
    }
  };

  const handleAcceptOffer = async () => {
    if (!rtcManual || !offerIn.trim()) return;
    setPairError('');
    try {
      const ans = await rtcManual.acceptOfferAndCreateAnswer(offerIn);
      setAnswerOut(ans);
    } catch (e) {
      setPairError(e instanceof Error ? e.message : 'Invalid offer code');
    }
  };

  const handleFinalizeAnswer = async () => {
    if (!rtcManual || !answerIn.trim()) return;
    setPairError('');
    try {
      await rtcManual.finalizeWithAnswer(answerIn);
      setShowPairModal(false);
    } catch (e) {
      setPairError(e instanceof Error ? e.message : 'Invalid answer code');
    }
  };

  return (
    <div className="flex flex-col h-full overflow-y-auto p-4 space-y-6">
      {/* Browser Demo Clarification */}
      <div className="rounded-2xl bg-amber-50 dark:bg-amber-950/30 border border-amber-200 dark:border-amber-800/60 p-3.5 text-xs text-amber-900 dark:text-amber-200 leading-relaxed space-y-1">
        <div className="font-semibold">Local Browser Demonstration (Same Browser Only)</div>
        <p>
          This web UI uses <code className="font-mono">BroadcastChannel</code> to simulate discovery across tabs in this browser only (plus optional manual WebRTC SDP copy/paste). It does <strong>not</strong> use real Bluetooth or Wi-Fi Direct radios. The real native offline Android messenger lives in <code className="font-mono">/android-app</code>.
        </p>
      </div>

      {/* Discovery controls */}
      <div className="rounded-2xl bg-slate-50 dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 p-4 space-y-3">
        <div className="flex items-center justify-between gap-3">
          <div className="flex items-center gap-2.5">
            <Radio className={`w-5 h-5 ${nearbyEnabled ? 'text-teal-600' : 'text-slate-400'}`} />
            <div>
              <div className="text-sm font-semibold">
                {nearbyEnabled ? t.nearbyModeOn : t.nearbyModeOff}
              </div>
              <div className="text-xs text-slate-500 dark:text-slate-400">
                {nearbyEnabled ? t.discoveringPeers : 'Radio beacons paused'}
              </div>
            </div>
          </div>
          <button
            type="button"
            onClick={() => onToggleNearby(!nearbyEnabled)}
            className={`min-h-[36px] px-3.5 rounded-xl text-xs font-semibold transition-colors cursor-pointer ${
              nearbyEnabled
                ? 'bg-teal-700 text-white'
                : 'bg-slate-200 dark:bg-slate-800 text-slate-700 dark:text-slate-200'
            }`}
          >
            {nearbyEnabled ? 'On' : 'Off'}
          </button>
        </div>

        <div className="flex items-center justify-between pt-2 border-t border-slate-200/70 dark:border-slate-800 text-xs">
          <span className="text-slate-600 dark:text-slate-300">{t.discoverableToggle}</span>
          <button
            type="button"
            onClick={() => onToggleDiscoverable(!discoverable)}
            className={`px-3 py-1 rounded-lg font-medium cursor-pointer ${
              discoverable
                ? 'bg-teal-700/15 text-teal-800 dark:text-teal-300'
                : 'bg-slate-200 dark:bg-slate-800 text-slate-500'
            }`}
          >
            {discoverable ? 'Visible' : 'Hidden'}
          </button>
        </div>

        <div className="flex flex-wrap gap-2 pt-1">
          <a
            href={typeof window !== 'undefined' ? window.location.href : '/'}
            target="_blank"
            rel="noopener noreferrer"
            className="flex-1 min-h-[40px] px-3 py-2 rounded-xl border border-slate-200 dark:border-slate-700 bg-white dark:bg-slate-900 hover:bg-slate-100 dark:hover:bg-slate-800 text-xs font-medium flex items-center justify-center gap-1.5 whitespace-nowrap"
          >
            <ExternalLink className="w-3.5 h-3.5" />
            <span>{t.openSecondTabBtn}</span>
          </a>
          <button
            type="button"
            onClick={() => setShowPairModal(true)}
            className="min-h-[40px] px-3 py-2 rounded-xl border border-slate-200 dark:border-slate-700 bg-white dark:bg-slate-900 hover:bg-slate-100 dark:hover:bg-slate-800 text-xs font-medium flex items-center justify-center gap-1.5 whitespace-nowrap cursor-pointer"
          >
            <QrCode className="w-3.5 h-3.5" />
            <span>QR / LAN Pair</span>
          </button>
        </div>
      </div>

      {/* Discovered Nearby Users */}
      <section className="space-y-2.5">
        <div className="flex items-center justify-between text-xs font-semibold text-slate-500 dark:text-slate-400">
          <span>Nearby Devices ({visiblePeers.length})</span>
          <span className="font-mono tabular-nums">WebRTC: {webrtcManualState}</span>
        </div>

        {visiblePeers.length === 0 ? (
          <div className="rounded-2xl border border-dashed border-slate-300 dark:border-slate-700 p-5 text-center space-y-2">
            <div className="text-sm font-medium text-slate-700 dark:text-slate-200">
              {t.noPeersFound}
            </div>
            <p className="text-xs text-slate-500 dark:text-slate-400 leading-relaxed">
              {t.openSecondTabHint}
            </p>
          </div>
        ) : (
          <div className="divide-y divide-slate-100 dark:divide-slate-800 border border-slate-200 dark:border-slate-800 rounded-2xl bg-white dark:bg-[#111B21]">
            {visiblePeers.map((peer) => (
              <div key={peer.deviceId} className="p-3.5 flex items-center justify-between gap-3">
                <div className="flex items-center gap-3 min-w-0">
                  <AvatarBadge
                    avatar={peer.avatar}
                    name={peer.displayName}
                    onlineDot={peer.status === 'connected' || peer.status === 'discovered'}
                  />
                  <div className="min-w-0">
                    <div className="text-sm font-semibold truncate">{peer.displayName}</div>
                    <div className="text-xs text-slate-500 dark:text-slate-400 flex items-center gap-1.5 truncate tabular-nums">
                      <Signal className="w-3 h-3 shrink-0" />
                      <span>
                        {peer.hopCount > 0 ? `${t.relayedLink} (${peer.hopCount}h)` : t.directLink}
                      </span>
                      <span aria-hidden="true">·</span>
                      <span>
                        {peer.status === 'connected'
                          ? t.connected
                          : peer.status === 'out_of_range'
                          ? t.outOfRange
                          : peer.status === 'request_sent'
                          ? t.requestSent
                          : 'Nearby'}
                      </span>
                    </div>
                  </div>
                </div>

                <div className="flex items-center gap-1.5 shrink-0">
                  {peer.status === 'request_received' ? (
                    <>
                      <button
                        type="button"
                        onClick={() => onAcceptRequest(peer.deviceId)}
                        className="min-h-[38px] px-3 rounded-xl bg-teal-700 text-white text-xs font-semibold cursor-pointer"
                      >
                        {t.accept}
                      </button>
                      <button
                        type="button"
                        onClick={() => onDeclineRequest(peer.deviceId)}
                        className="min-h-[38px] px-3 rounded-xl bg-slate-100 dark:bg-slate-800 text-xs font-medium cursor-pointer"
                      >
                        {t.decline}
                      </button>
                    </>
                  ) : peer.status === 'connected' ? (
                    <button
                      type="button"
                      onClick={() => onOpenChat(peer.deviceId)}
                      className="min-h-[38px] px-3.5 rounded-xl bg-teal-700/15 text-teal-800 dark:text-teal-300 text-xs font-semibold cursor-pointer"
                    >
                      Chat
                    </button>
                  ) : peer.status === 'request_sent' ? (
                    <span className="text-xs text-slate-500 px-2">{t.requestSent}</span>
                  ) : (
                    <button
                      type="button"
                      onClick={() => onSendRequest(peer.deviceId)}
                      className="min-h-[38px] px-3.5 rounded-xl bg-[#0F766E] hover:bg-[#0D635C] text-white text-xs font-semibold cursor-pointer"
                    >
                      {t.connect}
                    </button>
                  )}
                </div>
              </div>
            ))}
          </div>
        )}
      </section>

      {/* Nearby Rooms */}
      <section className="space-y-2.5">
        <div className="flex items-center justify-between">
          <span className="text-xs font-semibold text-slate-500 dark:text-slate-400">
            {t.roomsTitle} ({rooms.length})
          </span>
          <button
            type="button"
            onClick={() => setShowCreateRoom(true)}
            className="text-xs font-semibold text-teal-700 dark:text-teal-400 hover:underline flex items-center gap-1 cursor-pointer"
          >
            <Plus className="w-3.5 h-3.5" />
            <span>{t.createRoom}</span>
          </button>
        </div>

        <div className="divide-y divide-slate-100 dark:divide-slate-800 border border-slate-200 dark:border-slate-800 rounded-2xl bg-white dark:bg-[#111B21]">
          {rooms.map((room) => (
            <button
              key={room.id}
              type="button"
              onClick={async () => {
                if (room.hasPassword) {
                  setJoinPromptRoom(room);
                  setJoinPass('');
                  setJoinError('');
                } else {
                  await onJoinRoom(room);
                }
              }}
              className="w-full p-3.5 flex items-center justify-between gap-3 hover:bg-slate-50 dark:hover:bg-slate-800/50 text-left cursor-pointer"
            >
              <div className="flex items-center gap-3 min-w-0">
                <div className="w-10 h-10 rounded-full bg-teal-700/15 text-teal-700 dark:text-teal-300 flex items-center justify-center shrink-0">
                  <Users className="w-4 h-4" />
                </div>
                <div className="min-w-0">
                  <div className="text-sm font-semibold truncate flex items-center gap-1.5">
                    <span>{room.isPublicEveryone ? t.everyoneNearby : room.name}</span>
                    {room.hasPassword && <Lock className="w-3.5 h-3.5 text-amber-600 shrink-0" />}
                  </div>
                  <div className="text-xs text-slate-500 dark:text-slate-400 truncate">
                    {room.isPublicEveryone ? 'Open mesh channel · spam rate-limited' : `Host: ${room.creatorName}`}
                  </div>
                </div>
              </div>
              <span className="text-xs font-medium text-teal-700 dark:text-teal-400 shrink-0">
                Open
              </span>
            </button>
          ))}
        </div>
      </section>

      {/* Create Room Modal */}
      {showCreateRoom && (
        <div className="fixed inset-0 z-50 bg-black/50 backdrop-blur-xs flex items-center justify-center p-4">
          <form
            onSubmit={(e) => {
              e.preventDefault();
              if (!roomName.trim()) return;
              onCreateRoom(roomName, roomPass.trim() || undefined);
              setRoomName('');
              setRoomPass('');
              setShowCreateRoom(false);
            }}
            className="bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 rounded-3xl max-w-sm w-full p-6 space-y-4"
          >
            <div className="flex items-center justify-between">
              <h3 className="font-display font-bold text-base">{t.createRoom}</h3>
              <button type="button" onClick={() => setShowCreateRoom(false)}>
                <X className="w-5 h-5" />
              </button>
            </div>
            <input
              type="text"
              required
              value={roomName}
              onChange={(e) => setRoomName(e.target.value)}
              placeholder="Room name (e.g. Basecamp Bravo)"
              className="w-full h-11 px-3.5 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-sm"
            />
            <input
              type="password"
              value={roomPass}
              onChange={(e) => setRoomPass(e.target.value)}
              placeholder="Optional password (SHA-256)"
              className="w-full h-11 px-3.5 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-sm"
            />
            <button
              type="submit"
              className="w-full h-11 rounded-xl bg-[#0F766E] text-white text-sm font-semibold cursor-pointer"
            >
              Announce Room Nearby
            </button>
          </form>
        </div>
      )}

      {/* Join Password Prompt */}
      {joinPromptRoom && (
        <div className="fixed inset-0 z-50 bg-black/50 backdrop-blur-xs flex items-center justify-center p-4">
          <form
            onSubmit={async (e) => {
              e.preventDefault();
              const ok = await onJoinRoom(joinPromptRoom, joinPass);
              if (!ok) {
                setJoinError('Incorrect room password');
              } else {
                setJoinPromptRoom(null);
              }
            }}
            className="bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 rounded-3xl max-w-sm w-full p-6 space-y-4"
          >
            <div className="flex items-center justify-between">
              <h3 className="font-display font-bold text-base">Join {joinPromptRoom.name}</h3>
              <button type="button" onClick={() => setJoinPromptRoom(null)}>
                <X className="w-5 h-5" />
              </button>
            </div>
            <input
              type="password"
              required
              value={joinPass}
              onChange={(e) => setJoinPass(e.target.value)}
              placeholder="Enter room password"
              className="w-full h-11 px-3.5 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-sm"
            />
            {joinError && <p className="text-xs text-rose-600">{joinError}</p>}
            <button
              type="submit"
              className="w-full h-11 rounded-xl bg-[#0F766E] text-white text-sm font-semibold cursor-pointer"
            >
              Join Room
            </button>
          </form>
        </div>
      )}

      {/* Serverless WebRTC QR / Manual LAN Pairing */}
      {showPairModal && (
        <div className="fixed inset-0 z-50 bg-black/50 backdrop-blur-xs flex items-center justify-center p-4">
          <div className="bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 rounded-3xl max-w-lg w-full p-6 space-y-4 max-h-[90vh] overflow-y-auto">
            <div className="flex items-center justify-between">
              <h3 className="font-display font-bold text-base">Serverless WebRTC Pairing (LAN / Hotspot)</h3>
              <button type="button" onClick={() => setShowPairModal(false)}>
                <X className="w-5 h-5" />
              </button>
            </div>
            <p className="text-xs text-slate-500 dark:text-slate-400 leading-relaxed">
              Pair two separate phones or laptops on the same Wi-Fi/hotspot without any signaling server by exchanging Offer & Answer codes.
            </p>
            {pairError && <div className="text-xs text-rose-600">{pairError}</div>}

            <div className="space-y-3 pt-2 border-t border-slate-200 dark:border-slate-800">
              <div className="text-xs font-semibold">Device A: Start Pairing</div>
              <button
                type="button"
                onClick={handleGenerateOffer}
                className="h-10 px-4 rounded-xl bg-[#0F766E] text-white text-xs font-semibold cursor-pointer"
              >
                Generate Offer Code
              </button>
              {offerOut && (
                <div className="space-y-2">
                  <QrCodeView value={offerOut.slice(0, 800)} size={140} />
                  <textarea
                    readOnly
                    value={offerOut}
                    rows={3}
                    className="w-full p-2 text-[11px] font-mono rounded-xl bg-slate-100 dark:bg-slate-900 border border-slate-200 dark:border-slate-700"
                  />
                  <button
                    type="button"
                    onClick={() => navigator.clipboard?.writeText(offerOut)}
                    className="text-xs text-teal-700 dark:text-teal-400 font-medium flex items-center gap-1"
                  >
                    <Check className="w-3.5 h-3.5" /> Copy Offer Code
                  </button>
                </div>
              )}
              <div className="flex gap-2">
                <input
                  type="text"
                  value={answerIn}
                  onChange={(e) => setAnswerIn(e.target.value)}
                  placeholder="Paste Answer Code from Device B…"
                  className="flex-1 h-10 px-3 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-xs"
                />
                <button
                  type="button"
                  onClick={handleFinalizeAnswer}
                  className="h-10 px-4 rounded-xl bg-slate-900 dark:bg-white text-white dark:text-slate-900 text-xs font-semibold cursor-pointer"
                >
                  Connect
                </button>
              </div>
            </div>

            <div className="space-y-3 pt-3 border-t border-slate-200 dark:border-slate-800">
              <div className="text-xs font-semibold">Device B: Accept Offer</div>
              <div className="flex gap-2">
                <input
                  type="text"
                  value={offerIn}
                  onChange={(e) => setOfferIn(e.target.value)}
                  placeholder="Paste Offer Code from Device A…"
                  className="flex-1 h-10 px-3 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-xs"
                />
                <button
                  type="button"
                  onClick={handleAcceptOffer}
                  className="h-10 px-4 rounded-xl bg-[#0F766E] text-white text-xs font-semibold cursor-pointer"
                >
                  Create Answer
                </button>
              </div>
              {answerOut && (
                <div className="space-y-2">
                  <textarea
                    readOnly
                    value={answerOut}
                    rows={3}
                    className="w-full p-2 text-[11px] font-mono rounded-xl bg-slate-100 dark:bg-slate-900 border border-slate-200 dark:border-slate-700"
                  />
                  <button
                    type="button"
                    onClick={() => navigator.clipboard?.writeText(answerOut)}
                    className="text-xs text-teal-700 dark:text-teal-400 font-medium flex items-center gap-1"
                  >
                    <Check className="w-3.5 h-3.5" /> Copy Answer Code
                  </button>
                </div>
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
