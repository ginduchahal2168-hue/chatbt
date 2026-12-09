import React, { useEffect, useState } from 'react';
import {
  BatteryCharging,
  Code2,
  Download,
  Globe,
  HardDrive,
  KeyRound,
  Moon,
  Shield,
  Sun,
  Trash2,
  UserX,
} from 'lucide-react';
import { localDb } from '../db/localDb';
import { LANGUAGE_LABELS, TRANSLATIONS } from '../i18n/translations';
import { AppLanguage, AppSettings, LocalProfile } from '../types/nearchat';
import { AvatarBadge } from './AvatarBadge';

interface SettingsPaneProps {
  profile: LocalProfile;
  settings: AppSettings;
  onUpdateProfile: (patch: Partial<LocalProfile>) => void;
  onUpdateSettings: (patch: Partial<AppSettings>) => void;
  onExportChats: () => void;
  onOpenAndroidStudio: () => void;
  onLockApp: () => void;
  onWipeAll: () => void;
}

export const SettingsPane: React.FC<SettingsPaneProps> = ({
  profile,
  settings,
  onUpdateProfile,
  onUpdateSettings,
  onExportChats,
  onOpenAndroidStudio,
  onLockApp,
  onWipeAll,
}) => {
  const t = TRANSLATIONS[settings.language];
  const [nameDraft, setNameDraft] = useState(profile.displayName);
  const [pinDraft, setPinDraft] = useState(settings.appLockPin ?? '');
  const [storageBytes, setStorageBytes] = useState(0);
  const [confirmWipe, setConfirmWipe] = useState(false);

  useEffect(() => {
    localDb.estimateStorageBytes().then(setStorageBytes).catch(() => {});
  }, []);

  const handlePhotoChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      if (typeof reader.result === 'string') {
        onUpdateProfile({
          avatar: { ...profile.avatar, imageDataUrl: reader.result },
        });
      }
    };
    reader.readAsDataURL(file);
  };

  return (
    <div className="h-full overflow-y-auto p-4 sm:p-6 space-y-6">
      {/* Local Profile Card */}
      <section className="rounded-2xl bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 p-4 space-y-4">
        <div className="flex items-center gap-4">
          <AvatarBadge avatar={profile.avatar} name={profile.displayName} size="lg" />
          <div className="flex-1 min-w-0 space-y-1">
            <div className="font-semibold text-sm truncate">{profile.displayName}</div>
            <div className="font-mono text-[11px] text-slate-500 truncate">{profile.deviceId}</div>
            <label className="inline-block text-xs font-medium text-teal-700 dark:text-teal-400 hover:underline cursor-pointer">
              Change photo
              <input type="file" accept="image/*" onChange={handlePhotoChange} className="hidden" />
            </label>
          </div>
        </div>

        <div className="flex gap-2">
          <input
            type="text"
            value={nameDraft}
            onChange={(e) => setNameDraft(e.target.value)}
            className="flex-1 h-10 px-3 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-sm"
          />
          <button
            type="button"
            onClick={() => nameDraft.trim() && onUpdateProfile({ displayName: nameDraft.trim() })}
            className="h-10 px-4 rounded-xl bg-[#0F766E] text-white text-xs font-semibold cursor-pointer"
          >
            Save
          </button>
        </div>
      </section>

      {/* Appearance & Language */}
      <section className="rounded-2xl bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 p-4 space-y-4">
        <div className="flex items-center justify-between">
          <span className="text-sm font-medium flex items-center gap-2">
            {settings.theme === 'dark' ? <Moon className="w-4 h-4" /> : <Sun className="w-4 h-4" />}
            <span>{settings.theme === 'dark' ? t.darkTheme : t.lightTheme}</span>
          </span>
          <button
            type="button"
            onClick={() => onUpdateSettings({ theme: settings.theme === 'dark' ? 'light' : 'dark' })}
            className="h-9 px-3.5 rounded-xl bg-slate-100 dark:bg-slate-800 text-xs font-semibold cursor-pointer"
          >
            Switch to {settings.theme === 'dark' ? 'Light' : 'Dark'}
          </button>
        </div>

        <div className="space-y-2 pt-2 border-t border-slate-100 dark:border-slate-800">
          <div className="text-xs font-medium text-slate-500 flex items-center gap-1.5">
            <Globe className="w-3.5 h-3.5" />
            <span>{t.languageLabel}</span>
          </div>
          <div className="grid grid-cols-2 gap-2">
            {(Object.keys(LANGUAGE_LABELS) as AppLanguage[]).map((lang) => (
              <button
                key={lang}
                type="button"
                onClick={() => onUpdateSettings({ language: lang })}
                className={`h-10 px-3 rounded-xl text-xs font-medium border cursor-pointer ${
                  settings.language === lang
                    ? 'bg-teal-700 text-white border-teal-700'
                    : 'bg-slate-50 dark:bg-slate-900 border-slate-200 dark:border-slate-700'
                }`}
              >
                {LANGUAGE_LABELS[lang].nativeName}
              </button>
            ))}
          </div>
        </div>
      </section>

      {/* Privacy, Security & Battery */}
      <section className="rounded-2xl bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 p-4 space-y-3.5 text-sm">
        <div className="text-xs font-semibold text-slate-500 flex items-center gap-1.5">
          <Shield className="w-3.5 h-3.5" />
          <span>Privacy & Mesh Controls</span>
        </div>

        <label className="flex items-center justify-between cursor-pointer">
          <span className="flex items-center gap-2 text-xs font-medium">
            <UserX className="w-4 h-4 text-slate-500" />
            <span>{t.anonymousMode} ({profile.anonymousAlias})</span>
          </span>
          <input
            type="checkbox"
            checked={profile.anonymousMode}
            onChange={(e) => onUpdateProfile({ anonymousMode: e.target.checked })}
            className="w-4 h-4 accent-teal-700"
          />
        </label>

        <label className="flex items-center justify-between cursor-pointer">
          <span className="text-xs font-medium">{t.autoConnect}</span>
          <input
            type="checkbox"
            checked={settings.autoConnectTrusted}
            onChange={(e) => onUpdateSettings({ autoConnectTrusted: e.target.checked })}
            className="w-4 h-4 accent-teal-700"
          />
        </label>

        <label className="flex items-center justify-between cursor-pointer">
          <span className="flex items-center gap-2 text-xs font-medium">
            <BatteryCharging className="w-4 h-4 text-slate-500" />
            <span>Battery Saver (6s adaptive beacon)</span>
          </span>
          <input
            type="checkbox"
            checked={settings.batterySaverMode}
            onChange={(e) => onUpdateSettings({ batterySaverMode: e.target.checked })}
            className="w-4 h-4 accent-teal-700"
          />
        </label>

        <div className="flex items-center justify-between pt-1">
          <span className="text-xs font-medium">Who can connect</span>
          <select
            value={settings.whoCanConnect}
            onChange={(e) =>
              onUpdateSettings({ whoCanConnect: e.target.value as 'everyone' | 'trusted_only' })
            }
            className="h-9 px-2.5 rounded-lg bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-xs"
          >
            <option value="everyone">Everyone Nearby</option>
            <option value="trusted_only">Trusted Contacts Only</option>
          </select>
        </div>

        <div className="flex items-center justify-between">
          <span className="text-xs font-medium">{t.disappearingMessages}</span>
          <select
            value={settings.disappearingTimerSec}
            onChange={(e) => onUpdateSettings({ disappearingTimerSec: Number(e.target.value) })}
            className="h-9 px-2.5 rounded-lg bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-xs"
          >
            <option value={0}>Off</option>
            <option value={60}>1 minute</option>
            <option value={3600}>1 hour</option>
            <option value={86400}>24 hours</option>
          </select>
        </div>

        <div className="pt-2 border-t border-slate-100 dark:border-slate-800 space-y-2">
          <div className="text-xs font-medium flex items-center gap-1.5">
            <KeyRound className="w-3.5 h-3.5" />
            <span>{t.appLockPin}</span>
          </div>
          <div className="flex gap-2">
            <input
              type="password"
              maxLength={6}
              value={pinDraft}
              onChange={(e) => setPinDraft(e.target.value.replace(/\D/g, ''))}
              placeholder="4–6 digit PIN (blank = off)"
              className="flex-1 h-9 px-3 rounded-lg bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-xs font-mono"
            />
            <button
              type="button"
              onClick={() => onUpdateSettings({ appLockPin: pinDraft.length >= 4 ? pinDraft : null })}
              className="h-9 px-3 rounded-lg bg-slate-900 dark:bg-slate-700 text-white text-xs font-medium cursor-pointer"
            >
              Set
            </button>
            {settings.appLockPin && (
              <button
                type="button"
                onClick={onLockApp}
                className="h-9 px-3 rounded-lg bg-amber-600 text-white text-xs font-medium cursor-pointer"
              >
                Lock
              </button>
            )}
          </div>
        </div>
      </section>

      {/* Android Studio Project Export */}
      <section className="rounded-2xl bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 p-4 space-y-3">
        <div className="text-xs font-semibold text-teal-700 dark:text-teal-400 flex items-center gap-1.5">
          <Code2 className="w-4 h-4" />
          <span>Native Android Offline App (/android-app)</span>
        </div>
        <p className="text-xs text-slate-600 dark:text-slate-400 leading-relaxed">
          This web session is a local browser demonstration (<code className="font-mono">BroadcastChannel</code> within this browser only, without Bluetooth or Wi-Fi Direct). The real native Android offline P2P project (Google Nearby Connections, Wi-Fi Direct, Room, Tink X25519/AES-GCM, ADPCM Voice, H.264 Video) lives in <code className="font-mono">/android-app</code>.
        </p>
        <button
          type="button"
          onClick={onOpenAndroidStudio}
          className="w-full h-10 rounded-xl bg-[#0F766E] hover:bg-[#0D635C] text-white text-xs font-semibold cursor-pointer"
        >
          Open {t.androidStudioCode}
        </button>
      </section>

      {/* Storage & Data */}
      <section className="rounded-2xl bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 p-4 space-y-3">
        <div className="flex items-center justify-between text-xs">
          <span className="flex items-center gap-1.5 font-medium text-slate-600 dark:text-slate-300">
            <HardDrive className="w-4 h-4" />
            <span>Local IndexedDB Usage</span>
          </span>
          <span className="font-mono tabular-nums">{(storageBytes / 1024).toFixed(1)} KB</span>
        </div>

        <button
          type="button"
          onClick={onExportChats}
          className="w-full h-10 rounded-xl border border-slate-200 dark:border-slate-700 text-xs font-medium flex items-center justify-center gap-2 hover:bg-slate-50 dark:hover:bg-slate-800 cursor-pointer"
        >
          <Download className="w-3.5 h-3.5" />
          <span>{t.exportChats}</span>
        </button>

        <button
          type="button"
          onClick={async () => {
            await localDb.clearMediaCache();
            localDb.estimateStorageBytes().then(setStorageBytes);
          }}
          className="w-full h-10 rounded-xl border border-slate-200 dark:border-slate-700 text-xs font-medium hover:bg-slate-50 dark:hover:bg-slate-800 cursor-pointer"
        >
          {t.clearCache}
        </button>

        {!confirmWipe ? (
          <button
            type="button"
            onClick={() => setConfirmWipe(true)}
            className="w-full h-10 rounded-xl bg-rose-50 dark:bg-rose-950/30 text-rose-700 dark:text-rose-400 text-xs font-semibold flex items-center justify-center gap-2 cursor-pointer"
          >
            <Trash2 className="w-3.5 h-3.5" />
            <span>{t.clearAllData}</span>
          </button>
        ) : (
          <div className="p-3 rounded-xl bg-rose-50 dark:bg-rose-950/40 space-y-2">
            <div className="text-xs font-medium text-rose-700 dark:text-rose-300">
              Delete all local keys, chats, and profile?
            </div>
            <div className="flex gap-2">
              <button
                type="button"
                onClick={onWipeAll}
                className="flex-1 h-9 rounded-lg bg-rose-600 text-white text-xs font-semibold cursor-pointer"
              >
                Confirm Wipe
              </button>
              <button
                type="button"
                onClick={() => setConfirmWipe(false)}
                className="flex-1 h-9 rounded-lg bg-white dark:bg-slate-800 text-xs font-medium cursor-pointer"
              >
                Cancel
              </button>
            </div>
          </div>
        )}
      </section>
    </div>
  );
};
