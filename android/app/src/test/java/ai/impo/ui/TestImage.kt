package ai.impo.ui

import java.io.File

internal class TestImage(val argb: IntArray, val width: Int, val height: Int)

internal fun File.readTestImage(): TestImage {
    System.setProperty("java.awt.headless", "true")
    val image = Class.forName("javax.imageio.ImageIO").getMethod("read", File::class.java).invoke(null, this)
    val type = image.javaClass
    val width = type.getMethod("getWidth").invoke(image) as Int
    val height = type.getMethod("getHeight").invoke(image) as Int
    val int = Int::class.javaPrimitiveType
    val argb = type.getMethod("getRGB", int, int, int, int, IntArray::class.java, int, int).invoke(image, 0, 0, width, height, null, 0, width) as IntArray
    return TestImage(argb, width, height)
}
