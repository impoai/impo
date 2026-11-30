package ai.impo.ui

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DeliveredSvgInstrumentedTest {
    @Test fun svgIsDrawnAtItsAspectRatioOnWhite() {
        val directory = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        listOf(
            "<svg xmlns='http://www.w3.org/2000/svg' width='200' height='100'><rect x='50' y='25' width='100' height='50' fill='red'/></svg>" to 2.0,
            "<?xml version='1.0'?><svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 200'><rect x='25' y='50' width='50' height='100' fill='red'/></svg>" to 0.5,
        ).forEach { (svg, aspect) ->
            val file = File.createTempFile("delivered", ".svg", directory).apply { writeText(svg) }
            try {
                val bitmap = decodeDeliveredImage(file, 320)
                assertEquals(320, maxOf(bitmap.width, bitmap.height))
                assertEquals(aspect, bitmap.width.toDouble() / bitmap.height, 0.05)
                assertEquals(Color.RED, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
                assertEquals(Color.WHITE, bitmap.getPixel(bitmap.width / 20, bitmap.height / 20))
            } finally { file.delete() }
        }
    }

    @Test fun textThatIsNotSvgStillFails() {
        val file = File.createTempFile("delivered", ".jpg", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        file.writeText("not an image")
        try { decodeDeliveredImage(file, 320); assertTrue("Corrupt images must remain retryable", false) }
        catch (_: Exception) { } finally { file.delete() }
    }
}
