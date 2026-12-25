/*
 * Android-On-Screen — unit tests for QR generation of the connect URL (M2).
 *
 * Exercises the same zxing core code path MainActivity.generateQr() uses
 * (pure Java; only the Bitmap rasterization is Android-side, skipped here).
 *
 * GPL-2.0-only, see the COPYING file at the repository root.
 */

package com.androidonscreen.app

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeTest {

    private fun encode(url: String, size: Int = 220): BitMatrix {
        val hints = HashMap<EncodeHintType, Any>()
        hints[EncodeHintType.ERROR_CORRECTION] = ErrorCorrectionLevel.M
        hints[EncodeHintType.MARGIN] = 1
        return QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, size, size, hints)
    }

    @Test
    fun encodesRealConnectUrl() {
        val url = "http://192.168.0.164:5800/vnc.html?autoconnect=true&show_dot=true&host=192.168.0.164&port=5900"
        val matrix = encode(url)
        assertEquals(220, matrix.width)
        assertEquals(220, matrix.height)
        // a QR code with a finder pattern must have dark modules somewhere
        var dark = 0
        for (x in 0 until matrix.width) {
            for (y in 0 until matrix.height) {
                if (matrix.get(x, y)) dark++
            }
        }
        assertTrue("expected a meaningful number of dark modules, got $dark", dark > 220)
    }

    @Test
    fun encodesLoopbackUrlToo() {
        val url = "http://127.0.0.1:5800/vnc.html?autoconnect=true&show_dot=true&host=127.0.0.1&port=5900"
        val matrix = encode(url)
        assertNotNull(matrix)
        assertEquals(220, matrix.width)
    }

    @Test(expected = Exception::class)
    fun rejectsPathologicallyLongInput() {
        // sanity: the activity catches this and keeps the URL text copyable
        encode("http://192.168.0.1/" + "a".repeat(5000))
    }
}