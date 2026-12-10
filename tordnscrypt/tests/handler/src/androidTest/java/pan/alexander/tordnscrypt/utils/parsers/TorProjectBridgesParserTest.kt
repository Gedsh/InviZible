package pan.alexander.tordnscrypt.utils.parsers

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.bridges.ParseBridgesResult
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class TorProjectBridgesParserTest {
    private val parser = TorProjectBridgesParser()

    private fun imageData(width: Int, height: Int, format: Bitmap.CompressFormat): ByteArray {
        val source = createBitmap(width, height)
        return try {
            source.eraseColor(Color.GREEN)
            ByteArrayOutputStream().use {
                assertTrue(source.compress(format, 100, it))
                it.toByteArray()
            }
        } finally {
            source.recycle()
        }
    }

    private fun captchaHtml(data: ByteArray, mimeType: String = "png"): String = """
        <img src="data:image/$mimeType;base64,${Base64.encodeToString(data, Base64.NO_WRAP)}">
        <form method="POST">
        <input type="hidden" name="challenge" value="challenge_123">
        <button type="submit">Submit</button>
        </form>
    """.trimIndent()

    private fun checkImage(width: Int, height: Int, check: (Bitmap) -> Unit) {
        captchaHtml(imageData(width, height, Bitmap.CompressFormat.PNG)).byteInputStream().use {
            val (bitmap, challenge) = parser.parseCaptchaImage(it)
            try {
                assertEquals("challenge_123", challenge)
                check(bitmap)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun normalCaptchaKeepsOriginalResolutionAndPixels() = checkImage(300, 100) {
        assertEquals(300, it.width)
        assertEquals(100, it.height)
        assertEquals(Color.GREEN, it[150, 50])
    }

    @Test fun captchaAtLimitIsNotDownsampled() = checkImage(1024, 256) {
        assertEquals(1024, it.width)
        assertEquals(256, it.height)
    }

    @Test fun largeCaptchaIsDownsampledDuringDecode() = checkImage(4096, 2048) {
        assertEquals(1024, it.width)
        assertEquals(512, it.height)
        assertTrue(it.allocationByteCount <= 1024 * 1024 * 4)
    }

    @Test fun portraitCaptchaUsesHeightForSampling() = checkImage(512, 4096) {
        assertEquals(128, it.width)
        assertEquals(1024, it.height)
    }

    @Test fun oddJpegDimensionsStayWithinLimit() {
        val html = captchaHtml(imageData(2049, 65, Bitmap.CompressFormat.JPEG), "jpeg")
        html.byteInputStream().use {
            val (bitmap, challenge) = parser.parseCaptchaImage(it)
            try {
                assertEquals("challenge_123", challenge)
                assertTrue(bitmap.width in 1..1024)
                assertTrue(bitmap.height in 1..1024)
                assertTrue(bitmap.allocationByteCount <= 1024 * 1024 * 4)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test(expected = IllegalStateException::class)
    fun undecodableImageIsRejected() {
        captchaHtml(byteArrayOf(1, 2, 3)).byteInputStream().use { parser.parseCaptchaImage(it) }
    }

    @Test fun bridgesResponseWithCaptchaUsesBoundedDecode() {
        captchaHtml(imageData(2048, 2048, Bitmap.CompressFormat.PNG)).byteInputStream().use {
            val result = parser.parseBridges(it) as ParseBridgesResult.RecaptchaChallenge
            try {
                assertEquals(1024, result.captcha.width)
                assertEquals(1024, result.captcha.height)
                assertEquals("challenge_123", result.secretCode)
            } finally {
                result.captcha.recycle()
            }
        }
    }
}
