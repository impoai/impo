package ai.impo.data

import ai.impo.BuildConfig
import com.clerk.api.Clerk
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.user.User
import com.clerk.api.user.deleteProfileImage
import com.clerk.api.user.reload
import com.clerk.api.user.setProfileImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal object AccountPhotos {
    val configured: Boolean get() = BuildConfig.CLERK_PUBLISHABLE_KEY.isNotBlank()

    fun key(account: Account?): String? = account?.takeIf { configured && !it.development }?.requestScope

    fun user(account: Account?): User? {
        val signedIn = account?.takeIf { configured && !it.development } ?: return null
        return Clerk.user?.takeIf { it.id == signedIn.id }
    }

    fun imageUrl(user: User?): String? = user?.takeIf { it.hasImage }?.imageUrl?.takeIf { it.isNotBlank() }

    suspend fun upload(user: User, jpeg: ByteArray, cache: File) {
        val file = withContext(Dispatchers.IO) {
            File(File(cache, "account-photo").apply { mkdirs() }, "${UUID.randomUUID()}.jpg").apply { writeBytes(jpeg) }
        }
        try { user.setProfileImage(file).valueOrThrow() }
        finally { withContext(NonCancellable + Dispatchers.IO) { file.delete() } }
    }

    suspend fun remove(user: User) { user.deleteProfileImage().valueOrThrow() }

    suspend fun refresh(user: User): User = user.reload().valueOrThrow()

    private fun <T : Any> ClerkResult<T, ClerkErrorResponse>.valueOrThrow(): T = when (this) {
        is ClerkResult.Success -> value
        is ClerkResult.Failure -> throw IllegalStateException(error?.errors?.firstOrNull()?.code ?: "clerk_failure", throwable)
    }
}
