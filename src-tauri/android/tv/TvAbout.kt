package dev.psysonic.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

/** Who develops Psysonic: the maintainers' GitHub names and how many others contributed. */
data class TvCredits(val maintainers: List<String>, val contributors: Int)

/** `credits` from the web side's settings answer (`tvCredits.ts`); null when it has none. */
fun tvCreditsOf(answer: JSONObject?): TvCredits? {
  val o = answer?.optJSONObject("credits") ?: return null
  val list = o.optJSONArray("maintainers") ?: return null
  return TvAbout.credits((0 until list.length()).map { list.optString(it) }, o.optInt("contributors"))
}

object TvAbout {
  /** Where the QR code leads: the main repository (source, downloads, issues). */
  const val REPO_URL = "https://github.com/Psysonic/psysonic"

  /** Shown under the QR code. */
  const val REPO_SHOWN = "github.com/Psysonic/psysonic"

  /** The desktop platforms keep their names in every language. */
  const val DESKTOP = "Windows · macOS · Linux"

  /** The platforms, one line each: desktop, the two phone families, then the TV. */
  fun platforms(android: String, apple: String): List<String> = listOf(DESKTOP, android, apple, ANDROID_TV)

  /** Blank names dropped, no count below zero; null without a maintainer (the row stays out). */
  fun credits(maintainers: List<String>, contributors: Int): TvCredits? {
    val names = maintainers.map { it.trim() }.filter { it.isNotEmpty() }
    return if (names.isEmpty()) null else TvCredits(names, contributors.coerceAtLeast(0))
  }

  const val ANDROID_TV = "Android TV"

  /** "Psychotoxical · cucadmuh". */
  fun developers(credits: TvCredits): String = credits.maintainers.joinToString(" · ")
}

/**
 * Settings › Info (draft B), on the page itself: left the head (wordmark, motto, one line on
 * what Psysonic is) and the facts as one block TalkBack reads whole; right the platforms, the
 * QR code to the repository and "Über die TV-App". [entry] is where Down from the tabs lands.
 */
@Composable
internal fun TvAboutGroup(version: String, credits: TvCredits?, entry: FocusRequester) {
  Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
    var factsFocused by remember { mutableStateOf(false) }
    Column(
      Modifier
        .weight(1f)
        .border(2.dp, if (factsFocused) TvColors.Text else Color.Transparent, RoundedCornerShape(10.dp))
        .padding(10.dp)
        .focusRequester(entry)
        .onFocusChanged { factsFocused = it.isFocused }
        .semantics(mergeDescendants = true) {}
        .focusable(),
      verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
          Image(TvWordmark, contentDescription = "Psysonic", modifier = Modifier.width(200.dp))
          TvLabel(TvText.aboutForTv, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = TvColors.Subtext, maxLines = 1, modifier = Modifier.padding(bottom = 6.dp))
        }
        TvMotto()
        TvLabel(TvText.aboutBlurb, fontSize = 15.sp, color = TvColors.Subtext, modifier = Modifier.padding(top = 4.dp))
      }
      Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (version.isNotEmpty()) TvFact(TvText.versionRow, version)
        if (credits != null) {
          TvFact(TvText.aboutDevelopedBy, TvAbout.developers(credits), credits.contributors.takeIf { it > 0 }?.let(TvText::aboutContributors))
        }
        TvFact(TvText.aboutLicense, "GNU GPL v3", TvText.aboutLicenseNote)
      }
    }
    Column(Modifier.width(textWidth(330.dp, 150.dp)), verticalArrangement = Arrangement.spacedBy(18.dp)) {
      TvFact(TvText.aboutPlatforms, null) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          for (line in TvAbout.platforms(TvText.platformAndroid, TvText.platformApple)) {
            TvLabel(line, fontSize = 15.sp, color = TvColors.Text)
          }
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        TvQrCode(TvAbout.REPO_URL, 96.dp, TvText.aboutQrSpoken)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          TvLabel(TvText.aboutQrNote, fontSize = 13.sp, color = TvColors.Subtext)
          TvLabel(TvAbout.REPO_SHOWN, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = TvColors.Mauve)
        }
      }
      // What the TV app is for: the welcome sheet again.
      val introFocus = remember { FocusRequester() }
      TvSettingRow(
        TvText.introRow, TvText.introRowNote, arrow = true, onLeft = entry,
        modifier = Modifier.focusRequester(introFocus),
      ) { TvIntro.show(introFocus) }
    }
  }
}

/** One fact: its name small above, the value (and a note) below, wrapping as needed. */
@Composable
private fun TvFact(label: String, value: String?, note: String? = null, extra: (@Composable () -> Unit)? = null) {
  Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
    TvLabel(label, fontSize = 13.sp, color = TvColors.Subtext)
    if (value != null) TvLabel(value, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TvColors.Text)
    if (!note.isNullOrEmpty()) TvLabel(note, fontSize = 13.sp, color = TvColors.Subtext)
    extra?.invoke()
  }
}

