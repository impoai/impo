package ai.impo.data

import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest

internal class PersonalAgentPhotos(private val root: File) {
    internal fun file(scope: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(scope.toByteArray(Charsets.UTF_8))
        return File(root, hash.joinToString("") { "%02x".format(it) } + ".jpg")
    }

    @Synchronized
    fun remove(scope: String) {
        val file = file(scope)
        AtomicFile(file).delete()
        check(!file.exists())
    }
}
