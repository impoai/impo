package ai.impo.photos

import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.R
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
            WaitingReason.coolingDown -> appString(R.string.photo_text_waiting_for_the_phone_to)
            WaitingReason.lowMemory -> appString(R.string.photo_text_waiting_for_free_memory)
            WaitingReason.network -> appString(R.string.photo_text_waiting_for_a_connection)
            WaitingReason.foreground -> appString(R.string.photo_text_continues_when_impo_is_open)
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
                IndexFailure.Kind.cellularNotAllowed -> PhotoFailureNotice(appString(R.string.photo_text_waiting_for_wi_fi),
                    appString(R.string.photo_text_the_photo_models_are_about), true, code)
                IndexFailure.Kind.offline -> PhotoFailureNotice(appString(R.string.photo_text_this_phone_is_offline), appString(R.string.photo_text_connect_to_the_internet_then), code = code)
                IndexFailure.Kind.network -> PhotoFailureNotice(appString(R.string.photo_text_the_connection_failed), appString(R.string.photo_text_downloading_the_photo_models_stopped), code = code)
                IndexFailure.Kind.server -> PhotoFailureNotice(if (code?.startsWith("server.5") == true) appString(R.string.photo_text_photo_models_arent_available_right) else appString(R.string.photo_text_impos_server_refused_the_download),
                    appString(R.string.photo_text_impos_server_couldnt_send_the), code = code)
                IndexFailure.Kind.attestation -> PhotoFailureNotice(appString(R.string.photo_text_this_phone_couldnt_be_verified),
                    appString(R.string.photo_text_impo_sends_its_photo_models), code = code)
                IndexFailure.Kind.verification -> PhotoFailureNotice(appString(R.string.photo_text_the_download_didnt_verify),
                    appString(R.string.photo_text_a_photo_model_file_was), code = code)
                IndexFailure.Kind.storage -> PhotoFailureNotice(appString(R.string.photo_text_not_enough_space), appString(R.string.photo_text_the_photo_models_couldnt_be), code = code)
                IndexFailure.Kind.models -> PhotoFailureNotice(appString(R.string.photo_text_the_photo_models_didnt_load), appString(R.string.photo_text_try_again_what_was_read), code = code)
                IndexFailure.Kind.other, null -> PhotoFailureNotice(appString(R.string.photo_text_couldnt_finish), appString(R.string.photo_text_reading_your_photos_failed_what), code = code)
            }
        }
    }
}

/** What the profile card says about the profile's state (pure). */
object PhotoLifeProfileLine {
    fun text(status: String, stale: Boolean, hasContent: Boolean, hidden: Int, pending: String?): String? {
        if (pending != null) return pending
        return when (status) {
            "pending", "running" -> if (hasContent) appString(R.string.photo_text_updating_with_your_newer_photos) else appString(R.string.photo_text_writing_your_profile)
            "failed" -> if (hasContent) appString(R.string.photo_text_couldnt_update_what_you_see) else appString(R.string.photo_text_couldnt_write_your_profile)
            else -> when {
                stale -> appString(R.string.photo_text_your_photos_changed_an_update)
                hidden > 0 -> appQuantity(R.plurals.photo_remaining_statements, hidden, hidden)
                else -> null
            }
        }
    }

    /** "Based on 1,840 photos on this phone · 3,560 not read yet". */
    fun coverage(coverage: PhotoLifeCoverage?, indexedNow: Int?): String? {
        coverage ?: return null
        val parts = mutableListOf(appString(R.string.photo_text_based_on_1_s_on, PhotoCount.text(coverage.indexed)))
        val total = coverage.total
        if (indexedNow != null && indexedNow > coverage.indexed) parts.add(appString(R.string.photo_text_1_s_newer_not_included, indexedNow - coverage.indexed))
        else if (total != null && total > coverage.indexed) parts.add(appString(R.string.photo_text_1_s_not_read_yet, total - coverage.indexed))
        if (coverage.scope == "recent") parts.add(appString(R.string.photo_text_recent_photos_only))
        if (coverage.scope == "chosen") parts.add(appString(R.string.photo_text_only_the_photos_you_chose))
        if (coverage.access == "limited") parts.add(appString(R.string.photo_text_only_the_photos_you_selected))
        return parts.joinToString(" · ")
    }
}

/** "1 photo", "12 photos". */
object PhotoCount {
    fun text(count: Int): String = appQuantity(R.plurals.photo_count, count, count)
}

/**
 * The Photo Recap prompt (contracts/client-protocol.md, Photo Recap consent, word for word; iOS says "this iPhone"):
 * asked until the person allows, never again after the server has it.
 */
object PhotoRecapConsent {
    val TITLE get() = appString(R.string.photo_text_allow_photo_recap_question)
    val TEXT get() = appString(R.string.photo_text_impo_analyzes_your_photos_on)
}

object MyPhotosText {
    /** The start shows only the feature (contracts/photo-life.md, Flow): what is processed where is said in [PhotoRecapConsent]. */
    val INTRO get() = appString(R.string.photo_text_impo_learns_where_you_go)
    /** The profile card while the profile is off, before its Turn on. */
    val PROFILE_OFF get() = appString(R.string.photo_text_impo_isnt_learning_from_these)

    fun rangeDetail(range: MyPhotosRange): String = when (range) {
        MyPhotosRange.chosen -> appString(R.string.photo_text_only_the_photos_and_videos)
        MyPhotosRange.recent -> appString(R.string.photo_text_photos_from_the_last_3)
        MyPhotosRange.year -> appString(R.string.photo_text_photos_from_the_last_year)
        MyPhotosRange.all -> appString(R.string.photo_text_every_photo_impo_may_read)
    }
}

/** Photo questions use the ordinary message timestamp contract; only the source prefix differs. */
object PhotoAskCommand {
    fun create(text: String, zone: ZoneId = ZoneId.systemDefault(), now: Instant = Instant.now()): MessageCommand {
        val message = MessageCommand.create(text, timeZone = zone.id, now = now)
        return message.copy(clientMessageId = "photos-ask:" + message.clientMessageId)
    }
}
