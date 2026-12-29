package ai.impo.client

/** A group's Tasks list (the Tasks tab): plain single-line titles, the latest change first. */
object SidebarTasks {
    private val whitespace = Regex("\\s+")

    /** Every Task but the gadgets' own conversations, the latest change first. */
    fun rows(tasks: List<TaskSummary>, gadgets: List<Gadget>): List<TaskSummary> {
        val bound = gadgets.mapNotNull { it.conversation?.taskId }.toSet()
        return tasks.filter { it.taskId !in bound }.sortedByDescending { it.updatedAt ?: it.createdAt }
    }

    /** The rows whose title contains [search], ignoring case; a blank search keeps them all. */
    fun matching(rows: List<TaskSummary>, search: String): List<TaskSummary> =
        if (search.isBlank()) rows else rows.filter { it.title.contains(search, ignoreCase = true) }

    /** A row's title on one line: line breaks and runs of spaces become one space. */
    fun title(task: TaskSummary): String = task.title.replace(whitespace, " ").trim()
}
