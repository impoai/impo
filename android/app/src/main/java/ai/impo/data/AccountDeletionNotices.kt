package ai.impo.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal class AccountDeletionNotices {
    private val notice = MutableStateFlow<SavedAccountDeletion?>(null)
    val visible = notice.asStateFlow()

    fun confirmed(saved: SavedAccountDeletion, signedInId: String?) {
        if (signedInId == null || signedInId == saved.accountId) notice.value = saved
    }

    fun signedIn(accountId: String) {
        notice.update { it?.takeIf { saved -> saved.accountId == accountId } }
    }

    fun dismiss(requestId: String) {
        notice.update { it?.takeUnless { saved -> saved.receipt.requestId == requestId } }
    }
}
