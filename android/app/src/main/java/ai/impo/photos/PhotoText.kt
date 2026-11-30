package ai.impo.photos

import ai.impo.client.PhotoLifeCoverage
import ai.impo.client.MessageCommand
import java.time.Instant
import java.time.ZoneId
import com.photolife.intelligence.IndexFailure
import com.photolife.intelligence.IndexingState
import com.photolife.intelligence.WaitingReason
import kotlin.math.roundToInt

/** Where Photo Recap is, in words the screen shows (the port of iOS PhotoLifeProgress). Pure. */
sealed class PhotoProgress {
    data object Off : PhotoProgress()
    data object NeedsAccess : PhotoProgress()
    data class Downloading(val percent: Int) : PhotoProgress()
    data class Reading(val done: Int, val total: Int, val waiting: String?) : PhotoProgress()
    data class Paused(val count: Int) : PhotoProgress()
    /** A run stopped before the index held every photo; what it finished is usable. */
    data class Unfinished(val count: Int) : PhotoProgress()
    data class UpToDate(val count: Int) : PhotoProgress()
    data object Failed : PhotoProgress()

    /** Search, the groups and Ask work on what is indexed so far. */
    val usable: Boolean get() = when (this) {
        is Reading -> done > 0
        is Paused -> count > 0
        is Unfinished -> count > 0
        is UpToDate -> count > 0
        else -> false
    }

    companion object {
        fun of(state: IndexingState): PhotoProgress = when (state) {
            IndexingState.NotConfigured -> Off
            IndexingState.NeedsPhotoAccess -> NeedsAccess
            is IndexingState.DownloadingAssets -> Downloading((state.fraction * 100).roundToInt())
            is IndexingState.Preparing -> Reading(state.progress.completed, state.progress.total, waiting(state.progress.waitingFor))
            is IndexingState.Indexing -> Reading(state.progress.completed, state.progress.total, waiting(state.progress.waitingFor))
            is IndexingState.Paused -> Paused(state.summary.indexedCount)
            is IndexingState.Unfinished -> Unfinished(state.summary.indexedCount)
            is IndexingState.Ready -> UpToDate(state.summary.indexedCount)
            is IndexingState.Failed -> Failed
        }

        private fun waiting(reason: WaitingReason?): String? = when (reason) {
            WaitingReason.coolingDown -> "Waiting for the phone to cool down"
            WaitingReason.lowMemory -> "Waiting for free memory"
            WaitingReason.network -> "Waiting for a connection"
            WaitingReason.foreground -> "Continues when Impo is open"
            null -> null
        }
    }
}

/**
 * What Photo Recap says when a run failed, and what it offers (contracts/photo-intelligence.md, When a run fails). Each kind
 * of failure has its own words; the code under them is for support.
 */
data class PhotoFailureNotice(val title: String, val detail: String, val offersCellular: Boolean = false, val code: String? = null) {
    companion object {
        fun of(failure: IndexFailure?): PhotoFailureNotice {
            val code = failure?.code
            return when (failure?.kind) {
                IndexFailure.Kind.cellularNotAllowed -> PhotoFailureNotice("Waiting for Wi‑Fi",
                    "The photo models are about 160 MB, and this phone is on mobile data or a metered network. Connect to Wi‑Fi and try again, or download with mobile data. What is downloaded stays.", true, code)
                IndexFailure.Kind.offline -> PhotoFailureNotice("This phone is offline", "Connect to the internet, then try again. What is downloaded stays.", code = code)
                IndexFailure.Kind.network -> PhotoFailureNotice("The connection failed", "Downloading the photo models stopped. What is downloaded stays; try again.", code = code)
                IndexFailure.Kind.server -> PhotoFailureNotice(if (code?.startsWith("server.5") == true) "Photo models aren't available right now" else "Impo's server refused the download",
                    "Impo's server couldn't send the photo models. Try again in a few minutes.", code = code)
                IndexFailure.Kind.attestation -> PhotoFailureNotice("This phone couldn't be verified",
                    "Impo sends its photo models only to a genuine copy of the app on a phone with hardware key attestation, and that check didn't pass. Try again; if it keeps failing, update Impo.", code = code)
                IndexFailure.Kind.verification -> PhotoFailureNotice("The download didn't verify",
                    "A photo model file was damaged or isn't the one Impo signed, so it was thrown away. Try again.", code = code)
                IndexFailure.Kind.storage -> PhotoFailureNotice("Not enough space", "The photo models couldn't be saved. Free some space on this phone, then try again.", code = code)
                IndexFailure.Kind.models -> PhotoFailureNotice("The photo models didn't load", "Try again. What was read stays usable.", code = code)
                IndexFailure.Kind.other, null -> PhotoFailureNotice("Couldn't finish", "Reading your photos failed. What was read stays usable.", code = code)
            }
        }
    }
}

