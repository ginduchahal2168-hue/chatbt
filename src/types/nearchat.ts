export type AppLanguage = 'en' | 'pa' | 'hi' | 'ur';
export type ThemeMode = 'light' | 'dark';
export type MainTab = 'chats' | 'nearby' | 'calls' | 'contacts' | 'settings';

export type TransportKind = 'broadcast_p2p' | 'webrtc_lan' | 'mesh_relay';
export type ConnectionStatus =
  | 'discovered'
  | 'request_sent'
  | 'request_received'
  | 'connected'
  | 'out_of_range'
  | 'rejected';

export type MessageKind =
  | 'text'
  | 'image'
  | 'video'
  | 'audio'
  | 'voice_note'
  | 'document'
  | 'location'
  | 'sos';

export type MessageStatus = 'pending' | 'sent' | 'delivered' | 'read' | 'failed';
export type DeliveryPath = 'direct' | 'relayed';

export interface AvatarConfig {
  color: string;
  initials: string;
  imageDataUrl?: string;
}

export interface LocalProfile {
  deviceId: string;
  displayName: string;
  anonymousMode: boolean;
  anonymousAlias: string;
  avatar: AvatarConfig;
  publicKeyJwk: JsonWebKey;
  privateKeyJwk: JsonWebKey;
  createdAt: number;
}

export interface PeerDevice {
  deviceId: string;
  displayName: string;
  avatar: AvatarConfig;
  publicKeyJwk?: JsonWebKey;
  status: ConnectionStatus;
  transport: TransportKind;
  signalStrength: 'strong' | 'medium' | 'weak';
  hopCount: number;
  viaDeviceId?: string;
  viaDeviceName?: string;
  lastSeenAt: number;
  trusted: boolean;
  blocked: boolean;
  verifiedFingerprint?: string;
  isTyping?: boolean;
}

export interface AttachmentData {
  name: string;
  mimeType: string;
  sizeBytes: number;
  dataUrl: string;
  durationSec?: number;
  waveform?: number[];
  latitude?: number;
  longitude?: number;
}

export interface ReplyPreview {
  messageId: string;
  senderName: string;
  snippet: string;
}

export interface ChatMessage {
  id: string;
  conversationId: string;
  senderId: string;
  senderName: string;
  recipientId: string; // peer deviceId, roomId, or 'BROADCAST_ALL'
  kind: MessageKind;
  text: string;
  attachment?: AttachmentData;
  replyTo?: ReplyPreview;
  forwardedFrom?: string;
  timestamp: number;
  status: MessageStatus;
  deliveryPath: DeliveryPath;
  hopCount: number;
  relayTrail: string[];
  encrypted: boolean;
  expiresAt?: number;
  deletedLocally?: boolean;
}

export interface Conversation {
  id: string; // peer deviceId or 'room:<roomId>' or 'room:everyone'
  type: 'direct' | 'room';
  title: string;
  avatar: AvatarConfig;
  peerDeviceId?: string;
  roomId?: string;
  pinned: boolean;
  muted: boolean;
  unreadCount: number;
  lastMessageText: string;
  lastMessageAt: number;
  lastMessageStatus?: MessageStatus;
}

export interface NearbyRoom {
  id: string;
  name: string;
  creatorId: string;
  creatorName: string;
  hasPassword: boolean;
  passwordHash?: string;
  isPublicEveryone?: boolean;
  memberIds: string[];
  createdAt: number;
}

export interface CallRecord {
  id: string;
  peerId: string;
  peerName: string;
  peerAvatar: AvatarConfig;
  direction: 'outgoing' | 'incoming';
  callType: 'voice' | 'video';
  outcome: 'answered' | 'missed' | 'rejected' | 'failed';
  startedAt: number;
  durationSec: number;
  transport: TransportKind;
}

export interface MeshRouteEntry {
  destinationId: string;
  destinationName: string;
  nextHopId: string;
  nextHopName: string;
  hopCount: number;
  ttlRemaining: number;
  updatedAt: number;
}

export interface MeshPacketLog {
  id: string;
  packetId: string;
  fromName: string;
  toName: string;
  action: 'originated' | 'relayed' | 'delivered' | 'dropped_ttl' | 'dedup_ignored' | 'queued';
  hopCount: number;
  ttl: number;
  timestamp: number;
  note: string;
}

export interface AppSettings {
  theme: ThemeMode;
  language: AppLanguage;
  nearbyEnabled: boolean;
  discoverable: boolean;
  autoConnectTrusted: boolean;
  whoCanConnect: 'everyone' | 'trusted_only';
  notificationsEnabled: boolean;
  soundEnabled: boolean;
  batterySaverMode: boolean;
  disappearingTimerSec: number; // 0 = off, 60 = 1m, 3600 = 1h, 86400 = 24h
  appLockPin: string | null;
}

export interface MeshEnvelope {
  type:
    | 'BEACON'
    | 'BEACON_OFF'
    | 'CONN_REQUEST'
    | 'CONN_ACCEPT'
    | 'CONN_REJECT'
    | 'TYPING'
    | 'CHAT_PACKET'
    | 'ACK_DELIVERED'
    | 'ACK_READ'
    | 'ROOM_ANNOUNCE'
    | 'ROOM_JOIN'
    | 'SOS_ALERT'
    | 'CALL_SIGNAL'
    | 'PTT_AUDIO';
  packetId: string;
  originId: string;
  originName: string;
  originAvatar: AvatarConfig;
  originPublicKeyJwk?: JsonWebKey;
  targetId: string; // peer deviceId, 'ALL', or roomId
  ttl: number;
  hopCount: number;
  trail: string[];
  timestamp: number;
  payload: unknown;
}
