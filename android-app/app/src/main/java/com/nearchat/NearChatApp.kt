package com.nearchat

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class NearChatApp : Application() {

    companion object {
        const val CHANNEL_MESH_SERVICE = "nearchat_mesh_service"
        const val CHANNEL_MESSAGES = "nearchat_messages"
        const val CHANNEL_INCOMING_CALL = "nearchat_incoming_call"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MESH_SERVICE,
                "Offline Nearby Service",
                NotificationManager.IMPORTANCE_LOW
            )
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MESSAGES,
                "NearChat Messages",
                NotificationManager.IMPORTANCE_HIGH
            )
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_INCOMING_CALL,
                "Incoming Offline Calls",
                NotificationManager.IMPORTANCE_HIGH
            )
        )
    }
}
