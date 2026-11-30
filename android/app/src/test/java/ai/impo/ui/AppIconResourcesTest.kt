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

    @Test fun adaptiveIconUsesWaterAndSuppliesAThemedLayer() {
        val path = "mipmap-anydpi-v26/impo_icon.xml"
        assertEquals("@drawable/impo_icon_water", elements(path, "background").single().android("drawable"))
        assertEquals("@drawable/impo_icon_foreground", elements(path, "foreground").single().android("drawable"))
        assertEquals("@drawable/impo_icon_monochrome", elements(path, "monochrome").single().android("drawable"))
        assertTrue(File(resources, "drawable-nodpi/impo_icon_water.png").isFile)
        assertTrue(File(resources, "drawable-nodpi/avatar_impo.png").isFile)
        assertFalse(File(resources, "drawable/impo_icon_background.xml").exists())
    }

    @Test fun foregroundAndMonochromeKeepIdenticalSafeGeometry() {
        val foreground = "drawable/impo_icon_foreground.xml"
        val monochrome = "drawable/impo_icon_monochrome.xml"
        val fg = elements(foreground, "path")
        val mono = elements(monochrome, "path")
        assertEquals(listOf("#FFFFFFFF", "#FFE0914D"), fg.map { it.android("fillColor") })
        assertEquals(listOf("#FFFFFFFF", "#FFFFFFFF"), mono.map { it.android("fillColor") })
        assertEquals(fg.map { it.android("pathData") }, mono.map { it.android("pathData") })
        for (attribute in listOf("width", "height", "viewportWidth", "viewportHeight")) {
            assertEquals(xml(foreground).documentElement.android(attribute), xml(monochrome).documentElement.android(attribute))
        }
        val fgGroups = elements(foreground, "group")
        val monoGroups = elements(monochrome, "group")
        assertEquals(fgGroups.size, monoGroups.size)
        fgGroups.zip(monoGroups).forEach { (a, b) ->
            for (attribute in listOf("translateX", "translateY", "scaleX", "scaleY")) assertEquals(a.android(attribute), b.android(attribute))
        }
        // The shared source artwork sits in a 1,254-unit canvas, centered inside the 108 dp layer.
        // Its canvas is smaller than the 66 dp safe zone; both layers retain the same placement.
        val viewport = xml(foreground).documentElement.android("viewportWidth").toFloat()
        assertTrue(1254f / viewport * 108f <= 66f)
        assertEquals((viewport - 1254f) / 2f, fgGroups.first().android("translateX").toFloat(), .01f)
        assertEquals(fgGroups.first().android("translateX"), fgGroups.first().android("translateY"))
    }
}
