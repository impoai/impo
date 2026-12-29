package ai.impo.nativebridge

import ai.impo.ui.DeviceContact
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.content.ContextCompat

internal object InviteContacts {
    private const val PREFERENCES = "impo.invites"
    private const val EXPLAINED = "contactsExplained"
    private const val ASKED = "contactsAsked"

    enum class Access { NotAsked, Full, Denied }

    fun granted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun access(context: Context): Access = when {
        granted(context) -> Access.Full
        preferences(context).getBoolean(ASKED, false) -> Access.Denied
        else -> Access.NotAsked
    }

    fun explained(context: Context): Boolean = preferences(context).getBoolean(EXPLAINED, false)
    fun markExplained(context: Context) = preferences(context).edit().putBoolean(EXPLAINED, true).apply()
    fun markAsked(context: Context) = preferences(context).edit().putBoolean(ASKED, true).apply()

    fun openedInvites(context: Context, account: String): List<String> =
        preferences(context).getString("opened.$account", null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    fun keepOpenedInvites(context: Context, account: String, ids: List<String>) =
        preferences(context).edit().putString("opened.$account", ids.joinToString("\n")).apply()

    private fun preferences(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun read(context: Context, region: String): List<DeviceContact> {
        if (!granted(context)) return emptyList()
        val projection = arrayOf(Data.CONTACT_ID, Data.DISPLAY_NAME_PRIMARY, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3, Data.PHOTO_THUMBNAIL_URI)
        val kinds = arrayOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE)
        val found = LinkedHashMap<String, Entry>()
        runCatching {
            context.contentResolver.query(Data.CONTENT_URI, projection, "${Data.MIMETYPE} IN (?, ?)", kinds,
                "${Data.SORT_KEY_PRIMARY} ASC, ${Data.CONTACT_ID} ASC, ${Data._ID} ASC")?.use { cursor ->
                fun value(index: Int): String? = if (cursor.isNull(index)) null else cursor.getString(index)
                fun type(index: Int): Int = if (cursor.isNull(index)) 0 else cursor.getInt(index)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0).toString()
                    val raw = value(3)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    val entry = found.getOrPut(id) { Entry(value(1), value(6)) }
                    when (value(2)) {
                        Phone.CONTENT_ITEM_TYPE -> entry.phones += DeviceContact.Raw(raw,
                            Phone.getTypeLabel(context.resources, type(4), value(5)).toString(), mobile(type(4)))
                        Email.CONTENT_ITEM_TYPE -> entry.emails += DeviceContact.Raw(raw,
                            Email.getTypeLabel(context.resources, type(4), value(5)).toString())
                    }
                }
            }
        }
        return found.mapNotNull { (id, entry) -> DeviceContact.of(id, entry.name, entry.phones, entry.emails, entry.thumbnail, region) }
    }

    fun picked(context: Context, uri: Uri, region: String): DeviceContact? = runCatching {
        context.contentResolver.query(uri, arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.PHOTO_THUMBNAIL_URI),
            null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            fun value(index: Int): String? = if (cursor.isNull(index)) null else cursor.getString(index)
            val type = if (cursor.isNull(3)) 0 else cursor.getInt(3)
            val number = value(2)?.trim()?.takeIf { it.isNotEmpty() } ?: return@use null
            val phone = DeviceContact.Raw(number, Phone.getTypeLabel(context.resources, type, value(4)).toString(), mobile(type))
            DeviceContact.of(value(0) ?: uri.toString(), value(1), listOf(phone), emptyList(), value(5), region)
        }
    }.getOrNull()

    fun thumbnail(context: Context, uri: String): Bitmap? = runCatching {
        context.contentResolver.openInputStream(Uri.parse(uri))?.use(BitmapFactory::decodeStream)
    }.getOrNull()

    private fun mobile(type: Int) = type == Phone.TYPE_MOBILE || type == Phone.TYPE_WORK_MOBILE

    private class Entry(val name: String?, val thumbnail: String?) {
        val phones = mutableListOf<DeviceContact.Raw>()
        val emails = mutableListOf<DeviceContact.Raw>()
    }

    object PickPhone : ActivityResultContract<Unit, Uri?>() {
        override fun createIntent(context: Context, input: Unit): Intent = Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE)
        override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
    }
}
