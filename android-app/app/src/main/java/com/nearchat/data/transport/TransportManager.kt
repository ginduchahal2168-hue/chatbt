package com.nearchat.data.transport

import kotlinx.coroutines.flow.Flow
import java.io.File
import java.io.InputStream

data class DiscoveredEndpoint(
    val endpointId: String,
    val deviceId: String,
    val displayName: String,
    val transportName: String
)

sealed class TransportEvent {
    data class EndpointFound(val endpoint: DiscoveredEndpoint) : TransportEvent()
    data class EndpointLost(val endpointId: String) : TransportEvent()
    data class ConnectionRequested(
        val endpointId: String,
        val endpointName: String,
        val authDigits: String
    ) : TransportEvent()
    data class Connected(val endpointId: String) : TransportEvent()
    data class Disconnected(val endpointId: String) : TransportEvent()
    data class BytesReceived(val endpointId: String, val bytes: ByteArray) : TransportEvent()
    data class FileProgress(val endpointId: String, val payloadId: Long, val progress: Float) : TransportEvent()
    data class FileFinished(val payloadId: Long, val succeeded: Boolean) : TransportEvent()
    data class FileReceived(val endpointId: String, val payloadId: Long, val file: File) : TransportEvent()
    data class StreamReceived(val endpointId: String, val payloadId: Long, val stream: InputStream) : TransportEvent()
    data class Error(val message: String) : TransportEvent()
}

interface TransportManager {
    val events: Flow<TransportEvent>
    suspend fun startDiscoveryAndAdvertising(localName: String, deviceId: String, lowPower: Boolean)
    suspend fun stopAll()
    suspend fun requestConnection(endpointId: String, localIdentity: String)
    suspend fun acceptConnection(endpointId: String)
    suspend fun rejectConnection(endpointId: String)
    suspend fun disconnectFromEndpoint(endpointId: String)
    suspend fun sendBytes(endpointId: String, data: ByteArray)
    suspend fun sendFile(endpointId: String, file: File): Long
    suspend fun sendStream(endpointId: String, inputStream: InputStream): Long
    suspend fun cancelPayload(payloadId: Long)
}
