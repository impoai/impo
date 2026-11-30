package ai.impo.client

/*
 * An answer to a request that started before a local write can land after it. These rules keep
 * such a late answer from taking the write back (Today items, chat suggestions, read state).
 * The classes here are not thread-safe; the app uses them from the main thread only.
 */

/** Numbers requests as they start, so an answer older than the last one applied can be dropped. */
class AnswerOrder {
    private var started = 0L
    private var applied = 0L
    fun start(): Long = ++started
    /** True when [request] started after every answer applied so far; it is then the last one applied. */
    fun accept(request: Long): Boolean = (request > applied).also { if (it) applied = request }
}

/** Every app item card (one with an intent), keyed by post and card id. */
private fun List<Brief>.itemStates(): Map<Pair<String, String>, BriefCard> = buildMap {
    for (brief in this@itemStates) for (card in brief.content?.cards.orEmpty()) if (card.intent != null) card.id?.let { put(brief.id to it, card) }
}

private fun Brief.mapItems(change: (BriefCard) -> BriefCard): Brief =
    copy(content = content?.let { it.copy(cards = it.cards.map { card -> if (card.intent != null) change(card) else card }) })

/**
 * A Today list answer with each item state at least as new as this device knows: an item whose
 * known revision is higher keeps its known check mark (a list read before a tick landed).
 */
fun List<Brief>.keepingNewerItems(known: List<Brief>): List<Brief> {
    val states = known.itemStates()
    if (states.isEmpty()) return this
    return map { brief -> brief.mapItems { item ->
        val local = item.id?.let { states[brief.id to it] }
        if (local != null && local.revision > item.revision) item.copy(completed = local.completed, revision = local.revision) else item
    } }
}

/** Applies a saved item state, unless this device already knows a higher revision of it. */
fun List<Brief>.applyingItem(briefId: String, saved: BriefItemState): List<Brief> = map { brief ->
    if (brief.id != briefId) brief else brief.mapItems { item ->
        if (item.id == saved.id && saved.revision >= item.revision) item.copy(completed = saved.completed, revision = saved.revision) else item
    }
}

/** Sets the Star of one card of one post (contracts/brief.md, Discuss and Star). */
fun List<Brief>.starring(briefId: String, cardId: String, starred: Boolean): List<Brief> = map { brief ->
    if (brief.id != briefId) brief
    else brief.copy(content = brief.content?.let { it.copy(cards = it.cards.map { card -> if (card.id == cardId) card.copy(starred = starred) else card }) })
}

/** A list answer that keeps [opened] (a post opened from a notification after the list was requested) at the top. */
fun List<Brief>.keeping(opened: Brief?): List<Brief> =
    if (opened == null || any { it.id == opened.id }) this else listOf(opened) + this
