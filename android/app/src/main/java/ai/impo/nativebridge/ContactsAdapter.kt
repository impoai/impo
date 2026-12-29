package ai.impo.nativebridge

import ai.impo.appString
import ai.impo.R
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.Im
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Relation
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.CommonDataKinds.Website
import androidx.core.content.ContextCompat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Device-only read path. It never asks for permission, writes contacts, or reads notes/photos. */
internal class ContactsAdapter(private val context: Context) {
    val granted get() = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** `Website` has no framework label helper; these mirror its type constants. */
    private fun websiteLabel(type: Int, custom: String?): String? = when (type) {
        Website.TYPE_CUSTOM -> custom; Website.TYPE_HOMEPAGE -> "Homepage"; Website.TYPE_BLOG -> "Blog"; Website.TYPE_PROFILE -> "Profile"
        Website.TYPE_HOME -> appString(R.string.common_home); Website.TYPE_WORK -> "Work"; Website.TYPE_FTP -> "FTP"; Website.TYPE_OTHER -> "Other"; else -> null
    }

    suspend fun search(arguments: JsonElement): JsonObject {
        val input = ContactSearchInput.parse(arguments)
        check(granted) { "permission_required" }
        val coroutine = currentCoroutineContext()
        coroutine.ensureActive()
        val results = ContactSearchResults(input)
        val projection = arrayOf(Data.CONTACT_ID, Data.DISPLAY_NAME_PRIMARY, Data.MIMETYPE,
            Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA4, Data.DATA5, Data.DATA6, Data.DATA7, Data.DATA8, Data.DATA9, Data.DATA10)
        val kinds = arrayOf(StructuredName.CONTENT_ITEM_TYPE, Nickname.CONTENT_ITEM_TYPE,
            Organization.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE, Event.CONTENT_ITEM_TYPE,
            StructuredPostal.CONTENT_ITEM_TYPE, Website.CONTENT_ITEM_TYPE, Im.CONTENT_ITEM_TYPE, Relation.CONTENT_ITEM_TYPE)
        // Parameters are fixed MIME types, never model-supplied SQL. Sorting groups linked raw
        // contacts so memory stays bounded to one candidate and at most `limit` matching contacts.
        val selection = "${Data.MIMETYPE} IN (${kinds.joinToString(",") { "?" }})"
        context.contentResolver.query(Data.CONTENT_URI, projection, selection, kinds,
            "${Data.CONTACT_ID} ASC, ${Data._ID} ASC")?.use { cursor ->
            var contactId: String? = null
            var candidate: ContactCandidate? = null
            var stopped = false
            fun value(index: Int): String? = if (cursor.isNull(index)) null else cursor.getString(index)
            fun type(index: Int): Int = if (cursor.isNull(index)) 0 else cursor.getInt(index)
            while (cursor.moveToNext()) {
                coroutine.ensureActive()
                val nextId = cursor.getLong(0).toString()
                if (nextId != contactId) {
                    if (candidate?.let(results::accept) == false) { stopped = true; break }
                    contactId = nextId
                    candidate = ContactCandidate(input, nextId, value(1))
                }
                val current = checkNotNull(candidate)
                // DATA1 is the primary value; DATA2 the type; DATA3 the custom label; later columns are kind-specific.
                when (value(2)) {
                    StructuredName.CONTENT_ITEM_TYPE -> current.addName(value(3), given = value(4), family = value(5))
                    Nickname.CONTENT_ITEM_TYPE -> current.addNickname(value(3))
                    Organization.CONTENT_ITEM_TYPE -> current.addOrganization(value(3), value(6), departmentName = value(7))
                    Phone.CONTENT_ITEM_TYPE -> current.addPhone(value(3),
                        Phone.getTypeLabel(context.resources, type(4), value(5)).toString())
                    Email.CONTENT_ITEM_TYPE -> current.addEmail(value(3),
                        Email.getTypeLabel(context.resources, type(4), value(5)).toString())
                    Event.CONTENT_ITEM_TYPE -> if (type(4) == Event.TYPE_BIRTHDAY) current.addBirthday(value(3))
                        else current.addDate(Event.getTypeLabel(context.resources, type(4), value(5)).toString(), value(3))
                    StructuredPostal.CONTENT_ITEM_TYPE -> current.addPostalAddress(
                        StructuredPostal.getTypeLabel(context.resources, type(4), value(5)).toString(),
                        street = value(6), city = value(9), state = value(10), postalCode = value(11), country = value(12))
                    Website.CONTENT_ITEM_TYPE -> current.addUrl(value(3), websiteLabel(type(4), value(5)))
                    Im.CONTENT_ITEM_TYPE -> current.addInstantMessage(Im.getProtocolLabel(context.resources, type(7), value(8)).toString(), value(3))
                    Relation.CONTENT_ITEM_TYPE -> current.addRelation(value(3), Relation.getTypeLabel(context.resources, type(4), value(5)).toString())
                }
            }
            if (!stopped) candidate?.let(results::accept)
        } ?: error("contacts_unavailable")
        coroutine.ensureActive()
        check(granted) { "permission_revoked" }
        return results.envelope()
    }
}
