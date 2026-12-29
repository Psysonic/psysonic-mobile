package dev.psysonic.player

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import android.app.Activity
import android.app.UiModeManager
import android.content.res.Configuration
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Android TV build only (`PSYSONIC_ANDROID_TV=1`, Cargo feature `tv`), and there only on a
 * TV: the native TV screens over the web view. The web side then runs without a page
 * (`features/tvNative`); sign-in and library come from it through `TvWeb`, playback is
 * `TvPlayer` over the Rust core. A phone build has none of these files.
 */
object TvNative {
  fun isTv(activity: Activity): Boolean =
    activity.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

  fun attach(activity: Activity, webView: WebView) {
    if (!isTv(activity)) return
    val host = activity as? ComponentActivity ?: return
    // Before the page loads, so the web side starts in its TV mode (`IS_TV_NATIVE`).
    val web = TvWeb(webView).also { it.install() }
    TvHotCache.init(activity)
    TvCovers.init(activity)
    TvLook.init(activity)
    TvPlayer.start()
    TvHubBridge.start(web)
    TvMedia.start(activity) { TvPlayer.currentServer }
    val view = ComposeView(host).apply {
      setContent { TvTheme { TvApp(host, web) } }
    }
    TvFieldSpeech.install(view)
    // wry sets the web view as the content view right after `onWebViewCreate`, which would
    // throw this view out again: add it once that has happened.
    host.window.decorView.post {
      host.addContentView(
        view,
        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
      )
      // The web view has no page here: the remote's keys must never land in it.
      webView.isFocusable = false
      webView.isFocusableInTouchMode = false
      webView.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
      // Nothing of the page is shown: the web view keeps one pixel, so it is out of the picture
      // but stays visible to Chromium (a hidden page would get its timers throttled, the hub's too).
      webView.layoutParams = webView.layoutParams.apply { width = 1; height = 1 }
      view.isFocusable = true
      view.requestFocus()
      // Back from the screen saver or the background: the keys must reach the TV screens.
      view.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus ->
        if (hasFocus && !view.hasFocus()) view.requestFocus()
      }
      android.util.Log.i("PsysonicTv", "native TV screens attached")
    }
  }
}

@Composable
private fun TvApp(activity: ComponentActivity, web: TvWeb) {
  val state by web.state.collectAsState()
  val scope = rememberCoroutineScope()
  var askQuit by remember { mutableStateOf(false) }
  // When the hint "press Back again to quit" was shown; it goes after its time.
  var exitHintSince by remember { mutableStateOf<Long?>(null) }
  LaunchedEffect(exitHintSince) {
    if (exitHintSince == null) return@LaunchedEffect
    delay(TvRules.EXIT_HINT_MS)
    exitHintSince = null
  }

  /** Quits for good: music off, the queue saved for the other devices, the process gone. */
  fun quit() {
    scope.launch {
      TvPlayer.pause()
      runCatching { TvRadio.stop(web) }
      // The save blocks in the network call (up to 8 s connect + 15 s read against a server
      // that does not answer), and a timeout around it waited for that. Waiting on a detached
      // save gives up after 3 s; the process goes either way.
      val save = CoroutineScope(Dispatchers.IO).async { runCatching { TvPlayer.saveQueueNow() } }
      withTimeoutOrNull(QUIT_SAVE_WAIT_MS) {
        TvPlayer.closeListen()
        save.await()
      }
      delay(400) // the resume point and the engine's pause on their way
      activity.finishAndRemoveTask()
      android.os.Process.killProcess(android.os.Process.myPid())
    }
  }

  // The outermost Back: with music playing a question, keep listening in the background or
  // quit; with nothing playing a hint first and a second Back quits (one Back with the
  // setting off).
  BackHandler {
    val playing = TvPlayer.state.value.playing || TvRadio.current.value != null
    val now = android.os.SystemClock.uptimeMillis()
    when (TvRules.outermostBack(playing, TvLook.doubleBackExit.value, exitHintSince, now)) {
      TvExit.Ask -> askQuit = true
      TvExit.Hint -> exitHintSince = now
      TvExit.Quit -> quit()
    }
  }

  // Fixed rule: whenever the window has the focus and nothing on the screen does (the app
  // started under the screen saver, came back to the front, a focused button went away),
  // the focus goes to the first element of the page. Otherwise the remote does nothing.
  val rootFocus = remember { FocusRequester() }
  var anyFocused by remember { mutableStateOf(false) }
  val windowFocused = LocalWindowInfo.current.isWindowFocused
  LaunchedEffect(windowFocused, anyFocused, state?.loggedIn) {
    if (!windowFocused || anyFocused) return@LaunchedEffect
    delay(1500) // let a page load and place its own first focus (else the rail would get it)
    if (!anyFocused) focusWhenReady(rootFocus)
  }

  Box(
    Modifier
      .fillMaxSize()
      .background(TvColors.Base)
      .focusRequester(rootFocus)
      .onFocusChanged { anyFocused = it.hasFocus }
      // The remote's media keys work on every screen, whatever has the focus.
      .onPreviewKeyEvent { e -> tvMediaKey(e) }
      .focusGroup(),
  ) {
    val s = state
    val server = s?.activeServer
    when {
      s == null -> TvSplash()
      !s.loggedIn || server == null -> TvLogin(web)
      else -> TvHome(web, server)
    }
    TvHintPill(TvText.exitHint, visible = exitHintSince != null, modifier = Modifier.align(Alignment.BottomCenter))
    // What the TV app is for: once after the first sign-in, later from Settings › Info.
    val introSeen by TvLook.introSeen.collectAsState()
    val introAsked by TvIntro.asked.collectAsState()
    if (TvIntro.visible(loggedIn = s?.loggedIn == true && server != null, seen = introSeen, asked = introAsked)) {
      TvIntroSheet {
        val back = TvIntro.close()
        if (back != null) scope.launch { focusWhenReady(back) }
      }
    }
    if (askQuit) {
      TvQuitSheet(
        onBackground = {
          askQuit = false
          activity.moveTaskToBack(true)
        },
        onQuit = {
          askQuit = false
          quit()
        },
        onCancel = { askQuit = false },
      )
    }
  }
}

/** Play/pause, next, previous, wind: true when [e] was one of the media keys and was used. */
private fun tvMediaKey(e: androidx.compose.ui.input.key.KeyEvent): Boolean {
  // The same way as the media session's buttons: during radio these stop the station.
  val name = when (e.key) {
    Key.MediaPlayPause -> "toggle"
    Key.MediaPlay -> "play"
    Key.MediaPause -> "pause"
    Key.MediaStop -> "stop"
    Key.MediaNext -> "next"
    Key.MediaPrevious -> "prev"
    Key.MediaFastForward -> "forward"
    Key.MediaRewind -> "rewind"
    else -> return false
  }
  if (e.type == KeyEventType.KeyDown) TvMedia.command(name)
  return true
}

@Composable
private fun TvSplash() {
  Column(
    Modifier.fillMaxSize(),
    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Image(TvWordmark, contentDescription = "Psysonic", modifier = Modifier.width(260.dp))
    // The motto is shown; a screen reader hears that the app is starting.
    val starting = TvText.starting(stringResource(R.string.tv_starting))
    TvLabel(
      stringResource(R.string.tv_motto),
      fontSize = 14.sp,
      color = TvColors.Subtext,
      modifier = Modifier.clearAndSetSemantics { spokenLabel(starting) },
    )
  }
}

/** How long quitting waits for the queue to reach the server. */
private const val QUIT_SAVE_WAIT_MS = 3_000L
