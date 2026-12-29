package ai.impo.ui

import ai.impo.client.Gadget
import ai.impo.client.OwnerContext
import ai.impo.client.SpaceNavigation
import ai.impo.client.TaskSummary

internal enum class GroupTab(val route: String) {
    Chat("chat"), Tasks("tasks"), Files(GroupRoutes.FILES), Members(GroupRoutes.MEMBERS), Home(SpaceNavigation.LOCATION),
    Rewind("memories"), Gadgets("gadgets"), Agent(GroupRoutes.AGENT), Toymix("toymix");

    val analyticsRoute: String get() = if (this == Tasks) "scheduled-tasks" else route

    companion object {
        fun tabs(family: Boolean): List<GroupTab> = if (family)
            listOf(Members, Home, Tasks, Files, Gadgets, Agent, Toymix)
        else listOf(Tasks, Files, Rewind, Gadgets, Agent)
    }
}

internal sealed interface GroupMove {
    data object List : GroupMove
    data object NewTask : GroupMove
    data class Tab(val tab: GroupTab) : GroupMove
    data class Page(val route: String, val tab: GroupTab?, val inGroup: Boolean) : GroupMove
}

internal object GroupRoutes {
    const val LIST = "groups"
    const val GROUP = "group"
    const val DETAILS = "circle-details"
    const val MEMBERS = "family-members"
    const val INSTRUCTIONS = "custom-instructions"
    const val INVITES = "group-invites"
    const val RECOVERY = "group-recovery"
    const val LANGUAGE_REGION = "language-region"
    const val AGENT = "assistant"
    const val GROUP_INFO = MEMBERS
    const val FILES = "files"
    const val BOOST = "group-boost"

    private val tabRoutes = GroupTab.entries.associateBy { it.route } + mapOf(
        "brief" to GroupTab.Chat, "brief-settings" to GroupTab.Chat, "scheduled-tasks" to GroupTab.Tasks, "more" to GroupTab.Agent)
    private val personPages = setOf("settings", "notifications", "plan", "family-create", INVITES, RECOVERY)
    private val agentPages = setOf("about-you", "memory-category", "saved-logins", "usage",
        "model", INSTRUCTIONS, "connections", "browser", LANGUAGE_REGION)

    fun move(target: String, family: Boolean): GroupMove {
        val route = SpaceNavigation.route(target, family)
        if (route == "family" && family) return GroupMove.Tab(GroupTab.Members)
        if (route.startsWith("source/")) return GroupMove.Tab(GroupTab.Chat)
        tabRoutes[route]?.let { return GroupMove.Tab(if (it in GroupTab.tabs(family)) it else GroupTab.Chat) }
        return when {
            route == LIST -> GroupMove.List
            family && (route == "new-task" || route == "schedule/new") -> GroupMove.Tab(GroupTab.Tasks)
            route == "new-task" -> GroupMove.NewTask
            route in personPages || route.startsWith("$INVITES/") || route.startsWith("plan/") -> GroupMove.Page(route, null, inGroup = false)
            route == "family" && !family -> GroupMove.Page(route, null, inGroup = false)
            else -> GroupMove.Page(route, tabUnder(route, family), inGroup = true)
        }
    }

    fun invite(id: String) = "$INVITES/$id"

    fun isPersonalAlert(ownerId: String?, contexts: List<OwnerContext>): Boolean =
        ownerId == null || contexts.any { !it.isFamily && it.ownerId.equals(ownerId, ignoreCase = true) }

    fun familyAlert(ownerId: String?, contexts: List<OwnerContext>, inFamily: Boolean, inviteId: String): String =
        if (inFamily && !isPersonalAlert(ownerId, contexts)) GROUP_INFO else invite(inviteId)

    fun tabUnder(route: String, family: Boolean): GroupTab? = when {
        route.startsWith("task/") || route.startsWith("schedule/") -> GroupTab.Tasks
        SpaceNavigation.isRewind(route) -> GroupTab.Rewind
        route == "shared-links" -> if (family) GroupTab.Files else GroupTab.Agent
        route == "family-photos" || route == "my-photos" -> GroupTab.Files
        route in agentPages || route.startsWith("vault/") || route.startsWith("connections/") -> GroupTab.Agent
        route.startsWith("family-gadget/") -> GroupTab.Gadgets
        route == BOOST -> GroupTab.Chat
        route == "call" || route.startsWith("call/") || route.startsWith("gadget-live/") || route.startsWith("chat-live/") || route == "photo-main-chat" -> GroupTab.Chat
        else -> null
    }
}

internal fun runningGroupTasks(tasks: List<TaskSummary>, gadgets: List<Gadget>): Int {
    val bound = gadgets.mapNotNull { it.conversation?.taskId }.toSet()
    return tasks.count { it.taskId !in bound && (it.status == "queued" || it.status == "in_progress") }
}

internal enum class AgentSettingsRow(val tag: String) {
    Memory("group.agent.memory"), LanguageRegion("agent.languageRegion"), Model("group.agent.model"), Instructions("group.agent.instructions"),
    ExternalServices("group.agent.connections"), Browser("group.agent.browser"), SavedLogins("group.agent.logins"), Usage("group.agent.usage"),
    SharedLinks("group.agent.sharedLinks"), Scene("group.agent.scene"),
}

internal object AgentSettingsRows {
    fun rows(family: Boolean, browser: Boolean): List<AgentSettingsRow> = listOfNotNull(AgentSettingsRow.Memory, AgentSettingsRow.LanguageRegion,
        AgentSettingsRow.Model, AgentSettingsRow.Instructions, AgentSettingsRow.ExternalServices, AgentSettingsRow.Browser.takeIf { browser },
        AgentSettingsRow.SavedLogins, AgentSettingsRow.Usage, AgentSettingsRow.SharedLinks.takeIf { !family })
    fun sections(family: Boolean, browser: Boolean, scene: Boolean = false): List<List<AgentSettingsRow>> {
        val editors = setOf(AgentSettingsRow.Model, AgentSettingsRow.Instructions)
        val rows = rows(family, browser)
        return listOfNotNull(listOf(AgentSettingsRow.Memory), listOf(AgentSettingsRow.LanguageRegion), rows.filter { it in editors },
            listOf(AgentSettingsRow.Scene).takeIf { family && scene },
            rows.filter { it != AgentSettingsRow.Memory && it != AgentSettingsRow.LanguageRegion && it !in editors })
    }
    fun route(row: AgentSettingsRow): String = when (row) {
        AgentSettingsRow.Memory -> "about-you"
        AgentSettingsRow.LanguageRegion -> GroupRoutes.LANGUAGE_REGION
        AgentSettingsRow.Model -> "model"
        AgentSettingsRow.Instructions -> GroupRoutes.INSTRUCTIONS
        AgentSettingsRow.ExternalServices -> "connections"
        AgentSettingsRow.Browser -> "browser"
        AgentSettingsRow.SavedLogins -> "saved-logins"
        AgentSettingsRow.Usage -> "usage"
        AgentSettingsRow.SharedLinks -> "shared-links"
        AgentSettingsRow.Scene -> GroupRoutes.AGENT
    }
}
