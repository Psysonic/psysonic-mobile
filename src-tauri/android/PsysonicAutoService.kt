// ⚠️ Android territory. Copied into the generated project by `patch-gen.mjs`; declared in
// the manifest by the same script, with `res/xml/automotive_app_desc.xml`.
//
// Android Auto: the car browses Psysonic through this service and plays through the
// MediaSession in PsysonicMedia (now playing, buttons, voice search). The lists are the
// same the CarPlay screen shows; the web view builds them (`mobileShell/car/carplayContent`,
// asked through `mobileShell/android/androidAuto.ts`).
package dev.psysonic.player

import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaDescriptionCompat
import androidx.media.MediaBrowserServiceCompat

class PsysonicAutoService : MediaBrowserServiceCompat() {
  companion object {
    /** The root the car opens; its children become the tabs (Start, Playlists, …). */
    const val ROOT = "tabs"
    /**
     * The row that asks to open Psysonic on the phone. A tap plays (once the app is open):
     * as a folder it opened the Start tab as a page of its own, without the tabs, which
     * never refreshed (car test 21.10.).
     */
    const val OPEN_ON_PHONE = "open-on-phone"
    /** The root an unknown client gets: nothing to browse. */
    private const val EMPTY_ROOT = "empty"
    /** `MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM`. */
    private const val STYLE_LIST = 1

    /** Android Auto (also the Desktop Head Unit) and Android Automotive's media centre. */
    private val CAR_CLIENTS = setOf("com.google.android.projection.gearhead", "com.android.car.media")

    /** The running service, while the car is connected. */
    private var current: PsysonicAutoService? = null

    /**
     * The web view can answer now. The car kept the "open Psysonic on your phone" lists it
     * got before and never asked again until it was reconnected (car test 21.10.): each of
     * them is told it changed.
     */
    fun listsReady() {
      val service = current ?: return
      val waiting = service.waiting.toList()
      service.waiting.clear()
      service.notifyChildrenChanged(ROOT)
      waiting.filter { it != ROOT }.forEach(service::notifyChildrenChanged)
    }

    /** The web view's lists changed (the Start tab after a song change); the car asks again. */
    fun listsChanged(nodes: List<String>) {
      val service = current ?: return
      nodes.forEach(service::notifyChildrenChanged)
    }
  }

  /** Lists answered with the "open on phone" row, to be refreshed once the web view is there. */
  private val waiting = HashSet<String>()

  override fun onCreate() {
    super.onCreate()
    current = this
    sessionToken = PsysonicMedia.sessionTokenFor(applicationContext)
    // No opening the app from here: starting the activity from this service (Android allows
    // it with "display over other apps") made Play Protect block the APK as harmful (Honor,
    // 28.10.). With the app closed the car plays the copy the app left (PsysonicCarPlayer).
  }

  /**
   * A car browses (Android Auto, a car's own media centre). Other clients bind this service
   * too (the system's media resumption, a watch); counted as a car, they turned the phone's
   * EQ off and kept the web view awake.
   */
  private var carBrowsing = false

  override fun onDestroy() {
    if (current === this) current = null
    if (carBrowsing) PsysonicMedia.onCarConnected(false)
    super.onDestroy()
  }

  // Rows are lists unless a row asks for a grid (the Start tab's cover rows); the car only
  // honours such per-row hints when the root says it uses content styles.
  override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot {
    val recent = rootHints?.getBoolean(BrowserRoot.EXTRA_RECENT) == true
    android.util.Log.i("PsysonicAuto", "browser root for $clientPackageName${if (recent) " (recent)" else ""}")
    // The service is exported for the car; any other installed app could bind it too and read
    // the library. Those get an empty root: they can still control playback through the session.
    if (!trusted(clientPackageName, clientUid)) return BrowserRoot(EMPTY_ROOT, null)
    if (!recent && clientPackageName in CAR_CLIENTS && !carBrowsing) {
      carBrowsing = true
      PsysonicMedia.onCarConnected(true)
    }
    return BrowserRoot(ROOT, Bundle().apply {
      putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
      putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", STYLE_LIST)
      putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", STYLE_LIST)
    })
  }

  /** The car, the app itself and system apps (the system's media resumption) browse. */
  private fun trusted(clientPackageName: String, clientUid: Int): Boolean =
    PsysonicRules.trustedBrowser(
      client = clientPackageName,
      clientUid = clientUid,
      ownPackage = packageName,
      ownUid = android.os.Process.myUid(),
      systemUid = android.os.Process.SYSTEM_UID,
      carClients = CAR_CLIENTS,
    ) {
      // A client that binds this service is visible to the app (package visibility), so its
      // flags can be read without a <queries> entry.
      runCatching {
        packageManager.getApplicationInfo(clientPackageName, 0).flags and
          android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
      }.getOrDefault(false)
    }

  override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaItem>>) {
    if (parentId == EMPTY_ROOT) {
      result.sendResult(mutableListOf())
      return
    }
    if (!PsysonicMedia.webReady()) {
      // Started by the car with no Psysonic open on the phone: there is no web view yet to
      // build the lists. Without a copy (an app that never ran this far), the tabs come from
      // the last run, so the car keeps real tabs; their content says to open the app instead
      // of showing an empty screen.
      waiting += parentId
      // The copy the app left (androidAutoSnapshot.ts): its lists, played by PsysonicCarPlayer.
      result.detach()
      PsysonicMedia.copiedCarItems(this, parentId) { items ->
        result.sendResult((items ?: listOf(openOnPhoneItem())).toMutableList())
      }
      return
    }
    result.detach()
    PsysonicMedia.requestCarList(parentId) { items ->
      result.sendResult((items ?: listOf(openOnPhoneItem())).toMutableList())
    }
  }

  private fun openOnPhoneItem(): MediaItem {
    val description = MediaDescriptionCompat.Builder()
      .setMediaId(OPEN_ON_PHONE)
      .setTitle(getString(R.string.app_name))
      .setSubtitle(getString(R.string.car_open_on_phone))
      .build()
    return MediaItem(description, MediaItem.FLAG_PLAYABLE)
  }
}
