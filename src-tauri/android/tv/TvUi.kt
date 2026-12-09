package dev.psysonic.player

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalDensity
import android.app.ActivityManager
import android.content.Context
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

// Catppuccin Mocha, accent Mauve (the Psy apps' colours).
object TvColors {
  val Crust = Color(0xFF11111B)
  val Mantle = Color(0xFF181825)
  val Base = Color(0xFF1E1E2E)
  val Surface0 = Color(0xFF313244)
  val Surface1 = Color(0xFF45475A)
  val Overlay2 = Color(0xFF9399B2)
  val Subtext = Color(0xFFA6ADC8)
  val Text = Color(0xFFCDD6F4)
  val Mauve = Color(0xFFCBA6F7)
  val Blue = Color(0xFF89B4FA)
  val Green = Color(0xFFA6E3A1)
  val Red = Color(0xFFF38BA8)
  /** Mauve dark enough to read on the light focused surface. */
  val MauveDeep = Color(0xFF8839EF)
  /** Red dark enough to read on the light focused surface (Latte red). */
  val RedDeep = Color(0xFFD20F39)

  /** The main action, filled (the desktop's `.player-btn-primary`: `--accent`, `--text-on-accent`). */
  val Accent = Mauve
  val OnAccent = Crust

  /**
   * Dims the page under the open rail, lighter than under a panel: a page opened by resting on
   * its entry still shows. The rail itself is opaque and stays as it is.
   */
  val RailScrim = Crust.copy(alpha = 0.45f)
  /** Dims the page under a side panel. */
  val PanelScrim = Crust.copy(alpha = 0.6f)
  /** Dims the page under the question before leaving. */
  val QuestionScrim = Crust.copy(alpha = 0.72f)
}

/** The open page's focus memory and the requester its remembered card carries (5.4). */
class TvFocusReturn(val memory: TvFocusMemory, val requester: FocusRequester)

val LocalTvFocusReturn = staticCompositionLocalOf<TvFocusReturn?> { null }

/** A card that tells the page it has the focus, so the rail can return to it (5.4). */
@Composable
fun Modifier.tvRemembered(key: String): Modifier {
  val back = LocalTvFocusReturn.current ?: return this
  return this
    .then(if (back.memory.holds(key)) Modifier.focusRequester(back.requester) else Modifier)
    .onFocusChanged { if (it.isFocused) back.memory.focused(key) }
}

/** A panel over a dimmed page: the remote's focus never leaves it for the page behind. */
fun Modifier.tvModalPanel(): Modifier = focusProperties { onExit = { cancelFocusChange() } }.focusGroup()

@Composable
fun TvTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = darkColorScheme(
      primary = TvColors.Mauve,
      onPrimary = TvColors.Base,
      background = TvColors.Base,
      onBackground = TvColors.Text,
      surface = TvColors.Surface0,
      onSurface = TvColors.Text,
      surfaceVariant = TvColors.Surface0,
      onSurfaceVariant = TvColors.Subtext,
      inverseSurface = TvColors.Text,
      inverseOnSurface = TvColors.Base,
    ),
    content = content,
  )
}

/**
 * The Psy apps' fonts: Space Grotesk for headings, like the desktop's
 * `--font-display`; body text stays in the system font. Space Grotesk has Latin only: Android
 * draws Cyrillic, Greek and CJK from the system font, glyph by glyph.
 */
object TvFonts {
  @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
  private fun grotesk(weight: androidx.compose.ui.text.font.FontWeight) = androidx.compose.ui.text.font.Font(
    R.font.space_grotesk,
    weight = weight,
    variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(weight.weight)),
  )

  val Display = androidx.compose.ui.text.font.FontFamily(
    grotesk(androidx.compose.ui.text.font.FontWeight.Medium),
    grotesk(androidx.compose.ui.text.font.FontWeight.SemiBold),
    grotesk(androidx.compose.ui.text.font.FontWeight.Bold),
  )
}

/**
 * The one focus look (look C, the finer one): the focused element turns light with
 * dark text, a thin Mauve edge and a slight lift, so focus never rests on colour alone.
 */
object TvFocus {
  val scale = 1.04f
  val edge = 2.dp
  val container = TvColors.Text
  val content = TvColors.Base

  @Composable
  fun colors(container: Color = Color.Transparent, content: Color = TvColors.Text) =
    ClickableSurfaceDefaults.colors(
      containerColor = container,
      contentColor = content,
      focusedContainerColor = TvFocus.container,
      focusedContentColor = TvFocus.content,
      pressedContainerColor = TvColors.Subtext,
      pressedContentColor = TvColors.Base,
    )

