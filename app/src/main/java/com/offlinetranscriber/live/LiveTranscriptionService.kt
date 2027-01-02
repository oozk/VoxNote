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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sends the microphone to [LiveController], also while the screen is off or another app is open. */
class LiveTranscriptionService : LifecycleService() {
    companion object {
        private const val ACTION_STOP = "stop"
        private const val CHANNEL = "live"
        private const val NOTIFICATION_ID = 2
        private const val CHANNEL_STOPPED = "live_stopped"
        private const val STOPPED_ID = 4

        /** Listening ended without the user asking for it: say so, with a way to go on. */
        fun notifyStopped(context: Context, why: String) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_STOPPED) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL_STOPPED, "Listening has stopped", NotificationManager.IMPORTANCE_DEFAULT))
            // Android lets an app open the microphone only from the screen, so the button opens VoxNote
            val start = PendingIntent.getActivity(context, 7, Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "live").putExtra(MainActivity.EXTRA_LISTEN, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(STOPPED_ID, NotificationCompat.Builder(context, CHANNEL_STOPPED).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("VoxNote is not listening").setContentText(why).setStyle(NotificationCompat.BigTextStyle().bigText(why))
                .setAutoCancel(true).setContentIntent(start).addAction(0, "Listen again", start).build())
        }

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
        if (intent == null) {
            // Android ended the app and now restarts this service, which may not open the microphone from here
            notifyStopped(this, "Android closed the app to free memory. The text up to then is in History.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent.action == ACTION_STOP) {
            byUser = true
            if (mic != null || starting) finish() else stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(null),
            if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        if (mic != null || starting) return START_STICKY
        starting = true
        byUser = false
        getSystemService(NotificationManager::class.java).cancel(STOPPED_ID)
        lifecycleScope.launch {
            val ok = runCatching { live.begin(LiveSource.MICROPHONE, intent.getBooleanExtra(EXTRA_OPENED, false)) }.onFailure { live.problem.value = it.message }.getOrDefault(false)
            if (!ok) { starting = false; close(); return@launch }
            val container = (application as OfflineTranscriberApp).container
            val m = MicCapture(this@LiveTranscriptionService, container.settings.current().microphone, onFrames = live::feed, onError = { e -> live.problem.value = e; lifecycleScope.launch { finish() } },
                onSilence = { s -> live.silenced(when (s) { MicCapture.Silence.NONE -> null; MicCapture.Silence.TAKEN -> LiveController.MIC_TAKEN; MicCapture.Silence.MUTED -> LiveController.MIC_MUTED }) })
            if (!m.start()) {
                live.problem.value = "The microphone could not be opened. Is another app using it?"
                finish()
                return@launch
            }
            mic = m
            // from here on every way of ending closes this microphone; when it has ended already, that happens now
            if (!live.attach { m.stop() }) m.stop()
            starting = false
            launch { live.silenced.collect { s -> if (live.source.value != null) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(s)) } }
            // the recogniser gave up (for example: not enough memory), or listening ended elsewhere: stop too
            combine(live.text, live.source) { t, source -> source == null || t.error != null }.first { it }
            finish()
        }
        return START_STICKY
    }

    private var byUser = false
    private var finishing = false
    private fun finish() {
        if (finishing) return
        finishing = true
        // not tied to the service's own life, so the last words are always saved
        (application as OfflineTranscriberApp).appScope.launch {
            live.end()
            withContext(Dispatchers.IO) { mic?.stop() }
            withContext(Dispatchers.Main) {
                mic = null
                starting = false
                finishing = false
                val why = live.text.value.error ?: live.problem.value
                if (!byUser && why != null && !(application as OfflineTranscriberApp).container.onScreen) notifyStopped(this@LiveTranscriptionService, why)
                close()
            }
        }
    }

    private fun close() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (mic != null && !finishing) {
            if (live.problem.value == null) live.problem.value = "Android stopped VoxNote while it was listening."
            finish()
        }
        super.onDestroy()
    }

    private fun notification(silenced: String?) = run {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Live transcription", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "live"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, LiveTranscriptionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (silenced == null) "Listening" else "No sound from the microphone")
            .setContentText(silenced ?: "Live transcription on this device. No audio is saved.")
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).addAction(0, "Stop", stop).build()
    }
}
