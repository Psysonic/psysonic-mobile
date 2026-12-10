package dev.psysonic.player

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Large text (4.9, measured on the projector at font size 2.0):
 * a setting's value pill took the whole row, the title vanished ("Device name") or broke into
 * "Conn / ecte…". The pill now has a capped width that grows with the font, so the title keeps
 * the rest of the row and the arrow stays at its end. Compose layout needs a running
 * UI, which these JVM tests do not have, so this checks the source; the look on the projector.
 */
class TvSettingRowTest {
  @Test fun theValueNeverTakesTheTitlesPlace() {
    val text = File("src/main/java/dev/psysonic/player/TvSettings.kt").readText()
    val start = text.indexOf("internal fun TvSettingRow(")
    val end = text.indexOf("\n@Composable", start)
    val row = text.substring(start, end)
    val value = row.indexOf("value,\n")
    assertTrue(value >= 0)
    assertTrue(row.substring(value).contains(".widthIn(max = textWidth(TvRules.SETTING_VALUE_MAX_DP.dp, TvRules.SETTING_VALUE_TEXT_DP.dp))"))
  }

  @Test fun atDoubleFontTheTitleStillHasMoreRoomThanTheValue() {
    val column = TvRules.textWidth(430f, 200f, 2f)
    val value = TvRules.textWidth(TvRules.SETTING_VALUE_MAX_DP, TvRules.SETTING_VALUE_TEXT_DP, 2f)
    // Padding (40), gaps (32) and the arrow (~12) come off as well.
    assertTrue(column - value - 84f > value)
  }

  @Test fun rowsWithoutANoteCenterTheirText() {
    // The inner row takes the surface's minimum height, so a single line sits in the middle.
    val text = File("src/main/java/dev/psysonic/player/TvSettings.kt").readText()
    assertTrue(text.contains("Modifier.fillMaxWidth().heightIn(min = 68.dp).silent()"))
    assertTrue(text.contains("Modifier.fillMaxWidth().heightIn(min = 52.dp).silent()"))
    assertTrue(text.contains("Modifier.fillMaxWidth().heightIn(min = 60.dp).silent()"))
  }
}
