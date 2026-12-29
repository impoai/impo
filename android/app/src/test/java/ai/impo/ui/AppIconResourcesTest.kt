package ai.impo.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class AppIconResourcesTest {
    private val resources = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "android/app/src/main/res") }.first { it.isDirectory }
    private fun xml(path: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File(resources, path))
    private fun Element.android(name: String) = getAttributeNS("http://schemas.android.com/apk/res/android", name)
    private fun elements(path: String, tag: String): List<Element> {
        val nodes = xml(path).getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test fun adaptiveIconKeepsTheSmileInsideTheSafeCircleInBothAppearances() {
        val path = "mipmap-anydpi-v26/impo_icon.xml"
        for (layer in listOf("background", "foreground", "monochrome")) {
            assertEquals("@drawable/impo_icon_$layer", elements(path, layer).single().android("drawable"))
        }
        val art = File(resources, "drawable-nodpi/impo_icon_foreground.png").readTestImage()
        assertEquals(432, art.width)
        assertEquals(art.width, art.height)
        var visible = 0
        for (y in 0 until art.height) for (x in 0 until art.width) {
            if (art.argb[y * art.width + x] ushr 24 < 16) continue
            visible++
            val dx = x - 215.5
            val dy = y - 215.5
            assertTrue(dx * dx + dy * dy <= 132 * 132)
        }
        assertTrue(visible > 10_000)
        val backgrounds = listOf("drawable-nodpi", "drawable-night-nodpi").map {
            val image = File(resources, "$it/impo_icon_background.png").readTestImage()
            assertEquals(art.width, image.width)
            assertEquals(art.height, image.height)
            assertTrue(image.argb.all { pixel -> pixel ushr 24 == 255 })
            image.argb[216 * image.width + 216]
        }
        assertNotEquals(backgrounds.first(), backgrounds.last())
    }

    @Test fun themedIconKeepsTheFaceAndSeparateBody() {
        val path = "drawable/impo_icon_monochrome.xml"
        val layers = elements(path, "path")
        assertEquals(2, layers.size)
        assertTrue(layers.all { it.android("fillColor") == "#FFFFFFFF" && it.android("fillType") == "evenOdd" })
        assertTrue(layers.first().android("pathData").count { it == 'M' } >= 4)
    }
}
