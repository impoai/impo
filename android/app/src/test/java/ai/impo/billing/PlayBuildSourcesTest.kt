package ai.impo.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlayBuildSourcesTest {
    private val android = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .map { it.resolve("android") }.first { it.resolve("app/src/main/AndroidManifest.xml").isFile }
    private val shipped = listOf("app/src/main", "app/src/play", "app/src/debug", "app/src/release", "client/src/main", "voiceinput/src/main")
    private val text = setOf("kt", "java", "xml", "kts", "json", "properties", "pro", "txt", "html", "js", "css", "md")

    @Test fun theGooglePlayBuildCarriesNoOtherPaymentProvider() {
        val files = shipped.map(android::resolve).filter(File::isDirectory)
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension.lowercase() in text } }
        assertTrue("the shared sources were found", files.size > 100)
        val found = files.filter { it.readText().contains("stripe", ignoreCase = true) }.map { it.relativeTo(android).path }
        assertEquals("Stripe Checkout belongs to app/src/apk only (contracts/subscriptions.md, Stripe from the Android direct APK)", emptyList<String>(), found)
    }
}
