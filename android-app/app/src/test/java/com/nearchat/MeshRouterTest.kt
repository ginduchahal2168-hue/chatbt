package com.nearchat

import com.nearchat.domain.mesh.MeshRouter
import org.junit.Assert.*
import org.junit.Test

class MeshRouterTest {

    @Test
    fun duplicatePacketIdIsRejected() {
        val router = MeshRouter()
        assertFalse(router.markAndCheckDuplicate("pkt-101"))
        assertTrue(router.markAndCheckDuplicate("pkt-101"))
    }

    @Test
    fun ttlAndLoopPreventionAreEnforced() {
        val router = MeshRouter()
        assertFalse(
            router.shouldRelay(
                myDeviceId = "dev-B",
                originId = "dev-A",
                targetId = "dev-C",
                ttl = 1,
                trail = listOf("dev-A")
            )
        )
        assertFalse(
            router.shouldRelay(
                myDeviceId = "dev-B",
                originId = "dev-A",
                targetId = "dev-C",
                ttl = 4,
                trail = listOf("dev-A", "dev-B")
            )
        )
        assertTrue(
            router.shouldRelay(
                myDeviceId = "dev-B",
                originId = "dev-A",
                targetId = "dev-C",
                ttl = 4,
                trail = listOf("dev-A")
            )
        )
    }

    @Test
    fun staleRoutesExpireAfter60Seconds() {
        val router = MeshRouter()
        val t0 = 1_000_000L
        router.recordRoute(destinationId = "dev-C", nextHopEndpointId = "ep-B", hopCount = 2, ttl = 3, nowMs = t0)
        assertEquals(1, router.getRoutes(nowMs = t0 + 30_000L).size)
        assertEquals(0, router.getRoutes(nowMs = t0 + 61_000L).size)
    }
}
