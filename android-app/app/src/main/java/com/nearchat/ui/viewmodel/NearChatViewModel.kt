package com.nearchat.ui.viewmodel

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nearchat.call.CallManager
import com.nearchat.data.db.ConversationEntity
import com.nearchat.data.db.PeerEntity
import com.nearchat.data.repository.ChatRepository
import com.nearchat.data.repository.UserProfilePrefs
import com.nearchat.data.video.VideoCallEngine
import com.nearchat.data.wifidirect.WifiDirectFallbackTransport
import com.nearchat.service.NearChatForegroundService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class DeviceHealthStatus(
    val bluetoothOn: Boolean = true,
    val locationReady: Boolean = true,
    val lowStorage: Boolean = false
)

@HiltViewModel
class NearChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: ChatRepository,
    val callManager: CallManager,
    val videoEngine: VideoCallEngine,
    private val wifiDirect: WifiDirectFallbackTransport
) : ViewModel() {

    val profile: StateFlow<UserProfilePrefs> = repository.profileFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, UserProfilePrefs())

    val conversations = repository.conversationsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val peers = repository.peersFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val calls = repository.callsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val meshLogs = repository.meshLogsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val meshRoutes = repository.meshRoutes
    val pendingCount = repository.pendingCountFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val activeTransfers = repository.activeTransfers
    val pendingAuthDialog = repository.pendingAuthDialog
    val callState = callManager.state
    val voiceQuality = callManager.voiceQuality
    val wifiDirectState = wifiDirect.state

    private val _toastMessage = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toastMessage: SharedFlow<String> = _toastMessage.asSharedFlow()

    private val _health = MutableStateFlow(DeviceHealthStatus())
    val health: StateFlow<DeviceHealthStatus> = _health.asStateFlow()

    init {
        viewModelScope.launch {
            repository.errors.collect { _toastMessage.tryEmit(it) }
        }
        refreshDeviceHealth()
    }

    fun showToast(message: String) {
        _toastMessage.tryEmit(message)
    }

    fun refreshDeviceHealth() {
        val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val btOn = btMgr?.adapter?.isEnabled ?: false
        val locMgr = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val locOn = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            locMgr?.let(LocationManagerCompat::isLocationEnabled) ?: false
        } else true
        val stat = StatFs(context.filesDir.absolutePath)
        val availMb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024L * 1024L)
        _health.value = DeviceHealthStatus(
            bluetoothOn = btOn,
            locationReady = locOn,
            lowStorage = availMb < 50L
        )
        wifiDirect.refreshLocalIp()
    }

    fun createWifiDirectGroupForVideo() {
        wifiDirect.createGroup { ok ->
            _toastMessage.tryEmit(
                if (ok) "Wi-Fi Direct group active — high-bandwidth video ready"
                else "Unable to create Wi-Fi Direct group on this device"
            )
        }
    }

    fun startForegroundMeshService() {
        try {
            val intent = Intent(context, NearChatForegroundService::class.java).apply {
                action = NearChatForegroundService.ACTION_START_MESH
            }
            ContextCompat.startForegroundService(context, intent)
        } catch (e: Exception) {
            _toastMessage.tryEmit("Unable to start Nearby background service: ${e.message}")
        }
    }

    fun observeMessages(convId: String) = repository.observeMessages(convId)

    fun completeOnboarding(name: String, colorHex: Long, language: String) {
        viewModelScope.launch {
            repository.saveOnboardingProfile(name, colorHex, language)
            startForegroundMeshService()
        }
    }

    fun requestConnect(peerDeviceId: String) {
        viewModelScope.launch { repository.requestConnection(peerDeviceId) }
    }

    fun acceptPendingConnection() {
        viewModelScope.launch { repository.acceptPendingConnection() }
    }

    fun rejectPendingConnection() {
        viewModelScope.launch { repository.rejectPendingConnection() }
    }

    fun markPeerVerified(peerDeviceId: String, verified: Boolean) {
        viewModelScope.launch {
            repository.markPeerIdentityVerified(peerDeviceId, verified)
            _toastMessage.tryEmit(if (verified) "Peer safety fingerprint marked verified" else "Verification cleared")
        }
    }

    fun rotateIdentityKey() {
        viewModelScope.launch {
            repository.rotateIdentityKey()
            _toastMessage.tryEmit("New X25519 identity key generated & announced to connected peers")
        }
    }

    fun sendMessage(convId: String, text: String, replyToId: String? = null, replyToSnippet: String? = null, forwardedFrom: String? = null) {
        viewModelScope.launch {
            val res = repository.sendTextMessage(convId, text, replyToId, replyToSnippet, forwardedFrom)
            res.onFailure { _toastMessage.tryEmit(it.message ?: "Failed to send message") }
        }
    }

    fun sendUriAttachment(convId: String, uri: Uri, kind: String) {
        viewModelScope.launch {
            val mimeType = context.contentResolver.getType(uri).orEmpty().ifBlank { "application/octet-stream" }
            var displayName = "attachment_${System.currentTimeMillis()}"
            var reportedSize = -1L
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (nameIdx >= 0) cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) reportedSize = cursor.getLong(sizeIdx)
                }
            }

            if (reportedSize > ChatRepository.MAX_FILE_BYTES) {
                _toastMessage.tryEmit("File exceeds 25 MB offline transfer limit")
                return@launch
            }

            val safeName = ChatRepository.sanitizeFileName(displayName)
            val tempDir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "send_").toFile()
            val temp = File(tempDir, safeName)
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { out ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var totalBytes = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            totalBytes += count
                            require(totalBytes <= ChatRepository.MAX_FILE_BYTES) { "File exceeds 25 MB offline transfer limit" }
                            out.write(buffer, 0, count)
                        }
                    }
                } ?: run {
                    _toastMessage.tryEmit("Unable to open selected file")
                    return@launch
                }
                val res = repository.sendFileAttachment(convId, temp, kind, mimeType)
                res.onFailure { _toastMessage.tryEmit(it.message ?: "File send failed") }
            } catch (e: Exception) {
                _toastMessage.tryEmit("Unable to read file: ${e.message}")
            } finally {
                temp.delete()
                tempDir.delete()
            }
        }
    }

    fun sendFileDirect(convId: String, file: File, kind: String) {
        viewModelScope.launch {
            val res = repository.sendFileAttachment(convId, file, kind)
            res.onFailure { _toastMessage.tryEmit(it.message ?: "Attachment send failed") }
        }
    }

    fun retryMessage(messageId: String) {
        viewModelScope.launch {
            repository.retryMessage(messageId).onFailure {
                _toastMessage.tryEmit(it.message ?: "Retry failed")
            }
        }
    }

    fun cancelTransfer(payloadId: Long) {
        viewModelScope.launch { repository.cancelFileTransfer(payloadId) }
    }

    fun sendTyping(peerId: String, typing: Boolean) {
        viewModelScope.launch { repository.sendTyping(peerId, typing) }
    }

    fun markConversationRead(convId: String) {
        viewModelScope.launch { repository.markConversationRead(convId) }
    }

    fun createOrJoinRoom(name: String, password: String?, onCreated: (String) -> Unit) {
        viewModelScope.launch {
            val id = repository.createOrJoinRoom(name, password)
            onCreated(id)
        }
    }

    fun unlockRoom(roomId: String, passphrase: String) {
        viewModelScope.launch {
            val ok = repository.unlockPrivateRoom(roomId, passphrase)
            _toastMessage.tryEmit(if (ok) "Private room unlocked" else "Incorrect room passphrase")
        }
    }

    fun sendSos(note: String) {
        viewModelScope.launch {
            val sent = repository.sendSosBroadcast(note)
            _toastMessage.tryEmit(
                if (sent) "SOS broadcast transmitted to nearby peers"
                else "SOS failed: no nearby peer accepted the broadcast"
            )
        }
    }

    fun startCall(peerId: String, peerName: String, isVideo: Boolean) {
        viewModelScope.launch {
            val err = callManager.startOutgoingCall(peerId, peerName, isVideo)
            if (err != null) {
                _toastMessage.tryEmit(err)
            }
        }
    }

    fun switchVideoCamera(owner: LifecycleOwner) {
        videoEngine.switchCamera(owner) { err ->
            _toastMessage.tryEmit(err)
        }
    }

    fun setThemeDark(dark: Boolean) {
        viewModelScope.launch {
            repository.updateProfileSettings { it[booleanPreferencesKey("dark_theme")] = dark }
        }
    }

    fun setLanguage(code: String) {
        viewModelScope.launch {
            repository.updateProfileSettings { it[stringPreferencesKey("language_code")] = code }
        }
    }

    fun setNearbyEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateProfileSettings { it[booleanPreferencesKey("nearby_enabled")] = enabled }
            if (enabled) repository.startNearbyRadio() else repository.stopNearbyRadio()
        }
    }

    fun setBatterySaver(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateProfileSettings { it[booleanPreferencesKey("battery_saver")] = enabled }
            if (profile.value.nearbyEnabled) repository.startNearbyRadio()
        }
    }

    fun setDisappearingSec(sec: Long) {
        viewModelScope.launch {
            repository.updateProfileSettings { it[longPreferencesKey("disappearing_sec")] = sec }
        }
    }

    fun setAppPin(pin: String) {
        viewModelScope.launch {
            repository.updateProfileSettings { it[stringPreferencesKey("app_pin")] = pin }
        }
    }

    fun setAnonymousMode(anon: Boolean) {
        viewModelScope.launch {
            repository.updateProfileSettings { it[booleanPreferencesKey("anon_mode")] = anon }
            if (profile.value.nearbyEnabled) repository.startNearbyRadio()
        }
    }

    fun deleteMessage(id: String) = viewModelScope.launch { repository.deleteMessage(id) }
    fun togglePin(conv: ConversationEntity) = viewModelScope.launch { repository.togglePin(conv) }
    fun toggleMute(conv: ConversationEntity) = viewModelScope.launch { repository.toggleMute(conv) }
    fun clearChat(convId: String) = viewModelScope.launch { repository.clearConversationMessages(convId) }
    fun toggleBlock(peer: PeerEntity) = viewModelScope.launch { repository.toggleBlockPeer(peer) }

    fun exportChats(onReady: (File) -> Unit) {
        viewModelScope.launch {
            val file = repository.exportChatsToTxt()
            onReady(file)
        }
    }

    fun wipeAllData() {
        viewModelScope.launch { repository.wipeAllLocalData() }
    }
}
