package com.nearchat.data.nearby

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import com.nearchat.data.transport.DiscoveredEndpoint
import com.nearchat.data.transport.TransportEvent
import com.nearchat.data.transport.TransportManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.tasks.await
import java.io.File
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NearbyTransportManager @Inject constructor(
    @ApplicationContext private val context: Context
) : TransportManager {

    private val client: ConnectionsClient = Nearby.getConnectionsClient(context)
    private val serviceId = "com.nearchat.offline.P2P_CLUSTER_V1"
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 128)
    override val events: Flow<TransportEvent> = _events.asSharedFlow()

    private val incomingFilePayloads = mutableMapOf<Long, Payload>()

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> {
                    payload.asBytes()?.let { bytes ->
                        _events.tryEmit(TransportEvent.BytesReceived(endpointId, bytes))
                    }
                }
                Payload.Type.FILE -> {
                    incomingFilePayloads[payload.id] = payload
                }
                Payload.Type.STREAM -> {
                    payload.asStream()?.asInputStream()?.let { stream ->
                        _events.tryEmit(TransportEvent.StreamReceived(endpointId, payload.id, stream))
                    }
                }
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.totalBytes > 0) {
                val progress = (update.bytesTransferred.toFloat() / update.totalBytes.toFloat()).coerceIn(0f, 1f)
                _events.tryEmit(TransportEvent.FileProgress(endpointId, update.payloadId, progress))
            }
            when (update.status) {
                PayloadTransferUpdate.Status.SUCCESS -> {
                    val payload = incomingFilePayloads.remove(update.payloadId)
                    if (payload == null) {
                        _events.tryEmit(TransportEvent.FileFinished(update.payloadId, succeeded = true))
                        return
                    }
                    val uri = payload.asFile()?.asUri()
                    val destDir = File(context.filesDir, "received").apply { mkdirs() }
                    val destFile = File(destDir, "payload_${update.payloadId}_${System.currentTimeMillis()}")
                    try {
                        if (uri != null) {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                destFile.outputStream().use { output -> input.copyTo(output) }
                            }
                            _events.tryEmit(TransportEvent.FileReceived(endpointId, update.payloadId, destFile))
                        } else {
                            payload.asFile()?.asJavaFile()?.let { rawFile ->
                                rawFile.copyTo(destFile, overwrite = true)
                                _events.tryEmit(TransportEvent.FileReceived(endpointId, update.payloadId, destFile))
                            }
                        }
                    } catch (e: Exception) {
                        _events.tryEmit(TransportEvent.Error("Failed saving received file: ${e.message}"))
                    }
                }
                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> {
                    if (incomingFilePayloads.remove(update.payloadId) != null) {
                        _events.tryEmit(TransportEvent.Error("Incoming file transfer interrupted or canceled"))
                    } else {
                        _events.tryEmit(TransportEvent.FileFinished(update.payloadId, succeeded = false))
                    }
                }
                else -> Unit
            }
        }
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            _events.tryEmit(
                TransportEvent.ConnectionRequested(
                    endpointId = endpointId,
                    endpointName = info.endpointName,
                    authDigits = info.authenticationDigits
                )
            )
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                _events.tryEmit(TransportEvent.Connected(endpointId))
            } else {
                _events.tryEmit(TransportEvent.Disconnected(endpointId))
            }
        }

        override fun onDisconnected(endpointId: String) {
            _events.tryEmit(TransportEvent.Disconnected(endpointId))
        }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val parts = info.endpointName.split("|", limit = 2)
            val deviceId = parts.getOrNull(0) ?: endpointId
            val displayName = parts.getOrNull(1) ?: info.endpointName
            _events.tryEmit(
                TransportEvent.EndpointFound(
                    DiscoveredEndpoint(
                        endpointId = endpointId,
                        deviceId = deviceId,
                        displayName = displayName,
                        transportName = "Nearby(P2P_CLUSTER)"
                    )
                )
            )
        }

        override fun onEndpointLost(endpointId: String) {
            _events.tryEmit(TransportEvent.EndpointLost(endpointId))
        }
    }

    override suspend fun startDiscoveryAndAdvertising(localName: String, deviceId: String, lowPower: Boolean) {
        val advertisedIdentity = "$deviceId|$localName"
        val advOptions = AdvertisingOptions.Builder()
            .setStrategy(Strategy.P2P_CLUSTER)
            .setLowPower(lowPower)
            .build()
        val discOptions = DiscoveryOptions.Builder()
            .setStrategy(Strategy.P2P_CLUSTER)
            .setLowPower(lowPower)
            .build()
        try {
            client.stopAdvertising()
            client.stopDiscovery()
            client.startAdvertising(advertisedIdentity, serviceId, lifecycleCallback, advOptions).await()
            client.startDiscovery(serviceId, discoveryCallback, discOptions).await()
        } catch (e: Exception) {
            _events.tryEmit(TransportEvent.Error("Nearby discovery start failed: ${e.message}"))
        }
    }

    override suspend fun stopAll() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
    }

    override suspend fun requestConnection(endpointId: String, localIdentity: String) {
        try {
            client.requestConnection(localIdentity, endpointId, lifecycleCallback).await()
        } catch (e: Exception) {
            _events.tryEmit(TransportEvent.Error("Connection request failed: ${e.message}"))
        }
    }

    override suspend fun acceptConnection(endpointId: String) {
        try {
            client.acceptConnection(endpointId, payloadCallback).await()
        } catch (e: Exception) {
            _events.tryEmit(TransportEvent.Error("Accept connection failed: ${e.message}"))
        }
    }

    override suspend fun rejectConnection(endpointId: String) {
        try {
            client.rejectConnection(endpointId).await()
        } catch (_: Exception) {
        }
    }

    override suspend fun disconnectFromEndpoint(endpointId: String) {
        client.disconnectFromEndpoint(endpointId)
        _events.tryEmit(TransportEvent.Disconnected(endpointId))
    }

    override suspend fun sendBytes(endpointId: String, data: ByteArray) {
        client.sendPayload(endpointId, Payload.fromBytes(data)).await()
    }

    override suspend fun sendFile(endpointId: String, file: File): Long {
        val payload = Payload.fromFile(file)
        client.sendPayload(endpointId, payload).await()
        return payload.id
    }

    override suspend fun sendStream(endpointId: String, inputStream: InputStream): Long {
        val payload = Payload.fromStream(inputStream)
        client.sendPayload(endpointId, payload).await()
        return payload.id
    }

    override suspend fun cancelPayload(payloadId: Long) {
        try {
            client.cancelPayload(payloadId).await()
        } catch (_: Exception) {
        }
    }
}
