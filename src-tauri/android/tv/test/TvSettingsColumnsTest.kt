package dev.psysonic.player

import androidx.compose.ui.focus.FocusDirection
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Settings in two columns: the groups as tabs, the focused setting's choice on the right.
 * Nothing slides in over the page. The layout needs a running UI, which these JVM tests do
 * not have; the focus rule is pure, the rest is checked in the source.
 */
class TvSettingsColumnsTest {
  private fun source(name: String) = File("src/main/java/dev/psysonic/player/$name").readText()
  private fun page(): String = source("TvSettings.kt").let {
    it.substring(it.indexOf("fun TvSettingsPage("), it.indexOf("fun TvSoundSheet("))
  }

  @Test fun leftReturnsToTheSettingAndNothingElseLeavesTheChoice() {
    assertEquals(TvDetailExit.Back, TvRules.detailExit(FocusDirection.Left))
    assertEquals(TvDetailExit.Stay, TvRules.detailExit(FocusDirection.Up))
    assertEquals(TvDetailExit.Stay, TvRules.detailExit(FocusDirection.Down))
    assertEquals(TvDetailExit.Stay, TvRules.detailExit(FocusDirection.Right))
    // Moves the app makes itself (back to the setting, into a page) go through.
    assertEquals(TvDetailExit.Let, TvRules.detailExit(FocusDirection.Enter))
    assertEquals(TvDetailExit.Let, TvRules.detailExit(FocusDirection.Exit))
  }

  @Test fun theChoiceIsShownButQuieterUntilTheFocusIsIn() {
    assertTrue(TvRules.DETAIL_PREVIEW_ALPHA in 0.4f..0.8f)
    assertTrue(page().contains("alpha = if (inDetail || shown is TvSheet.Lastfm) 1f else TvRules.DETAIL_PREVIEW_ALPHA"))
  }

  @Test fun nothingSlidesInOverTheSettings() {
    val page = page()
    assertFalse(page.contains("slideInHorizontally"))
    assertFalse(page.contains("AnimatedVisibility"))
    assertFalse(page.contains("PanelScrim"))
    // The choice is the sheet's content, drawn in the page's own column.
    assertTrue(page.contains("inline = true"))
  }

  @Test fun theGroupsAreTabsThatPickOnFocus() {
    val page = page()
    assertTrue(page.contains("TvChip(g.label, selected = g == group, selectOnFocus = true, onSelect = { group = g })"))
    assertTrue(page.contains(".focusRestorer(groupsEntry)"))
    assertFalse(source("TvSettings.kt").contains("TvGroupItem"))
  }

  @Test fun everySettingSaysWhatStandsOnTheRight() {
    // A row either shows its choice or clears the column, so nothing of another row lingers.
    val page = page()
    val rows = Regex("TvSettingRow\\(").findAll(page).count()
    val marked = Regex("\\.showing\\(|\\.plain\\(\\)").findAll(page).count()
    assertTrue("rows $rows, marked $marked", marked >= rows)
  }

  @Test fun backInTheChoiceReturnsToTheSetting() {
    assertTrue(page().contains("BackHandler(enabled = inDetail) { closeSheet() }"))
  }

  @Test fun thePlayersSoundSheetStaysASheet() {
    val sound = source("TvSettings.kt").let { it.substring(it.indexOf("fun TvSoundSheet(")) }
    assertTrue(sound.contains("TvSheetPanel("))
    assertFalse(sound.substring(0, sound.indexOf("\n}\n")).contains("inline = true"))
  }

  @Test fun theSettingKeepsAQuietFrameWhileItsChoiceHasTheFocus() {
    assertTrue(TvRules.DETAIL_OWNER_FRAME_ALPHA in 0.3f..0.7f)
    assertTrue(page().contains("if (inDetail && returnTo == focus) Modifier.border("))
  }
}
