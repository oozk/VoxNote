@file:Suppress("PackageDirectoryMismatch")
package androidx.activity.compose

import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The Esc key does what Back does on a phone. */
object BackKey {
    private val handlers = ArrayList<() -> Unit>()
    fun add(f: () -> Unit) { handlers.add(f) }
    fun remove(f: () -> Unit) { handlers.remove(f) }
    fun press(): Boolean { (handlers.lastOrNull() ?: return false)(); return true }
}

@Composable fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val now by rememberUpdatedState(onBack)
    DisposableEffect(enabled) {
        val f = { now() }
        if (enabled) BackKey.add(f)
        onDispose { BackKey.remove(f) }
    }
}

class Launcher<I, O>(private val scope: CoroutineScope, private val contract: ActivityResultContract<I, O>, private val onResult: (O) -> Unit) {
    fun launch(input: I) { scope.launch { onResult(contract.ask(input)) } }
}

@Composable fun <I, O> rememberLauncherForActivityResult(contract: ActivityResultContract<I, O>, onResult: (O) -> Unit): Launcher<I, O> {
    val now by rememberUpdatedState(onResult)
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(contract)
    return remember { Launcher(scope, object : ActivityResultContract<I, O> { override suspend fun ask(input: I) = latest.ask(input) }) { now(it) } }
}
