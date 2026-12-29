// ⚠️ Android territory. Copied into the generated project by `patch-gen.mjs`.
//
// The player lives in the web view and in Rust; Android only learns about it through
// this bridge. The web view reports what plays (`PsysonicAndroidMedia` JavaScript
// interface); this object mirrors it into a MediaSession (lock screen, notification,
// Bluetooth and headset buttons) and keeps PsysonicMediaService in the foreground while
// music plays, so Android neither stops the app nor cuts its network with the screen off.
// Buttons travel back as `window.__psyAndroidMediaCommand(name, seconds)`.
package dev.psysonic.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.car.app.connection.CarConnection
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import org.json.JSONObject

object PsysonicMedia {
  private val main = Handler(Looper.getMainLooper())
  private var appContext: Context? = null
  private var webView: WebView? = null
  private var session: MediaSessionCompat? = null
  private var wakeLock: PowerManager.WakeLock? = null
  private var focusRequest: AudioFocusRequest? = null
  private var noisyRegistered = false
  private var resumeOnFocusGain = false
  private var activityPaused = false
  /** The activity's window is not on screen (activity stopped, screen off). */
  private var windowHidden = false

  /** How long a pause keeps the service (and quick resume from a headset) in place. */
  private const val RELEASE_AFTER_PAUSE_MS = 10 * 60 * 1000L
  /**
   * Not while a call holds the pause (`resumeOnFocusGain`): released, the service could not be
   * started again from the background when the call ended, and the music played on without
   * its notification. Checked again a pause later.
   */
  private val releaseAfterPause: Runnable = object : Runnable {
    override fun run() {
      when (PsysonicRules.idleRelease(playing, resumeOnFocusGain)) {
        PsysonicRules.IdleRelease.Skip -> {}
        PsysonicRules.IdleRelease.Postpone -> main.postDelayed(this, RELEASE_AFTER_PAUSE_MS)
        PsysonicRules.IdleRelease.Release -> {
          appContext?.let(::abandonFocus)
          PsysonicMediaService.release()
        }
      }
    }
  }

  var playing = false
    private set
  var title: String? = null
    private set
  var artist: String? = null
    private set
  var cover: Bitmap? = null
    private set

  // ── A whole library downloading (libraryDownloadKeepAwake.ts): the web view drives the
  // download queue, so it stays running as while music plays, with its own wake lock and a
  // data-sync foreground service that keeps the process from being stopped.
  private var downloading = false
  /** For the notification permission prompt; the activity can go away while the app lives on. */
  private var activity: java.lang.ref.WeakReference<MainActivity>? = null
  private var downloadLock: PowerManager.WakeLock? = null
  var downloadTitle = ""
    private set
  var downloadText = ""
    private set

  // ── Settings → System → "Keep the screen on" (mobileScreenStore.ts). The window flag only
  // acts while the activity is in front; a new activity gets it again in `attach`.
  private var keepScreenOn = false

  private fun setKeepScreenOn(keepOn: Boolean) {
    keepScreenOn = keepOn
    applyKeepScreenOn()
  }

  private fun applyKeepScreenOn() {
    val window = activity?.get()?.window ?: return
    if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
  }

