package com.nearchat.data.wifidirect

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import com.google.crypto.tink.subtle.Random
import com.nearchat.data.crypto.CryptoEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

enum class WifiP2pConnectionStatus {
    DISCONNECTED,
    DISCOVERING,
    CONNECTING,
    CONNECTED,
    FAILED
}

data class WifiDirectState(
    val p2pEnabled: Boolean = false,
    val connectionStatus: WifiP2pConnectionStatus = WifiP2pConnectionStatus.DISCONNECTED,
    val groupFormed: Boolean = false,
    val isGroupOwner: Boolean = false,
    val groupOwnerIp: String? = null,
    val localP2pIp: String? = null,
    val localWlanIp: String? = null,
    val localP2pOrLanIp: String? = null,
    val thisDeviceAddress: String? = null,
    val thisDeviceName: String? = null,
    val discoveredDevices: List<WifiP2pDevice> = emptyList(),
    val matchedPeerDeviceIds: Set<String> = emptySet(),
    val statusMessage: String = "Wi-Fi Direct idle"
)

data class P2pConnectResult(
    val success: Boolean,
    val localIp: String?,
    val groupOwnerIp: String?,
    val isGroupOwner: Boolean,
    val message: String
)

/**
 * Manages complete Wi-Fi Direct lifecycle across Android 8–15:
 * - Local DNS-SD (`_nearchat._tcp`) service advertisement & discovery carrying NearChat `deviceId`
 *   so peers match reliably even on Android 10–15 where self MAC is redacted (`02:00:00:00:00:00`).
 * - Never assumes a Nearby Connections endpoint ID or Bluetooth MAC is a Wi-Fi Direct MAC.
 * - Group owner/client negotiation with retry, group formation monitoring, and clean teardown.
 * - Strict interface filtering (`p2p*` and `wlan*` ONLY — excludes mobile-data `rmnet`/`ccmni` IPs).
 * - Authenticated application-level TCP challenge-response handshake over negotiated Wi-Fi Direct links
 *   (no reliance on blocked ICMP ping or unverified subnet matching).
 */
