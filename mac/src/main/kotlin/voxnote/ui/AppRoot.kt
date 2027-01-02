package com.offlinetranscriber.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument

data class Dest(val route: String, val label: String, val icon: ImageVector)

/** The list on the left. */
val MainDestinations = listOf(
    Dest("live", "Live", Icons.Filled.Mic),
    Dest("vocabulary", "Vocabulary", Icons.Filled.Spellcheck),
    Dest("history", "History", Icons.Filled.History),
    Dest("people", "People", Icons.Filled.Groups),
    Dest("transcribe", "Files", Icons.Filled.AudioFile),
    Dest("models", "Languages", Icons.Filled.Translate),
    Dest("settings", "Settings", Icons.Filled.Settings),
)

/** Gives every screen access to navigation, snackbars and the app ViewModel. */
class AppScope(val nav: NavHostController, val snackbar: SnackbarHostState, val appVm: AppViewModel) {
    fun go(route: String) = nav.navigate(route) { launchSingleTop = true }
    fun goTop(route: String) = nav.navigate(route) {
        popUpTo("live") { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

val LocalApp = staticCompositionLocalOf<AppScope> { error("no app scope") }

@Composable
fun AppRoot(appVm: AppViewModel) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val appScope = remember { AppScope(nav, snackbar, appVm) }
    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route?.substringBefore('?')?.substringBefore('/') ?: "live"
    val busy by appVm.busy.collectAsStateWithLifecycle()

    // menu commands: main screens as a click in the list on the left, others on top of what is there
    LaunchedEffect(Unit) { appVm.routes.collect { r -> if (MainDestinations.any { it.route == r }) appScope.goTop(r) else appScope.go(r) } }
    LaunchedEffect(Unit) { for (m in appVm.messages) snackbar.showSnackbar(m) }

    CompositionLocalProvider(LocalApp provides appScope) {
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
            Row(Modifier.padding(padding).fillMaxSize()) {
                NavigationRail {
                    MainDestinations.forEach { d ->
                        NavigationRailItem(selected = currentRoute == d.route || currentRoute == "transcript" && d.route == "history" || currentRoute == "legal" && d.route == "settings",
                            onClick = { appScope.goTop(d.route) }, icon = { Icon(d.icon, null) }, label = { Text(d.label, maxLines = 1) })
                    }
                }
                NavHost(nav, startDestination = "live", modifier = Modifier.weight(1f)) {
                    composable("live") { LiveScreen() }
                    composable("transcribe?job={job}", arguments = listOf(navArgument("job") { type = NavType.LongType; defaultValue = -1L })) {
                        TranscribeScreen(it.arguments?.getLong("job")?.takeIf { id -> id > 0 })
                    }
                    composable("vocabulary") { VocabularyScreen() }
                    composable("vocabulary/bulk?pick={pick}", arguments = listOf(navArgument("pick") { type = NavType.BoolType; defaultValue = false })) {
                        BulkAddScreen(it.arguments?.getBoolean("pick") == true)
                    }
                    composable("models") { ModelsScreen() }
                    composable("history") { HistoryScreen() }
                    composable("people") { PeopleScreen() }
                    composable("settings") { SettingsScreen() }
                    composable("legal") { LegalScreen(Legal.mac) }
                    composable("transcript/{id}?find={find}", arguments = listOf(navArgument("id") { type = NavType.LongType }, navArgument("find") { type = NavType.StringType; defaultValue = "" })) {
                        TranscriptScreen(it.arguments!!.getLong("id"), it.arguments?.getString("find").orEmpty())
                    }
                }
            }
        }
        busy?.let { b ->
            AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text(b.message) }, text = {
                Column {
                    Spacer(Modifier.height(8.dp))
                    if (b.fraction != null) LinearProgressIndicator(progress = { b.fraction }, modifier = Modifier.fillMaxWidth())
                    else CircularProgressIndicator()
                }
            })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(title: String, showBack: Boolean = false, actions: @Composable RowScope.() -> Unit = {}) {
    val app = LocalApp.current
    TopAppBar(
        title = { Text(title, maxLines = 1) },
        navigationIcon = { if (showBack) IconButton(onClick = { app.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        actions = actions,
    )
}

/** Enter sends, as in Messages; with Shift it makes a new line. */
fun Modifier.sendOnEnter(send: () -> Unit) = onPreviewKeyEvent { e ->
    val enter = (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed
    if (enter && e.type == KeyEventType.KeyDown) send()
    enter
}