  @Composable
  fun border(shape: Shape) = ClickableSurfaceDefaults.border(
    focusedBorder = Border(BorderStroke(edge, TvColors.Mauve), inset = 0.dp, shape = shape),
  )

  /**
   * A button filled in Mauve would hide the Mauve edge: focused, it gets a ring outside with a
   * strip of the background in between, as Psysonic's Vision themes draw it (`outline: 2px solid
   * var(--accent); outline-offset: 2px`).
   */
  val ringWidth = 2.dp
  val ringGap = 2.dp

  /** How far the ring reaches out of its button. */
  val ringReach = ringGap + ringWidth

  /**
   * The border's inset is the middle of its stroke, not its outer edge: measured on the
   * projector, an inset of gap + width left a 3 dp gap and reached 5 dp out.
   */
  val ringInset = ringGap + ringWidth / 2

  /** The strip of background the ring keeps to the next button in its row. */
  val ringClearance = 1.dp

  /**
   * What a ringed button of [size] in a row spaced by [gap] needs on each side, so its ring,
   * grown with the focus lift, keeps [ringClearance] to its neighbours: otherwise the next
   * button in the row is drawn over the ring.
   */
  fun ringRoom(size: Dp, gap: Dp): Dp =
    (ringReach + size * ((scale - 1f) / 2f) + ringClearance - gap).coerceAtLeast(0.dp)

  @Composable
  fun ring(shape: Shape) = ClickableSurfaceDefaults.border(
    focusedBorder = Border(BorderStroke(ringWidth, TvColors.Accent), inset = ringInset, shape = shape),
  )

  @Composable
  fun scale() = ClickableSurfaceDefaults.scale(focusedScale = scale)
}

/** The round buttons: on pages, in the player and its "Jetzt läuft" bar, and the player's Play. */
object TvButtonSize {
  val round = 36.dp
  val player = 44.dp
  val playerBig = 54.dp
}

/**
 * Moves the focus to [requester] once it is attached: a lazy row's first card is composed
 * a frame or two after the data arrives, and a request before that goes nowhere.
 */
suspend fun focusWhenReady(requester: androidx.compose.ui.focus.FocusRequester, tries: Int = 20): Boolean {
  repeat(tries) {
    if (runCatching { requester.requestFocus() }.getOrDefault(false)) return true
    kotlinx.coroutines.delay(50)
  }
  return false
}

// ── Icons: Lucide path data (TvGraphics.kt) as image vectors, built once each.
private val iconCache = HashMap<String, ImageVector>()

fun tvIcon(path: String, filled: Boolean = false): ImageVector = iconCache.getOrPut(path + filled) {
  val nodes = PathParser().parsePathString(path).toNodes()
  ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    .addPath(
      pathData = nodes,
      fill = if (filled) SolidColor(Color.Black) else null,
      stroke = if (filled) null else SolidColor(Color.Black),
      strokeLineWidth = 2f,
      strokeLineCap = StrokeCap.Round,
      strokeLineJoin = StrokeJoin.Round,
    )
    .build()
}

@Composable
fun TvIcon(path: String, tint: Color, size: Dp = 20.dp, filled: Boolean = false, modifier: Modifier = Modifier) {
  Image(
    imageVector = tvIcon(path, filled),
    contentDescription = null,
    colorFilter = ColorFilter.tint(tint),
    modifier = modifier.size(size),
  )
}

// ── The wordmark and the small P, in the Psysonic gradient (Mauve to Blue).
private fun logoVector(width: Float, height: Float, dx: Float, dy: Float, path: String): ImageVector =
  ImageVector.Builder(defaultWidth = width.dp, defaultHeight = height.dp, viewportWidth = width, viewportHeight = height)
    .addGroup(translationX = dx, translationY = dy)
    .addPath(
      pathData = PathParser().parsePathString(path).toNodes(),
      fill = Brush.linearGradient(
        listOf(TvColors.Mauve, TvColors.Blue),
        start = Offset(-dx, -dy),
        end = Offset(width - dx, height - dy),
      ),
    )
    .clearGroup()
    .build()

val TvWordmark: ImageVector by lazy {
  with(TvLogoPaths) { logoVector(WordmarkWidth, WordmarkHeight, WordmarkDx, WordmarkDy, WordmarkPath) }
}
val TvMark: ImageVector by lazy {
  with(TvLogoPaths) { logoVector(MarkWidth, MarkHeight, MarkDx, MarkDy, MarkPath) }
}

