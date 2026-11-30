package ai.impo.client

import kotlinx.serialization.Serializable

@Serializable data class UsageBreakdown(val personalPercent: Int, val groupsPercent: Int)

@Serializable data class Usage(val percent: Int, val resetsAt: String, val scope: String? = null, val breakdown: UsageBreakdown? = null) {
    val isGroupUsage: Boolean get() = scope == "group"
    val usesLighterModel: Boolean get() = percent >= 100
}
