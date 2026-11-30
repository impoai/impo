package ai.impo.data

import org.junit.Assert.*
import org.junit.Test

/**
 * F12 (contracts/family.md, "Why a header, not Clerk's active organization"): Impo never uses a Clerk active
 * organization. A session that began while the person was in a Family carries that organization, and Clerk refuses a
 * token request that names it once the Family is dissolved or the person left (404
 * `organization_not_found_or_unauthorized`). iOS and Web therefore set such a session to no organization before a token
 * request. clerk-android-api 1.0.1 needs no such step: it asks with the session id only, and Clerk mints the token for
 * the session's current organization, which Clerk clears with the organization or the membership. Later SDKs (1.3.0)
 * send the cached `lastActiveOrganizationId` as `organization_id`, as clerk-ios does. This test fails on such an SDK, so
 * an upgrade has to bring the iOS/Web rule with it.
 */
class ClerkTokenRequestTest {
    @Test fun sessionTokenRequestNamesNoOrganization() {
        val requests = Class.forName("com.clerk.api.network.api.SessionApi").declaredMethods.filter { it.name == "tokens" }
        assertTrue("SessionApi.tokens is gone: check what the SDK's token request sends", requests.isNotEmpty())
        val parameters = requests.flatMap { method -> method.parameterAnnotations.flatMap { it.asList() } }.map { annotation ->
            val type = annotation.annotationClass.java
            "${type.name}:${runCatching { type.getMethod("value").invoke(annotation) }.getOrNull()}"
        }
        // Retrofit's annotations are readable here, so a missing field is really missing.
        assertTrue(parameters.toString(), "retrofit2.http.Path:id" in parameters)
        assertFalse(parameters.toString(), parameters.any { it.endsWith(":organization_id") })
    }
}
