package ai.impo.client

import kotlinx.serialization.encodeToString
import java.io.File
import java.time.Instant

/**
 * What the open space's empty Main Chat draws. A Group draws its opening at once from what this device kept (the open
 * space and its look) while `GET /family` reads in the background; only an answer without the Group changes it.
 */
enum class GroupOpening {
    /** Personal: the Personal opening. */
    Personal,
    /** The open Group: read, or kept and not answered otherwise yet. */
    Group,
    /** The server answered without the open Group, so the app is leaving it. */
    Gone,
}

/** [activeOwnerId] is the open Group, null in Personal; [family] and [familyLoaded] are the last `GET /family` answer. */
fun groupOpening(activeOwnerId: String?, family: Family?, familyLoaded: Boolean): GroupOpening = when {
    activeOwnerId == null -> GroupOpening.Personal
    family != null && family.id.equals(activeOwnerId, ignoreCase = true) -> GroupOpening.Group
    familyLoaded -> GroupOpening.Gone
    else -> GroupOpening.Group
}

/**
 * The open Group as this device kept it, for its pages before `GET /family` answers: its name, the faces and count of
 * its look, and whether the reader owns it. [people] is empty and [count] null while its members were never read.
 */
data class KeptGroup(val name: String, val people: List<LookPerson>, val count: Int?, val owner: Boolean)

/**
 * The kept Group for the open space only: [activeOwnerId] selects its look in [kept], which holds one account's
 * spaces. The context's [activeName] wins over the look's name, because a rename reaches the context first. Null in
 * Personal, and when nothing names the Group.
 */
fun keptGroup(activeOwnerId: String?, activeName: String?, activeRole: String?, kept: KeptSpaces): KeptGroup? {
    activeOwnerId ?: return null
    val look = kept.family(activeOwnerId)
    val name = activeName?.trim()?.takeIf { it.isNotEmpty() } ?: look?.name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return KeptGroup(name, look?.people?.takeIf { look.peopleKnown }.orEmpty(), look?.count, activeRole == "owner")
}

/**
 * The invite code each Group last answered with, per signed-in account. With a [file] the codes outlive the process, as
 * iOS `KeptInviteCode`: the invite sheet shows the kept code at once after a restart and asks again in the background.
 * A code at or past its expiry is never shown.
 */
class KeptInviteCodes(private val file: File? = null) {
    private val codes: HashMap<String, GroupCode> by lazy { HashMap(read()) }

    private fun key(account: String, group: String) = account + "\n" + group.lowercase()

    /** The kept code of [group] for [account] while it is still valid at [now]; an expired or unreadable one is dropped. */
    @Synchronized fun shown(account: String, group: String, now: Instant = Instant.now()): GroupCode? {
        val key = key(account, group)
        val code = codes[key] ?: return null
        if (!code.isCurrent(now)) {
            codes.remove(key)
            write()
            return null
        }
        return code
    }

    /** Keeps the server's answer for [group], replacing what was kept. */
    @Synchronized fun keep(account: String, group: String, code: GroupCode) {
        if (codes[key(account, group)] == code) return
        codes[key(account, group)] = code
        write()
    }

    /** The server refused the reader for [group]: its kept code goes. */
    @Synchronized fun refused(account: String, group: String) { if (codes.remove(key(account, group)) != null) write() }

    /** Signing out of [account] drops its codes. */
    @Synchronized fun forget(account: String) { if (codes.keys.removeAll { it.startsWith(account + "\n") }) write() }

    private fun read(): Map<String, GroupCode> = file?.takeIf { it.isFile }?.let { stored ->
        runCatching { ProtocolJson.decodeFromString<Map<String, GroupCode>>(stored.readText(Charsets.UTF_8)) }.getOrNull()
    }.orEmpty()

    private fun write() {
        val target = file ?: return
        runCatching {
            if (codes.isEmpty()) { target.delete(); return }
            target.parentFile?.mkdirs()
            val temporary = File(target.parentFile, target.name + ".tmp")
            temporary.writeText(ProtocolJson.encodeToString(codes.toMap()), Charsets.UTF_8)
            if (!temporary.renameTo(target)) temporary.delete()
        }
    }
}

/**
 * A refusal ends what this device kept for a space (a Group's invite code, a known-empty chat): signed out (401), no
 * longer allowed (403, `owner_unavailable`) or gone (404). A lost connection or a server failure keeps it.
 */
fun refusesKeptState(error: Throwable): Boolean = error is ApiException &&
    (error.statusCode == 401 || error.statusCode == 403 || error.statusCode == 404 || error.code == "owner_unavailable")
