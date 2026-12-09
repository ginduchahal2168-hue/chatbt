export class RingtonePlayer {
  private ctx: AudioContext | null = null;
  private timer: number | null = null;

  start() {
    this.stop();
    try {
      const AudioCtx = window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
      this.ctx = new AudioCtx();
      const playTone = () => {
        if (!this.ctx) return;
        const now = this.ctx.currentTime;
        const osc1 = this.ctx.createOscillator();
        const osc2 = this.ctx.createOscillator();
        const gain = this.ctx.createGain();
        osc1.frequency.value = 440;
        osc2.frequency.value = 480;
        gain.gain.setValueAtTime(0.001, now);
        gain.gain.exponentialRampToValueAtTime(0.08, now + 0.05);
        gain.gain.exponentialRampToValueAtTime(0.001, now + 0.65);
        osc1.connect(gain);
        osc2.connect(gain);
        gain.connect(this.ctx.destination);
        osc1.start(now);
        osc2.start(now);
        osc1.stop(now + 0.7);
        osc2.stop(now + 0.7);
      };
      playTone();
      this.timer = window.setInterval(playTone, 2000);
    } catch {
      // Browser autoplay restriction before gesture
    }
  }

  stop() {
    if (this.timer !== null) {
      clearInterval(this.timer);
      this.timer = null;
    }
    if (this.ctx) {
      this.ctx.close().catch(() => {});
      this.ctx = null;
    }
  }
}

export interface CallSignalPayload {
  action: 'offer' | 'answer' | 'ice' | 'hangup' | 'reject' | 'busy';
  callId: string;
  callType: 'voice' | 'video';
  sdp?: RTCSessionDescriptionInit;
  candidate?: RTCIceCandidateInit;
}

export class WebRtcCallSession {
  private pc: RTCPeerConnection;
  private localStream: MediaStream | null = null;
  private remoteStream: MediaStream = new MediaStream();
  private facingMode: 'user' | 'environment' = 'user';

  constructor(
    private onIceCandidate: (candidate: RTCIceCandidateInit) => void,
    private onRemoteStream: (stream: MediaStream) => void,
    private onConnectionState: (state: RTCPeerConnectionState) => void
  ) {
    // Local host/mDNS ICE without internet STUN servers
    this.pc = new RTCPeerConnection({ iceServers: [] });
    this.pc.onicecandidate = (ev) => {
      if (ev.candidate) {
        this.onIceCandidate(ev.candidate.toJSON());
      }
    };
    this.pc.ontrack = (ev) => {
      ev.streams[0]?.getTracks().forEach((track) => {
        if (!this.remoteStream.getTracks().some((t) => t.id === track.id)) {
          this.remoteStream.addTrack(track);
        }
      });
      this.onRemoteStream(this.remoteStream);
    };
    this.pc.onconnectionstatechange = () => {
      this.onConnectionState(this.pc.connectionState);
    };
  }

  async initLocalMedia(callType: 'voice' | 'video'): Promise<MediaStream> {
    this.localStream = await navigator.mediaDevices.getUserMedia({
      audio: {
        echoCancellation: true,
        noiseSuppression: true,
        autoGainControl: true,
      },
      video:
        callType === 'video'
          ? { facingMode: this.facingMode, width: { ideal: 640 }, height: { ideal: 480 }, frameRate: { ideal: 24 } }
          : false,
    });
    this.localStream.getTracks().forEach((track) => {
      this.pc.addTrack(track, this.localStream!);
    });
    return this.localStream;
  }

  async createOffer(): Promise<RTCSessionDescriptionInit> {
    const offer = await this.pc.createOffer();
    await this.pc.setLocalDescription(offer);
    return offer;
  }

  async handleOfferCreateAnswer(offer: RTCSessionDescriptionInit): Promise<RTCSessionDescriptionInit> {
    await this.pc.setRemoteDescription(new RTCSessionDescription(offer));
    const answer = await this.pc.createAnswer();
    await this.pc.setLocalDescription(answer);
    return answer;
  }

  async handleAnswer(answer: RTCSessionDescriptionInit): Promise<void> {
    if (this.pc.signalingState !== 'stable') {
      await this.pc.setRemoteDescription(new RTCSessionDescription(answer));
    }
  }

  async addIceCandidate(candidate: RTCIceCandidateInit): Promise<void> {
    try {
      await this.pc.addIceCandidate(new RTCIceCandidate(candidate));
    } catch {
      // Ignore late candidates
    }
  }

  setMicMuted(muted: boolean) {
    this.localStream?.getAudioTracks().forEach((t) => {
      t.enabled = !muted;
    });
  }

  setCameraEnabled(enabled: boolean) {
    this.localStream?.getVideoTracks().forEach((t) => {
      t.enabled = enabled;
    });
  }

  async switchCamera(): Promise<MediaStream | null> {
    if (!this.localStream) return null;
    this.facingMode = this.facingMode === 'user' ? 'environment' : 'user';
    const oldVideo = this.localStream.getVideoTracks()[0];
    if (!oldVideo) return this.localStream;
    try {
      const nextStream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: this.facingMode, width: { ideal: 640 }, height: { ideal: 480 } },
      });
      const newTrack = nextStream.getVideoTracks()[0];
      const sender = this.pc.getSenders().find((s) => s.track?.kind === 'video');
      if (sender && newTrack) {
        await sender.replaceTrack(newTrack);
      }
      oldVideo.stop();
      this.localStream.removeTrack(oldVideo);
      if (newTrack) this.localStream.addTrack(newTrack);
      return this.localStream;
    } catch {
      return this.localStream;
    }
  }

  close() {
    this.localStream?.getTracks().forEach((t) => t.stop());
    this.localStream = null;
    this.pc.close();
  }
}
