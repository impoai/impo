package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.InviteContact
import ai.impo.data.PhoneNumbers
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.util.Locale

internal object PersonInviteInput {
    private val email = Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""")

    fun parse(input: String, region: String): InviteContact? {
        val value = input.trim()
        if (value.isEmpty() || value.any { it.isISOControl() }) return null
        if ('@' in value) return if (value.length <= 254 && email.matches(value)) InviteContact.Email(value.lowercase(Locale.ROOT)) else null
        if (!phoneCharacters(value) || '+' in value.drop(1)) return null
        return PhoneNumbers.e164(region, value)?.let { InviteContact.Phone(it) }
    }

    fun showsCountry(input: String): Boolean {
        val value = input.trim()
        return !value.startsWith("+") && phoneCharacters(value)
    }

    fun region(deviceRegion: String?, locale: Locale): String =
        PhoneNumbers.defaultRegion(deviceRegion?.takeIf { it.isNotBlank() } ?: locale.country)

    fun spoken(e164: String): String = try {
        val util = PhoneNumberUtil.getInstance()
        util.format(util.parse(e164, "ZZ"), PhoneNumberUtil.PhoneNumberFormat.INTERNATIONAL).replace('-', ' ')
    } catch (_: NumberParseException) { e164 }

    private fun phoneCharacters(value: String) = value.all { it.isWhitespace() || it in '0'..'9' || it in "+()-." }

    fun canSendText(context: Context): Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
}

internal fun openInviteText(context: Context, number: String?, message: String): Boolean {
    if (PersonInviteInput.canSendText(context)) {
        val sms = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number.orEmpty(), null)).putExtra("sms_body", message)
        try { context.startActivity(sms); return true }
        catch (_: ActivityNotFoundException) { }
        catch (_: SecurityException) { }
    }
    val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, message)
    return runCatching { context.startActivity(Intent.createChooser(share, appString(R.string.group_invite_share_invite))) }.isSuccess
}
