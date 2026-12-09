import React from 'react';
import {
  Ban,
  MessageSquare,
  Phone,
  PhoneIncoming,
  PhoneMissed,
  PhoneOutgoing,
  ShieldCheck,
  UserMinus,
  Video,
} from 'lucide-react';
import { TRANSLATIONS } from '../i18n/translations';
import { AppLanguage, CallRecord, PeerDevice } from '../types/nearchat';
import { AvatarBadge } from './AvatarBadge';

interface CallsPaneProps {
  language: AppLanguage;
  calls: CallRecord[];
  onStartCall: (peerId: string, type: 'voice' | 'video') => void;
}

export const CallsPane: React.FC<CallsPaneProps> = ({ language, calls, onStartCall }) => {
  const t = TRANSLATIONS[language];

  return (
    <div className="h-full overflow-y-auto p-4 space-y-3">
      <div className="text-xs font-semibold text-slate-500 dark:text-slate-400">
        {t.calls} ({calls.length})
      </div>

      {calls.length === 0 ? (
        <div className="rounded-2xl border border-dashed border-slate-300 dark:border-slate-700 p-6 text-center text-xs text-slate-500">
          No offline voice or video calls logged yet. Connect with a nearby peer to place a P2P WebRTC call.
        </div>
      ) : (
        <div className="divide-y divide-slate-100 dark:divide-slate-800 border border-slate-200 dark:border-slate-800 rounded-2xl bg-white dark:bg-[#111B21]">
          {calls.map((c) => (
            <div key={c.id} className="p-3.5 flex items-center justify-between gap-3">
              <div className="flex items-center gap-3 min-w-0">
                <AvatarBadge avatar={c.peerAvatar} name={c.peerName} size="md" />
                <div className="min-w-0">
                  <div className="text-sm font-semibold truncate">{c.peerName}</div>
                  <div className="text-xs text-slate-500 dark:text-slate-400 flex items-center gap-1.5 tabular-nums">
                    {c.outcome === 'missed' || c.outcome === 'rejected' ? (
                      <PhoneMissed className="w-3.5 h-3.5 text-rose-500" />
                    ) : c.direction === 'incoming' ? (
                      <PhoneIncoming className="w-3.5 h-3.5 text-teal-600" />
                    ) : (
                      <PhoneOutgoing className="w-3.5 h-3.5 text-teal-600" />
                    )}
                    <span>{c.outcome}</span>
                    {c.durationSec > 0 && (
                      <>
                        <span aria-hidden="true">·</span>
                        <span>{c.durationSec}s</span>
                      </>
                    )}
                    <span aria-hidden="true">·</span>
                    <span>{new Date(c.startedAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</span>
                  </div>
                </div>
              </div>
              <button
                type="button"
                onClick={() => onStartCall(c.peerId, c.callType)}
                className="min-w-[40px] min-h-[40px] rounded-xl hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center text-teal-700 dark:text-teal-400 cursor-pointer"
                title={c.callType === 'video' ? t.videoCall : t.voiceCall}
              >
                {c.callType === 'video' ? <Video className="w-4 h-4" /> : <Phone className="w-4 h-4" />}
              </button>
            </div>
          ))}
        </div>
      )}
    </div>
  );
};

interface ContactsPaneProps {
  language: AppLanguage;
  peers: PeerDevice[];
  onOpenChat: (peerId: string) => void;
  onToggleBlock: (peerId: string) => void;
  onRemoveTrusted: (peerId: string) => void;
}

export const ContactsPane: React.FC<ContactsPaneProps> = ({
  language,
  peers,
  onOpenChat,
  onToggleBlock,
  onRemoveTrusted,
}) => {
  const t = TRANSLATIONS[language];
  const trusted = peers.filter((p) => p.trusted && !p.blocked);
  const blocked = peers.filter((p) => p.blocked);

  return (
    <div className="h-full overflow-y-auto p-4 space-y-6">
      <section className="space-y-2.5">
        <div className="text-xs font-semibold text-slate-500 dark:text-slate-400">
          {t.trustedContacts} ({trusted.length})
        </div>
        {trusted.length === 0 ? (
          <div className="rounded-2xl border border-dashed border-slate-300 dark:border-slate-700 p-5 text-center text-xs text-slate-500">
            Accepted nearby peers are saved here locally for auto-reconnect without creating any online account.
          </div>
        ) : (
          <div className="divide-y divide-slate-100 dark:divide-slate-800 border border-slate-200 dark:border-slate-800 rounded-2xl bg-white dark:bg-[#111B21]">
            {trusted.map((p) => (
              <div key={p.deviceId} className="p-3.5 flex items-center justify-between gap-3">
                <div className="flex items-center gap-3 min-w-0">
                  <AvatarBadge avatar={p.avatar} name={p.displayName} onlineDot={p.status === 'connected'} />
                  <div className="min-w-0">
                    <div className="text-sm font-semibold truncate flex items-center gap-1.5">
                      <span>{p.displayName}</span>
                      <ShieldCheck className="w-3.5 h-3.5 text-teal-600 shrink-0" />
                    </div>
                    <div className="text-xs text-slate-500 dark:text-slate-400 font-mono truncate">
                      {p.verifiedFingerprint ? p.verifiedFingerprint.slice(0, 17) + '…' : p.deviceId}
                    </div>
                  </div>
                </div>
                <div className="flex items-center gap-1 shrink-0">
                  <button
                    type="button"
                    onClick={() => onOpenChat(p.deviceId)}
                    className="min-w-[38px] min-h-[38px] rounded-xl hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center text-teal-700 dark:text-teal-400 cursor-pointer"
                    title="Open chat"
                  >
                    <MessageSquare className="w-4 h-4" />
                  </button>
                  <button
                    type="button"
                    onClick={() => onRemoveTrusted(p.deviceId)}
                    className="min-w-[38px] min-h-[38px] rounded-xl hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center text-slate-500 cursor-pointer"
                    title="Remove trusted device"
                  >
                    <UserMinus className="w-4 h-4" />
                  </button>
                  <button
                    type="button"
                    onClick={() => onToggleBlock(p.deviceId)}
                    className="min-w-[38px] min-h-[38px] rounded-xl hover:bg-rose-50 dark:hover:bg-rose-950/40 flex items-center justify-center text-rose-600 cursor-pointer"
                    title="Block device"
                  >
                    <Ban className="w-4 h-4" />
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
      </section>

      {blocked.length > 0 && (
        <section className="space-y-2.5">
          <div className="text-xs font-semibold text-rose-600 dark:text-rose-400">
            {t.blockedDevices} ({blocked.length})
          </div>
          <div className="divide-y divide-slate-100 dark:divide-slate-800 border border-slate-200 dark:border-slate-800 rounded-2xl bg-white dark:bg-[#111B21]">
            {blocked.map((p) => (
              <div key={p.deviceId} className="p-3.5 flex items-center justify-between gap-3">
                <div className="flex items-center gap-3 min-w-0">
                  <AvatarBadge avatar={p.avatar} name={p.displayName} />
                  <div className="text-sm font-medium truncate">{p.displayName}</div>
                </div>
                <button
                  type="button"
                  onClick={() => onToggleBlock(p.deviceId)}
                  className="px-3 py-1.5 rounded-xl bg-slate-100 dark:bg-slate-800 text-xs font-medium cursor-pointer"
                >
                  Unblock
                </button>
              </div>
            ))}
          </div>
        </section>
      )}
    </div>
  );
};
