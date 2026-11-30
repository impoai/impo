package ai.impo.client

/**
 * The one-line hints under Gadgets and Rewind in the sidebar (contracts/family-everyday.md, The sidebar's pages), made
 * from what the app already knows: no request of their own.
 */
object SidebarHints {
    /** "{n} online" when any gadget is online, else "{n} gadgets" ("1 gadget"), else "Set up a gadget"; null until the list has loaded. */
    fun gadgets(gadgets: List<Gadget>, loaded: Boolean): String? {
        if (!loaded) return null
        val online = gadgets.count { it.online }
        return when {
            online > 0 -> "$online online"
            gadgets.size == 1 -> "1 gadget"
            gadgets.isNotEmpty() -> "${gadgets.size} gadgets"
            else -> "Set up a gadget"
        }
    }

    /**
     * How many recordings wait to upload: those this phone started that the server does not list yet, else one while
     * audio from an earlier recording still waits (the phone counts its audio in batches, not recordings).
     */
    fun waitingRewinds(localRecordings: Int, pendingBatches: Int): Int = when {
        localRecordings > 0 -> localRecordings
        pendingBatches > 0 -> 1
        else -> 0
    }

    /** "Recording" or "Paused" while a Rewind runs, else "{n} waiting to upload" while recordings wait, else "Record a conversation". */
    fun rewind(recording: Boolean, paused: Boolean, waiting: Int): String = when {
        recording -> "Recording"
        paused -> "Paused"
        waiting > 0 -> "$waiting waiting to upload"
        else -> "Record a conversation"
    }
}

/**
 * The sidebar's one-time note after the dock lost Gadgets and Rewind: "Gadgets and Rewind moved here from the dock."
 * It shows in Personal only (a Family's dock never had Gadgets) until the person closes it or opens Gadgets or Rewind
 * from the sidebar; it is kept per device.
 */
object DockMoveNote {
    const val text = "Gadgets and Rewind moved here from the dock."
    const val dismiss = "Dismiss"
    /** The device preference that records the note was closed. */
    const val PREFERENCE = "dockMoveNote.closed"

    fun shown(family: Boolean, closed: Boolean): Boolean = !family && !closed

    /** Whether opening [route] from the sidebar closes the note: Gadgets and the Rewind page do. */
    fun closedBy(route: String): Boolean = route == "gadgets" || route == "memories"
}