  fun attach(activity: MainActivity, view: WebView) {
    appContext = activity.applicationContext
    this.activity = java.lang.ref.WeakReference(activity)
    applyKeepScreenOn()
    webView = view
    view.addJavascriptInterface(JsBridge, "PsysonicAndroidMedia")
    // The queue lives in this web view. By default Android demotes its renderer process
    // once the view is off screen and may freeze it, so the next track never starts. Keep
    // it at the app's own priority, which the playback service holds up while music plays.
    view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
    // The listener is Android 14+; before that, the activity's stop and start mark the same
    // moments (onActivityStopped / onActivityStarted). Calling it on Android 13 and older
    // crashed the app.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      view.viewTreeObserver.addOnWindowVisibilityChangeListener { visibility ->
        windowShown(visibility == View.VISIBLE)
      }
    }
    watchOutputs(activity.applicationContext)
  }

  /**
   * The activity and its web view are gone. Today the process ends with them (tao exits), but
   * should it live on, buttons and car lists must not go to a dead page: without a web view
   * the car player and the copy of the car's lists answer, as after a car start.
   */
  fun detach(view: WebView) {
    if (webView !== view) return
    webView = null
    carListsReady = false
    activity = null
    main.removeCallbacks(reportOutput)
    val ctx = appContext
    val waiting = carRequests.values.toList()
    carRequests.clear()
    lateCarRequests.clear()
    for ((node, reply) in waiting) {
      copiedCarItems(ctx, node, reply)
    }
  }

  // ── The output music plays on (speaker, wired, a Bluetooth headset), for the EQ per
  // device (mobileEqDevice.ts). The audio engine only sees "the default output" here.
  private var outputsWatched = false

  private val outputCallback = object : AudioDeviceCallback() {
    override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = outputChanged()
    override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = outputChanged()
  }

  private fun watchOutputs(ctx: Context) {
    if (outputsWatched) return
    (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).registerAudioDeviceCallback(outputCallback, main)
    outputsWatched = true
  }

  /** The route settles a moment after the device list changes. */
  private fun outputChanged() {
    main.removeCallbacks(reportOutput)
    main.postDelayed(reportOutput, 600)
  }

  private val reportOutput = Runnable {
    val json = JSONObject.quote(currentOutput())
    webView?.evaluateJavascript("window.__psyOutputChanged && window.__psyOutputChanged($json)", null)
  }

  /** `{"kind","name"}` of the output media plays on now. */
  fun currentOutput(): String {
    val ctx = appContext ?: return "{}"
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val device = if (Build.VERSION.SDK_INT >= 33) {
      val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
      am.getAudioDevicesForAttributes(media).firstOrNull()
    } else null
    // Before Android 13 there is no direct answer: the system routes media to the most
    // personal output that is there, which is the order below.
    val picked = device ?: am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).minByOrNull { outputRank(it.type) }
    return JSONObject()
      .put("kind", picked?.let { outputKind(it.type) } ?: "speaker")
      .put("name", picked?.productName?.toString().orEmpty())
      .toString()
  }

  private fun outputKind(type: Int): String = when (type) {
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST -> "bluetooth"
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired"
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "usb"
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "speaker"
    else -> "other"
  }

  private fun outputRank(type: Int): Int = when (outputKind(type)) {
    "bluetooth" -> 0
    "usb" -> 1
    "wired" -> 2
    "speaker" -> 4
    else -> 3
  }

  fun sessionToken(): MediaSessionCompat.Token? = session?.sessionToken

  /** Android Auto may start before the app: the session exists from the first ask on. */
  fun sessionTokenFor(ctx: Context): MediaSessionCompat.Token {
    if (appContext == null) appContext = ctx.applicationContext
    return ensureSession(ctx.applicationContext).sessionToken
  }

  /** The web view's Android Auto half is listening (androidAuto.ts reports it). */
  @Volatile private var carListsReady = false

  fun webReady(): Boolean = webView != null && carListsReady

  private fun setCarListsReady() {
    carListsReady = true
    PsysonicAutoService.listsReady()
    refreshPlaybackState()
    // The car player plays on until the app takes its queue (`takeCarPlayer`).
    if (PsysonicCarPlayer.active) {
      playWhenReady = false
      return
    }
    if (playWhenReady) {
      playWhenReady = false
      command("play")
    }
  }

  // ── Android Auto lists out of the library index (PsysonicCarLibrary), app open or closed.

  /** Reads and asks servers off the main thread; one slow server must not hold up the others. */
  private val carThreads = java.util.concurrent.Executors.newFixedThreadPool(3) { r ->
    Thread(r, "psysonic-car-lists").apply { isDaemon = true }
  }

  /**
   * The list behind `node`. `standIn` says that a copy or nothing took its place, so the car
   * should ask again once the app is open.
   */
  fun carList(ctx: Context, node: String, reply: (items: List<MediaBrowserCompat.MediaItem>?, standIn: Boolean) -> Unit) =
    slowLists.ask(node, { done -> readCarList(ctx, node, done) }, reply)

  /** Well below the ten seconds or so after which the car gives a list up. */
  private const val CAR_LIST_LIMIT_MS = 4_000L

  private val slowLists = PsysonicSlowList<List<MediaBrowserCompat.MediaItem>>(
    limitMs = CAR_LIST_LIMIT_MS,
    later = { ms, run -> main.postDelayed(run, ms) },
    copy = { node, done ->
      copiedCarItems(appContext, node) { items ->
        if (!items.isNullOrEmpty()) android.util.Log.i("PsysonicAuto", "list ${node.substringBefore('|')}: library still reading, the copy's first")
        done(items?.ifEmpty { null })
      }
    },
    changed = { node -> PsysonicAutoService.listsChanged(listOf(node)) },
    now = SystemClock::elapsedRealtime,
  )

  private fun readCarList(ctx: Context, node: String, reply: (items: List<MediaBrowserCompat.MediaItem>?, standIn: Boolean) -> Unit) {
    val fromLibrary = PsysonicRules.carLibraryNode(node)
    val elsewhere = {
      if (webReady()) requestCarList(node) { reply(it, false) } else copiedCarItems(ctx, node) { reply(it, true) }
    }
    // The open app has playlists, stations and downloads at hand.
    if (webReady() && !fromLibrary) return elsewhere()
    carThreads.execute {
      val started = SystemClock.elapsedRealtime()
      val json = PsysonicCarLibrary.list(ctx, node)
      val items = json?.let { runCatching { carItems(it.toString()) }.getOrNull() }
      android.util.Log.i(
        "PsysonicAuto",
        "list ${node.substringBefore('|')}: ${items?.size ?: "none"} in ${SystemClock.elapsedRealtime() - started} ms" +
          (json?.optJSONObject("took")?.let { " $it" } ?: ""),
      )
      main.post {
        // Nothing in the library may only mean it was never read in.
        if (items == null || (fromLibrary && items.isEmpty())) elsewhere() else reply(items, false)
      }
      if (json != null) fetchCarPictures(ctx, node, json)
      if (json != null && node == "library") readLettersAhead(ctx)
    }
  }

  /** The letters of a large library take seconds the first time; the core keeps them then. */
  private fun readLettersAhead(ctx: Context) = carPictureThread.execute {
    PsysonicCarLibrary.list(ctx, "artists")
    PsysonicCarLibrary.list(ctx, "albums")
  }

  /** Pictures wait in a line of their own: lists and songs go first. */
  private val carPictureThread = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
    Thread(r, "psysonic-car-pictures").apply { isDaemon = true }
  }

  /** Pictures a server was asked for since the service started; one it lacks is not asked for again. */
  private val askedCarPictures = java.util.Collections.synchronizedSet(HashSet<String>())
  private const val CAR_PICTURES_PER_LIST = 60

  /** Covers the phone lacks: fetched after the list, which the car then asks for once more. */
  private fun fetchCarPictures(ctx: Context, node: String, json: JSONObject) {
    val sections = json.optJSONArray("sections") ?: return
    val wanted = (0 until sections.length()).flatMap { s ->
      val rows = sections.getJSONObject(s).optJSONArray("items")
      (0 until (rows?.length() ?: 0)).mapNotNull { rows!!.getJSONObject(it).optJSONObject("fetch") }
    }.filter { it.optString("file") !in askedCarPictures }.take(CAR_PICTURES_PER_LIST)
    if (wanted.isEmpty()) return
    carPictureThread.execute {
      var fetched = 0
      for (fetch in wanted) {
        when (fetchPicture(ctx, fetch)) {
          PsysonicCarHttp.Picture.Here -> fetched++
          PsysonicCarHttp.Picture.None -> {}
          // Out of reach: the rest would only wait for nothing.
          PsysonicCarHttp.Picture.NoAnswer -> break
        }
      }
      if (fetched > 0) main.post { PsysonicAutoService.listsChanged(listOf(node)) }
    }
  }

  private fun fetchPicture(ctx: Context, fetch: JSONObject): PsysonicCarHttp.Picture {
    val urls = fetch.optJSONArray("urls") ?: return PsysonicCarHttp.Picture.None
    val file = java.io.File(fetch.optString("file"))
    if (file.exists()) return PsysonicCarHttp.Picture.Here
    val picture = PsysonicCarHttp.picture(ctx, (0 until urls.length()).map(urls::getString), file)
    if (picture != PsysonicCarHttp.Picture.NoAnswer) askedCarPictures.add(file.path)
    return picture
  }

  /** The playing song's cover; `done` runs on the main thread once it is there. */
  fun fetchCarPicture(ctx: Context, fetch: JSONObject, done: (path: String) -> Unit) {
    carPictureThread.execute {
      if (fetchPicture(ctx, fetch) == PsysonicCarHttp.Picture.Here) main.post { done(fetch.optString("file")) }
    }
  }

  /** Counts what the listener picked: only the last pick plays, however long the others took. */
  private var carPick = 0

  /**
   * Plays what `make` finds in the library with the car player. Without an answer `otherwise`
   * runs; with the app open by then, the app plays (`inApp`).
   */
  private fun playFromLibrary(ctx: Context, make: () -> JSONObject?, inApp: () -> Unit, otherwise: () -> Unit) {
    val pick = ++carPick
    carThreads.execute {
      val made = make()
      main.post {
        when {
          pick != carPick -> {}
          webReady() && !PsysonicCarPlayer.active -> inApp()
          made != null && PsysonicCarPlayer.playMade(ctx, made) -> {}
          else -> otherwise()
        }
      }
    }
  }

  /** The car is gone. */
  fun closeCarLibrary(ctx: Context) = carThreads.execute { PsysonicCarLibrary.close(ctx) }

  // ── Android Auto lists: asked of the web view (androidAuto.ts), answered by carListResult.
  private var nextCarRequest = 1
  private val carRequests = HashMap<Int, Pair<String, (List<MediaBrowserCompat.MediaItem>?) -> Unit>>()
  /** Requests answered without the web view after the timeout, by id: a late answer refreshes their list. */
  private val lateCarRequests = HashMap<Int, String>()
  /** When a late answer last refreshed a list: a list that is always slow must not loop. */
  private val lateRefreshedAt = HashMap<String, Long>()

  /** The list behind `node`, from the web view or the copy; null when neither has it. */
  fun requestCarList(node: String, reply: (List<MediaBrowserCompat.MediaItem>?) -> Unit) {
    val view = webView ?: return copiedCarItems(appContext, node, reply)
    val id = nextCarRequest++
    android.util.Log.i("PsysonicAuto", "list $node requested")
    carRequests[id] = node to reply
    view.evaluateJavascript(
      "window.__psyAutoList && window.__psyAutoList($id, ${JSONObject.quote(node)})",
      null,
    )
    // No answer (web view busy or gone): the copy's list beats a car screen that spins. Right
    // after a start the library can be busy for longer (the Start tab stayed empty, car test
    // 21.10.): when the answer still comes, the car is told to ask again.
    main.postDelayed({
      carRequests.remove(id)?.let { (late, reply) ->
        android.util.Log.w("PsysonicAuto", "list $late: no answer after 10 s, sending the copy's")
        lateCarRequests[id] = late
        copiedCarItems(appContext, late, reply)
      }
    }, 10_000)
  }

  /**
   * The tabs as the web view last sent them. A car that started Psysonic itself gets them
   * before the web view is there: the car keeps the tabs it got first, and a single "open
   * on phone" row in their place never turned into tabs (car test 21.10.).
   */
  fun cachedCarTabsJson(): String? = appContext
    ?.getSharedPreferences(CAR_PREFS, Context.MODE_PRIVATE)
    ?.getString(CAR_TABS_KEY, null)

  /**
   * Covers for a car list are decoded off the main thread: a list holds up to 200 of them
   * (about 50 MB of decoding), which froze the app and the car's list on the main thread.
   * `reply` runs on the main thread.
   */
  private val carIconThread = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
    Thread(r, "psysonic-car-icons").apply { isDaemon = true }
  }

  fun carItemsAsync(json: String, reply: (List<MediaBrowserCompat.MediaItem>) -> Unit) {
    carIconThread.execute {
      val items = runCatching { carItems(json) }.getOrDefault(emptyList())
      main.post { reply(items) }
    }
  }

  /**
   * The list behind `node` from the copy the app left, or for the tabs from the last run; null
   * when there is neither. Reading the copy takes a moment too, so it happens off the main
   * thread like the covers; `reply` runs on the main thread.
   */
  fun copiedCarItems(ctx: Context?, node: String, reply: (List<MediaBrowserCompat.MediaItem>?) -> Unit) {
    carIconThread.execute {
      val items = runCatching {
        ctx?.let { PsysonicCarSnapshot.list(it, node) }?.let(::carItems)?.let { it + copyHint(ctx, node) }
          ?: (if (node == PsysonicAutoService.ROOT) cachedCarTabsJson() else null)
            ?.let(::carItems)?.takeIf { it.isNotEmpty() }
      }.getOrNull()
      main.post { reply(items) }
    }
  }

  /**
   * The copy holds no artists, albums and genres: a row in the library says so while the app
   * is closed. With the app open (the copy only stands in for a slow answer) it would be wrong.
   */
  private fun copyHint(ctx: Context, node: String): List<MediaBrowserCompat.MediaItem> {
    if (node != CAR_LIBRARY_NODE || webReady()) return emptyList()
    val hint = PsysonicCarSnapshot.hint(ctx) ?: return emptyList()
    val description = MediaDescriptionCompat.Builder()
      .setMediaId(PsysonicAutoService.OPEN_ON_PHONE)
      .setTitle(hint.optString("title"))
      .setSubtitle(hint.optString("subtitle"))
      .build()
    return listOf(MediaBrowserCompat.MediaItem(description, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE))
  }

  /** The library tab's node (`carplayContent.ts`). */
  private const val CAR_LIBRARY_NODE = "library"

  private fun carListResult(id: Int, json: String) {
    val (node, reply) = carRequests.remove(id) ?: run {
      lateCarRequests.remove(id)?.let { late ->
        val now = SystemClock.elapsedRealtime()
        if (lateRefreshedAt[late]?.let { now - it > 60_000 } != false) {
          android.util.Log.i("PsysonicAuto", "list $late: late answer, asking the car to reload")
          lateRefreshedAt[late] = now
          PsysonicAutoService.listsChanged(listOf(late))
        }
      }
      return
    }
    // The web view could not load the list: the copy's goes first, if it has rows.
    if (JSONObject(json).optBoolean("failed")) {
      copiedCarItems(appContext, node) { copied ->
        if (copied.isNullOrEmpty()) carItemsAsync(json, reply) else reply(copied)
      }
      return
    }
    carItemsAsync(json) { items ->
      if (node == PsysonicAutoService.ROOT && items.isNotEmpty()) {
        appContext?.getSharedPreferences(CAR_PREFS, Context.MODE_PRIVATE)
          ?.edit()?.putString(CAR_TABS_KEY, json)?.apply()
      }
      reply(items)
    }
  }

  private const val CAR_PREFS = "psysonic_car"
  private const val CAR_TABS_KEY = "tabs"

  fun carItems(json: String): List<MediaBrowserCompat.MediaItem> {
    val items = ArrayList<MediaBrowserCompat.MediaItem>()
    val sections = JSONObject(json).optJSONArray("sections")
    for (s in 0 until (sections?.length() ?: 0)) {
      val section = sections!!.getJSONObject(s)
      val header = section.optString("header").ifEmpty { null }
      val grid = section.optBoolean("grid")
      val rows = section.optJSONArray("items") ?: continue
      for (r in 0 until rows.length()) {
        val row = rows.getJSONObject(r)
        val description = MediaDescriptionCompat.Builder()
          .setMediaId(row.getString("node"))
          .setTitle(row.optString("title"))
          .setSubtitle(row.optString("subtitle").ifEmpty { null })
        val image = row.optString("image").ifEmpty { null }?.let { path -> carIcon(path) }
          ?: if (grid) moreIcon() else null
        image?.let(description::setIconBitmap)
        val extras = android.os.Bundle()
        header?.let { extras.putString(GROUP_TITLE, it) }
        if (grid) extras.putInt(SINGLE_ITEM_STYLE, STYLE_GRID)
        if (!extras.isEmpty) description.setExtras(extras)
        val flags = if (row.optBoolean("browse")) {
          MediaBrowserCompat.MediaItem.FLAG_BROWSABLE
        } else {
          MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        }
        items += MediaBrowserCompat.MediaItem(description.build(), flags)
      }
    }
    return items
  }

  /** Android Auto groups rows under this header (`MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE`). */
  private const val GROUP_TITLE = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"

  /** Per-row style (`MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM`): the Start tab's cover rows as a grid. */
  private const val SINGLE_ITEM_STYLE = "android.media.browse.CONTENT_STYLE_SINGLE_ITEM_HINT"
  private const val STYLE_GRID = 2

  /** The "show all" tile of a cover row; a tile without a picture shows a warning sign. */
  private fun moreIcon(): Bitmap? = appContext?.let { ctx ->
    runCatching { ContextCompat.getDrawable(ctx, R.drawable.ic_car_more)?.toBitmap(192, 192) }.getOrNull()
  }

  /** A cover from the app's cache, at most `CAR_ICON_PX` wide for a car list row. */
  private fun carIcon(path: String): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= CAR_ICON_PX) sample *= 2
    // Sampling halves only: what it leaves (up to twice the size) is scaled down the rest.
    val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
      ?: return@runCatching null
    if (decoded.width <= CAR_ICON_PX) return@runCatching decoded
    val height = (decoded.height * CAR_ICON_PX.toFloat() / decoded.width).toInt().coerceAtLeast(1)
    Bitmap.createScaledBitmap(decoded, CAR_ICON_PX, height, true).also { if (it !== decoded) decoded.recycle() }
  }.getOrNull()

  private const val CAR_ICON_PX = 256

  /**
   * The activity went to the background (screen off, another app). Wry pauses the web view
   * with it, which stops the page's timers: the queue would stop at the end of a track that
   * is not chained gapless. While music plays the web view stays running; paused, it rests.
   */
  fun onActivityPaused() {
    activityPaused = true
    if (keepWebAwake()) webView?.onResume()
  }

  private fun windowShown(shown: Boolean) {
    windowHidden = !shown
    if (windowHidden) main.post { applyWebAwake() }
  }

  /** Android 13 and older: the window leaves the screen when the activity stops. */
  fun onActivityStopped() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) windowShown(false)
  }

  fun onActivityStarted() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) windowShown(true)
  }

  /**
   * In the background the page is hidden twice over: wry pauses the web view with the
   * activity, and its window goes off screen when the activity stops. Chromium freezes a
   * hidden page; timers, server requests and Rust's answers then wait until the app is opened
   * again (S22 16.11.: frozen about 40 s after the screen went off, while music played; the
   * Android Auto lists stayed empty). While the app has work to do (music, the car, a
   * download) both are undone; otherwise the page rests.
   */
  private fun applyWebAwake() {
    if (!activityPaused) return
    val view = webView ?: return
    if (keepWebAwake()) {
      view.onResume()
      if (windowHidden) view.dispatchWindowVisibilityChanged(View.VISIBLE)
    } else {
      view.onPause()
      if (windowHidden) view.dispatchWindowVisibilityChanged(View.GONE)
    }
  }

  /**
   * Android Auto is there and reads the lists (`PsysonicRules.CarPresence`). The phone shows the car screen,
   * so Psysonic sits in the background with its web view paused, and a list that needs the
   * page's timers (an album, a playlist) would never answer. While the car is there the web
   * view stays running, as it does while music plays.
   */
  @Volatile private var carConnected = false

  private val car = PsysonicRules.CarPresence()
  /** Android's own word on the car. Watched from the first car on, for as long as the process lives. */
  private var carConnection: CarConnection? = null

  /** The car started or stopped reading the lists (PsysonicAutoService). */
  fun onCarBrowsing(ctx: Context, browsing: Boolean) {
    main.post {
      car.browsing = browsing
      if (carConnection == null) {
        carConnection = CarConnection(ctx.applicationContext).also {
          it.type.observeForever { type ->
            car.onType(type)
            updateCarConnected()
          }
        }
      }
      updateCarConnected()
    }
  }

  private fun updateCarConnected() {
    if (car.connected == carConnected) return
    carConnected = car.connected
    android.util.Log.i("PsysonicAuto", "car ${if (carConnected) "connected" else "gone"}")
    // The car has its own EQ: the web view keeps ours out while it is there (androidCarEq.ts).
    webView?.evaluateJavascript(
      "window.__psyCarConnected && window.__psyCarConnected($carConnected)",
      null,
    )
    refreshPlaybackState()
    applyWebAwake()
  }

  private fun keepWebAwake() = playing || carConnected || downloading

  // ── Android Auto player buttons: shuffle, repeat, favourite and the infinite queue, as
  // custom actions. Only while a car is connected, so the phone's media notification keeps
  // its usual buttons. The web view reports their state (`setCarState`, androidAuto.ts).
  private var carShuffle = false
  private var carRepeat = "off"
  private var carStarred = false
  private var carInfinite = false

  private fun setCarState(json: String) {
    val o = JSONObject(json)
    carShuffle = o.optBoolean("shuffle")
    carRepeat = o.optString("repeat").ifEmpty { "off" }
    carStarred = o.optBoolean("starred")
    carInfinite = o.optBoolean("infinite")
    if (carConnected) refreshPlaybackState()
  }

  private fun carAction(ctx: Context, id: String, name: Int, icon: Int) =
    PlaybackStateCompat.CustomAction.Builder(id, ctx.getString(name), icon).build()

  private fun playbackState(state: Int, positionMs: Long, speed: Float, updatedAt: Long): PlaybackStateCompat {
    val builder = PlaybackStateCompat.Builder().setActions(ACTIONS).setState(state, positionMs, speed, updatedAt)
    if (state == PlaybackStateCompat.STATE_ERROR) {
      builder.setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR, errorText)
    }
    val ctx = appContext
    // The app's own buttons; the car player (app closed) has none of their state.
    if (carConnected && ctx != null && webReady()) {
      builder.addCustomAction(carAction(ctx, "shuffle", R.string.car_shuffle,
        if (carShuffle) R.drawable.ic_car_shuffle_on else R.drawable.ic_car_shuffle_off))
      builder.addCustomAction(carAction(ctx, "repeat", R.string.car_repeat, when (carRepeat) {
        "all" -> R.drawable.ic_car_repeat_all
        "one" -> R.drawable.ic_car_repeat_one
        else -> R.drawable.ic_car_repeat_off
      }))
      builder.addCustomAction(carAction(ctx, "star", R.string.car_favorite,
        if (carStarred) R.drawable.ic_car_heart_filled else R.drawable.ic_car_heart))
      builder.addCustomAction(carAction(ctx, "infinite", R.string.car_infinite,
        if (carInfinite) R.drawable.ic_car_infinite_on else R.drawable.ic_car_infinite_off))
    }
    return builder.build()
  }

  /** Same play state and position, buttons redrawn. */
  private fun refreshPlaybackState() {
    val s = session ?: return
    val current = s.controller.playbackState ?: return
    s.setPlaybackState(
      playbackState(current.state, current.position, current.playbackSpeed, current.lastPositionUpdateTime),
    )
  }

  fun onActivityResumed() {
    activityPaused = false
    if (outputsWatched) outputChanged()
    // Back from the notification permission prompt: a notification posted before the grant
    // stays hidden until it is posted again.
    appContext?.let { if (downloading) PsysonicDownloadService.refresh(it) }
  }

  /**
   * Android 13+ shows an app's notifications only once the user allowed them, and nothing
   * else in the app asks for that since the music alarm is off (alarmAvailability.ts): a
   * library download ran without its progress notification (Honor, 29.10.). Asked when such
   * a download starts. The media notification does not need it.
   */
  private fun askForNotifications(ctx: Context) {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return
    if (ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) ==
      android.content.pm.PackageManager.PERMISSION_GRANTED
    ) return
    activity?.get()?.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST)
  }

  private const val NOTIFICATION_REQUEST = 43

  /**
   * Android Auto starts playback as it connects ("start music automatically"), before a
   * Psysonic it launched itself has a web view: the press was lost and the restored song sat
   * paused while the car waited for sound (car test 21.10.). It is played once the page is up.
   */
  private var playWhenReady = false

  /** A button from the lock screen, notification or a headset: hand it to the web view. */
  /**
   * Android TV build only (`TvMedia`): there the native TV screens play, not the web view, so
   * the session's buttons go to them. Null on phones and in the car, where nothing changes.
   */
  @Volatile
  var nativeCommands: ((String, Double) -> Unit)? = null

  fun command(name: String, seconds: Double = 0.0) {
    android.util.Log.i("PsysonicMedia", "command $name (web ready: ${webReady()})")
    nativeCommands?.let { handler ->
      main.post { handler(name, seconds) }
      return
    }
    main.post {
      val ctx = appContext
      // The car player plays (the app is closed, or still starting up): the buttons are its.
      if (ctx != null && PsysonicCarPlayer.active) {
        PsysonicCarPlayer.command(ctx, name, seconds)
        return@post
      }
      PsysonicCarPlayer.commandWhileHeld(name)
      if (!webReady()) {
        // The app is closed: the car player plays the copy the app left, if there is one.
        if (ctx != null && name == "play" && PsysonicCarSnapshot.resume(ctx) != null) {
          PsysonicCarPlayer.command(ctx, name, seconds)
          return@post
        }
        playWhenReady = name == "play" || (playWhenReady && name != "pause" && name != "stop")
        return@post
      }
      webView?.evaluateJavascript(
        "window.__psyAndroidMediaCommand && window.__psyAndroidMediaCommand('$name', $seconds)",
        null,
      )
    }
  }

  private fun ensureSession(ctx: Context): MediaSessionCompat =
    session ?: MediaSessionCompat(ctx, "Psysonic").also { s ->
      s.setCallback(object : MediaSessionCompat.Callback() {
        override fun onPlay() = command("play")
        override fun onPause() = command("pause")
        override fun onSkipToNext() = command("next")
        override fun onSkipToPrevious() = command("prev")
        override fun onStop() = command("pause")
        override fun onSeekTo(pos: Long) = command("seek", pos / 1000.0)
        // Android Auto's own buttons (shuffle, repeat, favourite, infinite queue).
        override fun onCustomAction(action: String?, extras: android.os.Bundle?) {
          action?.let { js("window.__psyAutoCommand && window.__psyAutoCommand(${JSONObject.quote(it)})") }
        }
        // Android Auto: a list row, or "Play … on Psysonic" by voice.
        override fun onPlayFromMediaId(mediaId: String?, extras: android.os.Bundle?) {
          val inApp = {
            // The app is up and plays the row itself; the car player gives way.
            PsysonicCarPlayer.stop()
            js("window.__psyAutoPlay && window.__psyAutoPlay(${JSONObject.quote(mediaId ?: "")})")
          }
          when {
            mediaId == null -> {}
            mediaId == PsysonicAutoService.OPEN_ON_PHONE -> command("play")
            webReady() -> inApp()
            PsysonicRules.carResumeNode(mediaId) -> PsysonicCarPlayer.resume(ctx)
            else -> playFromLibrary(ctx, { PsysonicCarLibrary.play(ctx, mediaId) }, inApp) {
              if (!PsysonicCarPlayer.playNode(ctx, mediaId)) android.util.Log.w("PsysonicAuto", "nothing to play")
            }
          }
        }
        // "Play … on Psysonic": the spoken text, plus what the assistant made of it (a song,
        // album, artist or playlist and its fields), handed on like a Siri request.
        override fun onPlayFromSearch(query: String?, extras: android.os.Bundle?) {
          val request = JSONObject()
            .put("query", query ?: "")
            .put("focus", extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS) ?: "")
            .put("title", extras?.getString(MediaStore.EXTRA_MEDIA_TITLE) ?: "")
            .put("artist", extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST) ?: "")
            .put("album", extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM) ?: "")
            .put("playlist", extras?.getString(MediaStore.EXTRA_MEDIA_PLAYLIST) ?: "")
          val inApp = {
            PsysonicCarPlayer.stop()
            js("window.__psyAutoSearch && window.__psyAutoSearch($request)")
          }
          if (webReady()) return inApp()
          val wantsPlaylist = request.optString("focus") == MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE
          // The core adds to its copy: this one goes to the web view if the app opens meanwhile.
          val asked = JSONObject(request.toString())
          playFromLibrary(ctx, { PsysonicCarLibrary.search(ctx, asked, wantsPlaylist) }, inApp) {
            PsysonicCarPlayer.search(ctx, query, extras)
          }
        }
      })
      // Android Auto only offers the app once the session states what it can do.
      s.setPlaybackState(
        PlaybackStateCompat.Builder().setActions(ACTIONS)
          .setState(PlaybackStateCompat.STATE_NONE, 0, 0f).build(),
      )
      s.isActive = true
      session = s
    }

  private const val ACTIONS =
    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
      PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
      PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_SEEK_TO or
      PlaybackStateCompat.ACTION_STOP or PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or
      PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH

  private fun js(script: String) {
    main.post { webView?.evaluateJavascript(script, null) }
  }

  /** What the car player (app closed) plays, shown as the web view's songs are. */
  fun showNative(title: String, artist: String, album: String, durationSecs: Double, coverPath: String) {
    setMetadata(
      JSONObject().put("title", title).put("artist", artist).put("album", album)
        .put("durationSecs", durationSecs).put("coverPath", coverPath).toString(),
    )
  }

  /** `buffering`: playback is wanted, but no sound comes out yet. */
  fun reportNative(isPlaying: Boolean, positionMs: Long, buffering: Boolean = false) =
    setPlayback(isPlaying, positionMs, buffering)

  /** The song the web view reported while the car player had the session. */
  private var heldBackMetadata: String? = null

  private fun webMetadata(json: String) {
    heldBackMetadata = if (PsysonicCarPlayer.active) json else null
    if (heldBackMetadata == null) setMetadata(json)
  }

  // ── A song that cannot be played, said on the car's screen: the driver does not see the app's
  // own message on the phone.
  private var errorText = ""
  private const val ERROR_SHOWN_MS = 8_000L

  /** Back to the paused song, whose Play button the message covers. */
  private val endError = Runnable {
    val s = session ?: return@Runnable
    val current = s.controller.playbackState ?: return@Runnable
    if (current.state != PlaybackStateCompat.STATE_ERROR) return@Runnable
    s.setPlaybackState(
      playbackState(PlaybackStateCompat.STATE_PAUSED, current.position, 0f, SystemClock.elapsedRealtime()),
    )
  }

  fun showError(message: String) {
    val s = session ?: return
    if (!carConnected || message.isEmpty()) return
    errorText = message
    val position = s.controller.playbackState?.position ?: 0
    s.setPlaybackState(playbackState(PlaybackStateCompat.STATE_ERROR, position, 0f, SystemClock.elapsedRealtime()))
    main.removeCallbacks(endError)
    main.postDelayed(endError, ERROR_SHOWN_MS)
  }

  private fun webPlayback(isPlaying: Boolean, positionMs: Long, buffering: Boolean) {
    when (PsysonicRules.webReport(PsysonicCarPlayer.active, isPlaying)) {
      PsysonicRules.WebReport.Ignore -> return
      PsysonicRules.WebReport.StopCarPlayer -> PsysonicCarPlayer.stop()
      PsysonicRules.WebReport.Accept -> {}
    }
    heldBackMetadata?.let(::setMetadata)
    heldBackMetadata = null
    setPlayback(isPlaying, positionMs, buffering)
  }

  /** The TV's native radio: a station plays through the web view's audio element. */
  fun radioNative(on: Boolean) = setRadio(on)

  /** The album `cover` belongs to. */
  private var shownAlbum: String? = null

  private fun setMetadata(json: String) {
    val ctx = appContext ?: return
    val o = JSONObject(json)
    title = o.optString("title").ifEmpty { null }
    artist = o.optString("artist").ifEmpty { null }
    val album = o.optString("album").ifEmpty { null }
    val durationMs = (o.optDouble("durationSecs", 0.0) * 1000).toLong()
    // Only covers from the app's own cache: remote cover URLs carry the server login.
    val coverPath = o.optString("coverPath")
    if (!PsysonicRules.keepCover(coverPath, album, shownAlbum)) {
      cover = coverPath.ifEmpty { null }?.let { path ->
        runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
      }
    }
    shownAlbum = album
    val meta = MediaMetadataCompat.Builder()
      .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
      .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
      .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, album)
    if (durationMs > 0) meta.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs)
    cover?.let { meta.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) }
    ensureSession(ctx).setMetadata(meta.build())
    if (playing || PsysonicMediaService.running) PsysonicMediaService.refresh(ctx)
  }

  private fun setPlayback(isPlaying: Boolean, positionMs: Long, buffering: Boolean = false) {
    val ctx = appContext ?: return
    val s = ensureSession(ctx)
    val state = when (PsysonicRules.sound(wanted = isPlaying, heard = !buffering)) {
      PsysonicRules.Sound.Playing -> PlaybackStateCompat.STATE_PLAYING
      PsysonicRules.Sound.Buffering -> PlaybackStateCompat.STATE_BUFFERING
      PsysonicRules.Sound.Paused -> PlaybackStateCompat.STATE_PAUSED
    }
    val speed = if (state == PlaybackStateCompat.STATE_PLAYING) 1f else 0f
    s.setPlaybackState(
      playbackState(state, positionMs.coerceAtLeast(0), speed, SystemClock.elapsedRealtime()),
    )
    if (isPlaying == playing && PsysonicMediaService.running) return
    playing = isPlaying
    applyWebAwake()
    if (isPlaying) {
      main.removeCallbacks(releaseAfterPause)
      // The route can change without a device coming or going (another connected output
      // picked in the system panel); the EQ per device asks again when music starts.
      outputChanged()
      if (!radio) requestFocus(ctx)
      registerNoisy(ctx)
      acquireWakeLock(ctx)
      // Android refuses a foreground start from the background unless the user just acted
      // (e.g. a resume by headset long after the service was released); play on without it.
      runCatching {
        ContextCompat.startForegroundService(ctx, Intent(ctx, PsysonicMediaService::class.java))
      }.onFailure { android.util.Log.w("PsysonicMedia", "foreground service refused: ${it.javaClass.simpleName}") }
    } else {
      unregisterNoisy(ctx)
      releaseWakeLock()
      if (PsysonicMediaService.running) PsysonicMediaService.refresh(ctx)
      main.removeCallbacks(releaseAfterPause)
      main.postDelayed(releaseAfterPause, RELEASE_AFTER_PAUSE_MS)
    }
  }

  /**
   * Radio plays through the web view's audio element, and Chromium asks for audio focus for
   * it on its own, which takes focus from this session; answering that with a pause stopped
   * every station right after it started (car test 21.10.). While radio plays, Chromium owns
   * focus and pauses the element itself for calls; this session neither asks nor reacts.
   */
  private var radio = false
  private const val FOCUS_LOSS_GRACE_MS = 800L

  private fun setRadio(isRadio: Boolean) {
    val wasRadio = radio
    radio = isRadio
    // A song plays where a station was meant to start (or did play): it needs focus of its
    // own, which `setPlayback` skipped while the radio flag was up.
    if (wasRadio && !isRadio && playing) appContext?.let(::requestFocus)
  }

  /** A loss waiting out the grace below; focus coming back in time cancels it. */
  private var pendingFocusLoss: Runnable? = null

  private fun cancelFocusLoss() {
    pendingFocusLoss?.let(main::removeCallbacks)
    pendingFocusLoss = null
  }

  // The radio's own focus request can race the web view's report that a station is starting,
  // so a loss waits a moment and is dropped if it was the radio, or if focus came back by then
  // (a short sound); otherwise music stayed paused after a beep.
  private fun loseFocus(transient: Boolean) {
    cancelFocusLoss()
    val loss = Runnable {
      pendingFocusLoss = null
      if (radio) return@Runnable
      resumeOnFocusGain = PsysonicRules.resumeAfterLoss(transient, playing)
      if (playing) command("pause")
    }
    pendingFocusLoss = loss
    main.postDelayed(loss, FOCUS_LOSS_GRACE_MS)
  }

  // ── Audio focus: a call or another player takes the speaker → pause (and resume after a call).
  private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
    if (radio) return@OnAudioFocusChangeListener
    when (change) {
      AudioManager.AUDIOFOCUS_LOSS -> loseFocus(transient = false)
      AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> loseFocus(transient = true)
      AudioManager.AUDIOFOCUS_GAIN -> {
        duck(false)
        if (pendingFocusLoss != null) {
          cancelFocusLoss()
        } else if (resumeOnFocusGain && !playing) {
          command("play")
        }
        resumeOnFocusGain = false
      }
      // A navigation prompt or a notification speaks over the music. Android ducks AudioTrack
      // players itself (the car player's ExoPlayer) but never AAudio ones, and the web view's
      // engine plays through AAudio (`PlaybackActivityMonitor.UNDUCKABLE_PLAYER_TYPES`): the
      // music stayed as loud as before under every prompt (car test 21.11.). So it ducks itself.
      AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> duck(true)
    }
  }

  private const val DUCK_GAIN = 0.25

  /** Lowers (or restores) the web view engine's output; the car player is ducked by Android. */
  private fun duck(on: Boolean) {
    if (PsysonicCarPlayer.active) return
    js("window.__psyAndroidDuck && window.__psyAndroidDuck(${if (on) DUCK_GAIN else 1.0})")
  }

  private fun requestFocus(ctx: Context) {
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
      .setAudioAttributes(
        AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_MEDIA)
          .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
          .build(),
      )
      .setOnAudioFocusChangeListener(focusListener, main)
      // During a call the request is answered later instead of refused; the music then waits.
      .setAcceptsDelayedFocusGain(true)
      .build().also { focusRequest = it }
    val answer = PsysonicRules.focusAnswer(
      am.requestAudioFocus(req),
      granted = AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
      delayed = AudioManager.AUDIOFOCUS_REQUEST_DELAYED,
    )
    when (answer) {
      PsysonicRules.FocusAnswer.Play -> {}
      // Granted once the call ends (AUDIOFOCUS_GAIN): pause until then, then play on.
      PsysonicRules.FocusAnswer.WaitForCall -> {
        resumeOnFocusGain = true
        command("pause")
      }
      // Refused: played anyway, the music ran over a call.
      PsysonicRules.FocusAnswer.Pause -> command("pause")
    }
  }

  /** Gives focus back once the service is released (a pause long past). */
  private fun abandonFocus(ctx: Context) {
    val req = focusRequest ?: return
    (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(req)
  }

  // ── Headphones unplugged / Bluetooth gone → pause, like every music app.
  private val noisyReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) command("pause")
    }
  }

  private fun registerNoisy(ctx: Context) {
    if (noisyRegistered) return
    ContextCompat.registerReceiver(
      ctx, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    noisyRegistered = true
  }

  private fun unregisterNoisy(ctx: Context) {
    if (!noisyRegistered) return
    runCatching { ctx.unregisterReceiver(noisyReceiver) }
    noisyRegistered = false
  }

  // ── Keep the CPU up between tracks (the next one loads over the network).
  private fun acquireWakeLock(ctx: Context) {
    val lock = wakeLock ?: (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
      .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Psysonic:playback")
      .also { it.setReferenceCounted(false); wakeLock = it }
    if (!lock.isHeld) lock.acquire()
  }

  private fun releaseWakeLock() {
    wakeLock?.let { if (it.isHeld) it.release() }
  }

  /** The download's foreground time ran out: it goes on as a background app, without the lock. */
  fun releaseDownloadLock() {
    downloadLock?.let { if (it.isHeld) it.release() }
  }

  private fun setBackgroundWork(active: Boolean, title: String, text: String) {
    val ctx = appContext ?: return
    downloadTitle = title
    downloadText = text
    if (active == downloading) {
      PsysonicDownloadService.refresh(ctx)
      return
    }
    downloading = active
    applyWebAwake()
    if (active) {
      val lock = downloadLock ?: (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Psysonic:download")
        .also { it.setReferenceCounted(false); downloadLock = it }
      if (!lock.isHeld) lock.acquire()
      // Refused from the background (e.g. a pass after a library sync with the app hidden);
      // the download then runs as a background app until the app is in front again.
      runCatching {
        ContextCompat.startForegroundService(ctx, Intent(ctx, PsysonicDownloadService::class.java))
      }
      if (!activityPaused) askForNotifications(ctx)
    } else {
      downloadLock?.let { if (it.isHeld) it.release() }
      PsysonicDownloadService.stop()
    }
  }

  /**
   * One handover of the car player's queue: either the main thread starts it, or the waiting
   * web view gives up first, never both.
   */
  private class HandoverClaim {
    private val state = java.util.concurrent.atomic.AtomicInteger(PENDING)

    fun start() = state.compareAndSet(PENDING, STARTED)

    fun abandon() = state.compareAndSet(PENDING, ABANDONED)

    private companion object {
      const val PENDING = 0
      const val STARTED = 1
      const val ABANDONED = 2
    }
  }

  /** Called from the web view's JavaScript thread; everything else runs on the main thread. */
  private object JsBridge {
    @JavascriptInterface
    fun setMetadata(json: String) {
      main.post { runCatching { PsysonicMedia.webMetadata(json) } }
    }

    @JavascriptInterface
    fun setPlayback(isPlaying: Boolean, positionSecs: Double, buffering: Boolean) {
      main.post { runCatching { PsysonicMedia.webPlayback(isPlaying, (positionSecs * 1000).toLong(), buffering) } }
    }

    /** A song that cannot be played; `message` is shown in the car. */
    @JavascriptInterface
    fun setPlaybackError(message: String) {
      main.post { runCatching { PsysonicMedia.showError(message) } }
    }

    @JavascriptInterface
    fun carListsReady() {
      main.post { PsysonicMedia.setCarListsReady() }
    }

    @JavascriptInterface
    fun carListsChanged(nodesJson: String) {
      main.post {
        runCatching {
          val nodes = org.json.JSONArray(nodesJson)
          PsysonicAutoService.listsChanged((0 until nodes.length()).map(nodes::getString))
        }
      }
    }

    @JavascriptInterface
    fun setBackgroundWork(active: Boolean, title: String, text: String) {
      main.post { runCatching { PsysonicMedia.setBackgroundWork(active, title, text) } }
    }

    @JavascriptInterface
    fun setKeepScreenOn(keepOn: Boolean) {
      main.post { PsysonicMedia.setKeepScreenOn(keepOn) }
    }

    /** The output media plays on now, as JSON (asked once when the web view starts). */
    @JavascriptInterface
    fun currentOutput(): String = PsysonicMedia.currentOutput()

    /** Android Auto is connected right now (asked once when the web view starts). */
    @JavascriptInterface
    fun isCarConnected(): Boolean = carConnected

    @JavascriptInterface
    fun setRadio(radio: Boolean) {
      main.post { PsysonicMedia.setRadio(radio) }
    }

    @JavascriptInterface
    fun setCarState(json: String) {
      main.post { runCatching { PsysonicMedia.setCarState(json) } }
    }

    /** The copy of the car's lists for a car start with the app closed (androidAutoSnapshot.ts). */
    @JavascriptInterface
    fun saveCarSnapshot(json: String) {
      appContext?.let { PsysonicCarSnapshot.saveSnapshot(it, json) }
    }

    @JavascriptInterface
    fun saveCarResume(json: String) {
      appContext?.let { PsysonicCarSnapshot.saveResume(it, json) }
    }

    /** What the car's service reads the library and plays with (androidAutoAccess.ts). */
    @JavascriptInterface
    fun saveCarAccess(json: String) {
      appContext?.let { PsysonicCarSnapshot.saveAccess(it, json) }
    }

    @JavascriptInterface
    fun saveCarFiles(json: String) {
      appContext?.let { PsysonicCarSnapshot.saveDownloads(it, json) }
    }

    /** Another login: the copy of the old one's lists goes (androidAutoCopy.ts). */
    @JavascriptInterface
    fun clearCarCopy() {
      appContext?.let(PsysonicCarSnapshot::clear)
    }

    /** The app plays what it took over (`taken`), or it did not get it going. */
    @JavascriptInterface
    fun finishCarHandover(taken: Boolean) {
      main.post { runCatching { PsysonicCarPlayer.finishHandover(taken) } }
    }

    /** The app is up: it takes the car player's queue (`PsysonicCarPlayer.handover`), or ''. */
    @JavascriptInterface
    fun takeCarPlayer(): String {
      val result = java.util.concurrent.atomic.AtomicReference("")
      val done = java.util.concurrent.CountDownLatch(1)
      val handover = HandoverClaim()
      // The player lives on the main thread; this call comes on the web view's own.
      main.post {
        if (handover.start()) {
          runCatching { PsysonicCarPlayer.handover(appContext)?.let(result::set) }
        }
        done.countDown()
      }
      // A busy main thread: the car player plays on rather than hand its queue to a caller
      // that stopped waiting (the queue and the songs to scrobble were lost that way).
      if (!done.await(2, java.util.concurrent.TimeUnit.SECONDS) && handover.abandon()) {
        android.util.Log.w("PsysonicAuto", "car player handover timed out; the car player plays on")
        return ""
      }
      done.await()
      if (result.get().isNotEmpty()) android.util.Log.i("PsysonicAuto", "car player hands its queue to the app")
      return result.get()
    }

    @JavascriptInterface
    fun carListResult(id: Int, json: String) {
      main.post { runCatching { PsysonicMedia.carListResult(id, json) } }
    }
  }
}
