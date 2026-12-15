package dev.psysonic.player

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings › Last.fm: the sign-in as a QR code for the phone. */
class TvLastfmTest {
  /** As long as a real one: key and token have 32 characters each. */
  private val page = "https://www.last.fm/api/auth/?api_key=${"0123456789abcdef".repeat(2)}&token=${"AbCdEfGhIjKlMnOp".repeat(2)}"

  @Test fun asksForACodeOnlyWhileThereIsNone() {
    val none = TvLastfmInfo(connected = false, user = "", reconnect = false, url = "", failed = false)
    assertTrue(none.needsCode)
    assertFalse(none.copy(url = page).needsCode)
    assertFalse(none.copy(connected = true).needsCode)
    // Refused: the new try is the user's, not an endless loop.
    assertFalse(none.copy(failed = true).needsCode)
  }

  @Test fun theLongSignInAddressStillReadsWithThePInTheMiddle() {
    val rows = TvQr.matrix(page)
    val box = TvQr.logoBox(rows.size)
    val scale = 4
    val side = (rows.size + 2 * TvQr.QUIET_ZONE) * scale
    val pixels = IntArray(side * side) { i ->
      val x = i % side / scale - TvQr.QUIET_ZONE
      val y = i / side / scale - TvQr.QUIET_ZONE
      val dark = rows.getOrNull(y)?.getOrNull(x) == true && !(y in box && x in box)
      if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }
    val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
    assertEquals(page, QRCodeReader().decode(bitmap).text)
  }

  @Test fun itsModulesStayLargeEnoughForAPhoneAcrossTheRoom() {
    // 240 dp are 480 px on a 1080p TV; whole pixels per module.
    val modules = TvQr.matrix(page).size + 2 * TvQr.QUIET_ZONE
    assertTrue("$modules modules", 480 / modules >= 6)
  }
}
