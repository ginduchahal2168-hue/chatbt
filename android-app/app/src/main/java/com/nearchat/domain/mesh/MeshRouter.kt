package com.nearchat.domain.mesh

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class MeshRouteEntry(
    val destinationId: String,
    val nextHopEndpointId: String,
    val hopCount: Int,
    val ttlRemaining: Int,
    val updatedAtMs: Long
)

@Singleton
class MeshRouter @Inject constructor() {
    companion object {
        const val MAX_TTL = 5
        const val ROUTE_EXPIRY_MS = 60_000L
    }

    private val seenPacketIds = LinkedHashSet<String>()
    private val routingTable = ConcurrentHashMap<String, MeshRouteEntry>()

    @Synchronized
    fun markAndCheckDuplicate(packetId: String): Boolean {
        if (seenPacketIds.contains(packetId)) return true
        seenPacketIds.add(packetId)
        if (seenPacketIds.size > 4000) {
            val first = seenPacketIds.first()
            seenPacketIds.remove(first)
        }
        return false
    }

    fun recordRoute(
        destinationId: String,
        nextHopEndpointId: String,
        hopCount: Int,
        ttl: Int,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val existing = routingTable[destinationId]
        if (existing == null || hopCount <= existing.hopCount || nowMs - existing.updatedAtMs > 15_000L) {
            routingTable[destinationId] = MeshRouteEntry(
                destinationId = destinationId,
                nextHopEndpointId = nextHopEndpointId,
                hopCount = hopCount,
                ttlRemaining = ttl,
                updatedAtMs = nowMs
            )
        }
    }

    fun pruneExpired(nowMs: Long = System.currentTimeMillis()) {
        val iterator = routingTable.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (nowMs - entry.updatedAtMs > ROUTE_EXPIRY_MS) {
                iterator.remove()
            }
        }
    }

    fun getRoutes(nowMs: Long = System.currentTimeMillis()): List<MeshRouteEntry> {
        pruneExpired(nowMs)
        return routingTable.values.sortedBy { it.hopCount }
    }

    fun shouldRelay(
        myDeviceId: String,
        originId: String,
        targetId: String,
        ttl: Int,
        trail: List<String>
    ): Boolean {
        if (originId == myDeviceId) return false
        if (targetId == myDeviceId) return false
        if (trail.contains(myDeviceId)) return false
        if (ttl <= 1) return false
        return true
    }

    fun clear() {
        synchronized(this) { seenPacketIds.clear() }
        routingTable.clear()
    }
}
