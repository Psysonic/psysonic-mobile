package dev.psysonic.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** From the full-screen player to the song's artist and album: the names and the "Mehr" sheet. */
class TvSongLinksTest {
  private fun source(name: String) = File("src/main/java/dev/psysonic/player/$name").readText()

  private fun song(artistId: String? = "ar-1", albumId: String? = "al-1") = TvSong(
    id = "s-1", title = "Song", artist = "Band", album = "Album", albumId = albumId, coverArt = null,
    duration = 200.0, suffix = "flac", artistId = artistId,
  )

  @Test fun bothNamesLeadToTheirPageOnTheSongsServer() {
    val opened = mutableListOf<String>()
    val links = TvSongLinks.of(song(), "server-2", { id, s -> opened += "artist $id $s" }, { id, s -> opened += "album $id $s" })
    links.artist!!()
    links.album!!()
    assertEquals(listOf("artist ar-1 server-2", "album al-1 server-2"), opened)
  }

  @Test fun aMissingOrBlankIdLeavesThatNamePlain() {
    val links = TvSongLinks.of(song(artistId = " ", albumId = null), "server-1", { _, _ -> }, { _, _ -> })
    assertNull(links.artist)
    assertNull(links.album)
    assertFalse(links.any)
    assertTrue(TvSongLinks.of(song(artistId = null), "server-1", { _, _ -> }, { _, _ -> }).any)
  }

  @Test fun nothingPlayingHasNoLinks() {
    assertFalse(TvSongLinks.of(null, "server-1", { _, _ -> }, { _, _ -> }).any)
  }

  @Test fun theSheetListsTheArtistFirstWithTheNames() {
    val links = TvSongLinks.of(song(), "server-1", { _, _ -> }, { _, _ -> })
    assertEquals(listOf("Band", "Album"), links.goTo().map { it.note })
    val onlyAlbum = TvSongLinks.of(song(artistId = null), "server-1", { _, _ -> }, { _, _ -> })
    assertEquals(listOf("Album"), onlyAlbum.goTo().map { it.note })
  }

  @Test fun thePlayerAndTheSheetUseThem() {
    val player = source("TvNowPlaying.kt")
    assertTrue(player.contains("TvSongLinks.of(current, server.id, onOpenArtist, onOpenAlbum)"))
    assertTrue(player.contains("TvSoundSheet(web, goTo = links.goTo())"))
    assertTrue(player.contains("TvSongTitle(current, big = true, links = links)"))
    val settings = source("TvSettings.kt")
    assertTrue(settings.contains("sheet.goTo.forEachIndexed"))
  }

  @Test fun bothPlayerPlacesOpenTheDetailOverThePlayer() {
    val home = source("TvHome.kt")
    assertEquals(2, Regex("TvNowPlaying\\(web, server, player, openArtistFromPlayer, openAlbumFromPlayer\\)").findAll(home).count())
    assertTrue(home.contains("details.add(TvDetail.Artist(id, serverId))"))
    assertTrue(home.contains("details.add(TvDetail.Album(id, serverId))"))
  }

  @Test fun bandAndAlbumStandOnTwoLinesAndLongNamesGlide() {
    val links = source("TvSongLinks.kt")
    val row = links.substringAfter("internal fun TvSongLinkRow(").substringBefore("\n}\n")
    assertTrue(row.contains("Column {"))
    assertFalse(row.contains("Row("))
    val link = links.substringAfter("private fun TvSongLink(")
    // A name with a page and one without: both glide, none ends in an ellipsis.
    assertEquals(2, Regex("TvGlidingLabel\\(").findAll(link).count())
    assertFalse(link.contains("Ellipsis"))
    // The focus frame hugs the name instead of spanning the line.
    assertTrue(link.contains("fit = true"))
    assertTrue(source("TvGlide.kt").contains("if (fit && width > 0) Modifier.widthIn(max = natural)"))
  }
}
