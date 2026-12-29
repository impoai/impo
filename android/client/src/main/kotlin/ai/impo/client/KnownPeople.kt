package ai.impo.client

import java.io.File
import kotlinx.serialization.Serializable

@Serializable data class KnownPerson(val person: FamilyPerson, val groups: List<String> = emptyList()) {
    val id: String get() = person.userId
}
@Serializable internal data class KnownPeopleResponse(val people: List<KnownPerson> = emptyList())

data class AccountKnownPeople(val account: String, val people: List<KnownPerson>)

class KeptKnownPeople(private val file: File? = null) {
    private val people: HashMap<String, List<KnownPerson>> by lazy { HashMap(read()) }

    @Synchronized fun shown(account: String): List<KnownPerson> = people[account].orEmpty()

    @Synchronized fun keep(account: String, list: List<KnownPerson>) {
        if (people[account] == list) return
        people[account] = list
        write()
    }

    @Synchronized fun forget(account: String) { if (people.remove(account) != null) write() }

    private fun read(): Map<String, List<KnownPerson>> = file?.takeIf { it.isFile }?.let { stored ->
        runCatching { ProtocolJson.decodeFromString<Map<String, List<KnownPerson>>>(stored.readText(Charsets.UTF_8)) }.getOrNull()
    }.orEmpty()

    private fun write() = writeKept(file, people.isEmpty()) { ProtocolJson.encodeToString(people.toMap()) }
}

@Serializable data class InviteTextNote(val name: String, val phone: String)

class InviteTextNotes(private val file: File? = null) {
    private val notes: LinkedHashMap<String, LinkedHashMap<String, InviteTextNote>> by lazy {
        LinkedHashMap(read().mapValues { LinkedHashMap(it.value) })
    }

    private fun key(account: String, group: String) = account + "\n" + group.lowercase()

    @Synchronized fun note(account: String, group: String, memberId: String): InviteTextNote? = notes[key(account, group)]?.get(memberId)

    @Synchronized fun remember(account: String, group: String, memberId: String, name: String, phone: String) {
        val kept = notes.getOrPut(key(account, group)) { LinkedHashMap() }
        val note = InviteTextNote(name, phone)
        if (kept[memberId] == note) return
        kept.remove(memberId)
        kept[memberId] = note
        while (kept.size > LIMIT) kept.remove(kept.keys.first())
        write()
    }

    @Synchronized fun forget(account: String) { if (notes.keys.removeAll { it.startsWith(account + "\n") }) write() }

    private fun read(): Map<String, Map<String, InviteTextNote>> = file?.takeIf { it.isFile }?.let { stored ->
        runCatching { ProtocolJson.decodeFromString<Map<String, Map<String, InviteTextNote>>>(stored.readText(Charsets.UTF_8)) }.getOrNull()
    }.orEmpty()

    private fun write() = writeKept(file, notes.isEmpty()) { ProtocolJson.encodeToString(notes.mapValues { it.value.toMap() }) }

    companion object {
        const val LIMIT = 200
    }
}

private fun writeKept(target: File?, empty: Boolean, text: () -> String) {
    target ?: return
    runCatching {
        if (empty) { target.delete(); return }
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, target.name + ".tmp")
        temporary.writeText(text(), Charsets.UTF_8)
        if (!temporary.renameTo(target)) temporary.delete()
    }
}
