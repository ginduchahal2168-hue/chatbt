package com.nearchat.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nearchat.R
import com.nearchat.data.db.ConversationEntity
import com.nearchat.data.db.PeerEntity
import com.nearchat.data.wifidirect.WifiDirectState
import com.nearchat.ui.viewmodel.NearChatViewModel

@Composable
fun MainNavigationHost(vm: NearChatViewModel) {
    var selectedConvId by remember { mutableStateOf<String?>(null) }
    var showMeshScreen by remember { mutableStateOf(false) }

    val authDialog by vm.pendingAuthDialog.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        vm.toastMessage.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    if (authDialog != null) {
        val dlg = authDialog!!
        AlertDialog(
            onDismissRequest = { vm.rejectPendingConnection() },
            title = { Text("Connection Request") },
            text = {
                Text("${dlg.displayName} wants to connect.\n\nVerify authentication digits: ${dlg.authDigits}")
            },
            confirmButton = {
                Button(onClick = { vm.acceptPendingConnection() }) {
                    Text(stringResource(R.string.accept))
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.rejectPendingConnection() }) {
                    Text(stringResource(R.string.decline))
                }
            }
        )
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when {
                showMeshScreen -> MeshInspectorScreen(
                    vm = vm,
                    onBack = { showMeshScreen = false }
                )
                selectedConvId != null -> ChatScreen(
                    vm = vm,
                    conversationId = selectedConvId!!,
                    onBack = { selectedConvId = null }
                )
                else -> HomeTabsScreen(
                    vm = vm,
                    onOpenConversation = { selectedConvId = it },
                    onOpenMeshInspector = { showMeshScreen = true }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeTabsScreen(
    vm: NearChatViewModel,
    onOpenConversation: (String) -> Unit,
    onOpenMeshInspector: () -> Unit
) {
    var tabIndex by remember { mutableIntStateOf(0) }
    var showSosDialog by remember { mutableStateOf(false) }
    var sosNote by remember { mutableStateOf("") }
    var showCreateRoomDialog by remember { mutableStateOf(false) }
    var newRoomName by remember { mutableStateOf("") }
    var newRoomPass by remember { mutableStateOf("") }

    val profile by vm.profile.collectAsState()
    val health by vm.health.collectAsState()
    val conversations by vm.conversations.collectAsState()
    val peers by vm.peers.collectAsState()
    val calls by vm.calls.collectAsState()
    val wifiDirectState by vm.wifiDirectState.collectAsState()
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onOpenMeshInspector) {
                        Icon(Icons.Default.Hub, contentDescription = "Mesh Inspector")
                    }
                    TextButton(onClick = { showSosDialog = true }) {
                        Text("SOS", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tabIndex == 0,
                    onClick = { tabIndex = 0 },
                    icon = { Icon(Icons.Default.Chat, null) },
                    label = { Text(stringResource(R.string.tab_chats)) }
                )
                NavigationBarItem(
                    selected = tabIndex == 1,
                    onClick = { tabIndex = 1 },
                    icon = { Icon(Icons.Default.Sensors, null) },
                    label = { Text(stringResource(R.string.tab_nearby)) }
                )
                NavigationBarItem(
                    selected = tabIndex == 2,
                    onClick = { tabIndex = 2 },
                    icon = { Icon(Icons.Default.Call, null) },
                    label = { Text(stringResource(R.string.tab_calls)) }
                )
                NavigationBarItem(
                    selected = tabIndex == 3,
                    onClick = { tabIndex = 3 },
                    icon = { Icon(Icons.Default.Contacts, null) },
                    label = { Text(stringResource(R.string.tab_contacts)) }
                )
                NavigationBarItem(
                    selected = tabIndex == 4,
                    onClick = { tabIndex = 4 },
                    icon = { Icon(Icons.Default.Settings, null) },
                    label = { Text(stringResource(R.string.tab_settings)) }
                )
            }
        }
    ) { innerPadding ->
        Column(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            if (!health.bluetoothOn || !health.locationReady || health.lowStorage) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val issue = when {
                            !health.bluetoothOn -> "Bluetooth is OFF — enable Bluetooth for nearby discovery."
                            !health.locationReady -> "Location service is OFF (required by Android <=12 for BLE scan)."
                            else -> "Low device storage (<50 MB)."
                        }
                        Text(issue, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        }) { Text("Fix") }
                    }
                }
            }

            when (tabIndex) {
                0 -> ChatsTab(conversations = conversations, onOpen = onOpenConversation)
                1 -> NearbyTab(
                    nearbyEnabled = profile.nearbyEnabled,
                    wifiDirectState = wifiDirectState,
                    peers = peers,
                    onToggleNearby = vm::setNearbyEnabled,
                    onCreateWifiDirectGroup = vm::createWifiDirectGroupForVideo,
                    onConnect = vm::requestConnect,
                    onOpenChat = onOpenConversation,
                    onCreateRoomClick = { showCreateRoomDialog = true }
                )
                2 -> CallsTab(calls = calls, onCallBack = { id, name, vid -> vm.startCall(id, name, vid) })
                3 -> ContactsTab(peers = peers, onOpenChat = onOpenConversation, onToggleBlock = vm::toggleBlock)
                4 -> SettingsTab(vm = vm)
            }
        }
    }

    if (showSosDialog) {
        AlertDialog(
            onDismissRequest = { showSosDialog = false },
            title = { Text("Emergency SOS Broadcast") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Broadcasts an urgent alert across all connected nearby peers and mesh relays.")
                    OutlinedTextField(
                        value = sosNote,
                        onValueChange = { sosNote = it },
                        label = { Text("Optional message") }
                    )
                }
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        vm.sendSos(sosNote)
                        sosNote = ""
                        showSosDialog = false
                    }
                ) { Text("Broadcast SOS") }
            },
            dismissButton = {
                TextButton(onClick = { showSosDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showCreateRoomDialog) {
        AlertDialog(
            onDismissRequest = { showCreateRoomDialog = false },
            title = { Text("Create Encrypted Nearby Room") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newRoomName,
                        onValueChange = { newRoomName = it },
                        label = { Text("Room Name") }
                    )
                    OutlinedTextField(
                        value = newRoomPass,
                        onValueChange = { newRoomPass = it },
                        label = { Text("Optional Passphrase Label") }
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (newRoomName.isNotBlank()) {
                        vm.createOrJoinRoom(newRoomName, newRoomPass.ifBlank { null }) { roomId ->
                            showCreateRoomDialog = false
                            newRoomName = ""
                            newRoomPass = ""
                            onOpenConversation(roomId)
                        }
                    }
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateRoomDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ChatsTab(conversations: List<ConversationEntity>, onOpen: (String) -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(conversations, key = { it.id }) { conv ->
            ListItem(
                modifier = Modifier.clickable { onOpen(conv.id) },
                headlineContent = { Text(conv.title, fontWeight = FontWeight.SemiBold) },
                supportingContent = { Text(conv.lastMessageText, maxLines = 1) },
                trailingContent = {
                    if (conv.unreadCount > 0) {
                        Badge { Text(conv.unreadCount.toString()) }
                    }
                }
            )
            HorizontalDivider()
        }
    }
}

@Composable
private fun NearbyTab(
    nearbyEnabled: Boolean,
    wifiDirectState: WifiDirectState,
    peers: List<PeerEntity>,
    onToggleNearby: (Boolean) -> Unit,
    onCreateWifiDirectGroup: () -> Unit,
    onConnect: (String) -> Unit,
    onOpenChat: (String) -> Unit,
    onCreateRoomClick: () -> Unit
) {
    val activePeers = peers.filter { !it.blocked }
    val fastIp = wifiDirectState.localP2pOrLanIp ?: wifiDirectState.groupOwnerIp
    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Nearby Discovery (P2P_CLUSTER)", fontWeight = FontWeight.SemiBold)
                        Text(
                            if (nearbyEnabled) "Advertising & scanning nearby phones" else "Radio paused",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(checked = nearbyEnabled, onCheckedChange = onToggleNearby)
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (fastIp != null) "Wi-Fi Direct / LAN IP ready ($fastIp)" else "Bluetooth / Nearby Link Only (Voice works; Video needs Wi-Fi Direct/hotspot)",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (fastIp == null) {
                        OutlinedButton(onClick = onCreateWifiDirectGroup, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.WifiTethering, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Create Wi-Fi Direct Group for Video")
                        }
                    }
                }
            }
        }
        item {
            OutlinedButton(onClick = onCreateRoomClick, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.GroupAdd, null)
                Spacer(Modifier.width(8.dp))
                Text("Create / Join Encrypted Nearby Room")
            }
        }
        if (activePeers.isEmpty()) {
            item {
                Text(
                    "No nearby NearChat phones detected yet. Ensure Bluetooth and Wi-Fi radios are ON on both phones.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        } else {
            items(activePeers, key = { it.deviceId }) { peer ->
                ListItem(
                    headlineContent = { Text(peer.displayName, fontWeight = FontWeight.Medium) },
                    supportingContent = {
                        val verifyLabel = if (peer.identityVerified) "Verified" else "Unverified"
                        val status = when {
                            peer.connected -> "Connected · E2EE ($verifyLabel)"
                            peer.isRelayed -> "Mesh relayed (${peer.hopCount}h) · $verifyLabel"
                            peer.outOfRange -> "Out of range · $verifyLabel"
                            else -> "Discovered nearby"
                        }
                        Text(status)
                    },
                    trailingContent = {
                        if (peer.connected || peer.publicKeyB64 != null) {
                            Button(onClick = { onOpenChat(peer.deviceId) }) { Text("Chat") }
                        } else {
                            Button(onClick = { onConnect(peer.deviceId) }) { Text(stringResource(R.string.connect)) }
                        }
                    }
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun CallsTab(
    calls: List<com.nearchat.data.db.CallLogEntity>,
    onCallBack: (String, String, Boolean) -> Unit
) {
    if (calls.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No offline call history yet.")
        }
    } else {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(calls, key = { it.id }) { call ->
                ListItem(
                    headlineContent = { Text(call.peerName) },
                    supportingContent = { Text("${call.direction} · ${call.callType} · ${call.outcome} (${call.durationSec}s)") },
                    trailingContent = {
                        IconButton(onClick = { onCallBack(call.peerId, call.peerName, call.callType == "video") }) {
                            Icon(if (call.callType == "video") Icons.Default.Videocam else Icons.Default.Call, null)
                        }
                    }
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun ContactsTab(
    peers: List<PeerEntity>,
    onOpenChat: (String) -> Unit,
    onToggleBlock: (PeerEntity) -> Unit
) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(peers, key = { it.deviceId }) { peer ->
            val verifyBadge = if (peer.identityVerified) "Verified" else "Unverified"
            ListItem(
                headlineContent = { Text("${peer.displayName} ($verifyBadge)") },
                supportingContent = { Text(peer.safetyFingerprint ?: "Key pending handshake") },
                trailingContent = {
                    Row {
                        IconButton(onClick = { onOpenChat(peer.deviceId) }) { Icon(Icons.Default.Chat, null) }
                        IconButton(onClick = { onToggleBlock(peer) }) {
                            Icon(if (peer.blocked) Icons.Default.CheckCircle else Icons.Default.Block, null)
                        }
                    }
                }
            )
            HorizontalDivider()
        }
    }
}

@Composable
private fun SettingsTab(vm: NearChatViewModel) {
    val profile by vm.profile.collectAsState()
    val context = LocalContext.current
    var pinInput by remember { mutableStateOf(profile.appLockPin) }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Device ID: ${profile.deviceId}", style = MaterialTheme.typography.bodySmall)
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Dark Theme")
                Switch(checked = profile.darkTheme, onCheckedChange = vm::setThemeDark)
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Anonymous Mode")
                Switch(checked = profile.anonymousMode, onCheckedChange = vm::setAnonymousMode)
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Battery Saver Discovery")
                Switch(checked = profile.batterySaverMode, onCheckedChange = vm::setBatterySaver)
            }
        }
        item {
            Text("Language", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("en" to "English", "pa" to "ਪੰਜਾਬੀ", "hi" to "हिन्दी", "ur" to "اردو").forEach { (code, label) ->
                    FilterChip(
                        selected = profile.languageCode == code,
                        onClick = { vm.setLanguage(code) },
                        label = { Text(label) }
                    )
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { pinInput = it },
                    label = { Text("App Lock PIN (blank = off)") },
                    modifier = Modifier.weight(1f)
                )
                Button(onClick = { vm.setAppPin(pinInput.trim()) }) { Text("Save") }
            }
        }
        item {
            OutlinedButton(
                onClick = { vm.rotateIdentityKey() },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Rotate X25519 Identity Key") }
        }
        item {
            OutlinedButton(
                onClick = {
                    vm.exportChats { file ->
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, file.readText())
                        }
                        context.startActivity(Intent.createChooser(share, "Export NearChat History"))
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Export Chat History (.txt)") }
        }
        item {
            Button(
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                onClick = { vm.wipeAllData() },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Clear All Local Data") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeshInspectorScreen(vm: NearChatViewModel, onBack: () -> Unit) {
    val routes by vm.meshRoutes.collectAsState()
    val logs by vm.meshLogs.collectAsState()
    val pendingCount by vm.pendingCount.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Mesh Network Inspector") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) }
                }
            )
        }
    ) { padding ->
        LazyColumn(modifier = Modifier.padding(padding).fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text("Pending Store-and-Forward Queue: $pendingCount", fontWeight = FontWeight.SemiBold)
                Text("Active routes (60s TTL): ${routes.size}", style = MaterialTheme.typography.bodySmall)
            }
            items(routes, key = { it.destinationId }) { r ->
                Text("Dest ${r.destinationId.take(8)} -> via ${r.nextHopEndpointId} (${r.hopCount} hops, TTL ${r.ttlRemaining})")
            }
            item { HorizontalDivider(); Text("Packet Relay Audit Log", fontWeight = FontWeight.SemiBold) }
            items(logs, key = { it.rowId }) { log ->
                Text("${log.action}: ${log.fromDevice} -> ${log.toDevice} (hop ${log.hopCount}, TTL ${log.ttl}) · ${log.note}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
