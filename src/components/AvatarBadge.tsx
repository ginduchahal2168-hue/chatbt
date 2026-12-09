import React from 'react';
import { AvatarConfig } from '../types/nearchat';

interface AvatarBadgeProps {
  avatar: AvatarConfig;
  name: string;
  size?: 'sm' | 'md' | 'lg' | 'xl';
  onlineDot?: boolean;
}

const SIZE_MAP = {
  sm: 'w-9 h-9 text-xs',
  md: 'w-11 h-11 text-sm',
  lg: 'w-14 h-14 text-base',
  xl: 'w-20 h-20 text-xl',
};

export const AvatarBadge: React.FC<AvatarBadgeProps> = ({
  avatar,
  name,
  size = 'md',
  onlineDot = false,
}) => {
  const initials =
    avatar.initials ||
    name
      .trim()
      .split(/\s+/)
      .slice(0, 2)
      .map((s) => s[0]?.toUpperCase() ?? '')
      .join('') ||
    'NC';

  return (
    <div className={`relative shrink-0 ${SIZE_MAP[size]}`}>
      {avatar.imageDataUrl ? (
        <img
          src={avatar.imageDataUrl}
          alt={name}
          referrerPolicy="no-referrer"
          className="w-full h-full rounded-full object-cover border border-black/10 dark:border-white/10"
        />
      ) : (
        <div
          className="w-full h-full rounded-full flex items-center justify-center font-semibold text-white select-none"
          style={{ backgroundColor: avatar.color || '#0F766E' }}
        >
          {initials}
        </div>
      )}
      {onlineDot && (
        <span
          title="Online nearby"
          className="absolute bottom-0 right-0 w-3 h-3 rounded-full bg-emerald-500 ring-2 ring-white dark:ring-[#111B21]"
        />
      )}
    </div>
  );
};
