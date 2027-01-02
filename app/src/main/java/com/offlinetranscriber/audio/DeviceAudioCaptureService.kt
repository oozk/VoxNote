package com.offlinetranscriber.audio

import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.offlinetranscriber.OfflineTranscriberApp
import com.offlinetranscriber.R
import com.offlinetranscriber.ui.MainActivity
import com.offlinetranscriber.live.LiveSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Live transcription of audio that other apps play (videos, podcasts), using Android's playback
 * capture (Android 10+). Apps can opt out of being captured; their audio is then silent. The sound
 * goes straight to [com.offlinetranscriber.live.LiveController] and is not saved.
 */
@RequiresApi(29)
class DeviceAudioCaptureService : LifecycleService() {
    companion object {
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_DATA = "data"
        private const val ACTION_STOP = "stop"
        private const val CHANNEL = "device_audio"

        fun start(context: Context, resultCode: Int, data: Intent) {
            ContextCompat.startForegroundService(context, Intent(context, DeviceAudioCaptureService::class.java)
                .putExtra(EXTRA_RESULT, resultCode).putExtra(EXTRA_DATA, data))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, DeviceAudioCaptureService::class.java).setAction(ACTION_STOP))
        }
    }

    private val live get() = (application as OfflineTranscriberApp).container.live
    @Volatile private var running = false
    private var projection: MediaProjection? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) { running = false; return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Phone audio transcription", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 5, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "live"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 6, Intent(this, DeviceAudioCaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Transcribing phone audio").setContentText("On this device. No audio is saved.").setOngoing(true)
            .setContentIntent(open).addAction(0, "Stop", stop).build()
        ServiceCompat.startForeground(this, 3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        if (running) return START_NOT_STICKY
        val code = intent?.getIntExtra(EXTRA_RESULT, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (code != Activity.RESULT_OK || data == null) { live.problem.value = "Screen-audio permission was not granted."; close(); return START_NOT_STICKY }
        projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        projection?.registerCallback(object : MediaProjection.Callback() { override fun onStop() { running = false } }, null)
        capture()
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun capture() {
        val p = projection ?: return
        val config = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(WHISPER_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val record = try {
            AudioRecord.Builder().setAudioFormat(format).setAudioPlaybackCaptureConfig(config).setBufferSizeInBytes(WHISPER_SAMPLE_RATE * 2).build()
        } catch (e: Exception) {
            live.problem.value = "Device audio capture is not available: ${e.message}"; close(); return
        }
        running = true
        lifecycleScope.launch {
            val ok = runCatching { live.begin(LiveSource.DEVICE_AUDIO) }.onFailure { live.problem.value = it.message }.getOrDefault(false)
            if (ok && live.attach { running = false }) Thread({ loop(record) }, "device-audio").start()
            else { running = false; record.release(); p.stop(); close() }
        }
    }

    private fun loop(record: AudioRecord) {
        val buf = ShortArray(WHISPER_SAMPLE_RATE / 10)
        try {
            record.startRecording()
            while (running && live.text.value.error == null) {
                val n = record.read(buf, 0, buf.size)
                if (n < 0) throw IllegalStateException("audio error $n")
                if (n > 0) live.feed(FloatArray(n) { buf[it] / 32768f })
            }
        } catch (t: Throwable) {
            live.problem.value = "Phone audio stopped: ${t.message}"
        } finally {
            running = false
            runCatching { record.stop() }; record.release()
            projection?.stop()
            (application as OfflineTranscriberApp).appScope.launch {
                live.end()
                withContext(Dispatchers.Main) { close() }
            }
        }
    }

    private fun close() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { running = false; super.onDestroy() }
}
