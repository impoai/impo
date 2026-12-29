package ai.impo.client

import kotlinx.serialization.Serializable
import java.nio.CharBuffer
import java.security.MessageDigest
import java.util.UUID

@Serializable data class DriveTextBase(val versionId: String, val sha256: String)

@Serializable data class DriveTextSave(val id: String, val text: String, val replacementBase: String? = null)

@Serializable data class DriveTextSaved(val version: DriveVersion, val text: String, val writtenHash: String)

@Serializable data class DriveTextRefusal(val message: String? = null, val conflict: DriveVersion? = null)

@Serializable data class DriveWriting(
    val key: String,
    val name: String,
    val parentId: String?,
    val itemId: String = key,
    val base: DriveTextBase? = null,
    val draft: String? = null,
    val sending: DriveTextSave? = null,
    val waiting: String? = null,
    val saved: DriveTextSaved? = null,
    val refusal: DriveTextRefusal? = null,
    val savedAsNew: Boolean = false,
) {
    val unsaved: String? get() = waiting ?: sending?.text
    val isNew: Boolean get() = base == null
    val hasLocalText: Boolean get() = draft != null || sending != null
    val canSend: Boolean get() = sending != null && refusal == null
    val empty: Boolean get() = !hasLocalText && saved == null

    fun answered(shown: DriveVersion?): DriveTextSaved? = saved?.takeIf { shown == null || it.version.number >= shown.number }

    fun keep(text: String, shown: DriveTextBase?, originalHash: String): DriveWriting {
        if (draft != null || sending != null) return copy(draft = text)
        val last = saved
        val basis = if (last != null && (last.version.sha256 == originalHash || last.writtenHash == originalHash)) {
            DriveTextBase(last.version.id, originalHash)
        } else shown ?: base
        return copy(draft = text, base = basis)
    }

    fun finish(text: String, id: String = newId()): DriveWriting {
        if (unsaved == text && refusal == null || unsaved == null && (base?.sha256 == hash(text) || isNew && text.isBlank()))
            return copy(draft = null)
        if (sending != null && refusal == null) return copy(draft = null, waiting = text.takeUnless { it == sending.text })
        return copy(draft = null, sending = DriveTextSave(id, text), waiting = null, refusal = null)
    }

    fun accepted(version: DriveVersion, combined: String?, id: String = newId()): DriveWriting {
        val sent = sending ?: return this
        val writtenHash = hash(sent.text)
        val nextHash = if (draft != null || waiting != null) writtenHash else version.sha256
        return copy(base = DriveTextBase(version.id, nextHash), sending = waiting?.let { DriveTextSave(id, it) }, waiting = null,
            saved = DriveTextSaved(version, combined ?: sent.text, writtenHash), refusal = null)
    }

    fun refused(reason: DriveTextRefusal, id: String = newId()): DriveWriting =
        copy(sending = waiting?.let { DriveTextSave(id, it) } ?: sending, waiting = null, refusal = reason)

    fun gone(newItemId: String = newId(), newSaveId: String = newId()): DriveWriting = when {
        !isNew && sending != null -> copy(itemId = newItemId, base = null, saved = null, savedAsNew = true,
            sending = DriveTextSave(newSaveId, waiting ?: sending.text), waiting = null)
        parentId != null -> copy(parentId = null)
        else -> refused(DriveTextRefusal())
    }

    fun retry(id: String = newId()): DriveWriting {
        val sent = sending ?: return this
        return if (refusal != null) copy(sending = DriveTextSave(id, sent.text), refusal = null) else this
    }

    fun replace(id: String = newId()): DriveWriting {
        val current = refusal?.conflict ?: return this
        return copy(sending = sending?.copy(id = id, replacementBase = current.id), refusal = null)
    }

    fun closeEditor() = copy(draft = null, base = if (unsaved == null) saved?.version?.let { DriveTextBase(it.id, it.sha256) } ?: base else base)

    fun discard(): DriveWriting = if (refusal != null || isNew) copy(sending = null, waiting = null, refusal = null).closeEditor() else closeEditor()

    companion object {
        const val MAX_BYTES = 1024 * 1024
        fun newId(): String = UUID.randomUUID().toString()
        fun hash(text: String): String = hash(text.toByteArray(Charsets.UTF_8))
        fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun accepts(text: String): Boolean = text.isNotEmpty() && '\u0000' !in text && runCatching {
            Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text)).remaining() <= MAX_BYTES
        }.getOrDefault(false)
    }
}