// ── Covers: the server's cover art, kept in memory while the app runs.
object TvCovers {
  /** The app's memory class in MB (`ActivityManager.memoryClass`), set before the first cover. */
  private var memoryClassMb = 0

  fun init(context: Context) {
    memoryClassMb = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
  }

  private val cache by lazy {
    object : LruCache<String, ImageBitmap>(TvRules.coverCacheBytes(memoryClassMb)) {
      override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
  }
  private val gate = Semaphore(4)

  private fun key(server: TvServer, coverArt: String, size: Int) = "${server.id}:$coverArt@$size"

  fun cached(server: TvServer, coverArt: String, size: Int): ImageBitmap? = cache.get(key(server, coverArt, size))

  suspend fun load(server: TvServer, coverArt: String, size: Int): ImageBitmap? {
    cached(server, coverArt, size)?.let { return it }
    return gate.withPermit {
      withContext(Dispatchers.IO) {
        runCatching {
          val conn = URL(TvSubsonic.coverUrl(server, coverArt, size)).openConnection() as HttpURLConnection
          try {
            conn.connectTimeout = 8000
            conn.readTimeout = 15000
            conn.inputStream.use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
          } finally {
            conn.disconnect()
          }
        }.getOrNull()?.also { cache.put(key(server, coverArt, size), it) }
      }
    }
  }
}

/**
 * The full-screen player's background: the cover, blurred and darkened, worked out once per
 * cover off the main thread and then shown as a still picture, never
 * blurred while drawing. Small on purpose: the screen scales it up,
 * which also adds to the softness.
 */
object TvBackdrops {
  private const val SIDE = 48
  private const val PASSES = 3
  private const val RADIUS = 3
  /**
   * How much of the base colour is mixed in, per picture: just enough that its brightest part
   * stays at or below [MAX_BRIGHT], where the player's grey subtext still reads at 4.5:1 and
   * its white text at 7:1. Dark and colourful covers keep more of their colour that way.
   */
  internal const val MAX_BRIGHT = 64f
  private const val DARKEN_MIN = 0.45f
  private const val DARKEN_MAX = 0.9f

  private fun darkenFor(brightest: Float): Float {
    val base = 0.2126f * 0x11 + 0.7152f * 0x11 + 0.0722f * 0x1B
    if (brightest <= MAX_BRIGHT) return DARKEN_MIN
    return ((brightest - MAX_BRIGHT) / (brightest - base)).coerceIn(DARKEN_MIN, DARKEN_MAX)
  }

  private fun brightness(r: Float, g: Float, b: Float) = 0.2126f * r + 0.7152f * g + 0.0722f * b
  /**
   * By bytes, not entries: 12 entries held anything from small covers to full-screen
   * pictures, on a TV stick with little memory. The budget is what 12 screen-sized
   * backdrops took ([TvRules.BACKDROP_CACHE_BYTES]).
   */
  private val cache = object : LruCache<String, ImageBitmap>(TvRules.BACKDROP_CACHE_BYTES) {
    override fun sizeOf(key: String, value: ImageBitmap) = TvRules.bitmapBytes(value.width, value.height)
  }

  fun cached(server: TvServer, coverArt: String): ImageBitmap? = cache.get("${server.id}:$coverArt")

  /** Artists with no photo of their own, or one too small for the screen: the cover stands in. */
  private val noPhoto = HashSet<String>()
  private const val PHOTO_W = 960
  private const val PHOTO_H = 540
  /** Below this width a photo would show its pixels on the screen. */
  private const val PHOTO_MIN_W = 640

  fun cachedArtist(server: TvServer, artistId: String): ImageBitmap? = cache.get("${server.id}:artist:$artistId")

  fun hasNoPhoto(server: TvServer, artistId: String) = synchronized(noPhoto) { "${server.id}:$artistId" in noPhoto }

  /**
   * The artist's photo from the server (as desktop's "navidrome" backdrop source), cut to
   * the screen's shape at [PHOTO_W] × [PHOTO_H] and darkened, once per artist. Null when the
   * server has none (or Last.fm's empty placeholder) or it is too small.
   */
  suspend fun loadArtist(server: TvServer, artistId: String): ImageBitmap? {
    cachedArtist(server, artistId)?.let { return it }
    if (hasNoPhoto(server, artistId)) return null
    val made = withContext(Dispatchers.IO) {
      runCatching {
        val conn = URL(TvSubsonic.coverUrl(server, artistId, 1280)).openConnection() as HttpURLConnection
        val bytes = try {
          conn.connectTimeout = 8000
          conn.readTimeout = 15000
          if (conn.responseCode != 200) null else conn.inputStream.use { it.readBytes() }
        } finally {
          conn.disconnect()
        }
        bytes?.let(::makePhoto)
      }.getOrNull()
    }
    if (made == null) synchronized(noPhoto) { noPhoto += "${server.id}:$artistId" }
    else cache.put("${server.id}:artist:$artistId", made)
    return made
  }

