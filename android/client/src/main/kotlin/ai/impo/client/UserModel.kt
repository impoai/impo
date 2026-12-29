package ai.impo.client

import kotlinx.serialization.Serializable

/**
 * The structured model of the user the agent keeps (contracts/user-model.md): what they are working on,
 * what is still open between them and others, and who matters. Read with `GET /user-model`; never edited in place.
 */
@Serializable data class UserModel(
    val portrait: String = "",
    val threads: List<UserModelThread> = emptyList(),
    val commitments: List<UserModelCommitment> = emptyList(),
    val people: List<UserModelPerson> = emptyList(),
) {
    val isEmpty: Boolean get() = threads.isEmpty() && commitments.isEmpty() && people.isEmpty()
    /** Open commitments, in the server's order (soonest due first). */
    val open: List<UserModelCommitment> get() = commitments.filter { it.isOpen }
    /** Those closed in the last seven days. */
    val closed: List<UserModelCommitment> get() = commitments.filter { !it.isOpen }
}
@Serializable data class UserModelThread(
    val id: String, val title: String, val summary: String? = null,
    /** `active` or `paused`. */
    val status: String = "active",
    val lastActivityAt: String,
    val endsAt: String? = null,
    val goal: Boolean = true,
)
@Serializable data class UserModelCommitment(
    val id: String,
    /** `mine`: the user owes the counterpart; `theirs`: the counterpart owes the user. */
    val direction: String,
    val counterpart: String? = null,
    val what: String,
    val dueAt: String? = null,
    /** `open`, `done` or `dropped`. */
    val status: String = "open",
    val closedAt: String? = null,
) {
    val isOpen: Boolean get() = status == "open"
    /** The bold line: "You owe Jerry" or "Jerry owes you". */
    val heading: String get() = if (direction == "mine") "You owe ${counterpart ?: "someone"}" else "${counterpart ?: "Someone"} owes you"
}
@Serializable data class UserModelPerson(
    val id: String, val name: String, val relation: String? = null,
    val aliases: List<String> = emptyList(), val lastSeenAt: String? = null,
)

/** How an open commitment is closed: done, or it won't happen. */
enum class CommitmentClosing(val wire: String) { DONE("done"), DROPPED("dropped") }

/** The kinds of rows a user can remove from their model; the value is the path segment. */
enum class UserModelEntity(val path: String) { PERSON("people"), THREAD("threads"), COMMITMENT("commitments") }
