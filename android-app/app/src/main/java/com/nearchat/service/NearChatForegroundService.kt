package com.nearchat.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nearchat.NearChatApp
import com.nearchat.data.repository.ChatRepository
import com.nearchat.data.wifidirect.WifiDirectFallbackTransport
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class NearChatForegroundService : Service() {

    companion object {
        const val NOTIFICATION_ID = 1001
        const val ACTION_START_MESH = "com.nearchat.START_MESH"
        const val ACTION_ELEVATE_CALL = "com.nearchat.ELEVATE_CALL"
        const val EXTRA_VIDEO = "video"
        const val ACTION_STOP = "com.nearchat.STOP"
    }

    @Inject lateinit var repository: ChatRepository
    @Inject lateinit var wifiDirect: WifiDirectFallbackTransport

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    try {
                        repository.stopNearbyRadio()
                    } finally {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(startId)
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_ELEVATE_CALL -> {
                val started = startTypedForeground(includeMedia = true, includeCamera = intent.getBooleanExtra(EXTRA_VIDEO, false))
                if (!started) {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
            else -> {
                val started = startTypedForeground(includeMedia = false)
                if (!started) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                wifiDirect.register()
                serviceScope.launch { repository.startNearbyRadio() }
            }
        }
        return START_STICKY
    }

    private fun startTypedForeground(includeMedia: Boolean, includeCamera: Boolean = false): Boolean {
        if (!hasConnectedDevicePermission()) {
            repository.reportServiceError(
                "Nearby service cannot start: Bluetooth/Nearby permissions are missing."
            )
            return false
        }

        val notification = NotificationCompat.Builder(this, NearChatApp.CHANNEL_MESH_SERVICE)
            .setContentTitle(if (includeMedia) "NearChat call service" else "NearChat Offline P2P Active")
            .setContentText("Running locally without internet")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()

        var types = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else 0

        if (includeMedia && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            if (hasMic) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                repository.reportServiceError("Microphone permission denied — call service degraded.")
            }
            if (includeCamera && hasCam) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }

        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, types)
            true
        } catch (e: Exception) {
            val message = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException ->
                    "Android blocked background radio service start. Open NearChat in the foreground to resume."
                e is SecurityException ->
                    "Foreground service denied by OS permissions (${e.message})."
                else ->
                    "Unable to start NearChat background service: ${e.message ?: "unknown error"}"
            }
            repository.reportServiceError(message)
            false
        }
    }

    private fun hasConnectedDevicePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    override fun onDestroy() {
        wifiDirect.unregister()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
