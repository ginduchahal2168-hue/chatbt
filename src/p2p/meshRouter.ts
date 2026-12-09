import { MeshEnvelope, MeshPacketLog, MeshRouteEntry } from '../types/nearchat';

export const MAX_MESH_TTL = 5;

export class MeshRouter {
  private seenPackets = new Set<string>();
  private routingTable = new Map<string, MeshRouteEntry>();
  private outboundQueue: MeshEnvelope[] = [];
  private packetLogs: MeshPacketLog[] = [];
  private myDeviceId: string;

  constructor(myDeviceId: string) {
    this.myDeviceId = myDeviceId;
  }

  setDeviceId(id: string) {
    this.myDeviceId = id;
  }

  hasSeen(packetId: string): boolean {
    return this.seenPackets.has(packetId);
  }

  markSeen(packetId: string) {
    this.seenPackets.add(packetId);
    if (this.seenPackets.size > 2000) {
      const first = this.seenPackets.values().next().value;
      if (first) this.seenPackets.delete(first);
    }
  }

  recordRoute(
    destinationId: string,
    destinationName: string,
    nextHopId: string,
    nextHopName: string,
    hopCount: number,
    ttlRemaining: number
  ) {
    if (destinationId === this.myDeviceId) return;
    const existing = this.routingTable.get(destinationId);
    if (!existing || hopCount <= existing.hopCount || Date.now() - existing.updatedAt > 15000) {
      this.routingTable.set(destinationId, {
        destinationId,
        destinationName,
        nextHopId,
        nextHopName,
        hopCount,
        ttlRemaining,
        updatedAt: Date.now(),
      });
    }
  }

  getRoutes(): MeshRouteEntry[] {
    return Array.from(this.routingTable.values()).sort((a, b) => a.hopCount - b.hopCount);
  }

  enqueueStoreAndForward(envelope: MeshEnvelope, toName: string) {
    if (!this.outboundQueue.some((item) => item.packetId === envelope.packetId)) {
      this.outboundQueue.push(envelope);
      this.addLog({
        packetId: envelope.packetId,
        fromName: envelope.originName,
        toName,
        action: 'queued',
        hopCount: envelope.hopCount,
        ttl: envelope.ttl,
        note: 'Recipient out of range; queued for store-and-forward delivery',
      });
    }
  }

  popQueuedForPeer(peerId: string): MeshEnvelope[] {
    const matched: MeshEnvelope[] = [];
    const remaining: MeshEnvelope[] = [];
    for (const env of this.outboundQueue) {
      if (env.targetId === peerId) {
        matched.push(env);
      } else {
        remaining.push(env);
      }
    }
    this.outboundQueue = remaining;
    return matched;
  }

  getQueuedCount(): number {
    return this.outboundQueue.length;
  }

  shouldRelay(envelope: MeshEnvelope): { relay: boolean; nextEnvelope?: MeshEnvelope } {
    if (envelope.originId === this.myDeviceId) {
      return { relay: false };
    }
    if (envelope.trail.includes(this.myDeviceId)) {
      return { relay: false };
    }
    if (envelope.ttl <= 1) {
      this.addLog({
        packetId: envelope.packetId,
        fromName: envelope.originName,
        toName: envelope.targetId,
        action: 'dropped_ttl',
        hopCount: envelope.hopCount,
        ttl: envelope.ttl - 1,
        note: 'Packet dropped because TTL reached 0',
      });
      return { relay: false };
    }
    if (envelope.targetId === this.myDeviceId) {
      return { relay: false };
    }
    const nextEnvelope: MeshEnvelope = {
      ...envelope,
      ttl: envelope.ttl - 1,
      hopCount: envelope.hopCount + 1,
      trail: [...envelope.trail, this.myDeviceId],
    };
    return { relay: true, nextEnvelope };
  }

  addLog(entry: Omit<MeshPacketLog, 'id' | 'timestamp'>) {
    const log: MeshPacketLog = {
      id: `${entry.packetId}-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
      timestamp: Date.now(),
      ...entry,
    };
    this.packetLogs = [log, ...this.packetLogs].slice(0, 80);
  }

  getLogs(): MeshPacketLog[] {
    return this.packetLogs;
  }
}
