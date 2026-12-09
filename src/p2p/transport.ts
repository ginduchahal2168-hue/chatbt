import { MeshEnvelope } from '../types/nearchat';

export interface TransportManager {
  readonly kind: 'broadcast_p2p' | 'webrtc_lan';
  start(onEnvelope: (envelope: MeshEnvelope, viaTransport: 'broadcast_p2p' | 'webrtc_lan') => void): void;
  stop(): void;
  broadcast(envelope: MeshEnvelope): void;
}

/**
 * Browser Demo Transports:
 * - BroadcastP2PTransport uses Web BroadcastChannel, which operates strictly between tabs/windows
 *   in the SAME browser on the same machine. It does NOT provide Bluetooth or Wi-Fi Direct P2P.
 * - Real native Android Bluetooth, BLE, and Wi-Fi Direct P2P communication lives in `/android-app`.
 */
const CHANNEL_NAME = 'nearchat-p2p-mesh-v1';

export class BroadcastP2PTransport implements TransportManager {
  readonly kind = 'broadcast_p2p' as const;
  private channel: BroadcastChannel | null = null;
  private listener: ((envelope: MeshEnvelope, viaTransport: 'broadcast_p2p' | 'webrtc_lan') => void) | null = null;

  start(onEnvelope: (envelope: MeshEnvelope, viaTransport: 'broadcast_p2p' | 'webrtc_lan') => void) {
    this.listener = onEnvelope;
    if (typeof BroadcastChannel === 'undefined') return;
    if (this.channel) this.channel.close();
    this.channel = new BroadcastChannel(CHANNEL_NAME);
    this.channel.onmessage = (event) => {
      const envelope = event.data as MeshEnvelope;
      if (envelope && envelope.packetId && this.listener) {
        this.listener(envelope, 'broadcast_p2p');
      }
    };
  }

  stop() {
    if (this.channel) {
      this.channel.close();
      this.channel = null;
    }
    this.listener = null;
  }

  broadcast(envelope: MeshEnvelope) {
    if (!this.channel) return;
    try {
      this.channel.postMessage(envelope);
    } catch {
      // Channel might be closed
    }
  }
}

// Serverless WebRTC DataChannel transport for cross-device pairing via QR / SDP copy-paste (zero server)
export class WebRtcManualTransport implements TransportManager {
  readonly kind = 'webrtc_lan' as const;
  private pc: RTCPeerConnection | null = null;
  private dataChannel: RTCDataChannel | null = null;
  private listener: ((envelope: MeshEnvelope, viaTransport: 'broadcast_p2p' | 'webrtc_lan') => void) | null = null;
  private onStateChange?: (state: string) => void;

  constructor(onStateChange?: (state: string) => void) {
    this.onStateChange = onStateChange;
  }

  start(onEnvelope: (envelope: MeshEnvelope, viaTransport: 'broadcast_p2p' | 'webrtc_lan') => void) {
    this.listener = onEnvelope;
  }

  private setupDataChannel(dc: RTCDataChannel) {
    this.dataChannel = dc;
    dc.onopen = () => this.onStateChange?.('connected');
    dc.onclose = () => this.onStateChange?.('disconnected');
    dc.onmessage = (ev) => {
      try {
        const envelope = JSON.parse(ev.data) as MeshEnvelope;
        if (envelope && envelope.packetId && this.listener) {
          this.listener(envelope, 'webrtc_lan');
        }
      } catch {
        // Ignore malformed packets
      }
    };
  }

  async createOfferCode(): Promise<string> {
    this.stopConnectionOnly();
    // Empty iceServers ensures strictly local host / mDNS LAN candidates without internet STUN
    this.pc = new RTCPeerConnection({ iceServers: [] });
    this.pc.onconnectionstatechange = () => {
      this.onStateChange?.(this.pc?.connectionState ?? 'closed');
    };
    const dc = this.pc.createDataChannel('nearchat-p2p', { ordered: true });
    this.setupDataChannel(dc);

    const offer = await this.pc.createOffer();
    await this.pc.setLocalDescription(offer);
    await this.waitForIceGathering(this.pc);
    return btoa(JSON.stringify(this.pc.localDescription));
  }

  async acceptOfferAndCreateAnswer(offerCode: string): Promise<string> {
    this.stopConnectionOnly();
    this.pc = new RTCPeerConnection({ iceServers: [] });
    this.pc.onconnectionstatechange = () => {
      this.onStateChange?.(this.pc?.connectionState ?? 'closed');
    };
    this.pc.ondatachannel = (ev) => {
      this.setupDataChannel(ev.channel);
    };
    const remoteDesc = JSON.parse(atob(offerCode.trim())) as RTCSessionDescriptionInit;
    await this.pc.setRemoteDescription(remoteDesc);
    const answer = await this.pc.createAnswer();
    await this.pc.setLocalDescription(answer);
    await this.waitForIceGathering(this.pc);
    return btoa(JSON.stringify(this.pc.localDescription));
  }

  async finalizeWithAnswer(answerCode: string): Promise<void> {
    if (!this.pc) throw new Error('No pending offer session');
    const remoteDesc = JSON.parse(atob(answerCode.trim())) as RTCSessionDescriptionInit;
    await this.pc.setRemoteDescription(remoteDesc);
  }

  private waitForIceGathering(pc: RTCPeerConnection): Promise<void> {
    if (pc.iceGatheringState === 'complete') return Promise.resolve();
    return new Promise((resolve) => {
      const timeout = setTimeout(resolve, 1500);
      pc.onicegatheringstatechange = () => {
        if (pc.iceGatheringState === 'complete') {
          clearTimeout(timeout);
          resolve();
        }
      };
    });
  }

  isOpen(): boolean {
    return this.dataChannel?.readyState === 'open';
  }

  broadcast(envelope: MeshEnvelope) {
    if (this.dataChannel && this.dataChannel.readyState === 'open') {
      try {
        this.dataChannel.send(JSON.stringify(envelope));
      } catch {
        // Ignore send errors on closing channel
      }
    }
  }

  private stopConnectionOnly() {
    this.dataChannel?.close();
    this.pc?.close();
    this.dataChannel = null;
    this.pc = null;
  }

  stop() {
    this.stopConnectionOnly();
    this.listener = null;
  }
}
