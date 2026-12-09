package com.nearchat.data.model

import org.json.JSONArray
import org.json.JSONObject

object PacketType {
    const val HELLO_KEY_EXCHANGE = "HELLO_KEY_EXCHANGE"
    const val MESH_KEY_ANNOUNCE = "MESH_KEY_ANNOUNCE"
    const val ROOM_KEY_SHARE = "ROOM_KEY_SHARE"
    const val CHAT_MESSAGE = "CHAT_MESSAGE"
    const val ACK_DELIVERED = "ACK_DELIVERED"
    const val ACK_READ = "ACK_READ"
    const val TYPING = "TYPING"
    const val FILE_META = "FILE_META"
    const val ROOM_ANNOUNCE = "ROOM_ANNOUNCE"
    const val SOS_BROADCAST = "SOS_BROADCAST"
    const val CALL_SIGNAL = "CALL_SIGNAL"
}

data class WirePacket(
    val type: String,
    val packetId: String,
    val originId: String,
    val originName: String,
    val targetId: String,
    val ttl: Int,
    val hopCount: Int,
    val trail: List<String>,
    val timestampMs: Long,
    val payloadJson: String
) {
    fun toJsonBytes(): ByteArray = toJsonString().toByteArray(Charsets.UTF_8)

    fun toJsonString(): String {
        val trailArr = JSONArray().apply { trail.forEach { put(it) } }
        return JSONObject().apply {
            put("type", type)
            put("packetId", packetId)
            put("originId", originId)
            put("originName", originName)
            put("targetId", targetId)
            put("ttl", ttl)
            put("hopCount", hopCount)
            put("trail", trailArr)
            put("timestampMs", timestampMs)
            put("payloadJson", payloadJson)
        }.toString()
    }

    companion object {
        fun fromJsonBytes(bytes: ByteArray): WirePacket? =
            fromJsonString(String(bytes, Charsets.UTF_8))

        fun fromJsonString(raw: String): WirePacket? = try {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("trail") ?: JSONArray()
            val trailList = (0 until arr.length()).mapNotNull { arr.optString(it) }
            WirePacket(
                type = obj.getString("type"),
                packetId = obj.getString("packetId"),
                originId = obj.getString("originId"),
                originName = obj.optString("originName", "Peer"),
                targetId = obj.getString("targetId"),
                ttl = obj.optInt("ttl", 5),
                hopCount = obj.optInt("hopCount", 0),
                trail = trailList,
                timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
                payloadJson = obj.optString("payloadJson", "{}")
            )
        } catch (_: Exception) {
            null
        }
    }
}
