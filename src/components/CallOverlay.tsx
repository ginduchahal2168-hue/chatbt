import React, { useEffect, useRef, useState } from 'react';
import {
  Mic,
  MicOff,
  Phone,
  PhoneOff,
  RefreshCw,
  Video,
  VideoOff,
  Volume2,
  VolumeX,
} from 'lucide-react';
import { ActiveCallState } from '../hooks/useNearChatEngine';
import { TRANSLATIONS } from '../i18n/translations';
import { AppLanguage } from '../types/nearchat';
import { AvatarBadge } from './AvatarBadge';

interface CallOverlayProps {
  call: ActiveCallState;
  language: AppLanguage;
  onAccept: () => void;
  onEndOrReject: () => void;
  onToggleMic: () => void;
  onToggleCamera: () => void;
  onToggleSpeaker: () => void;
  onSwitchCamera: () => void;
}

export const CallOverlay: React.FC<CallOverlayProps> = ({
  call,
  language,
  onAccept,
  onEndOrReject,
  onToggleMic,
  onToggleCamera,
  onToggleSpeaker,
  onSwitchCamera,
}) => {
  const t = TRANSLATIONS[language];
  const [elapsedSec, setElapsedSec] = useState(0);
  const localVideoRef = useRef<HTMLVideoElement>(null);
  const remoteVideoRef = useRef<HTMLVideoElement>(null);
  const remoteAudioRef = useRef<HTMLAudioElement>(null);

  useEffect(() => {
    if (call.status !== 'connected' || !call.connectedAt) {
      setElapsedSec(0);
      return;
    }
    const timer = window.setInterval(() => {
      setElapsedSec(Math.floor((Date.now() - call.connectedAt!) / 1000));
    }, 1000);
    return () => clearInterval(timer);
  }, [call.status, call.connectedAt]);

  useEffect(() => {
    if (localVideoRef.current && call.localStream) {
      localVideoRef.current.srcObject = call.localStream;
    }
  }, [call.localStream]);

  useEffect(() => {
    if (remoteVideoRef.current && call.remoteStream) {
      remoteVideoRef.current.srcObject = call.remoteStream;
    }
    if (remoteAudioRef.current && call.remoteStream) {
      remoteAudioRef.current.srcObject = call.remoteStream;
      remoteAudioRef.current.muted = !call.speakerOn;
    }
  }, [call.remoteStream, call.speakerOn]);

  const formatDuration = (sec: number) => {
    const m = Math.floor(sec / 60)
      .toString()
      .padStart(2, '0');
    const s = (sec % 60).toString().padStart(2, '0');
    return `${m}:${s}`;
  };

  return (
    <div className="fixed inset-0 z-50 bg-[#0B141A] text-white flex flex-col justify-between p-6">
      <audio ref={remoteAudioRef} autoPlay playsInline />

      {/* Top status */}
      <div className="flex items-center justify-between text-xs text-slate-300">
        <span>{call.callType === 'video' ? t.videoCall : t.voiceCall} · P2P WebRTC</span>
        <span className="font-mono tabular-nums">
          {call.status === 'connected'
            ? formatDuration(elapsedSec)
            : call.direction === 'incoming'
            ? t.incomingCall
            : t.outgoingCall}
        </span>
      </div>

      {/* Center video or avatar stage */}
      <div className="relative flex-1 flex items-center justify-center my-4 rounded-3xl overflow-hidden bg-slate-900/60 border border-white/10">
        {call.callType === 'video' && call.remoteStream ? (
          <video
            ref={remoteVideoRef}
            autoPlay
            playsInline
            className="w-full h-full object-cover"
          />
        ) : (
          <div className="flex flex-col items-center gap-4 text-center p-6">
            <AvatarBadge avatar={call.peerAvatar} name={call.peerName} size="xl" />
            <div>
              <h2 className="font-display text-2xl font-bold">{call.peerName}</h2>
              <p className="text-sm text-slate-300 mt-1">
                {call.status === 'connected'
                  ? `Connected · ${formatDuration(elapsedSec)}`
                  : call.direction === 'incoming'
                  ? t.incomingCall
                  : t.outgoingCall}
              </p>
            </div>
          </div>
        )}

        {/* Picture-in-picture self camera */}
        {call.callType === 'video' && call.localStream && call.cameraOn && (
          <video
            ref={localVideoRef}
            autoPlay
            muted
            playsInline
            className="absolute bottom-4 right-4 w-28 sm:w-36 aspect-[3/4] rounded-2xl object-cover border-2 border-white/25 shadow-lg"
          />
        )}
      </div>

      {/* Controls */}
      <div className="flex items-center justify-center gap-4 pb-safe">
        {call.direction === 'incoming' && call.status === 'ringing' ? (
          <>
            <button
              type="button"
              onClick={onEndOrReject}
              className="min-w-[60px] min-h-[60px] px-6 rounded-full bg-rose-600 hover:bg-rose-700 flex items-center justify-center gap-2 font-semibold text-sm cursor-pointer"
            >
              <PhoneOff className="w-5 h-5" />
              <span>{t.decline}</span>
            </button>
            <button
              type="button"
              onClick={onAccept}
              className="min-w-[60px] min-h-[60px] px-6 rounded-full bg-emerald-600 hover:bg-emerald-700 flex items-center justify-center gap-2 font-semibold text-sm cursor-pointer"
            >
              <Phone className="w-5 h-5" />
              <span>{t.accept}</span>
            </button>
          </>
        ) : (
          <>
            <button
              type="button"
              onClick={onToggleMic}
              title={t.muteMic}
              className={`w-14 h-14 rounded-full flex items-center justify-center transition-colors cursor-pointer ${
                call.micMuted ? 'bg-white text-slate-900' : 'bg-white/15 hover:bg-white/25'
              }`}
            >
              {call.micMuted ? <MicOff className="w-5 h-5" /> : <Mic className="w-5 h-5" />}
            </button>

            <button
              type="button"
              onClick={onToggleSpeaker}
              title={t.speaker}
              className={`w-14 h-14 rounded-full flex items-center justify-center transition-colors cursor-pointer ${
                !call.speakerOn ? 'bg-white text-slate-900' : 'bg-white/15 hover:bg-white/25'
              }`}
            >
              {call.speakerOn ? <Volume2 className="w-5 h-5" /> : <VolumeX className="w-5 h-5" />}
            </button>

            {call.callType === 'video' && (
              <>
                <button
                  type="button"
                  onClick={onToggleCamera}
                  title="Camera on/off"
                  className={`w-14 h-14 rounded-full flex items-center justify-center transition-colors cursor-pointer ${
                    !call.cameraOn ? 'bg-white text-slate-900' : 'bg-white/15 hover:bg-white/25'
                  }`}
                >
                  {call.cameraOn ? <Video className="w-5 h-5" /> : <VideoOff className="w-5 h-5" />}
                </button>
                <button
                  type="button"
                  onClick={onSwitchCamera}
                  title="Switch front/rear camera"
                  className="w-14 h-14 rounded-full bg-white/15 hover:bg-white/25 flex items-center justify-center cursor-pointer"
                >
                  <RefreshCw className="w-5 h-5" />
                </button>
              </>
            )}

            <button
              type="button"
              onClick={onEndOrReject}
              title={t.endCall}
              className="w-14 h-14 rounded-full bg-rose-600 hover:bg-rose-700 flex items-center justify-center cursor-pointer"
            >
              <PhoneOff className="w-5 h-5" />
            </button>
          </>
        )}
      </div>
    </div>
  );
};