@Singleton
class WifiDirectFallbackTransport @Inject constructor(
    @ApplicationContext private val context: Context,
    private val crypto: CryptoEngine
) {
    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var registered = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var probeResponderJob: Job? = null
    private var activeProbeServer: ServerSocket? = null

    private var localServiceInfo: WifiP2pDnsSdServiceInfo? = null
    private var serviceRequest: WifiP2pDnsSdServiceRequest? = null

    // Maps NearChat deviceId <-> discovered WifiP2pDevice (ephemeral MAC valid within current scan session)
    private val deviceIdToP2pDevice = ConcurrentHashMap<String, WifiP2pDevice>()
    private val p2pMacToDeviceId = ConcurrentHashMap<String, String>()

    private val _state = MutableStateFlow(refreshIpFields(WifiDirectState()))
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val stateInt = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    val enabled = stateInt == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    _state.value = _state.value.copy(
                        p2pEnabled = enabled,
                        statusMessage = if (enabled) "Wi-Fi Direct enabled" else "Wi-Fi Direct disabled"
                    )
                }

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    val ch = channel ?: return
                    runCatching {
                        manager?.requestPeers(ch) { peers ->
                            val list = peers.deviceList.toList()
                            // Refresh device objects for already DNS-SD matched peers
                            list.forEach { dev ->
                                val mac = normalizeValidMac(dev.deviceAddress) ?: return@forEach
                                p2pMacToDeviceId[mac]?.let { id ->
                                    deviceIdToP2pDevice[id] = dev
                                }
                            }
                            _state.value = _state.value.copy(discoveredDevices = list)
                        }
                    }
                }

                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    @Suppress("DEPRECATION")
                    val selfDev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE, WifiP2pDevice::class.java)
                    } else {
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE)
                    }
                    if (selfDev != null) {
                        _state.value = _state.value.copy(
                            thisDeviceAddress = normalizeValidMac(selfDev.deviceAddress),
                            thisDeviceName = selfDev.deviceName
                        )
                    }
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val ch = channel ?: return
                    @Suppress("DEPRECATION")
                    val netInfo = intent.getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
                    if (netInfo?.isConnected == true) {
                        runCatching {
                            manager?.requestConnectionInfo(ch) { info: WifiP2pInfo? ->
                                if (info != null && info.groupFormed) {
                                    val updated = refreshIpFields(
                                        _state.value.copy(
                                            connectionStatus = WifiP2pConnectionStatus.CONNECTED,
                                            groupFormed = true,
                                            isGroupOwner = info.isGroupOwner,
                                            groupOwnerIp = info.groupOwnerAddress?.hostAddress,
                                            statusMessage = if (info.isGroupOwner) {
                                                "Wi-Fi Direct Group Owner (${info.groupOwnerAddress?.hostAddress})"
                                            } else {
                                                "Connected to Wi-Fi Direct group (${info.groupOwnerAddress?.hostAddress})"
                                            }
                                        )
                                    )
                                    _state.value = updated
                                }
                            }
                        }
                    } else {
                        _state.value = refreshIpFields(
                            _state.value.copy(
                                connectionStatus = WifiP2pConnectionStatus.DISCONNECTED,
                                groupFormed = false,
                                isGroupOwner = false,
                                groupOwnerIp = null,
                                statusMessage = "Wi-Fi Direct disconnected"
                            )
                        )
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun register() {
        if (registered) return
        val wifiManager = manager ?: return
        channel = wifiManager.initialize(context, context.mainLooper, null)
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        registered = true

        channel?.let { ch ->
            setupDnsSdListeners(ch)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    wifiManager.requestDeviceInfo(ch) { dev ->
                        if (dev != null) {
                            _state.value = _state.value.copy(
                                thisDeviceAddress = normalizeValidMac(dev.deviceAddress),
                                thisDeviceName = dev.deviceName
                            )
                        }
                    }
                }
            }
        }
    }

    fun unregister() {
        stopReachabilityProbeResponder()
        channel?.let { ch ->
            runCatching { manager?.clearLocalServices(ch, null) }
            runCatching { manager?.clearServiceRequests(ch, null) }
        }
        localServiceInfo = null
        serviceRequest = null
        deviceIdToP2pDevice.clear()
        p2pMacToDeviceId.clear()
        if (!registered) return
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        registered = false
    }

    @SuppressLint("MissingPermission")
    private fun setupDnsSdListeners(ch: WifiP2pManager.Channel) {
        runCatching {
            manager?.setDnsSdResponseListeners(
                ch,
                { _, _, _ -> /* service instance resolved via TXT record below */ },
                { fullDomainName, txtRecordMap, srcDevice ->
                    if (fullDomainName.contains(SERVICE_TYPE, ignoreCase = true)) {
                        val ncId = txtRecordMap[TXT_DEVICE_ID]?.takeIf { it.isNotBlank() }
                        val mac = normalizeValidMac(srcDevice.deviceAddress)
                        if (ncId != null && mac != null) {
                            deviceIdToP2pDevice[ncId] = srcDevice
                            p2pMacToDeviceId[mac] = ncId
                            _state.value = _state.value.copy(
                                matchedPeerDeviceIds = deviceIdToP2pDevice.keys.toSet()
                            )
                        }
                    }
                }
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun registerLocalService(deviceId: String, displayName: String) {
        val ch = channel ?: return
        if (deviceId.isBlank()) return
        val record = mapOf(
            TXT_DEVICE_ID to deviceId,
            TXT_DISPLAY_NAME to displayName.take(24)
        )
        val info = WifiP2pDnsSdServiceInfo.newInstance(SERVICE_INSTANCE, SERVICE_TYPE, record)
        localServiceInfo = info
        runCatching {
            manager?.clearLocalServices(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    runCatching { manager.addLocalService(ch, info, null) }
                }
                override fun onFailure(reason: Int) {
                    runCatching { manager.addLocalService(ch, info, null) }
                }
            })
        }
    }

    @SuppressLint("MissingPermission")
    fun discoverPeers(onResult: (Boolean) -> Unit = {}) {
        val ch = channel ?: return onResult(false)
        _state.value = _state.value.copy(
            connectionStatus = if (_state.value.groupFormed) WifiP2pConnectionStatus.CONNECTED else WifiP2pConnectionStatus.DISCOVERING,
            statusMessage = "Scanning Wi-Fi Direct peers & local services…"
        )
        try {
            val req = serviceRequest ?: WifiP2pDnsSdServiceRequest.newInstance().also { serviceRequest = it }
            manager?.clearServiceRequests(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    runCatching {
                        manager.addServiceRequest(ch, req, object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                runCatching { manager.discoverServices(ch, null) }
                            }
                            override fun onFailure(reason: Int) = Unit
                        })
                    }
                }
                override fun onFailure(reason: Int) = Unit
            })

            manager?.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = onResult(true)
                override fun onFailure(reason: Int) {
                    _state.value = _state.value.copy(
                        connectionStatus = if (_state.value.groupFormed) WifiP2pConnectionStatus.CONNECTED else WifiP2pConnectionStatus.FAILED,
                        statusMessage = "Wi-Fi Direct discovery failed (code $reason)"
                    )
                    onResult(false)
                }
            })
        } catch (se: SecurityException) {
            _state.value = _state.value.copy(
                connectionStatus = WifiP2pConnectionStatus.FAILED,
                statusMessage = "Wi-Fi Direct permission denied (${se.message})"
            )
            onResult(false)
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToPeer(
        deviceAddress: String,
        groupOwnerIntent: Int = -1,
        onResult: (Boolean) -> Unit = {}
    ) {
        val ch = channel ?: return onResult(false)
        val validMac = normalizeValidMac(deviceAddress)
        if (validMac == null) {
            _state.value = _state.value.copy(
                connectionStatus = WifiP2pConnectionStatus.FAILED,
                statusMessage = "Invalid or redacted Wi-Fi Direct peer address"
            )
            onResult(false)
            return
        }
        val config = WifiP2pConfig().apply {
            this.deviceAddress = validMac
            wps.setup = WpsInfo.PBC
            if (groupOwnerIntent in 0..15) {
                this.groupOwnerIntent = groupOwnerIntent
            }
        }
        _state.value = _state.value.copy(
            connectionStatus = WifiP2pConnectionStatus.CONNECTING,
            statusMessage = "Connecting Wi-Fi Direct to $validMac…"
        )
        try {
            manager?.connect(ch, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = onResult(true)
                override fun onFailure(reason: Int) {
                    _state.value = _state.value.copy(
                        connectionStatus = WifiP2pConnectionStatus.FAILED,
                        statusMessage = "Wi-Fi Direct connect failed (code $reason)"
                    )
                    onResult(false)
                }
            })
        } catch (se: SecurityException) {
            _state.value = _state.value.copy(
                connectionStatus = WifiP2pConnectionStatus.FAILED,
                statusMessage = "Wi-Fi Direct connect permission denied (${se.message})"
            )
            onResult(false)
        }
    }

    /**
     * Full two-phone Wi-Fi Direct handshake with:
     * - DNS-SD service matching by NearChat `deviceId` (Android 10–15 safe)
     * - Validated MAC or unambiguous display-name fallback (never Nearby ID or BT MAC)
     * - Retry on transient discovery/connect failures
     * - `groupFormed` + `p2p*` IPv4 assignment monitoring and timeout cleanup
     */
    suspend fun establishP2pConnection(
        targetDeviceId: String?,
        targetMac: String?,
        targetDisplayName: String?,
        groupOwnerIntent: Int,
        timeoutMs: Long = 16_000L
    ): P2pConnectResult {
        if (manager == null || channel == null) {
            return P2pConnectResult(false, null, null, false, "Wi-Fi Direct unavailable on this device")
        }
        if (_state.value.groupFormed) {
            val local = refreshLocalIp()
            return P2pConnectResult(true, local, _state.value.groupOwnerIp, _state.value.isGroupOwner, "Wi-Fi Direct already connected")
        }

        val sanitizedTargetMac = normalizeValidMac(targetMac)
        val result = withTimeoutOrNull(timeoutMs) {
            var discOk = false
            for (attempt in 0..1) {
                discOk = suspendCancellableCoroutine { cont ->
                    discoverPeers { ok -> if (cont.isActive) cont.resume(ok) }
                }
                if (discOk) break
                delay(600L)
            }
            if (!discOk) {
                return@withTimeoutOrNull P2pConnectResult(false, null, null, false, "Wi-Fi Direct peer discovery failed")
            }

            // Wait up to 7s for matching peer via DNS-SD deviceId, valid WFD MAC, or unambiguous device name
            var matched: WifiP2pDevice? = null
            val waitEnd = System.currentTimeMillis() + 7_000L
            while (matched == null && System.currentTimeMillis() < waitEnd && !_state.value.groupFormed) {
                matched = selectMatchingPeer(
                    targetDeviceId = targetDeviceId,
                    targetMac = sanitizedTargetMac,
                    targetDisplayName = targetDisplayName,
                    discovered = _state.value.discoveredDevices
                )
                if (matched == null) delay(400L)
            }

            if (!_state.value.groupFormed) {
                if (matched == null) {
                    return@withTimeoutOrNull P2pConnectResult(false, null, null, false, "No matching Wi-Fi Direct peer found nearby")
                }

                var initiated = false
                for (connectAttempt in 0..1) {
                    initiated = suspendCancellableCoroutine { cont ->
                        connectToPeer(matched.deviceAddress, groupOwnerIntent) { ok ->
                            if (cont.isActive) cont.resume(ok)
                        }
                    }
                    if (initiated || _state.value.groupFormed) break
                    channel?.let { ch -> runCatching { manager.cancelConnect(ch, null) } }
                    delay(600L)
                }

                if (!initiated && !_state.value.groupFormed) {
                    return@withTimeoutOrNull P2pConnectResult(false, null, null, false, "Wi-Fi Direct handshake rejected")
                }

                while (!_state.value.groupFormed) {
                    delay(300L)
                }
            }

            // Wait up to 2.4s for p2p* IPv4 address assignment
            var p2pIp = findBestLocalIpv4().first
            var tries = 0
            while (p2pIp == null && tries < 8) {
                delay(300L)
                p2pIp = findBestLocalIpv4().first
                tries++
            }
            refreshLocalIp()
            val st = _state.value
            P2pConnectResult(
                success = st.groupFormed && (!p2pIp.isNullOrBlank() || !st.groupOwnerIp.isNullOrBlank()),
                localIp = p2pIp ?: st.localP2pOrLanIp,
                groupOwnerIp = st.groupOwnerIp,
                isGroupOwner = st.isGroupOwner,
                message = "Wi-Fi Direct group formed (GO=${st.groupOwnerIp}, local=${p2pIp ?: st.localP2pOrLanIp})"
            )
        }

        if (result == null) {
            disconnectP2p()
            _state.value = _state.value.copy(
                connectionStatus = WifiP2pConnectionStatus.FAILED,
                statusMessage = "Wi-Fi Direct connection timed out after ${timeoutMs / 1000}s"
            )
            return P2pConnectResult(false, null, null, false, "Wi-Fi Direct connection timed out")
        }
        return result
    }

    internal fun selectMatchingPeer(
        targetDeviceId: String?,
        targetMac: String?,
        targetDisplayName: String?,
        discovered: List<WifiP2pDevice>
    ): WifiP2pDevice? {
        if (!targetDeviceId.isNullOrBlank()) {
            deviceIdToP2pDevice[targetDeviceId]?.let { mapped ->
                val live = discovered.firstOrNull {
                    it.deviceAddress.equals(mapped.deviceAddress, ignoreCase = true)
                }
                if (live != null) return live
                if (normalizeValidMac(mapped.deviceAddress) != null) return mapped
            }
        }
        if (!targetMac.isNullOrBlank() && normalizeValidMac(targetMac) != null) {
            discovered.firstOrNull { it.deviceAddress.equals(targetMac, ignoreCase = true) }?.let { return it }
        }
        if (!targetDisplayName.isNullOrBlank()) {
            val nameMatches = discovered.filter {
                it.deviceName.equals(targetDisplayName, ignoreCase = true) ||
                    it.deviceName.contains(targetDisplayName, ignoreCase = true)
            }
            if (nameMatches.size == 1) return nameMatches.first()
        }
        return null
    }

    @SuppressLint("MissingPermission")
    fun createGroup(onResult: (Boolean) -> Unit = {}) {
        val ch = channel ?: return onResult(false)
        try {
            manager?.createGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    refreshLocalIp()
                    onResult(true)
                }
                override fun onFailure(reason: Int) = onResult(false)
            })
        } catch (_: SecurityException) {
            onResult(false)
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnectP2p(onResult: (Boolean) -> Unit = {}) {
        val ch = channel ?: return onResult(false)
        runCatching { manager?.cancelConnect(ch, null) }
        try {
            manager?.removeGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = refreshIpFields(
                        _state.value.copy(
                            connectionStatus = WifiP2pConnectionStatus.DISCONNECTED,
                            groupFormed = false,
                            isGroupOwner = false,
                            groupOwnerIp = null,
                            statusMessage = "Wi-Fi Direct disconnected"
                        )
                    )
                    onResult(true)
                }
                override fun onFailure(reason: Int) {
                    _state.value = refreshIpFields(
                        _state.value.copy(
                            connectionStatus = WifiP2pConnectionStatus.DISCONNECTED,
                            groupFormed = false,
                            isGroupOwner = false,
                            groupOwnerIp = null
                        )
                    )
                    onResult(false)
                }
            })
        } catch (_: SecurityException) {
            onResult(false)
        }
    }

    fun refreshLocalIp(): String? {
        val updated = refreshIpFields(_state.value)
        _state.value = updated
        return updated.localP2pOrLanIp
    }

    /**
     * Starts an authenticated short-lived TCP reachability responder on [REACHABILITY_TCP_PORT].
     * Only responds to probes signed/encrypted with the caller-callee [callAesKey] and matching
     * [callId] + [expectedPeerId] + [localDeviceId].
     */
    fun startReachabilityProbeResponder(
        callId: String,
        localDeviceId: String,
        expectedPeerId: String,
        callAesKey: ByteArray,
        durationMs: Long = 25_000L
    ) {
        stopReachabilityProbeResponder()
        if (callId.isBlank() || localDeviceId.isBlank() || expectedPeerId.isBlank()) return
        val keyCopy = callAesKey.copyOf()
        probeResponderJob = scope.launch {
            var server: ServerSocket? = null
            try {
                server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(REACHABILITY_TCP_PORT))
                    soTimeout = 1_500
                }
                activeProbeServer = server
                val deadline = System.currentTimeMillis() + durationMs
                while (isActive && System.currentTimeMillis() < deadline) {
                    val sock = try {
                        server.accept()
                    } catch (_: Exception) {
                        null
                    } ?: continue

                    launch {
                        handleIncomingAuthenticatedProbe(
                            sock = sock,
                            crypto = crypto,
                            callId = callId,
                            localDeviceId = localDeviceId,
                            expectedPeerId = expectedPeerId,
                            callAesKey = keyCopy
                        )
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { server?.close() }
                if (activeProbeServer === server) {
                    activeProbeServer = null
                }
            }
        }
    }

    fun stopReachabilityProbeResponder() {
        probeResponderJob?.cancel()
        probeResponderJob = null
        runCatching { activeProbeServer?.close() }
        activeProbeServer = null
    }

    /**
     * Performs an authenticated application-level TCP challenge-response handshake over [port],
     * verifying peer identity, freshness nonce, timeout, retries, and clean socket teardown.
     */
    suspend fun testTcpReachability(
        remoteIp: String,
        callId: String,
        localDeviceId: String,
        expectedPeerId: String,
        callAesKey: ByteArray,
        port: Int = REACHABILITY_TCP_PORT,
        timeoutMs: Int = 2_500,
        maxAttempts: Int = 2
    ): Boolean = performAuthenticatedTcpHandshake(
        crypto = crypto,
        remoteIp = remoteIp,
        port = port,
        callId = callId,
        localDeviceId = localDeviceId,
        expectedPeerId = expectedPeerId,
        callAesKey = callAesKey,
        timeoutMs = timeoutMs,
        maxAttempts = maxAttempts
    )

    fun hasFastIpLink(): Boolean {
        val st = refreshIpFields(_state.value)
        _state.value = st
        return st.groupFormed || !st.localP2pIp.isNullOrBlank() || !st.localWlanIp.isNullOrBlank()
    }

    private fun refreshIpFields(cur: WifiDirectState): WifiDirectState {
        val (p2pIp, wlanIp) = findBestLocalIpv4()
        return cur.copy(
            localP2pIp = p2pIp,
            localWlanIp = wlanIp,
            localP2pOrLanIp = p2pIp ?: wlanIp
        )
    }

    /**
     * Strict interface filter: ONLY inspects `p2p*` and `wlan*` IPv4 interfaces.
     * Deliberately excludes cellular (`rmnet*`, `ccmni*`), VPN (`tun*`), or loopback.
     */
    internal fun findBestLocalIpv4(): Pair<String?, String?> {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = interfaces
                .filter { iface ->
                    iface.isUp && !iface.isLoopback &&
                        (iface.name.startsWith("p2p") || iface.name.startsWith("wlan"))
                }
                .flatMap { iface ->
                    iface.inetAddresses.toList()
                        .filterIsInstance<Inet4Address>()
                        .map { iface.name to it.hostAddress }
                }
            val p2p = candidates.firstOrNull { it.first.startsWith("p2p") }?.second
            val wlan = candidates.firstOrNull { it.first.startsWith("wlan") }?.second
            p2p to wlan
        } catch (_: Exception) {
            null to null
        }
    }

    companion object {
        const val REACHABILITY_TCP_PORT = 50102
        const val PROBE_SYN = "NC_PROBE_SYN"
        const val PROBE_ACK = "NC_PROBE_ACK"
        private const val SERVICE_INSTANCE = "NearChatP2P"
        private const val SERVICE_TYPE = "_nearchat._tcp"
        private const val TXT_DEVICE_ID = "ncId"
        private const val TXT_DISPLAY_NAME = "ncName"
        private const val REDACTED_MAC = "02:00:00:00:00:00"

        fun normalizeValidMac(mac: String?): String? {
            if (mac.isNullOrBlank()) return null
            val trimmed = mac.trim()
            if (trimmed.equals(REDACTED_MAC, ignoreCase = true)) return null
            val macRegex = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")
            return if (macRegex.matches(trimmed)) trimmed else null
        }

        fun isSameSlash24Subnet(ipA: String?, ipB: String?): Boolean {
            if (ipA.isNullOrBlank() || ipB.isNullOrBlank()) return false
            val a = ipA.split('.')
            val b = ipB.split('.')
            if (a.size != 4 || b.size != 4) return false
            return a[0] == b[0] && a[1] == b[1] && a[2] == b[2]
        }

        fun isSameWifiDirectGroup(
            localGroupFormed: Boolean,
            localGroupOwnerIp: String?,
            remoteGroupFormed: Boolean,
            remoteGroupOwnerIp: String?
        ): Boolean {
            if (!localGroupFormed || !remoteGroupFormed) return false
            if (localGroupOwnerIp.isNullOrBlank() || remoteGroupOwnerIp.isNullOrBlank()) return false
            return localGroupOwnerIp == remoteGroupOwnerIp
        }

        fun buildAuthenticatedProbeSyn(
            crypto: CryptoEngine,
            callAesKey: ByteArray,
            callId: String,
            localDeviceId: String,
            expectedPeerId: String,
            nonceB64: String
        ): String {
            val plain = "$PROBE_SYN|$callId|$localDeviceId|$expectedPeerId|$nonceB64"
                .toByteArray(Charsets.UTF_8)
            val aad = "WFD_TCP_SYN|$callId".toByteArray(Charsets.UTF_8)
            val enc = crypto.encryptBytes(callAesKey, plain, aad)
            return Base64.getEncoder().encodeToString(enc)
        }

        fun verifyProbeSynAndBuildAck(
            crypto: CryptoEngine,
            callAesKey: ByteArray,
            callId: String,
            localDeviceId: String,
            expectedPeerId: String,
            incomingSynLine: String
        ): String? {
            val synBytes = runCatching { Base64.getDecoder().decode(incomingSynLine.trim()) }.getOrNull()
                ?: return null
            val synAad = "WFD_TCP_SYN|$callId".toByteArray(Charsets.UTF_8)
            val plainBytes = runCatching { crypto.decryptBytes(callAesKey, synBytes, synAad) }.getOrNull()
                ?: return null
            val parts = String(plainBytes, Charsets.UTF_8).split('|')
            if (parts.size != 5) return null
            if (parts[0] != PROBE_SYN) return null
            if (parts[1] != callId) return null
            if (parts[2] != expectedPeerId) return null
            if (parts[3] != localDeviceId) return null
            val nonceB64 = parts[4].takeIf { it.isNotBlank() } ?: return null

            val ackPlain = "$PROBE_ACK|$callId|$localDeviceId|$expectedPeerId|$nonceB64"
                .toByteArray(Charsets.UTF_8)
            val ackAad = "WFD_TCP_ACK|$callId".toByteArray(Charsets.UTF_8)
            val ackEnc = crypto.encryptBytes(callAesKey, ackPlain, ackAad)
            return Base64.getEncoder().encodeToString(ackEnc)
        }

        fun verifyAuthenticatedProbeAck(
            crypto: CryptoEngine,
            callAesKey: ByteArray,
            callId: String,
            localDeviceId: String,
            expectedPeerId: String,
            expectedNonceB64: String,
            incomingAckLine: String
        ): Boolean {
            val ackBytes = runCatching { Base64.getDecoder().decode(incomingAckLine.trim()) }.getOrNull()
                ?: return false
            val ackAad = "WFD_TCP_ACK|$callId".toByteArray(Charsets.UTF_8)
            val plainBytes = runCatching { crypto.decryptBytes(callAesKey, ackBytes, ackAad) }.getOrNull()
                ?: return false
            val parts = String(plainBytes, Charsets.UTF_8).split('|')
            if (parts.size != 5) return false
            return parts[0] == PROBE_ACK &&
                parts[1] == callId &&
                parts[2] == expectedPeerId &&
                parts[3] == localDeviceId &&
                parts[4] == expectedNonceB64
        }

        fun handleIncomingAuthenticatedProbe(
            sock: Socket,
            crypto: CryptoEngine,
            callId: String,
            localDeviceId: String,
            expectedPeerId: String,
            callAesKey: ByteArray,
            socketTimeoutMs: Int = 1_500
        ) {
            try {
                sock.soTimeout = socketTimeoutMs
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val line = reader.readLine() ?: return
                val ackToken = verifyProbeSynAndBuildAck(
                    crypto = crypto,
                    callAesKey = callAesKey,
                    callId = callId,
                    localDeviceId = localDeviceId,
                    expectedPeerId = expectedPeerId,
                    incomingSynLine = line
                ) ?: return
                sock.getOutputStream().write("$ackToken\n".toByteArray(Charsets.UTF_8))
                sock.getOutputStream().flush()
            } catch (_: Exception) {
            } finally {
                runCatching { sock.close() }
            }
        }

        suspend fun performAuthenticatedTcpHandshake(
            crypto: CryptoEngine,
            remoteIp: String,
            port: Int,
            callId: String,
            localDeviceId: String,
            expectedPeerId: String,
            callAesKey: ByteArray,
            timeoutMs: Int = 2_500,
            maxAttempts: Int = 2
        ): Boolean = withContext(Dispatchers.IO) {
            if (remoteIp.isBlank() || callId.isBlank() || localDeviceId.isBlank() || expectedPeerId.isBlank()) {
                return@withContext false
            }
            val attempts = maxAttempts.coerceIn(1, 5)
            repeat(attempts) { attempt ->
                var sock: Socket? = null
                try {
                    val nonceB64 = Base64.getEncoder().encodeToString(Random.randBytes(16))
                    val synLine = buildAuthenticatedProbeSyn(
                        crypto = crypto,
                        callAesKey = callAesKey,
                        callId = callId,
                        localDeviceId = localDeviceId,
                        expectedPeerId = expectedPeerId,
                        nonceB64 = nonceB64
                    )
                    sock = Socket()
                    sock.connect(InetSocketAddress(remoteIp, port), timeoutMs)
                    sock.soTimeout = timeoutMs
                    sock.getOutputStream().write("$synLine\n".toByteArray(Charsets.UTF_8))
                    sock.getOutputStream().flush()
                    val ackLine = BufferedReader(InputStreamReader(sock.getInputStream())).readLine()
                    if (!ackLine.isNullOrBlank() && verifyAuthenticatedProbeAck(
                            crypto = crypto,
                            callAesKey = callAesKey,
                            callId = callId,
                            localDeviceId = localDeviceId,
                            expectedPeerId = expectedPeerId,
                            expectedNonceB64 = nonceB64,
                            incomingAckLine = ackLine
                        )
                    ) {
                        return@withContext true
                    }
                } catch (_: Exception) {
                } finally {
                    runCatching { sock?.close() }
                }
                if (attempt + 1 < attempts) {
                    delay(200L)
                }
            }
            false
        }
    }
}
