package com.nearchat

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nearchat.call.CallStatus
import com.nearchat.ui.screens.*
import com.nearchat.ui.theme.NearChatTheme
import com.nearchat.ui.viewmodel.NearChatViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val vm: NearChatViewModel = hiltViewModel()
            val profile by vm.profile.collectAsState()
            val callState by vm.callState.collectAsState()

            var permissionsGranted by remember { mutableStateOf(hasCoreNearbyPermissions()) }
            var appUnlocked by remember(profile.appLockPin) {
                mutableStateOf(profile.appLockPin.isBlank())
            }

            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        permissionsGranted = hasCoreNearbyPermissions()
                        vm.refreshDeviceHealth()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            LaunchedEffect(permissionsGranted, profile.deviceId) {
                if (permissionsGranted && profile.deviceId.isNotBlank()) {
                    vm.startForegroundMeshService()
                }
            }

            NearChatTheme(
                darkTheme = profile.darkTheme,
                isRtl = profile.languageCode == "ur"
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    when {
                        !appUnlocked && profile.appLockPin.isNotBlank() -> {
                            PinLockScreen(
                                expectedPin = profile.appLockPin,
                                onUnlocked = { appUnlocked = true }
                            )
                        }
                        !permissionsGranted -> {
                            PermissionExplainerScreen(
                                onAllGranted = {
                                    permissionsGranted = true
                                    vm.refreshDeviceHealth()
                                }
                            )
                        }
                        profile.deviceId.isBlank() -> {
                            OnboardingScreen(
                                currentLang = profile.languageCode,
                                onSelectLanguage = vm::setLanguage,
                                onComplete = vm::completeOnboarding
                            )
                        }
                        callState.status != CallStatus.IDLE -> {
                            CallScreen(vm = vm)
                        }
                        else -> {
                            MainNavigationHost(vm = vm)
                        }
                    }
                }
            }
        }
    }

    private fun hasCoreNearbyPermissions(): Boolean {
        val required = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
        }
        return required.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }
}

@Composable
private fun PinLockScreen(expectedPin: String, onUnlocked: () -> Unit) {
    var input by remember { mutableStateOf("") }
    var err by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("NearChat Locked", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = input,
            onValueChange = { input = it; err = false },
            label = { Text("Enter PIN") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            singleLine = true
        )
        if (err) {
            Text("Incorrect PIN", color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            if (input == expectedPin) onUnlocked() else err = true
        }) {
            Text("Unlock")
        }
    }
}
