import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  AlertTriangle,
  ArrowLeft,
  Check,
  CheckCheck,
  Clock,
  Copy,
  FileText,
  Forward,
  Lock,
  MapPin,
  Mic,
  MoreVertical,
  Paperclip,
  Phone,
  Pin,
  Radio,
  Reply,
  Search,
  Send,
  ShieldCheck,
  Smile,
  Square,
  Trash2,
  Video,
  Volume2,
  VolumeX,
  X,
} from 'lucide-react';
import { TRANSLATIONS } from '../i18n/translations';
import {
  AppLanguage,
  AttachmentData,
  ChatMessage,
  Conversation,
  LocalProfile,
  MessageKind,
  PeerDevice,
  ReplyPreview,
} from '../types/nearchat';
import { AvatarBadge } from './AvatarBadge';
import { QrCodeView } from './QrCodeView';

const QUICK_EMOJIS = ['👍', '❤️', '😂', '🙏', '🔥', '✅', '📍', '🆘', '👋', '🎉'];

interface ChatThreadPaneProps {
  profile: LocalProfile;
  language: AppLanguage;
  conversation: Conversation;
  peer?: PeerDevice;
  messages: ChatMessage[];
  allConversations: Conversation[];
  onBackMobile: () => void;
  onSendMessage: (params: {
    conversationId: string;
    text: string;
    kind?: MessageKind;
    attachment?: AttachmentData;
    replyTo?: ReplyPreview;
    forwardedFrom?: string;
  }) => void;
  onTyping: (peerId: string, typing: boolean) => void;
  onDeleteMessage: (msgId: string) => void;
  onTogglePin: (convId: string) => void;
  onToggleMute: (convId: string) => void;
  onClearHistory: (convId: string) => void;
  onStartCall: (peerId: string, type: 'voice' | 'video') => void;
  onWalkieTalkie: (dataUrl: string, targetRoomId: string) => void;
  onBlockPeer?: (peerId: string) => void;
}

