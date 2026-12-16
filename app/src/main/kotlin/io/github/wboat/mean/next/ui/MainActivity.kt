package io.github.wboat.mean.next.ui

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.trace
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import io.github.wboat.mean.next.settings.Settings
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val studio by lazy { ViewModelProvider(this)[Studio::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val session = trace("Mean.obtainStudio") { studio } // Restoration runs while the window is set up.
        enableEdgeToEdge()
        setContent {
            ReportDrawnWhen { session.book != null || !session.blocked }
            val dark = session.prefs.dark
            DisposableEffect(dark) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
                onDispose { }
            }
            NextTheme(dark, session.prefs.warm) { App(session) }
        }
    }

    override fun onResume() {
        super.onResume()
        studio.foreground(true)
    }

    override fun onPause() {
        studio.foreground(false)
        studio.flush()
        super.onPause()
    }

    override fun onStop() {
        studio.background()
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && onBackPressedDispatcher.hasEnabledCallbacks()) {
            if (event.repeatCount == 0) onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable internal fun App(s: Studio) {
    Feedback(s.prefs.motion) { StudioContent(s) }
}

@Composable private fun StudioContent(s: Studio) {
    val colors = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    fun leave() {
        focus.clearFocus()
        keyboard?.hide()
        s.back()
    }
    var confirmLeave by remember { mutableStateOf(false) }
    val activity = androidx.activity.compose.LocalActivity.current
    BackHandler(s.blocked || s.route != Route.PAPER || s.connecting || s.expanded || s.inlineVisible ||
        s.question != null || s.saving == SaveState.FAILED) {
        when {
            s.blocked -> Unit
            s.route == Route.PAPER && s.connecting -> s.closeConnection()
            s.route == Route.PAPER && s.expanded -> s.question?.let(s::collapse)
            s.route == Route.PAPER && (s.inlineVisible || s.question != null) -> s.dismissQuestion()
            s.route == Route.PAPER && s.saving == SaveState.FAILED -> confirmLeave = true
            else -> leave()
        }
    }
    if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false },
        title = { Text("还有内容未保存") }, text = { Text("红色箭头会退出，最近的修改可能丢失。点蓝色回转箭头重试保存，或返回后另存全文。") },
        confirmButton = { IconCommand(Mark.RETRY, "重试保存", primary = true) { confirmLeave = false; s.flush() } },
        dismissButton = { IconCommand(Mark.EXIT, "仍然退出", danger = true) { confirmLeave = false; activity?.finish() } })
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        // The writing surface handles the animated IME below its stable size measurement.
        val safe = if (s.route == Route.PAPER && s.book != null)
            WindowInsets.systemBars.union(WindowInsets.displayCutout) else WindowInsets.safeDrawing
        Box(Modifier.fillMaxSize().windowInsetsPadding(safe), contentAlignment = Alignment.TopCenter) {
            val drawer = s.route == Route.LIBRARY && s.shelfPage == "drawer"
            val route = if (drawer) Route.PAPER else s.route
            val depth = when (route) {
                Route.PAPER -> 0
                Route.LIBRARY, Route.PARTNER -> 1
                Route.SETTINGS, Route.CONNECTION -> 2
            }
            Column(Modifier.widthIn(max = 720.dp).fillMaxSize().pageMotion(route, depth)) {
                if (s.message.isNotBlank()) Row(Modifier.fillMaxWidth().background(colors.surfaceVariant)
                    .padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(s.message, Modifier.weight(1f), fontSize = 14.sp)
                    IconAction(Mark.CLOSE, "关闭提示") { s.message = "" }
                }
                val m = s.book
                if (m == null) {
                    // Never postpone the editor. Only mount the loading indicator for slow storage.
                    var slow by remember(s.blocked) { mutableStateOf(false) }
                    if (s.blocked) LaunchedEffect(Unit) { delay(250); slow = true }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        when {
                            !s.blocked -> IconCommand(Mark.RETRY, "重新读取文稿", primary = true, onClick = s::restore)
                            !slow -> Unit
                            LocalMotion.current -> CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
                            else -> Text("正在读取文稿", color = colors.onSurfaceVariant)
                        }
                    }
                } else when (route) {
                    Route.PAPER -> key(m.id) {
                        Box(Modifier.fillMaxSize()) {
                            Writing(s, m)
                            if (drawer) ChapterDrawer(s)
                        }
                    }
                    Route.LIBRARY -> Library(s, ::leave)
                    Route.SETTINGS, Route.CONNECTION, Route.PARTNER -> Settings(s.prefs, s.route == Route.CONNECTION, s.blocked,
                        { value -> focus.clearFocus(); keyboard?.hide(); s.savePrefs(value) }, ::leave,
                        companionOnly = s.route == Route.PARTNER, mind = s.mind, reason = s.reason,
                        privatePaper = s.privatePaper, onPrivate = s::setPrivate, onMind = s::manageMind,
                        onQuiet = s::toggleQuiet, quiet = s.quiet)
                }
            }
        }
    }
}
