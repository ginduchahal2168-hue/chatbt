import React, { useState } from 'react';
import { Shield, WifiOff, Radio, Lock, Upload, Globe } from 'lucide-react';
import { LANGUAGE_LABELS, TRANSLATIONS } from '../i18n/translations';
import { AppLanguage, AvatarConfig } from '../types/nearchat';
import { AvatarBadge } from './AvatarBadge';

const AVATAR_COLORS = [
  '#0F766E',
  '#0369A1',
  '#4338CA',
  '#B45309',
  '#BE123C',
  '#15803D',
  '#334155',
];

interface OnboardingScreenProps {
  initialLanguage: AppLanguage;
  onLanguageChange: (lang: AppLanguage) => void;
  onComplete: (displayName: string, avatar: AvatarConfig, language: AppLanguage) => void;
}

export const OnboardingScreen: React.FC<OnboardingScreenProps> = ({
  initialLanguage,
  onLanguageChange,
  onComplete,
}) => {
  const [language, setLanguage] = useState<AppLanguage>(initialLanguage);
  const [displayName, setDisplayName] = useState('');
  const [color, setColor] = useState(AVATAR_COLORS[0]);
  const [imageDataUrl, setImageDataUrl] = useState<string | undefined>(undefined);

  const t = TRANSLATIONS[language];

  const handleLangSelect = (lang: AppLanguage) => {
    setLanguage(lang);
    onLanguageChange(lang);
  };

  const handlePhotoUpload = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      if (typeof reader.result === 'string') {
        setImageDataUrl(reader.result);
      }
    };
    reader.readAsDataURL(file);
  };

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const cleanName = displayName.trim() || 'Traveler';
    const initials = cleanName
      .split(/\s+/)
      .slice(0, 2)
      .map((s) => s[0]?.toUpperCase() ?? '')
      .join('');
    onComplete(cleanName, { color, initials, imageDataUrl }, language);
  };

  return (
    <div className="min-h-screen bg-[#F6F7F5] dark:bg-[#0B1114] text-slate-900 dark:text-slate-100 flex items-center justify-center p-4 sm:p-8">
      <div className="w-full max-w-4xl grid grid-cols-1 lg:grid-cols-12 bg-white dark:bg-[#111B21] rounded-3xl border border-slate-200 dark:border-slate-800 overflow-hidden shadow-sm">
        {/* Left editorial intro column */}
        <div className="lg:col-span-5 bg-[#0F766E] text-white p-8 flex flex-col justify-between gap-8">
          <div>
            <div className="flex items-center gap-3 mb-6">
              <div className="w-10 h-10 rounded-xl bg-white/15 flex items-center justify-center">
                <Radio className="w-5 h-5 text-white" />
              </div>
              <span className="font-display text-xl font-bold tracking-tight">{t.appName}</span>
            </div>
            <h1 className="font-display text-2xl sm:text-3xl font-bold leading-tight mb-4" style={{ textWrap: 'balance' }}>
              {t.onboardingTitle}
            </h1>
            <p className="text-sm text-teal-50/90 leading-relaxed">
              {t.onboardingSubtitle}
            </p>
          </div>

          <div className="space-y-4 pt-6 border-t border-white/15 text-sm">
            <div className="flex items-start gap-3">
              <WifiOff className="w-4 h-4 mt-0.5 shrink-0 text-teal-200" />
              <span>
                <strong>Local Browser Demo:</strong> Simulates nearby peers between tabs in the same browser via <code className="font-mono text-xs bg-white/15 px-1 rounded">BroadcastChannel</code> (no Bluetooth or Wi-Fi Direct in browsers). The real native Android app lives in <code className="font-mono text-xs bg-white/15 px-1 rounded">/android-app</code>.
              </span>
            </div>
            <div className="flex items-start gap-3">
              <Lock className="w-4 h-4 mt-0.5 shrink-0 text-teal-200" />
              <span>ECDH P-256 + AES-256-GCM encryption keys generated locally in this browser.</span>
            </div>
            <div className="flex items-start gap-3">
              <Shield className="w-4 h-4 mt-0.5 shrink-0 text-teal-200" />
              <span>Zero accounts, zero phone numbers, zero cloud servers.</span>
            </div>
          </div>
        </div>

        {/* Right setup form */}
        <form onSubmit={handleSubmit} className="lg:col-span-7 p-6 sm:p-8 space-y-6">
          {/* Language selector */}
          <div>
            <label className="flex items-center gap-2 text-xs font-medium text-slate-500 dark:text-slate-400 mb-2">
              <Globe className="w-3.5 h-3.5" />
              <span>{t.languageLabel}</span>
            </label>
            <div className="grid grid-cols-2 sm:grid-cols-4 gap-2">
              {(Object.keys(LANGUAGE_LABELS) as AppLanguage[]).map((langKey) => {
                const active = language === langKey;
                return (
                  <button
                    key={langKey}
                    type="button"
                    onClick={() => handleLangSelect(langKey)}
                    className={`min-h-[44px] px-3 py-2 rounded-xl text-sm font-medium border transition-colors whitespace-nowrap ${
                      active
                        ? 'bg-teal-700 text-white border-teal-700'
                        : 'bg-slate-50 dark:bg-slate-800/60 text-slate-700 dark:text-slate-200 border-slate-200 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800'
                    }`}
                  >
                    {LANGUAGE_LABELS[langKey].nativeName}
                  </button>
                );
              })}
            </div>
          </div>

          {/* Avatar preview & upload */}
          <div className="flex flex-col sm:flex-row sm:items-center gap-5 pt-2">
            <AvatarBadge
              avatar={{
                color,
                initials: (displayName.trim() || 'NC').slice(0, 2).toUpperCase(),
                imageDataUrl,
              }}
              name={displayName || 'NearChat'}
              size="xl"
            />
            <div className="flex-1 space-y-3">
              <div className="text-xs font-medium text-slate-500 dark:text-slate-400">
                {t.chooseAvatarColor}
              </div>
              <div className="flex flex-wrap items-center gap-2">
                {AVATAR_COLORS.map((c) => (
                  <button
                    key={c}
                    type="button"
                    aria-label={`Select color ${c}`}
                    onClick={() => {
                      setColor(c);
                      setImageDataUrl(undefined);
                    }}
                    className={`w-8 h-8 rounded-full transition-transform ${
                      color === c && !imageDataUrl ? 'ring-2 ring-offset-2 ring-teal-600 scale-110 dark:ring-offset-[#111B21]' : ''
                    }`}
                    style={{ backgroundColor: c }}
                  />
                ))}
                <label className="min-h-[36px] px-3 py-1.5 rounded-lg border border-slate-200 dark:border-slate-700 text-xs font-medium text-slate-700 dark:text-slate-200 hover:bg-slate-50 dark:hover:bg-slate-800 cursor-pointer inline-flex items-center gap-1.5">
                  <Upload className="w-3.5 h-3.5" />
                  <span>{t.uploadPhoto}</span>
                  <input type="file" accept="image/*" onChange={handlePhotoUpload} className="hidden" />
                </label>
              </div>
            </div>
          </div>

          {/* Display name */}
          <div>
            <label htmlFor="onboard-name" className="block text-sm font-medium text-slate-700 dark:text-slate-200 mb-2">
              {t.displayNameLabel}
            </label>
            <input
              id="onboard-name"
              type="text"
              required
              maxLength={32}
              value={displayName}
              onChange={(e) => setDisplayName(e.target.value)}
              placeholder={t.displayNamePlaceholder}
              className="w-full h-12 px-4 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-slate-900 dark:text-slate-100 placeholder:text-slate-400 focus:outline-none focus:ring-2 focus:ring-teal-600"
            />
          </div>

          {/* Permissions explainer */}
          <div className="rounded-2xl bg-slate-50 dark:bg-slate-900/70 border border-slate-200 dark:border-slate-800 p-4 space-y-1.5">
            <div className="text-xs font-semibold text-slate-800 dark:text-slate-200">
              {t.permissionsTitle}
            </div>
            <p className="text-xs text-slate-600 dark:text-slate-400 leading-relaxed">
              {t.permissionsNote}
            </p>
          </div>

          <button
            type="submit"
            className="w-full h-12 rounded-xl bg-[#0F766E] hover:bg-[#0D635C] text-white font-semibold text-sm transition-colors cursor-pointer"
          >
            {t.startUsingApp}
          </button>
        </form>
      </div>
    </div>
  );
};
