package ai.impo.photos

import ai.impo.data.FamilyLibrarySharer
import android.content.ContentResolver
import android.content.ContextWrapper
import android.os.Build
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** The JVM Android stubs report API 0: an unsupported runtime must return before any media resolver read. */
class PhotoAssetsCompatibilityTest {
    private class NoMediaContext : ContextWrapper(null) {
        var reads = 0
        override fun getContentResolver(): ContentResolver {
            reads++
            error("The unsupported runtime must not read MediaStore")
        }
    }

    @Test fun noThumbnailReadBeforeAndroid10() = runBlocking {
        assertTrue(Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
        val context = NoMediaContext()
        assertNull(PhotoAssets.thumbnail(context, "content://media/external/images/media/1", 160))
        assertEquals(0, context.reads)
    }

    @Test fun noOriginalLocationReadBeforeAndroid10() = runBlocking {
        assertTrue(Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
        val context = NoMediaContext()
        assertNull(FamilyLibrarySharer.coordinates(context, "content://media/external/images/media/1"))
        assertEquals(0, context.reads)
    }
}
