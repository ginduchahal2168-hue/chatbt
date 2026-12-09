package com.nearchat

import com.nearchat.data.model.PacketType
import com.nearchat.data.model.WirePacket
import org.junit.Assert.*
import org.junit.Test

class WirePacketAndDedupTest {

    @Test
    fun wirePacketSerializationPreservesTrailAndPayload() {
        val original = WirePacket(
            type = PacketType.CHAT_MESSAGE,
            packetId = "pkt-999",
            originId = "dev-A",
            originName = "Aarav",
            targetId = "dev-C",
            ttl = 4,
            hopCount = 1,
            trail = listOf("dev-A", "dev-B"),
            timestampMs = 1700000000000L,
            payloadJson = """{"ciphertextB64":"abc","seqNumber":1}"""
        )
        val parsed = WirePacket.fromJsonBytes(original.toJsonBytes())
        assertNotNull(parsed)
        assertEquals(original, parsed)
    }
}
