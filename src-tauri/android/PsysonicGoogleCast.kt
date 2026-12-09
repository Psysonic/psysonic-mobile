package dev.psysonic.player

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.fragment.app.FragmentActivity
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.common.images.WebImage
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

object PsysonicGoogleCast {
    private const val TAG = "PsysonicGoogleCast"
    private const val JS_INTERFACE = "PsysonicGoogleCast"
    private const val JS_EVENT = "psysonic:google-cast"

    private var activity: FragmentActivity? = null
    private var webView: WebView? = null
    private var castContext: CastContext? = null
    private var sessionManager: SessionManager? = null
    private var scanning = false
    private var discovering = false
    private val castExecutor by lazy { Executors.newSingleThreadExecutor() }
    /** Error code for the UI: connect_failed, receiver_gone or unavailable. */
    private var failure: String? = null

    private var router: MediaRouter? = null
    private val discovery = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
            selectAgain()
            publishState()
        }
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = publishState()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) {
            selectAgain()
            publishState()
        }
    }

    // Discovery can expose a session route alongside the original route with a new ID.
    // Include the friendly name so a speaker group hosted on the same address stays distinct.
    private fun receiverKey(device: CastDevice): String {
        val address = device.inetAddress?.hostAddress ?: return device.deviceId
        return "$address/${device.friendlyName}"
    }

    private fun receiverId(route: MediaRouter.RouteInfo) =
        CastDevice.getFromBundle(route.extras)?.let(::receiverKey)

    private fun routes() = router?.routes.orEmpty().filter {
        it.isEnabled && !it.isDefault && !receiverId(it).isNullOrBlank()
    }.distinctBy { receiverId(it) }

    private var nextRouteId: String? = null

    // Right after a route is selected, the Cast provider can drop it from its list for about
    // 200 ms; MediaRouter then falls back to the device's own route and the starting session
    // ends. The requested receiver is selected again once it is listed (CastReselect).
    private val reselect = CastReselect()
    private val reselectHandler = Handler(Looper.getMainLooper())
    private val reselectTimeout = Runnable {
        if (reselect.expired(SystemClock.uptimeMillis())) {
            failure = "connect_failed"
            publishState()
        }
    }

    private fun selectAgain() {
        val id = reselect.next(routes().mapNotNull(::receiverId), SystemClock.uptimeMillis()) ?: return
        val route = routes().find { receiverId(it) == id } ?: return
        Log.i(TAG, "Cast receiver dropped while connecting; selecting it again")
        route.select()
    }

    /** The session for the requested receiver ended before it connected. */
    private fun connectionLost(): Boolean {
        if (!reselect.lost(SystemClock.uptimeMillis())) return false
        reselectHandler.removeCallbacks(reselectTimeout)
        reselectHandler.postDelayed(reselectTimeout, reselect.giveUpAfterMs)
        selectAgain()
        return true
    }

    private fun clearReselect() {
        reselect.clear()
        reselectHandler.removeCallbacks(reselectTimeout)
    }

    @JavascriptInterface
    fun select(id: String) {
        activity?.runOnUiThread {
            val route = routes().find { receiverId(it) == id } ?: return@runOnUiThread
            val manager = sessionManager ?: return@runOnUiThread
            val session = manager.currentCastSession
            if (session?.castDevice?.let(::receiverKey) == id) return@runOnUiThread
            failure = null
            clearReselect()
            reselect.requested(id, SystemClock.uptimeMillis())
            if (session != null) {
                nextRouteId = id
                manager.endCurrentSession(true)
            } else {
                route.select()
            }
        }
    }

    private var observedClient: com.google.android.gms.cast.framework.media.RemoteMediaClient? = null
    private var lastMedia: MediaInfo? = null
    private var acknowledgedContent: String? = null
    private val mediaChanges = object : com.google.android.gms.cast.framework.media.RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            publishState()
            observedClient?.let(::drainSeek)
        }
    }
    private val seekHandler = Handler(Looper.getMainLooper())
    private var seekReadyAt = 0L
    private var trackSeekReadyAt = 0L
    private val flushSeek = Runnable { observedClient?.let(::drainSeek) }
    private var seekGeneration = 0
    private var seeking = false
    private var pendingSeek: Long? = null
    private var seekRequest = 0
    private var reloadForSeek = false

    private fun resetSeek() {
        seekHandler.removeCallbacks(flushSeek)
        seekReadyAt = 0L
        trackSeekReadyAt = 0L
        seekGeneration++
        reloadForSeek = false
        seeking = false
        pendingSeek = null
    }

    private fun seekDuration(client: com.google.android.gms.cast.framework.media.RemoteMediaClient): Long {
        val media = lastMedia ?: return 0L
        if (!client.hasMediaSession() || client.mediaInfo?.contentId != media.contentId) return 0L
        val playerState = client.mediaStatus?.playerState
        if (playerState != MediaStatus.PLAYER_STATE_PLAYING && playerState != MediaStatus.PLAYER_STATE_PAUSED) return 0L
        return client.streamDuration.takeIf { it > 0 } ?: media.streamDuration
    }

    private fun canSeek(client: com.google.android.gms.cast.framework.media.RemoteMediaClient): Boolean {
        if (seekDuration(client) <= 0L) return false
        val now = SystemClock.uptimeMillis()
        if (trackSeekReadyAt == 0L) {
            trackSeekReadyAt = now + 1500L
            val generation = seekGeneration
            seekHandler.postDelayed({
                if (generation == seekGeneration) {
                    publishState()
                    drainSeek(client)
                }
            }, 1500L)
        }
        return now >= trackSeekReadyAt
    }

    private fun seekDebug(message: String) {
        val view = webView ?: return
        val detail = JSONObject.quote(message)
        view.post {
            view.evaluateJavascript("window.dispatchEvent(new CustomEvent('psysonic:cast-debug', { detail: $detail }));", null)
        }
    }

    private fun seekSnapshot(client: com.google.android.gms.cast.framework.media.RemoteMediaClient): String {
        val status = client.mediaStatus
        return "positionMs=${client.approximateStreamPosition} durationMs=${client.streamDuration} " +
            "state=${status?.playerState} idleReason=${status?.idleReason} seekSupported=" +
            "${status?.isMediaCommandSupported(MediaStatus.COMMAND_SEEK)}"
    }

    private fun drainSeek(client: com.google.android.gms.cast.framework.media.RemoteMediaClient) {
        val position = pendingSeek ?: return
        if (seeking || client !== observedClient || !canSeek(client)) return
        val duration = seekDuration(client)
        if (duration <= 0L) return
        val media = lastMedia ?: return
        val delay = seekReadyAt - SystemClock.uptimeMillis()
        if (delay > 0) {
            seekHandler.removeCallbacks(flushSeek)
            seekHandler.postDelayed(flushSeek, delay)
            return
        }
        pendingSeek = null
        seeking = true
        val generation = seekGeneration
        val request = seekRequest
        val at = position.coerceAtMost(duration - 1)
        fun stillCurrent() = generation == seekGeneration && request == seekRequest &&
            client === observedClient && client.mediaInfo?.contentId == media.contentId
        fun reloadAtPosition() {
            reloadForSeek = true
            seeking = true
            val autoplay = client.mediaStatus?.playerState != MediaStatus.PLAYER_STATE_PAUSED
            seekDebug("reload request=$request targetMs=$at ${seekSnapshot(client)}")
            client.load(MediaLoadRequestData.Builder().setMediaInfo(media)
                .setAutoplay(autoplay).setCurrentTime(at).build()).setResultCallback { result ->
                if (generation == seekGeneration && client === observedClient) {
                    seeking = false
                    seekReadyAt = SystemClock.uptimeMillis() + 400L
                    seekDebug("reload-result request=$request code=${result.status.statusCode} ${seekSnapshot(client)}")
                    publishState()
                    drainSeek(client)
                }
            }
        }
        if (reloadForSeek) {
            reloadAtPosition()
            return
        }
        seekDebug("send request=$request targetMs=$at ${seekSnapshot(client)}")
        client.seek(MediaSeekOptions.Builder().setPosition(at).build()).setResultCallback { result ->
            if (generation != seekGeneration || client !== observedClient) return@setResultCallback
            seeking = false
            seekDebug("result request=$request code=${result.status.statusCode} ${seekSnapshot(client)}")
            seekReadyAt = SystemClock.uptimeMillis() + 400L
            if (stillCurrent() && !result.status.isSuccess) {
                reloadAtPosition()
            } else if (stillCurrent() && at >= 5000L) {
                val reportedPosition = client.approximateStreamPosition
                val checkDelay = if (reportedPosition < 500L) 450L else 1400L
                seekHandler.postDelayed({
                    if (stillCurrent() && !seeking) {
                        seekDebug("settled request=$request targetMs=$at ${seekSnapshot(client)}")
                        val state = client.mediaStatus?.playerState
                        if ((state == MediaStatus.PLAYER_STATE_PLAYING || state == MediaStatus.PLAYER_STATE_PAUSED) &&
                            client.approximateStreamPosition < checkDelay + 1100L) {
                            seekDebug("reset-detected request=$request")
                            reloadAtPosition()
                        }
                    }
                }, checkDelay)
            }
            drainSeek(client)
        }
    }

    private fun observe(client: com.google.android.gms.cast.framework.media.RemoteMediaClient?) {
        if (observedClient === client) return
        observedClient?.unregisterCallback(mediaChanges)
        observedClient = client
        resetSeek()
        lastMedia = null
        acknowledgedContent = null
        client?.registerCallback(mediaChanges)
    }

    @JavascriptInterface
    fun load(url: String, title: String, position: Double, artist: String, album: String, artworkUrl: String, duration: Double, contentType: String) {
        activity?.runOnUiThread {
            val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
                putString(MediaMetadata.KEY_TITLE, title)
                if (artist.isNotBlank()) putString(MediaMetadata.KEY_ARTIST, artist)
                if (album.isNotBlank()) putString(MediaMetadata.KEY_ALBUM_TITLE, album)
                if (artworkUrl.startsWith("https://") || artworkUrl.startsWith("http://")) addImage(WebImage(Uri.parse(artworkUrl)))
            }
            val media = MediaInfo.Builder(url).setContentType(contentType)
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED).setMetadata(metadata)
                .apply { if (duration.isFinite() && duration > 0) setStreamDuration((duration * 1000).toLong()) }
                .build()
            val client = sessionManager?.currentCastSession?.remoteMediaClient ?: return@runOnUiThread
            observe(client)
            resetSeek()
            lastMedia = media
            acknowledgedContent = null
            publishState()
            client.load(
                MediaLoadRequestData.Builder().setMediaInfo(media).setAutoplay(true)
                    .setCurrentTime((position * 1000).toLong()).build()
            )?.setResultCallback { publishState() }
        }
    }

    @JavascriptInterface
    fun control(action: String, value: Double) {
        activity?.runOnUiThread {
            val session = sessionManager?.currentCastSession ?: return@runOnUiThread
            val client = session.remoteMediaClient ?: return@runOnUiThread
            when (action) {
                "pause" -> client.pause()
                "play", "toggle" -> when {
                    action == "toggle" && client.isPlaying -> client.pause()
                    client.hasMediaSession() && client.mediaStatus?.playerState != com.google.android.gms.cast.MediaStatus.PLAYER_STATE_IDLE -> client.play()
                    else -> lastMedia?.let { media ->
                        resetSeek()
                        acknowledgedContent = null
                        client.load(MediaLoadRequestData.Builder().setMediaInfo(media).setAutoplay(true).setCurrentTime(0L).build())
                    }
                }
                "volume" -> session.volume = value.coerceIn(0.0, 1.0)
                "seek" -> if (value.isFinite() && (client.hasMediaSession() || lastMedia != null)) {
                    seekRequest++
                    seekDebug("queued request=$seekRequest targetMs=${(value * 1000).toLong()} ${seekSnapshot(client)}")
                    pendingSeek = (value.coerceAtLeast(0.0) * 1000).toLong()
                    drainSeek(client)
                }
            }
        }
    }

    @JavascriptInterface
    fun refresh() { activity?.runOnUiThread { publishState() } }

    @Volatile
    private var stateJson = JSONObject()
        .put("status", "disconnected")
        .toString()

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {
            publishState()
        }

        override fun onSessionStarted(session: CastSession, sessionId: String) {
            nextRouteId = null
            failure = null
            clearReselect()
            publishState()
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            nextRouteId = null
            Log.w(TAG, "Cast session start failed: $error")
            if (!connectionLost()) failure = "connect_failed"
            publishState()
        }

        override fun onSessionEnding(session: CastSession) {
            publishState()
        }

        override fun onSessionEnded(session: CastSession, error: Int) {
            val id = nextRouteId
            activity?.runOnUiThread {
                if (id != null && id == nextRouteId) {
                    val route = routes().find { receiverId(it) == id }
                    if (route != null) route.select()
                    else {
                        nextRouteId = null
                        failure = "receiver_gone"
                    }
                } else {
                    connectionLost()
                }
                publishState()
            }
        }

        override fun onSessionResuming(session: CastSession, sessionId: String) {
            publishState()
        }

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            publishState()
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            publishState()
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) {
            publishState()
        }
    }

    fun attach(activity: FragmentActivity, webView: WebView) {
        detach()

        this.activity = activity
        this.webView = webView

        webView.addJavascriptInterface(this, JS_INTERFACE)
        // Load the Cast module off the main thread, so app start is not held up by it
        // (and devices without Google Play services just report an error state).
        try {
            CastContext.getSharedInstance(activity, castExecutor)
                .addOnSuccessListener(activity) { context ->
                    if (this.activity !== activity) return@addOnSuccessListener
                    castContext = context
                    sessionManager = context.sessionManager
                    sessionManager?.addSessionManagerListener(
                        sessionListener,
                        CastSession::class.java
                    )
                    router = MediaRouter.getInstance(activity)
                    updateDiscovery()
                    publishState()
                }
                .addOnFailureListener(activity) { error ->
                    if (this.activity === activity) fail(error)
                }
        } catch (error: Exception) {
            fail(error)
        }
    }

    private fun fail(error: Exception) {
        Log.e(TAG, "Failed to initialize Google Cast", error)
        failure = "unavailable"
        stateJson = JSONObject()
            .put("status", "error")
            .put("message", failure)
            .toString()
        dispatchState()
    }

    fun detach() {
        nextRouteId = null
        clearReselect()
        observe(null)
        sessionManager?.removeSessionManagerListener(
            sessionListener,
            CastSession::class.java
        )

        router?.removeCallback(discovery)
        router = null
        webView?.removeJavascriptInterface(JS_INTERFACE)

        scanning = false
        discovering = false
        failure = null
        sessionManager = null
        castContext = null
        webView = null
        activity = null
    }

    @JavascriptInterface
    fun scan(enabled: Boolean) {
        activity?.runOnUiThread {
            scanning = enabled
            updateDiscovery()
            publishState()
        }
    }

    /** Passive discovery, only while the hub needs the receiver list (see castHub.ts). */
    @JavascriptInterface
    fun discover(enabled: Boolean) {
        activity?.runOnUiThread {
            if (discovering == enabled) return@runOnUiThread
            discovering = enabled
            updateDiscovery()
            publishState()
        }
    }

    // No discovery at all unless the Cast sheet is open or the hub asks for receivers,
    // so phones that never cast do not search the network.
    private fun updateDiscovery() {
        val selector = castContext?.mergedSelector ?: return
        router?.removeCallback(discovery)
        if (!scanning && !discovering) return
        val flag = if (scanning) MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
            else MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY
        router?.addCallback(selector, discovery, flag)
    }

    @JavascriptInterface
    fun getState(): String = stateJson

    @JavascriptInterface
    fun endSession() {
        val host = activity ?: return

        host.runOnUiThread {
            clearReselect()
            sessionManager?.endCurrentSession(true)
        }
    }

    private fun publishState() {
        val session = sessionManager?.currentCastSession

        observe(session?.takeIf { it.isConnected }?.remoteMediaClient)

        val state = JSONObject()
            .put(
                "status",
                when {
                    failure != null -> "error"
                    nextRouteId != null -> "connecting"
                    session == null -> "disconnected"
                    session.isConnected -> "connected"
                    else -> "connecting"
                }
            )

        session?.castDevice?.let { device ->
            state.put("deviceName", device.friendlyName)
            state.put("deviceModel", device.modelName)
        }

        failure?.let { state.put("message", it) }
        state.put("routes", JSONArray().apply {
            for (route in routes()) put(JSONObject().put("id", receiverId(route)).put("name", route.name.toString())
                // Stable Cast device ID; castHub.ts sends only its hash to the hub.
                .put("deviceId", CastDevice.getFromBundle(route.extras)?.deviceId))
        })
        if (session?.isConnected == true && nextRouteId == null) {
            state.put("routeId", session.castDevice?.let(::receiverKey))
            val client = session.remoteMediaClient
            state.put("playing", client?.isPlaying == true)
            state.put("canSeek", client != null && canSeek(client))
            state.put("title", client?.mediaInfo?.metadata?.getString(MediaMetadata.KEY_TITLE))
            state.put("duration", (client?.streamDuration?.takeIf { it > 0 } ?: lastMedia?.streamDuration ?: 0L) / 1000.0)
            state.put("finished", client?.mediaStatus?.idleReason == com.google.android.gms.cast.MediaStatus.IDLE_REASON_FINISHED)
            val content = client?.mediaInfo?.contentId
            if (content != null && client?.isPlaying == true) acknowledgedContent = content
            state.put("contentId", content ?: acknowledgedContent)
            state.put("position", (client?.approximateStreamPosition ?: 0L) / 1000.0)
            state.put("volume", session.volume)
        }
        stateJson = state.toString()
        dispatchState()
    }

    private fun dispatchState() {
        val currentWebView = webView ?: return
        val payload = stateJson

        currentWebView.post {
            currentWebView.evaluateJavascript(
                """
                window.dispatchEvent(
                    new CustomEvent('$JS_EVENT', { detail: $payload })
                );
                """.trimIndent(),
                null
            )
        }
    }
}