export const ChatThreadPane: React.FC<ChatThreadPaneProps> = ({
  profile,
  language,
  conversation,
  peer,
  messages,
  allConversations,
  onBackMobile,
  onSendMessage,
  onTyping,
  onDeleteMessage,
  onTogglePin,
  onToggleMute,
  onClearHistory,
  onStartCall,
  onWalkieTalkie,
  onBlockPeer,
}) => {
  const t = TRANSLATIONS[language];
  const [text, setText] = useState('');
  const [replyTo, setReplyTo] = useState<ReplyPreview | null>(null);
  const [forwardMsg, setForwardMsg] = useState<ChatMessage | null>(null);
  const [showEmoji, setShowEmoji] = useState(false);
  const [showSearch, setShowSearch] = useState(false);
  const [searchQuery, setSearchQuery] = useState('');
  const [showMenu, setShowMenu] = useState(false);
  const [showSafetyModal, setShowSafetyModal] = useState(false);
  const [isRecordingVoice, setIsRecordingVoice] = useState(false);
  const [recordSec, setRecordSec] = useState(0);
  const [isPttActive, setIsPttActive] = useState(false);

  const endRef = useRef<HTMLDivElement>(null);
  const mediaRecorderRef = useRef<MediaRecorder | null>(null);
  const voiceChunksRef = useRef<Blob[]>([]);
  const recTimerRef = useRef<number | null>(null);
  const typingTimeoutRef = useRef<number | null>(null);

  const threadMessages = useMemo(() => {
    const filtered = messages
      .filter((m) => m.conversationId === conversation.id)
      .sort((a, b) => a.timestamp - b.timestamp);
    if (!searchQuery.trim()) return filtered;
    const q = searchQuery.toLowerCase();
    return filtered.filter((m) => m.text.toLowerCase().includes(q) || m.senderName.toLowerCase().includes(q));
  }, [conversation.id, messages, searchQuery]);

  useEffect(() => {
    endRef.current?.scrollIntoView({ behavior: 'smooth' });
  }, [threadMessages.length]);

  const handleTextChange = (val: string) => {
    setText(val);
    if (peer) {
      onTyping(peer.deviceId, val.length > 0);
      if (typingTimeoutRef.current) clearTimeout(typingTimeoutRef.current);
      typingTimeoutRef.current = window.setTimeout(() => {
        onTyping(peer.deviceId, false);
      }, 2000);
    }
  };

  const handleSend = (e?: React.FormEvent) => {
    e?.preventDefault();
    const clean = text.trim();
    if (!clean) return;
    onSendMessage({
      conversationId: conversation.id,
      text: clean,
      kind: 'text',
      replyTo: replyTo ?? undefined,
    });
    setText('');
    setReplyTo(null);
    setShowEmoji(false);
    if (peer) onTyping(peer.deviceId, false);
  };

  const handleFileAttach = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      const dataUrl = typeof reader.result === 'string' ? reader.result : '';
      let kind: MessageKind = 'document';
      if (file.type.startsWith('image/')) kind = 'image';
      else if (file.type.startsWith('video/')) kind = 'video';
      else if (file.type.startsWith('audio/')) kind = 'audio';

      onSendMessage({
        conversationId: conversation.id,
        text: file.name,
        kind,
        attachment: {
          name: file.name,
          mimeType: file.type || 'application/octet-stream',
          sizeBytes: file.size,
          dataUrl,
        },
        replyTo: replyTo ?? undefined,
      });
      setReplyTo(null);
    };
    reader.readAsDataURL(file);
    e.target.value = '';
  };

  const handleShareLocation = () => {
    if (!navigator.geolocation) return;
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        const lat = pos.coords.latitude;
        const lng = pos.coords.longitude;
        onSendMessage({
          conversationId: conversation.id,
          text: `Shared coordinates: ${lat.toFixed(5)}, ${lng.toFixed(5)}`,
          kind: 'location',
          attachment: {
            name: 'Location Pin',
            mimeType: 'application/geo+json',
            sizeBytes: 64,
            dataUrl: '',
            latitude: lat,
            longitude: lng,
          },
        });
      },
      () => {
        onSendMessage({
          conversationId: conversation.id,
          text: 'Location permission unavailable on this browser',
          kind: 'text',
        });
      },
      { timeout: 4000 }
    );
  };

  const startVoiceNote = async () => {
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      const recorder = new MediaRecorder(stream);
      voiceChunksRef.current = [];
      recorder.ondataavailable = (ev) => {
        if (ev.data.size > 0) voiceChunksRef.current.push(ev.data);
      };
      recorder.onstop = () => {
        stream.getTracks().forEach((tr) => tr.stop());
        const blob = new Blob(voiceChunksRef.current, { type: recorder.mimeType || 'audio/webm' });
        const reader = new FileReader();
        reader.onload = () => {
          const dataUrl = typeof reader.result === 'string' ? reader.result : '';
          onSendMessage({
            conversationId: conversation.id,
            text: `Voice note (${recordSec}s)`,
            kind: 'voice_note',
            attachment: {
              name: `voice-${Date.now()}.webm`,
              mimeType: blob.type,
              sizeBytes: blob.size,
              dataUrl,
              durationSec: recordSec,
              waveform: [22, 48, 72, 40, 88, 60, 32, 76, 54, 68, 38, 24],
            },
          });
        };
        reader.readAsDataURL(blob);
      };
      mediaRecorderRef.current = recorder;
      recorder.start();
      setIsRecordingVoice(true);
      setRecordSec(0);
      recTimerRef.current = window.setInterval(() => {
        setRecordSec((s) => s + 1);
      }, 1000);
    } catch {
      // Mic permission denied
    }
  };

  const stopVoiceNote = () => {
    if (recTimerRef.current) clearInterval(recTimerRef.current);
    mediaRecorderRef.current?.stop();
    setIsRecordingVoice(false);
  };

  const startPtt = async () => {
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      const recorder = new MediaRecorder(stream);
      const chunks: Blob[] = [];
      recorder.ondataavailable = (ev) => {
        if (ev.data.size > 0) chunks.push(ev.data);
      };
      recorder.onstop = () => {
        stream.getTracks().forEach((tr) => tr.stop());
        const blob = new Blob(chunks, { type: recorder.mimeType || 'audio/webm' });
        const reader = new FileReader();
        reader.onload = () => {
          if (typeof reader.result === 'string') {
            onWalkieTalkie(reader.result, conversation.id);
          }
        };
        reader.readAsDataURL(blob);
      };
      mediaRecorderRef.current = recorder;
      recorder.start();
      setIsPttActive(true);
    } catch {
      // Mic denied
    }
  };

  const stopPtt = () => {
    if (!isPttActive) return;
    mediaRecorderRef.current?.stop();
    setIsPttActive(false);
  };

  const renderStatusTick = (msg: ChatMessage) => {
    if (msg.senderId !== profile.deviceId) return null;
    if (msg.status === 'pending') return <Clock className="w-3.5 h-3.5 text-slate-400" />;
    if (msg.status === 'sent') return <Check className="w-3.5 h-3.5 text-slate-500 dark:text-slate-400" />;
    if (msg.status === 'delivered') return <CheckCheck className="w-3.5 h-3.5 text-slate-500 dark:text-slate-400" />;
    if (msg.status === 'read') return <CheckCheck className="w-3.5 h-3.5 text-teal-600 dark:text-teal-400" />;
    return <AlertTriangle className="w-3.5 h-3.5 text-rose-500" />;
  };

  const statusLine = peer
    ? peer.isTyping
      ? t.typing
      : peer.status === 'connected'
      ? `${t.connected} · ${peer.hopCount > 0 ? `${t.relayedLink} (${peer.hopCount}h)` : t.directLink}`
      : t.outOfRange
    : conversation.type === 'room'
    ? 'Local Room · Mesh Broadcast'
    : '';

  return (
    <div className="flex flex-col h-full bg-white dark:bg-[#0B141A]">
      {/* Chat Header */}
      <header className="h-16 px-4 bg-white dark:bg-[#111B21] border-b border-slate-200 dark:border-slate-800 flex items-center justify-between gap-3 shrink-0">
        <div className="flex items-center gap-3 min-w-0">
          <button
            type="button"
            onClick={onBackMobile}
            className="lg:hidden min-w-[44px] min-h-[44px] -ml-2 flex items-center justify-center rounded-xl hover:bg-slate-100 dark:hover:bg-slate-800"
            aria-label="Back"
          >
            <ArrowLeft className="w-5 h-5" />
          </button>
          <AvatarBadge
            avatar={conversation.avatar}
            name={conversation.title}
            onlineDot={peer?.status === 'connected'}
          />
          <div className="min-w-0">
            <div className="font-semibold text-sm sm:text-base text-slate-900 dark:text-slate-100 truncate">
              {conversation.title}
            </div>
            <div className="text-xs text-slate-500 dark:text-slate-400 truncate flex items-center gap-1.5">
              {peer?.publicKeyJwk && <Lock className="w-3 h-3 text-teal-600 shrink-0" />}
              <span>{statusLine}</span>
            </div>
          </div>
        </div>

        <div className="flex items-center gap-1 shrink-0 relative">
          {peer && (
            <>
              <button
                type="button"
                onClick={() => onStartCall(peer.deviceId, 'voice')}
                disabled={peer.status !== 'connected'}
                title={t.voiceCall}
                className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-xl text-slate-700 dark:text-slate-200 hover:bg-slate-100 dark:hover:bg-slate-800 disabled:opacity-40 cursor-pointer"
              >
                <Phone className="w-5 h-5" />
              </button>
              <button
                type="button"
                onClick={() => onStartCall(peer.deviceId, 'video')}
                disabled={peer.status !== 'connected'}
                title={t.videoCall}
                className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-xl text-slate-700 dark:text-slate-200 hover:bg-slate-100 dark:hover:bg-slate-800 disabled:opacity-40 cursor-pointer"
              >
                <Video className="w-5 h-5" />
              </button>
              <button
                type="button"
                onClick={() => setShowSafetyModal(true)}
                title={t.verifyKeys}
                className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-xl text-slate-700 dark:text-slate-200 hover:bg-slate-100 dark:hover:bg-slate-800 cursor-pointer"
              >
                <ShieldCheck className="w-5 h-5" />
              </button>
            </>
          )}

          <button
            type="button"
            onClick={() => setShowSearch((s) => !s)}
            title="Search"
            className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-xl text-slate-700 dark:text-slate-200 hover:bg-slate-100 dark:hover:bg-slate-800 cursor-pointer"
          >
            <Search className="w-5 h-5" />
          </button>

          <button
            type="button"
            onClick={() => setShowMenu((m) => !m)}
            title="Chat options"
            className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-xl text-slate-700 dark:text-slate-200 hover:bg-slate-100 dark:hover:bg-slate-800 cursor-pointer"
          >
            <MoreVertical className="w-5 h-5" />
          </button>

          {showMenu && (
            <div className="absolute right-0 top-12 w-52 bg-white dark:bg-[#1E293B] border border-slate-200 dark:border-slate-700 rounded-2xl shadow-lg py-1.5 z-30 text-sm">
              <button
                type="button"
                onClick={() => {
                  onTogglePin(conversation.id);
                  setShowMenu(false);
                }}
                className="w-full px-4 py-2.5 text-left hover:bg-slate-50 dark:hover:bg-slate-800 flex items-center gap-2.5"
              >
                <Pin className="w-4 h-4" />
                <span>{conversation.pinned ? 'Unpin Chat' : 'Pin Chat'}</span>
              </button>
              <button
                type="button"
                onClick={() => {
                  onToggleMute(conversation.id);
                  setShowMenu(false);
                }}
                className="w-full px-4 py-2.5 text-left hover:bg-slate-50 dark:hover:bg-slate-800 flex items-center gap-2.5"
              >
                {conversation.muted ? <Volume2 className="w-4 h-4" /> : <VolumeX className="w-4 h-4" />}
                <span>{conversation.muted ? 'Unmute' : 'Mute Notifications'}</span>
              </button>
              <button
                type="button"
                onClick={() => {
                  onClearHistory(conversation.id);
                  setShowMenu(false);
                }}
                className="w-full px-4 py-2.5 text-left hover:bg-slate-50 dark:hover:bg-slate-800 flex items-center gap-2.5 text-rose-600 dark:text-rose-400"
              >
                <Trash2 className="w-4 h-4" />
                <span>Clear Local Chat</span>
              </button>
              {peer && onBlockPeer && (
                <button
                  type="button"
                  onClick={() => {
                    onBlockPeer(peer.deviceId);
                    setShowMenu(false);
                  }}
                  className="w-full px-4 py-2.5 text-left hover:bg-slate-50 dark:hover:bg-slate-800 flex items-center gap-2.5 text-rose-600 dark:text-rose-400"
                >
                  <AlertTriangle className="w-4 h-4" />
                  <span>{peer.blocked ? 'Unblock Device' : 'Block Device'}</span>
                </button>
              )}
            </div>
          )}
        </div>
      </header>

      {/* Search bar */}
      {showSearch && (
        <div className="px-4 py-2 bg-slate-50 dark:bg-[#111B21] border-b border-slate-200 dark:border-slate-800 flex items-center gap-2">
          <Search className="w-4 h-4 text-slate-400" />
          <input
            type="text"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder={t.searchPlaceholder}
            className="flex-1 bg-transparent text-sm focus:outline-none"
          />
          <button type="button" onClick={() => { setShowSearch(false); setSearchQuery(''); }}>
            <X className="w-4 h-4 text-slate-400" />
          </button>
        </div>
      )}

      {/* Messages area */}
      <div className="flex-1 overflow-y-auto px-4 py-4 space-y-2.5 chat-canvas-light dark:chat-canvas-dark">
        {threadMessages.length === 0 && (
          <div className="max-w-md mx-auto my-8 p-4 rounded-2xl bg-white/90 dark:bg-[#111B21]/90 border border-slate-200/80 dark:border-slate-800 text-center space-y-1">
            <div className="flex items-center justify-center gap-1.5 text-xs font-semibold text-teal-700 dark:text-teal-400">
              <Lock className="w-3.5 h-3.5" />
              <span>Zero-Server Local Storage</span>
            </div>
            <p className="text-xs text-slate-600 dark:text-slate-400">
              {t.noChatHint}
            </p>
          </div>
        )}

        {threadMessages.map((msg) => {
          const isMine = msg.senderId === profile.deviceId;
          const isSos = msg.kind === 'sos';
          return (
            <div
              key={msg.id}
              className={`flex flex-col ${isMine ? 'items-end' : 'items-start'}`}
            >
              <div
                className={`group relative max-w-[82%] sm:max-w-[68%] rounded-2xl px-3.5 py-2.5 shadow-xs ${
                  isSos
                    ? 'bg-rose-600 text-white'
                    : isMine
                    ? 'bg-[#D9FDD3] dark:bg-[#005C4B] text-slate-900 dark:text-slate-100 rounded-br-sm'
                    : 'bg-white dark:bg-[#202C33] text-slate-900 dark:text-slate-100 rounded-bl-sm'
                }`}
              >
                {/* Sender name in rooms */}
                {!isMine && conversation.type === 'room' && (
                  <div className="text-xs font-semibold text-teal-700 dark:text-teal-300 mb-1">
                    {msg.senderName}
                  </div>
                )}

                {msg.forwardedFrom && (
                  <div className="text-[11px] italic opacity-75 mb-1 flex items-center gap-1">
                    <Forward className="w-3 h-3" />
                    <span>Forwarded from {msg.forwardedFrom}</span>
                  </div>
                )}

                {msg.replyTo && (
                  <div className="mb-1.5 rounded-lg bg-black/5 dark:bg-white/10 px-2.5 py-1.5 text-xs">
                    <div className="font-semibold text-teal-700 dark:text-teal-300">
                      {msg.replyTo.senderName}
                    </div>
                    <div className="truncate opacity-80">{msg.replyTo.snippet}</div>
                  </div>
                )}

                {/* Attachment renderings */}
                {msg.attachment && msg.kind === 'image' && msg.attachment.dataUrl && (
                  <img
                    src={msg.attachment.dataUrl}
                    alt={msg.attachment.name}
                    referrerPolicy="no-referrer"
                    className="rounded-xl max-h-64 object-cover mb-1.5 border border-black/5"
                  />
                )}

                {msg.attachment && msg.kind === 'video' && msg.attachment.dataUrl && (
                  <video
                    src={msg.attachment.dataUrl}
                    controls
                    className="rounded-xl max-h-64 mb-1.5 w-full"
                  />
                )}

                {msg.attachment && (msg.kind === 'voice_note' || msg.kind === 'audio') && msg.attachment.dataUrl && (
                  <div className="mb-1.5">
                    <audio src={msg.attachment.dataUrl} controls className="h-9 max-w-[240px]" />
                  </div>
                )}

                {msg.attachment && msg.kind === 'document' && msg.attachment.dataUrl && (
                  <a
                    href={msg.attachment.dataUrl}
                    download={msg.attachment.name}
                    className="flex items-center gap-2 p-2 rounded-xl bg-black/5 dark:bg-white/10 mb-1.5 text-xs font-medium hover:underline"
                  >
                    <FileText className="w-4 h-4 shrink-0" />
                    <span className="truncate">{msg.attachment.name}</span>
                  </a>
                )}

                {msg.kind === 'location' && msg.attachment?.latitude !== undefined && (
                  <div className="flex items-center gap-2 p-2 rounded-xl bg-black/5 dark:bg-white/10 mb-1.5 text-xs">
                    <MapPin className="w-4 h-4 text-rose-600 shrink-0" />
                    <span className="font-mono tabular-nums">
                      {msg.attachment.latitude.toFixed(5)}, {msg.attachment.longitude?.toFixed(5)}
                    </span>
                  </div>
                )}

                {isSos && (
                  <div className="flex items-center gap-1.5 font-bold text-xs uppercase tracking-wide mb-1">
                    <AlertTriangle className="w-4 h-4" />
                    <span>Emergency SOS</span>
                  </div>
                )}

                <p className="text-sm whitespace-pre-wrap break-words leading-relaxed">
                  {msg.text}
                </p>

                {/* Metadata row (unboxed, clean typographic separators) */}
                <div className="flex items-center justify-end gap-1.5 mt-1 text-[11px] opacity-75 tabular-nums">
                  {msg.encrypted && <Lock className="w-2.5 h-2.5" />}
                  <span>
                    {msg.deliveryPath === 'relayed'
                      ? `${t.relayedLink} · ${msg.hopCount}h`
                      : t.directLink}
                  </span>
                  <span aria-hidden="true">·</span>
                  <span>
                    {new Date(msg.timestamp).toLocaleTimeString([], {
                      hour: '2-digit',
                      minute: '2-digit',
                    })}
                  </span>
                  {renderStatusTick(msg)}
                </div>

                {/* Hover quick actions */}
                <div className="hidden group-hover:flex items-center gap-1 absolute -top-7 right-1 bg-white dark:bg-[#1E293B] border border-slate-200 dark:border-slate-700 rounded-lg px-1.5 py-1 shadow-sm z-10">
                  <button
                    type="button"
                    onClick={() =>
                      setReplyTo({
                        messageId: msg.id,
                        senderName: msg.senderName,
                        snippet: msg.text || `[${msg.kind}]`,
                      })
                    }
                    title="Reply"
                    className="p-1 hover:text-teal-600"
                  >
                    <Reply className="w-3.5 h-3.5" />
                  </button>
                  <button
                    type="button"
                    onClick={() => setForwardMsg(msg)}
                    title="Forward"
                    className="p-1 hover:text-teal-600"
                  >
                    <Forward className="w-3.5 h-3.5" />
                  </button>
                  <button
                    type="button"
                    onClick={() => navigator.clipboard?.writeText(msg.text)}
                    title="Copy"
                    className="p-1 hover:text-teal-600"
                  >
                    <Copy className="w-3.5 h-3.5" />
                  </button>
                  <button
                    type="button"
                    onClick={() => onDeleteMessage(msg.id)}
                    title="Delete locally"
                    className="p-1 hover:text-rose-600"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                  </button>
                </div>
              </div>
            </div>
          );
        })}
        <div ref={endRef} />
      </div>

      {/* Reply banner */}
      {replyTo && (
        <div className="px-4 py-2 bg-slate-100 dark:bg-[#111B21] border-t border-slate-200 dark:border-slate-800 flex items-center justify-between gap-3">
          <div className="min-w-0 text-xs">
            <span className="font-semibold text-teal-700 dark:text-teal-400">
              Replying to {replyTo.senderName}:
            </span>{' '}
            <span className="text-slate-600 dark:text-slate-300 truncate">{replyTo.snippet}</span>
          </div>
          <button type="button" onClick={() => setReplyTo(null)} className="p-1">
            <X className="w-4 h-4" />
          </button>
        </div>
      )}

      {/* Emoji tray */}
      {showEmoji && (
        <div className="px-4 py-2 bg-white dark:bg-[#111B21] border-t border-slate-200 dark:border-slate-800 flex flex-wrap gap-2">
          {QUICK_EMOJIS.map((em) => (
            <button
              key={em}
              type="button"
              onClick={() => setText((prev) => prev + em)}
              className="w-9 h-9 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-lg"
            >
              {em}
            </button>
          ))}
        </div>
      )}

      {/* Composer */}
      <form
        onSubmit={handleSend}
        className="px-3 py-2.5 bg-white dark:bg-[#111B21] border-t border-slate-200 dark:border-slate-800 flex items-center gap-1.5"
      >
        <button
          type="button"
          onClick={() => setShowEmoji((e) => !e)}
          className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-xl text-slate-600 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-slate-800 shrink-0"
          title="Emoji"
        >
          <Smile className="w-5 h-5" />
        </button>

        <label
          className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-xl text-slate-600 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-slate-800 cursor-pointer shrink-0"
          title="Attach image, video, audio, or document"
        >
          <Paperclip className="w-5 h-5" />
          <input type="file" onChange={handleFileAttach} className="hidden" />
        </label>

        <button
          type="button"
          onClick={handleShareLocation}
          className="hidden sm:flex min-w-[44px] min-h-[44px] items-center justify-center rounded-xl text-slate-600 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-slate-800 shrink-0"
          title="Share location pin"
        >
          <MapPin className="w-5 h-5" />
        </button>

        {conversation.type === 'room' && (
          <button
            type="button"
            onMouseDown={startPtt}
            onMouseUp={stopPtt}
            onMouseLeave={stopPtt}
            onTouchStart={startPtt}
            onTouchEnd={stopPtt}
            title={t.holdToTalk}
            className={`min-h-[44px] px-3 rounded-xl flex items-center gap-1.5 text-xs font-semibold shrink-0 transition-colors ${
              isPttActive
                ? 'bg-rose-600 text-white'
                : 'bg-slate-100 dark:bg-slate-800 text-slate-700 dark:text-slate-200'
            }`}
          >
            <Radio className="w-4 h-4" />
            <span className="hidden md:inline">{isPttActive ? 'Live PTT…' : 'PTT'}</span>
          </button>
        )}

        <input
          type="text"
          value={text}
          onChange={(e) => handleTextChange(e.target.value)}
          placeholder={isRecordingVoice ? `${t.recording} (${recordSec}s)` : t.typeMessage}
          className="flex-1 min-w-0 h-11 px-4 rounded-xl bg-slate-100 dark:bg-[#202C33] text-sm text-slate-900 dark:text-slate-100 placeholder:text-slate-400 focus:outline-none focus:ring-2 focus:ring-teal-600"
        />

        {text.trim() ? (
          <button
            type="submit"
            className="min-w-[44px] min-h-[44px] px-4 rounded-xl bg-[#0F766E] hover:bg-[#0D635C] text-white flex items-center justify-center shrink-0 cursor-pointer"
            aria-label={t.send}
          >
            <Send className="w-4 h-4" />
          </button>
        ) : isRecordingVoice ? (
          <button
            type="button"
            onClick={stopVoiceNote}
            className="min-w-[44px] min-h-[44px] px-3 rounded-xl bg-rose-600 text-white flex items-center gap-1.5 shrink-0 cursor-pointer"
            title="Stop and send voice note"
          >
            <Square className="w-4 h-4" />
            <span className="text-xs tabular-nums">{recordSec}s</span>
          </button>
        ) : (
          <button
            type="button"
            onClick={startVoiceNote}
            className="min-w-[44px] min-h-[44px] rounded-xl bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 text-slate-700 dark:text-slate-200 flex items-center justify-center shrink-0 cursor-pointer"
            title={t.voiceNoteHold}
          >
            <Mic className="w-5 h-5" />
          </button>
        )}
      </form>

      {/* Safety Fingerprint Modal */}
      {showSafetyModal && peer && (
        <div className="fixed inset-0 z-50 bg-black/50 backdrop-blur-xs flex items-center justify-center p-4">
          <div className="bg-white dark:bg-[#111B21] rounded-3xl border border-slate-200 dark:border-slate-800 max-w-md w-full p-6 space-y-5">
            <div className="flex items-center justify-between">
              <h3 className="font-display text-lg font-bold">{t.safetyNumber}</h3>
              <button type="button" onClick={() => setShowSafetyModal(false)} className="p-2">
                <X className="w-5 h-5" />
              </button>
            </div>
            <p className="text-xs text-slate-600 dark:text-slate-400 leading-relaxed">
              Compare this SHA-256 fingerprint or scan the QR code in person with {peer.displayName} to verify end-to-end ECDH P-256 encryption.
            </p>
            {peer.verifiedFingerprint ? (
              <div className="flex flex-col items-center gap-4">
                <QrCodeView value={peer.verifiedFingerprint} size={160} />
                <div className="font-mono text-sm text-center tracking-wider bg-slate-100 dark:bg-slate-900 p-3 rounded-xl tabular-nums">
                  {peer.verifiedFingerprint}
                </div>
              </div>
            ) : (
              <div className="text-sm text-amber-600">Peer public key not exchanged yet.</div>
            )}
          </div>
        </div>
      )}

      {/* Forward Message Modal */}
      {forwardMsg && (
        <div className="fixed inset-0 z-50 bg-black/50 backdrop-blur-xs flex items-center justify-center p-4">
          <div className="bg-white dark:bg-[#111B21] rounded-3xl border border-slate-200 dark:border-slate-800 max-w-sm w-full p-5 space-y-4">
            <div className="flex items-center justify-between">
              <h3 className="font-display font-bold text-base">Forward Message</h3>
              <button type="button" onClick={() => setForwardMsg(null)} className="p-1">
                <X className="w-5 h-5" />
              </button>
            </div>
            <div className="max-h-64 overflow-y-auto divide-y divide-slate-100 dark:divide-slate-800">
              {allConversations.map((c) => (
                <button
                  key={c.id}
                  type="button"
                  onClick={() => {
                    onSendMessage({
                      conversationId: c.id,
                      text: forwardMsg.text,
                      kind: forwardMsg.kind,
                      attachment: forwardMsg.attachment,
                      forwardedFrom: forwardMsg.senderName,
                    });
                    setForwardMsg(null);
                  }}
                  className="w-full py-3 px-2 flex items-center gap-3 hover:bg-slate-50 dark:hover:bg-slate-800/60 text-left rounded-xl"
                >
                  <AvatarBadge avatar={c.avatar} name={c.title} size="sm" />
                  <span className="text-sm font-medium truncate">{c.title}</span>
                </button>
              ))}
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
