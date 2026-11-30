package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** A saved website login (contracts/vault.md). The list never carries a password. */
@Serializable data class VaultLogin(val id: String, val name: String, val username: String, val websites: List<String>, val updatedAt: String)
@Serializable data class VaultOverview(val enabled: Boolean, val logins: List<VaultLogin>)
/** One login with its password, for the owner's edit screen only; never log, cache or persist it. */
@Serializable data class VaultLoginDetail(
    val id: String, val name: String, val username: String, val websites: List<String>, val updatedAt: String, val password: String,
) { override fun toString() = "VaultLoginDetail(id=$id, name=$name, password=<redacted>)" }
@Serializable internal data class VaultDeletion(val deleted: Boolean)

/** The add/edit form. Websites keep blank rows while editing; the server stores each as a host. */
data class VaultLoginDraft(val name: String = "", val username: String = "", val password: String = "", val websites: List<String> = listOf("")) {
    val sites get() = websites.map { it.trim() }.filter { it.isNotEmpty() }
    val valid get() = name.isNotBlank() && name.trim().length <= 120 && username.length <= 512 && password.isNotEmpty() && password.length <= 1024 &&
        sites.size in 1..10 && sites.all { it.length <= 2048 } && listOf(name, username, password).none { '\u0000' in it }
    /** A create body carries the client-chosen [id]; an update omits the password when it is unchanged. */
    fun body(id: String? = null, savedPassword: String? = null): JsonObject = buildJsonObject {
        id?.let { put("id", it) }
        put("name", name.trim()); put("username", username)
        if (password != savedPassword) put("password", password)
        putJsonArray("websites") { sites.forEach { add(it) } }
    }
    override fun toString() = "VaultLoginDraft(name=$name, password=<redacted>, websites=$sites)"
    companion object {
        fun from(detail: VaultLoginDetail) = VaultLoginDraft(detail.name, detail.username, detail.password, detail.websites.ifEmpty { listOf("") })
    }
}

/** The saved login a sign-in form updates: the first one whose websites cover the host. */
fun vaultLoginFor(logins: List<VaultLogin>, website: String): VaultLogin? =
    logins.firstOrNull { login -> login.websites.any { site -> website == site || website.endsWith(".$site") } }

/** The follow-up a sign-in form sends; it names the website, never the login. */
fun signInMessage(website: String) = "I saved my login for $website. Please sign in."
