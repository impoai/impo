package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class AppReleaseTest {
    private val release = """{"schemaVersion":1,"platform":"android","channel":"apk","latest":{"version":"0.1.5","build":6,"minimumSystemVersion":"28","url":"https://impo.ai/android.apk"}}"""
    private val sha = "ab".repeat(32)
    private val downloadable = release.replace("\"url\"", "\"apk\":{\"sha256\":\"$sha\",\"size\":123456,\"url\":\"https://impo.ai/android/releases/0.1.5-6/impo.apk\"},\"url\"")
    @Test fun comparesBuildsNumericallyAndRejectsIncompatibleUnsafeAndWrongChannelData() {
        assertEquals(6, AppRelease.answer(release, 5, 35)?.release?.build)
        assertNull(AppRelease.answer(release, 6, 35)?.release); assertNull(AppRelease.answer(release, 7, 35)?.release)
        for (raw in listOf("bad json", release.replace("android\"", "ios\""), release.replace("\"apk\"", "\"testflight\""), release.replace("impo.ai/android", "evil.test/android"), release.replace("\"28\"", "\"36\""), release.replace("\"build\":6", "\"build\":-1"), release.replace("\"schemaVersion\":1", "\"schemaVersion\":2")))
            assertNull(raw, AppRelease.answer(raw, 5, 35)?.release)
    }
    @Test fun optionalDownloadFieldsComeTogetherAndAreStrictlyValidated() {
        assertFalse(AppRelease.answer(release, 5, 35)!!.release!!.downloadable)
        val parsed = AppRelease.answer(downloadable, 5, 35)!!.release!!
        assertTrue(parsed.downloadable); assertEquals(sha, parsed.sha256); assertEquals(123456L, parsed.size)
        assertEquals("https://impo.ai/android/releases/0.1.5-6/impo.apk", parsed.downloadUrl)
        for (raw in listOf(downloadable.replace(sha, "AB".repeat(32)), downloadable.replace(sha, "ab".repeat(31)), downloadable.replace(sha, "ab".repeat(31) + "zz"),
            downloadable.replace("123456", "0"), downloadable.replace("123456", "-5"), downloadable.replace("123456", "${AppRelease.MAX_APK_BYTES + 1}"),
            downloadable.replace("0.1.5-6", "0.1.4-6"), downloadable.replace("0.1.5-6", "0.1.5-7"), downloadable.replace("https://impo.ai/android/releases", "https://evil.test/android/releases"),
            downloadable.replace("https://impo.ai/android/releases", "http://impo.ai/android/releases"), downloadable.replace("impo.apk\"", "impo.apk?x=1\""),
            downloadable.replace(",\"size\":123456", ""), downloadable.replace("\"sha256\":\"$sha\",", "")))
            assertFalse(raw, AppRelease.answer(raw, 5, 35)!!.release!!.downloadable)
    }

    @Test fun aHandCheckOriginReplacesOnlyTheArtifactHost() {
        val local = downloadable.replace("https://impo.ai/android/releases", "http://127.0.0.1:8765/android/releases")
        assertFalse(AppRelease.answer(local, 5, 35)!!.release!!.downloadable)
        val parsed = AppRelease.answer(local, 5, 35, apkOrigin = "http://127.0.0.1:8765/")!!.release!!
        assertEquals("http://127.0.0.1:8765/android/releases/0.1.5-6/impo.apk", parsed.downloadUrl)
        assertFalse(AppRelease.answer(downloadable, 5, 35, apkOrigin = "http://127.0.0.1:8765")!!.release!!.downloadable)
        assertNull(AppRelease.answer(local.replace("https://impo.ai/android.apk", "http://127.0.0.1:8765/android.apk"), 5, 35, apkOrigin = "http://127.0.0.1:8765")!!.release)
    }

    @Test fun legacyFlatFieldsDoNotSelectAnArtifact() {
        val legacy = release.replace("\"url\"", "\"sha256\":\"$sha\",\"size\":123456,\"downloadUrl\":\"https://impo.ai/android/releases/0.1.5-6/impo.apk\",\"url\"")
        assertFalse(AppRelease.answer(legacy, 5, 35)!!.release!!.downloadable)
    }

    @Test fun answerSeparatesNoNewerReleaseFromNoAnswer() {
        assertEquals(AppReleaseAnswer(null), AppRelease.answer(release, 6, 35))
        assertEquals(AppReleaseAnswer(null), AppRelease.answer("""{"schemaVersion":1,"platform":"android","channel":"apk","latest":null}""", 5, 35))
        assertEquals(6, AppRelease.answer(downloadable, 5, 35)?.release?.build)
        for (raw in listOf("bad json", release.replace("\"apk\"", "\"testflight\""), release.replace("\"schemaVersion\":1", "\"schemaVersion\":2")))
            assertNull(raw, AppRelease.answer(raw, 5, 35))
    }
    @Test fun downloadResumesAPartialFileAndRejectsWrongOrOversizedBytes() = runBlocking {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        MockWebServer().use { server ->
            val target = AppRelease("0.1.5", 6, "https://impo.ai/android.apk", "28", digest, bytes.size.toLong(), server.url("/impo.apk").toString())
            val download = AppReleaseDownload(OkHttpClient())
            val part = File.createTempFile("impo", ".part")
            part.writeBytes(bytes.copyOf(50_000))
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 50000-199999/200000").setBody(Buffer().write(bytes, 50_000, 150_000)))
            val progress = mutableListOf<Long>()
            assertEquals(AppReleaseDownload.Outcome.DONE, download.fetch(target, part) { progress.add(it) })
            assertEquals(50_000L, progress.first())
            assertEquals(200_000L, progress.last())
            assertEquals("bytes=50000-", server.takeRequest().getHeader("Range"))
            assertArrayEquals(bytes, part.readBytes())
            part.delete()
            server.enqueue(MockResponse().setBody(Buffer().write(bytes.copyOf().also { it[0] = 9 })))
            assertEquals(AppReleaseDownload.Outcome.REJECTED, download.fetch(target, part)); assertFalse(part.exists())
            server.enqueue(MockResponse().setBody(Buffer().write(bytes + bytes)))
            assertEquals(AppReleaseDownload.Outcome.REJECTED, download.fetch(target, part)); assertFalse(part.exists())
            server.enqueue(MockResponse().setResponseCode(503))
            assertEquals(AppReleaseDownload.Outcome.RETRY, download.fetch(target, part))
        }
    }
    @Test fun publicRequestSendsNoIdentityAndFailsOpenOnHttpHtmlAndLargeBodies() = runBlocking {
        MockWebServer().use { server ->
            val client = AppReleaseClient(server.url("/").toString())
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(release))
            assertEquals(6, client.answer(5, 35)?.release?.build)
            val request = server.takeRequest()
            assertEquals("/app-releases/android-apk.json", request.path)
            assertNull(request.getHeader("Authorization")); assertNull(request.getHeader("Cookie"))
            for (response in listOf(MockResponse().setResponseCode(503), MockResponse().setHeader("Content-Type", "text/html").setBody(release), MockResponse().setHeader("Content-Type", "application/json").setBody(" ".repeat(8193) + release))) {
                server.enqueue(response); assertNull(client.answer(5, 35))
            }
        }
    }
}
