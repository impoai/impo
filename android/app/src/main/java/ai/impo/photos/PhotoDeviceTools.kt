package ai.impo.photos

import ai.impo.client.DeviceInvocation
import ai.impo.nativebridge.NativeAccount
import ai.impo.nativebridge.PhotoToolHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.ZoneId

/** The nine photo tools a person's own agent may call on this phone (contracts/native-device-tools.md, Photos). */
object PhotoDeviceTools {
    /** Device tool name → the package's tool (photo-life PROTOCOL.md §5). */
    val tools: Map<String, String> = mapOf(
        "impo_photos_find_places" to "find_places", "impo_photos_find_labels" to "find_labels", "impo_photos_list_visits" to "list_visits",
        "impo_photos_timeline" to "timeline", "impo_photos_search" to "search_photos", "impo_photos_score" to "score_photos",
        "impo_photos_search_screenshots" to "search_screenshots", "impo_photos_count" to "count", "impo_photos_get_details" to "get_details",
    )
    val names: List<String> = tools.keys.sorted()

    /** The invocation is for the person's own chat: its owner is their personal owner (profile `accountId`). Unknown either way is not. */
    fun isPersonal(owner: String?, accountId: String?): Boolean =
        !owner.isNullOrEmpty() && accountId != null && owner.equals(accountId, ignoreCase = true)
}

/**
 * The photo tools for the device connection. The connection runs off the main thread; the index runs on it. The same
 * checks hold before and after the read: the call is for the person's own chat, the photo index is the signed-in
 * person's (an index still of the previous account is never read, and an account change during the read drops the
 * result), search is on and AI consent is given.
 */
class MyPhotosToolHost(
    private val index: MyPhotosIndex,
    /** The signed-in person's photo account now, or null. */
    private val account: () -> PhotoAccount?,
    /** The person's own owner id (profile `accountId`, the same in every context). */
    private val personalId: () -> String?,
    private val consent: () -> Boolean?,
) : PhotoToolHost {
    override val names: List<String> = PhotoDeviceTools.names

    override fun ready(account: NativeAccount): Boolean {
        val now = this.account() ?: return false
        val shown = index.current
        return shown.isEnabled && shown.account?.scope == now.scope
    }

    override fun allowed(invocation: DeviceInvocation): Boolean =
        consent() == true && PhotoDeviceTools.isPersonal(invocation.ownerId, personalId())

    override suspend fun run(invocation: DeviceInvocation): Pair<JsonElement?, String?>? = withContext(Dispatchers.Main.immediate) {
        val tool = PhotoDeviceTools.tools[invocation.toolName] ?: return@withContext null to "unsupported_tool"
        if (!PhotoDeviceTools.isPersonal(invocation.ownerId, personalId())) return@withContext null to "personal_tool_only"
        val scope = account()?.scope
        if (scope == null || index.current.account?.scope != scope) return@withContext null
        if (!index.current.isEnabled) return@withContext null to "photos_off"
        if (consent() != true) return@withContext null to "ai_consent_required"
        val arguments = (invocation.input as? JsonObject)?.let(PhotoToolResult::arguments) ?: emptyMap()
        val owner = invocation.ownerId
        val outcome = index.runTool(tool, arguments, ZoneId.systemDefault(), invocation.toolCallId) {
            consent() == true && account()?.scope == scope && index.current.account?.scope == scope && PhotoDeviceTools.isPersonal(owner, personalId())
        }
        if (account()?.scope != scope || index.current.account?.scope != scope) return@withContext null
        when (outcome) {
            is MyPhotosIndex.ToolOutcome.Result -> outcome.output to null
            is MyPhotosIndex.ToolOutcome.Refused -> null to outcome.code
            MyPhotosIndex.ToolOutcome.Cancelled -> null
        }
    }
}
