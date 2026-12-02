/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.bayoubrains.adaptiveanc.AdaptiveAncApplication
import dev.bayoubrains.adaptiveanc.MainActivity
import dev.bayoubrains.adaptiveanc.R
import dev.bayoubrains.adaptiveanc.session.formatDba
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground microphone + connected-device service. It is started only from
 * [MainActivity] after the user taps Start. It is not a boot receiver and it
 * uses [Service.START_NOT_STICKY], so the process being killed does not
 * silently reopen the microphone.
 */
class MonitoringForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var updates: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        container().diagnostics.info("service", "onStartCommand action=${intent?.action ?: "start"}")
        when (intent?.action) {
            ACTION_STOP -> {
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> container().session.pauseAutomation()
            ACTION_MAX_ANC -> container().session.maximumAnc()
            else -> startMonitoring()
        }
        return START_NOT_STICKY
    }

    private fun startMonitoring() {
        createChannel()
        val starting = buildNotification("Starting", "Estimated level pending", "—")
        startInForeground(starting)
        container().diagnostics.info("service", "Foreground microphone service is up")
        val session = container().session
        session.start()
        updates?.cancel()
        updates = scope.launch {
            session.ui.collect { ui ->
                val level = ui.estimatedDba?.let { formatDba(it) } ?: "—"
                val qualifier = if (ui.calibrated) "dBA" else "dBA est."
                val notification = buildNotification(
                    title = "$level $qualifier · ${ui.modeLabel}",
                    text = ui.failure ?: ui.status,
                    mode = ui.modeLabel,
                )
                notificationManager().notify(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun startInForeground(notification: Notification) {
        // ServiceCompat drops the type on API 25–28. Types exist from API 29.
        val type = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            else -> 0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (_: Exception) {
            val fallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fallback)
        }
    }

    private fun buildNotification(title: String, text: String, mode: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_anc)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(mode)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.action_pause), pending(ACTION_PAUSE))
            .addAction(0, getString(R.string.action_max_anc), pending(ACTION_MAX_ANC))
            .addAction(0, getString(R.string.action_stop), pending(ACTION_STOP))
            .build()
    }

    private fun pending(action: String): PendingIntent {
        val intent = Intent(this, MonitoringForegroundService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun stopEverything() {
        container().diagnostics.info("service", "Stopping foreground monitoring")
        container().session.stop()
        updates?.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        container().session.stop()
        updates?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = getString(R.string.notification_channel_description) }
        notificationManager().createNotificationChannel(channel)
    }

    private fun notificationManager() = getSystemService(NotificationManager::class.java)

    private fun container() = (application as AdaptiveAncApplication).container

    companion object {
        const val CHANNEL_ID = "adaptive_anc_monitoring"
        const val NOTIFICATION_ID = 40
        const val ACTION_PAUSE = "dev.bayoubrains.adaptiveanc.PAUSE"
        const val ACTION_MAX_ANC = "dev.bayoubrains.adaptiveanc.MAX_ANC"
        const val ACTION_STOP = "dev.bayoubrains.adaptiveanc.STOP"

        fun start(context: Context) {
            val intent = Intent(context, MonitoringForegroundService::class.java)
            // API 26+ uses startForegroundService. API 25 uses startService.
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitoringForegroundService::class.java))
        }
    }
}