  private fun makePhoto(bytes: ByteArray): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth < PHOTO_MIN_W) return null
    var step = 1
    while (bounds.outWidth / (step * 2) >= PHOTO_W && bounds.outHeight / (step * 2) >= PHOTO_H) step *= 2
    val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = step }) ?: return null
    // Cut to 16:9, a little above the middle: faces sit in the upper part of band photos.
    val scale = maxOf(PHOTO_W.toFloat() / full.width, PHOTO_H.toFloat() / full.height)
    val cropW = (PHOTO_W / scale).toInt().coerceAtMost(full.width)
    val cropH = (PHOTO_H / scale).toInt().coerceAtMost(full.height)
    val left = (full.width - cropW) / 2
    val top = ((full.height - cropH) * 0.3f).toInt()
    val cut = android.graphics.Bitmap.createBitmap(full, left, top, cropW, cropH)
    val out = android.graphics.Bitmap.createScaledBitmap(cut, PHOTO_W, PHOTO_H, true)
    if (cut !== full) cut.recycle()
    if (out !== full) full.recycle()
    // A photo has small bright spots; its 98th percentile counts as its brightest part.
    val sample = ArrayList<Int>()
    for (y in 0 until out.height step 4) for (x in 0 until out.width step 4) {
      val c = out.getPixel(x, y)
      sample += brightness((c shr 16 and 0xFF).toFloat(), (c shr 8 and 0xFF).toFloat(), (c and 0xFF).toFloat()).toInt()
    }
    sample.sort()
    val darken = darkenFor(sample[(sample.size * 0.98).toInt().coerceAtMost(sample.lastIndex)].toFloat())
    val canvas = android.graphics.Canvas(out)
    canvas.drawColor(android.graphics.Color.argb((darken * 255).toInt(), 0x11, 0x11, 0x1B))
    return out.asImageBitmap()
  }

  suspend fun load(server: TvServer, coverArt: String, coverPx: Int): ImageBitmap? {
    cached(server, coverArt)?.let { return it }
    val cover = TvCovers.load(server, coverArt, coverPx) ?: return null
    return withContext(Dispatchers.Default) {
      runCatching { make(cover.asAndroidBitmap()) }.getOrNull()?.also { cache.put("${server.id}:$coverArt", it) }
    }
  }

  private fun make(source: android.graphics.Bitmap): ImageBitmap {
    val small = android.graphics.Bitmap.createScaledBitmap(source, SIDE, SIDE, true)
    val px = IntArray(SIDE * SIDE)
    small.getPixels(px, 0, SIDE, 0, 0, SIDE, SIDE)
    if (small !== source) small.recycle()
    val r = FloatArray(px.size) { (px[it] shr 16 and 0xFF).toFloat() }
    val g = FloatArray(px.size) { (px[it] shr 8 and 0xFF).toFloat() }
    val b = FloatArray(px.size) { (px[it] and 0xFF).toFloat() }
    repeat(PASSES) { for (ch in arrayOf(r, g, b)) blur(ch) }
    val base = TvColors.Crust
    val br = base.red * 255f
    val bg = base.green * 255f
    val bb = base.blue * 255f
    var brightest = 0f
    for (i in px.indices) brightest = maxOf(brightest, brightness(r[i], g[i], b[i]))
    val darken = darkenFor(brightest)
    val out = IntArray(px.size) { i ->
      val rr = (r[i] * (1 - darken) + br * darken).toInt().coerceIn(0, 255)
      val gg = (g[i] * (1 - darken) + bg * darken).toInt().coerceIn(0, 255)
      val bl = (b[i] * (1 - darken) + bb * darken).toInt().coerceIn(0, 255)
      (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bl
    }
    return android.graphics.Bitmap.createBitmap(out, SIDE, SIDE, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
  }

  /** One box blur pass, rows then columns, edges clamped. */
  private fun blur(ch: FloatArray) {
    val tmp = FloatArray(ch.size)
    val n = RADIUS * 2 + 1
    for (y in 0 until SIDE) for (x in 0 until SIDE) {
      var sum = 0f
      for (k in -RADIUS..RADIUS) sum += ch[y * SIDE + (x + k).coerceIn(0, SIDE - 1)]
      tmp[y * SIDE + x] = sum / n
    }
    for (y in 0 until SIDE) for (x in 0 until SIDE) {
      var sum = 0f
      for (k in -RADIUS..RADIUS) sum += tmp[(y + k).coerceIn(0, SIDE - 1) * SIDE + x]
      ch[y * SIDE + x] = sum / n
    }
  }
}

/**
 * The player's background picture: the artist's photo when [artistPhoto] is on and the server
 * has a fitting one, else the blurred cover; plain base colour until it is ready.
 */
@Composable
fun TvCoverBackdrop(
  server: TvServer,
  coverArt: String?,
  coverPx: Int,
  artistId: String? = null,
  artistPhoto: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val wantPhoto = artistPhoto && artistId != null
  var image by remember(server.id, coverArt, artistId, wantPhoto) {
    mutableStateOf(
      (if (wantPhoto) TvBackdrops.cachedArtist(server, artistId!!) else null)
        ?: coverArt?.takeIf { !wantPhoto || TvBackdrops.hasNoPhoto(server, artistId!!) }?.let { TvBackdrops.cached(server, it) },
    )
  }
  LaunchedEffect(server.id, coverArt, artistId, wantPhoto) {
    if (image != null) return@LaunchedEffect
    val photo = if (wantPhoto) TvBackdrops.loadArtist(server, artistId!!) else null
    image = photo ?: coverArt?.let { TvBackdrops.load(server, it, coverPx) }
  }
  Box(modifier.fillMaxSize().background(TvColors.Base)) {
    image?.let {
      Image(
        it,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
        modifier = Modifier.fillMaxSize(),
      )
    }
  }
}

/** The pixel size to ask for a cover shown at [size] (`TvRules.coverRequestPx`). */
/** A box's width at the user's font size (4.9): see TvRules.textWidth. */
@Composable
fun textWidth(base: Dp, textPart: Dp): Dp =
  TvRules.textWidth(base.value, textPart.value, LocalDensity.current.fontScale).dp

@Composable
fun coverPx(size: Dp): Int = TvRules.coverRequestPx(with(LocalDensity.current) { size.roundToPx() })

@Composable
fun TvCover(
  server: TvServer,
  coverArt: String?,
  sizePx: Int,
  shape: Shape,
  /** Null when the title stands right beside it: TalkBack would read it twice. */
  description: String?,
  modifier: Modifier = Modifier,
) {
  var image by remember(server.id, coverArt, sizePx) { mutableStateOf(coverArt?.let { TvCovers.cached(server, it, sizePx) }) }
  LaunchedEffect(server.id, coverArt, sizePx) {
    if (image == null && coverArt != null) image = TvCovers.load(server, coverArt, sizePx)
  }
  Box(
    modifier
      .clip(shape)
      .background(Brush.linearGradient(listOf(TvColors.Surface1, TvColors.Surface0)))
      .then(if (description != null) Modifier.semantics { spokenLabel(description) } else Modifier),
  ) {
    image?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
  }
}

/**
 * A short hint as a pill at the bottom centre (suite pattern): [text] from the language files,
 * read out by TalkBack as a status, no focus. The caller decides how long it stays.
 */
@Composable
fun TvHintPill(text: String, visible: Boolean, modifier: Modifier = Modifier) {
  AnimatedVisibility(visible = visible, modifier = modifier.padding(bottom = 48.dp), enter = fadeIn(), exit = fadeOut()) {
    TvLabel(
      text,
      fontSize = 18.sp,
      color = TvColors.Text,
      modifier = Modifier
        .semantics { liveRegion = LiveRegionMode.Polite }
        .clip(RoundedCornerShape(50))
        .background(TvColors.Surface0)
        .padding(horizontal = 28.dp, vertical = 12.dp),
    )
  }
}

/**
 * The suite's motto under the wordmark (sign-in, Settings › About): small, muted, the same in
 * every language. TalkBack reads it in English, as it stands.
 */
@Composable
fun TvMotto(modifier: Modifier = Modifier) {
  val motto = stringResource(R.string.tv_motto)
  TvLabel(motto, fontSize = 14.sp, color = TvColors.Subtext, modifier = modifier.clearAndSetSemantics { spokenLabel(motto, "en") })
}
