package ai.impo.data

import ai.impo.client.AppRelease
import org.junit.Assert.*
import org.junit.Test

class ApkVerdictTest {
    private val sha = "ab".repeat(32)
    private val release = AppRelease("0.1.6", 7, "https://impo.ai/android.apk", "28", sha, 1000, "https://impo.ai/android/releases/0.1.6-7/impo.apk")
    private val installed = ApkIdentity("ai.impo.android", 6, setOf("cert"))
    private val archive = ApkIdentity("ai.impo.android", 7, setOf("cert"))

    @Test fun acceptsOnlyTheNamedNewerBuildWithTheFeedDigestAndTheInstalledSigner() {
        assertTrue(ApkVerdict.accept(release, 1000, sha, archive, installed))
        assertFalse(ApkVerdict.accept(release, 999, sha, archive, installed))
        assertFalse(ApkVerdict.accept(release, 1000, "cd".repeat(32), archive, installed))
        assertFalse(ApkVerdict.accept(release, 1000, sha, null, installed))
        assertFalse(ApkVerdict.accept(release, 1000, sha, archive.copy(packageName = "ai.impo.other"), installed))
        assertFalse(ApkVerdict.accept(release, 1000, sha, archive.copy(versionCode = 8), installed))
        assertFalse(ApkVerdict.accept(release, 1000, sha, archive, installed.copy(versionCode = 7)))
        assertFalse(ApkVerdict.accept(release, 1000, sha, archive.copy(signers = setOf("other")), installed))
        assertFalse(ApkVerdict.accept(release, 1000, sha, archive.copy(signers = setOf("cert", "other")), installed))
        assertFalse(ApkVerdict.accept(release, 1000, sha, archive.copy(signers = emptySet()), installed.copy(signers = emptySet())))
        assertFalse(ApkVerdict.accept(release.copy(sha256 = null, size = null, downloadUrl = null), 1000, sha, archive, installed))
    }

    @Test fun downloadsAreObsoleteOnceTheInstalledBuildIsTheSameOrHigher() {
        assertTrue(ApkVerdict.obsolete(7, 7)); assertTrue(ApkVerdict.obsolete(7, 8)); assertFalse(ApkVerdict.obsolete(8, 7))
    }
}
