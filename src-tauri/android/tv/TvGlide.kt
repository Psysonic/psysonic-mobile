package dev.psysonic.player

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import kotlinx.coroutines.delay

/** How long a gliding line rests at each end before it turns. */
private const val GLIDE_REST_MS = 2000L

/** How wide the soft edge is where the line runs on out of sight. */
private const val GLIDE_FADE_DP = 32f

/**
 * One line that glides slowly to its end and back when it does not fit (the full-screen player
 * only; lists stay still, it would be too restless there). With animations turned
 * off in the system it stays put and ends in "…". The text reads the same to TalkBack either way.
 */
@Composable
fun TvGlidingLabel(
  text: String,
  modifier: Modifier = Modifier,
  color: Color = Color.Unspecified,
  fontSize: TextUnit = TextUnit.Unspecified,
  lineHeight: TextUnit = TextUnit.Unspecified,
  fontWeight: FontWeight? = null,
  fontFamily: FontFamily? = null,
  // As wide as the text (up to the room there is), not the whole line: for a name inside a
  // button whose frame should hug it.
  fit: Boolean = false,
) {
  val context = LocalContext.current
  val still = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
  if (still) {
    TvLabel(text, modifier, color = color, fontSize = fontSize, lineHeight = lineHeight, fontWeight = fontWeight, fontFamily = fontFamily, maxLines = 1, overflow = TextOverflow.Ellipsis)
    return
  }
  val density = LocalDensity.current.density
  var room by remember { mutableIntStateOf(0) }
  var width by remember(text) { mutableIntStateOf(0) }
  val shift = remember(text) { Animatable(0f) }
  val overflow = (width - room).coerceAtLeast(0)
  LaunchedEffect(text, overflow) {
    shift.snapTo(0f)
    if (overflow == 0) return@LaunchedEffect
    val ms = TvRules.glideMillis(overflow, density)
    while (true) {
      delay(GLIDE_REST_MS)
      shift.animateTo(-overflow.toFloat(), tween(ms, easing = LinearEasing))
      delay(GLIDE_REST_MS)
      shift.animateTo(0f, tween(ms, easing = LinearEasing))
    }
  }
  val fade = GLIDE_FADE_DP * density
  val natural = with(LocalDensity.current) { width.toDp() }
  Box(
    modifier
      .then(if (fit && width > 0) Modifier.widthIn(max = natural) else Modifier)
      .fillMaxWidth()
      .clipToBounds()
      .onSizeChanged { room = it.width }
      .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
      .drawWithContent {
        drawContent()
        if (overflow == 0 || size.width <= 2 * fade) return@drawWithContent
        // Soft at each side where the line runs on beyond it.
        val (left, right) = TvRules.glideFades(shift.value, overflow, fade)
        val edge = fade / size.width
        drawRect(
          Brush.horizontalGradient(
            0f to Color.Black.copy(alpha = 1f - left),
            edge to Color.Black,
            1f - edge to Color.Black,
            1f to Color.Black.copy(alpha = 1f - right),
          ),
          blendMode = BlendMode.DstIn,
        )
      },
  ) {
    TvLabel(
      text,
      Modifier
        .wrapContentWidth(Alignment.Start, unbounded = true)
        .onSizeChanged { width = it.width }
        .graphicsLayer { translationX = shift.value },
      color = color,
      fontSize = fontSize,
      lineHeight = lineHeight,
      fontWeight = fontWeight,
      fontFamily = fontFamily,
      maxLines = 1,
      softWrap = false,
    )
  }
}