/** What the profile card says about the profile's state (pure). */
object PhotoLifeProfileLine {
    fun text(status: String, stale: Boolean, hasContent: Boolean, hidden: Int, pending: String?): String? {
        if (pending != null) return pending
        return when (status) {
            "pending", "running" -> if (hasContent) "Updating with your newer photos…" else "Writing your profile…"
            "failed" -> if (hasContent) "Couldn't update. What you see is from before." else "Couldn't write your profile."
            else -> when {
                stale -> "Your photos changed. An update is on its way."
                hidden > 0 -> "$hidden ${if (hidden == 1) "statement is" else "statements are"} hidden because the photos behind ${if (hidden == 1) "it" else "them"} changed."
                else -> null
            }
        }
    }

    /** "Based on 1,840 photos on this phone · 3,560 not read yet". */
    fun coverage(coverage: PhotoLifeCoverage?, indexedNow: Int?): String? {
        coverage ?: return null
        val parts = mutableListOf("Based on ${PhotoCount.text(coverage.indexed)} on this phone")
        val total = coverage.total
        if (indexedNow != null && indexedNow > coverage.indexed) parts.add("${indexedNow - coverage.indexed} newer not included yet")
        else if (total != null && total > coverage.indexed) parts.add("${total - coverage.indexed} not read yet")
        if (coverage.scope == "recent") parts.add("recent photos only")
        if (coverage.scope == "chosen") parts.add("only the photos you chose")
        if (coverage.access == "limited") parts.add("only the photos you selected")
        return parts.joinToString(" · ")
    }
}

/** "1 photo", "12 photos". */
object PhotoCount {
    fun text(count: Int): String = if (count == 1) "1 photo" else "${"%,d".format(count)} photos"
}

/**
 * The Photo Recap prompt (contracts/client-protocol.md, Photo Recap consent, word for word; iOS says "this iPhone"):
 * asked until the person allows, never again after the server has it.
 */
object PhotoRecapConsent {
    const val TITLE = "Allow Photo Recap?"
    const val TEXT = "Impo analyzes your photos on this phone. Your photos never leave it: Impo receives only a text description of them, such as dates and rough places."
}

object MyPhotosText {
    /** The start shows only the feature (contracts/photo-life.md, Flow): what is processed where is said in [PhotoRecapConsent]. */
    const val INTRO = "Impo learns where you go, what you do and what you like from your photos. Search them by what's in them and ask about your life."
    /** The profile card while the profile is off, before its Turn on. */
    const val PROFILE_OFF = "Impo isn't learning from these photos now."

    fun rangeDetail(range: MyPhotosRange): String = when (range) {
        MyPhotosRange.chosen -> "Only the photos and videos you pick."
        MyPhotosRange.recent -> "Photos from the last 3 months, then every new photo. The fastest start."
        MyPhotosRange.year -> "Photos from the last year, then every new photo."
        MyPhotosRange.all -> "Every photo Impo may read. The most complete picture; a large library takes a while, best while charging."
    }
}

/** Photo questions use the ordinary message timestamp contract; only the source prefix differs. */
object PhotoAskCommand {
    fun create(text: String, zone: ZoneId = ZoneId.systemDefault(), now: Instant = Instant.now()): MessageCommand {
        val message = MessageCommand.create(text, timeZone = zone.id, now = now)
        return message.copy(clientMessageId = "photos-ask:" + message.clientMessageId)
    }
}
