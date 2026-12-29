// ⚠️ Android territory. Copied over Tauri's generated MainActivity by `patch-gen.mjs`
// (the generated project under `src-tauri/gen/android` is not in git).
package dev.psysonic.player

import android.app.UiModeManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge

class MainActivity : TauriActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    // Psysonic's default themes are dark; the web view corrects this once a theme loads.
    applySystemBars(dark = true)
    super.onCreate(savedInstanceState)
    allowLandscape(false)
    PsysonicAlarm.onActivityIntent(this, intent)
    PsysonicWidgets.onActivityIntent(this, intent)
    // Last in the back chain: wry's callback (added later, so asked first) steps the web view
    // back through its history and hands on once there is nothing left. Closing the activity
    // would end the process and the music; a music player goes to the background instead.
    // A callback, not an onBackPressed() override: some makers (Honor, Android 14) send the
    // back key straight to onBackPressed(), which would skip wry and leave the app at once.
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        moveTaskToBack(true)
      }
    })
  }

  /** A ringing alarm or a widget tap opens the running activity again (PsysonicAlarm, PsysonicWidgets). */
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    PsysonicAlarm.onActivityIntent(this, intent)
    PsysonicWidgets.onActivityIntent(this, intent)
  }

  // Lock screen, notification and headset buttons (see PsysonicMedia), the theme's
  // brightness for the system bars (see androidSystemBars.ts), copies of picked files
  // (see PsysonicFiles), the music alarm (see PsysonicAlarm) and the home screen widgets
  // (see PsysonicWidgets).
  override fun onWebViewCreate(webView: WebView) {
    shellWebView = webView
    PsysonicMedia.attach(this, webView)
    PsysonicAlarm.attach(this, webView)
    PsysonicWidgets.attach(this, webView)
    PsysonicGoogleCast.attach(this, webView)
    webView.addJavascriptInterface(ShellBridge(this), "PsysonicAndroidShell")
    webView.addJavascriptInterface(PsysonicFiles(applicationContext, webView, this), "PsysonicAndroidFiles")
    watchMeteredNetwork(webView)
  }

  /**
   * Mobile data or a hotspot: downloads and the hot cache wait for Wi-Fi, as on iOS
   * (androidNetwork.ts). Android reports every change of the default network.
   */
  private fun watchMeteredNetwork(webView: WebView) {
    val cm = getSystemService(ConnectivityManager::class.java) ?: return
    val callback = object : ConnectivityManager.NetworkCallback() {
      /** The phone moved to this network: the server may answer on its other address now. */
      override fun onAvailable(network: Network) {
        webView.post {
          webView.evaluateJavascript(
            "window.__psyAndroidNetworkChanged && window.__psyAndroidNetworkChanged()",
            null,
          )
        }
      }

      override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
        val metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        webView.post {
          webView.evaluateJavascript(
            "window.__psyAndroidMetered && window.__psyAndroidMetered($metered)",
            null,
          )
        }
      }
    }
    cm.registerDefaultNetworkCallback(callback)
    networkCallback = callback
  }

  /** Unregistered with the activity: the system would otherwise hold it and its web view. */
  private var networkCallback: ConnectivityManager.NetworkCallback? = null

  /**
   * The app draws behind the status and navigation bars: their icons follow the theme,
   * light on a dark background and dark on a light one, with no tinted strip behind them.
   * Samsung did this on its own, other makers (Honor) kept dark icons on the dark app.
   */
  fun applySystemBars(dark: Boolean) {
    val style = if (dark) {
      SystemBarStyle.dark(Color.TRANSPARENT)
    } else {
      SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
    }
    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
  }

  private class ShellBridge(private val activity: MainActivity) {
    @JavascriptInterface
    fun setDarkBackground(dark: Boolean) {
      activity.runOnUiThread { activity.applySystemBars(dark) }
    }

    /** See `allowLandscape` and `mobileShell/utils/landscape.ts`. */
    @JavascriptInterface
    fun allowLandscape(allowed: Boolean) {
      activity.runOnUiThread { activity.allowLandscape(allowed) }
    }

    /** See `closeOverlayOnBack` and `mobileShell/android/androidBack.ts`. */
    @JavascriptInterface
    fun setOverlayOpen(open: Boolean) {
      activity.runOnUiThread { activity.setOverlayOpen(open) }
    }

    /** See `backPastOverlays` and `mobileShell/android/androidBack.ts`. */
    @JavascriptInterface
    fun back() {
      activity.runOnUiThread { activity.backPastOverlays() }
    }

    /** Android TV / Google TV: the hub lists the app as a TV (`hub/deviceKind.ts`). */
    @JavascriptInterface
    fun isTv(): Boolean = activity.isTv

    @JavascriptInterface
    fun isMetered(): Boolean =
      activity.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: false

    /** The camera is optional in the manifest (patch-gen.mjs): the hub's QR scan asks first. */
    @JavascriptInterface
    fun hasCamera(): Boolean =
      activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
  }

  private var shellWebView: WebView? = null

  /**
   * A sheet, menu or search is open: the back key closes it (androidBack.ts sends it an
   * Escape) instead of wry going back a page underneath it.
   */
  private val closeOverlayOnBack = object : OnBackPressedCallback(true) {
    override fun handleOnBackPressed() {
      shellWebView?.evaluateJavascript("window.__psyAndroidBack && window.__psyAndroidBack()", null)
    }
  }

  fun setOverlayOpen(open: Boolean) {
    // Added anew each time: the dispatcher asks the newest callback first, so this one
    // stays ahead of wry's.
    closeOverlayOnBack.remove()
    if (open) onBackPressedDispatcher.addCallback(this, closeOverlayOnBack)
  }

  /**
   * A back press reached the page while its overlays were already closing (a second press
   * during a sheet's slide-out): it does what it does without an overlay instead of being lost.
   */
  fun backPastOverlays() {
    closeOverlayOnBack.remove()
    onBackPressedDispatcher.onBackPressed()
  }

  /** What the web layer last asked for; the lock is worked out again on every screen change. */
  private var landscapeAllowed = false

  /**
   * Phones stay upright except in the full-screen player, as on the iPhone; tablets turn
   * freely, as the iPad does. Landscape follows the sensor unless the user locked rotation.
   */
  fun allowLandscape(allowed: Boolean) {
    landscapeAllowed = allowed
    val wanted = PsysonicRules.screenOrientation(
      smallestWidthDp = resources.configuration.smallestScreenWidthDp,
      landscapeAllowed = allowed,
      free = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
      user = ActivityInfo.SCREEN_ORIENTATION_USER,
      portrait = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
    )
    if (requestedOrientation != wanted) requestedOrientation = wanted
  }

  // A foldable folded or unfolded: the activity stays (configChanges) and the lock follows
  // the new screen. Without this, an app started unfolded turned sideways on the folded
  // phone, and one started folded kept the phone's lock on the unfolded screen.
  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    allowLandscape(landscapeAllowed)
  }

  /** Android TV / Google TV (leanback). Phones and tablets: false, nothing below changes for them. */
  val isTv: Boolean by lazy {
    getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
  }

  // Wry pauses the web view with the activity (screen off, app in the background); a
  // paused page stops its timers, and the player needs them (next track, crossfade).
  override fun onPause() {
    super.onPause()
    PsysonicMedia.onActivityPaused()
  }

  override fun onResume() {
    super.onResume()
    PsysonicMedia.onActivityResumed()
  }

  override fun onStart() {
    super.onStart()
    PsysonicMedia.onActivityStarted()
  }

  override fun onStop() {
    super.onStop()
    PsysonicMedia.onActivityStopped()
  }

  /** The web view goes with the activity; widget taps then open the app again. */
  override fun onDestroy() {
    PsysonicWidgets.detach(shellWebView)
    shellWebView?.let(PsysonicMedia::detach)
    networkCallback?.let { callback ->
      runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
    }
    networkCallback = null
    PsysonicGoogleCast.detach()
    super.onDestroy()
  }

}
