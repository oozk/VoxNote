package com.offlinetranscriber.live

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.offlinetranscriber.OfflineTranscriberApp
import com.offlinetranscriber.R
import com.offlinetranscriber.audio.MicCapture
import com.offlinetranscriber.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sends the microphone to [LiveController], also while the screen is off or another app is open. */
class LiveTranscriptionService : LifecycleService() {
    companion object {
        private const val ACTION_STOP = "stop"
        private const val CHANNEL = "live"
        private const val NOTIFICATION_ID = 2

        private const val EXTRA_OPENED = "opened"

        /** [opened]: because the app was opened, not because the user tapped the button. */
        fun start(context: Context, opened: Boolean = false) {
            // Android refuses this when the app has just left the screen; the next opening starts it then
            runCatching { ContextCompat.startForegroundService(context, Intent(context, LiveTranscriptionService::class.java).putExtra(EXTRA_OPENED, opened)) }
        }
        fun stop(context: Context) { context.startService(Intent(context, LiveTranscriptionService::class.java).setAction(ACTION_STOP)) }
    }

    private val live get() = (application as OfflineTranscriberApp).container.live
    private var mic: MicCapture? = null
    private var starting = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            if (mic != null || starting) finish() else stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(),
            if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        if (mic != null || starting) return START_NOT_STICKY
        starting = true
        lifecycleScope.launch {
            val ok = runCatching { live.begin(LiveSource.MICROPHONE, intent?.getBooleanExtra(EXTRA_OPENED, false) == true) }.onFailure { live.problem.value = it.message }.getOrDefault(false)
            if (!ok) { starting = false; close(); return@launch }
            val container = (application as OfflineTranscriberApp).container
            val m = MicCapture(this@LiveTranscriptionService, container.settings.current().microphone, onFrames = live::feed, onError = { e -> live.problem.value = e; lifecycleScope.launch { finish() } })
            if (!m.start()) {
                live.problem.value = "The microphone could not be opened. Is another app using it?"
                finish()
                return@launch
            }
            mic = m
            starting = false
            // the recogniser gave up (for example: not enough memory): stop listening too
            live.text.first { it.error != null }
            finish()
        }
        return START_NOT_STICKY
    }

    private var finishing = false
    private fun finish() {
        if (finishing) return
        finishing = true
        // not tied to the service's own life, so the last words are always saved
        (application as OfflineTranscriberApp).appScope.launch {
            withContext(Dispatchers.IO) { mic?.stop() }
            live.end()
            withContext(Dispatchers.Main) { mic = null; starting = false; finishing = false; close() }
        }
    }

    private fun close() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (mic != null) finish()
        super.onDestroy()
    }

    private fun notification() = run {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Live transcription", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "live"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, LiveTranscriptionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Listening").setContentText("Live transcription on this device. No audio is saved.")
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).addAction(0, "Stop", stop).build()
    }
}
