package com.offlinetranscriber.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.offlinetranscriber.ui.theme.OfflineTranscriberTheme

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_ROUTE = "route"
        /** Start live transcription at once. */
        const val EXTRA_LISTEN = "listen"
        private const val OWN_SCREEN_MS = 3 * 60_000L
    }

    private val appVm: AppViewModel by viewModels { vmFactory { AppViewModel(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        appVm.applyRetention()
        setContent {
            OfflineTranscriberTheme {
                AppRoot(appVm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        appVm.container.onScreen = true
        appVm.resumePaused()
        val comingBack = leftForOwnScreen > 0 && SystemClock.elapsedRealtime() - leftForOwnScreen < OWN_SCREEN_MS
        leftForOwnScreen = 0
        opening = !appVm.recreating && !comingBack
        appVm.recreating = false
    }

    // a file shared to the app can arrive between start and resume
    override fun onPostResume() {
        super.onPostResume()
        leftForOwnScreen = 0
        if (opening && !openedForFile) appVm.opened()
        opening = false
        openedForFile = false
    }

    override fun onStop() {
        super.onStop()
        appVm.container.onScreen = false
        appVm.recreating = isChangingConfigurations
        if (!isChangingConfigurations && leftForOwnScreen == 0L) appVm.left()
    }

    /** File pickers, the share list and permission questions: coming back from those is not opening the app. */
    @Deprecated("Deprecated in Java")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        leftForOwnScreen = SystemClock.elapsedRealtime()
        @Suppress("DEPRECATION") super.startActivityForResult(intent, requestCode, options)
    }

    private var leftForOwnScreen = 0L
    private var opening = false
    private var openedForFile = false

    /** Audio shared from other apps (Share menu / Open with) is copied into app storage. */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        intent.getStringExtra(EXTRA_ROUTE)?.let { appVm.navigate(it) }
        if (intent.getBooleanExtra(EXTRA_LISTEN, false)) appVm.startListening.value = true
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        if (uri != null || intent.getStringExtra(EXTRA_ROUTE).let { it != null && it != "live" }) { openedForFile = true; appVm.startListening.value = false }
        if (uri != null) appVm.importSharedAudio(uri)
    }
}
