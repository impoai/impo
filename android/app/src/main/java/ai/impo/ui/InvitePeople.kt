package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.displayName
import ai.impo.client.AccountChangedException
import ai.impo.client.ApiException
import ai.impo.client.Family
import ai.impo.client.FamilyMember
import ai.impo.client.GroupCode
import ai.impo.client.InviteContact
import ai.impo.client.InviteTextNote
import ai.impo.client.KnownPerson
import ai.impo.FamilyText
import ai.impo.data.mayInvite
import ai.impo.client.refusesKeptState
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.PhoneNumbers
import ai.impo.familyError
import ai.impo.interfaceList
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable internal sealed interface InviteMethod {
    val value: String

    @Serializable @SerialName("phone") data class Phone(override val value: String) : InviteMethod
    @Serializable @SerialName("email") data class Email(override val value: String) : InviteMethod

    val display: String get() = when (this) {
        is Phone -> PhoneNumbers.display(value)
        is Email -> value
    }
    val contact: InviteContact get() = when (this) {
        is Phone -> InviteContact.Phone(value)
        is Email -> InviteContact.Email(value)
    }
    val isPhone: Boolean get() = this is Phone

    companion object {
        fun of(contact: InviteContact): InviteMethod = when (contact) {
            is InviteContact.Phone -> Phone(contact.value)
            is InviteContact.Email -> Email(contact.value)
        }
    }
}

@Serializable internal sealed interface InviteCandidate {
    @Serializable @SerialName("known") data class Known(val known: KnownPerson) : InviteCandidate {
        override val name: String get() = known.person.name
    }
    @Serializable @SerialName("contact") data class Contact(override val name: String, val via: InviteMethod, val thumbnail: String? = null) : InviteCandidate
    @Serializable @SerialName("typed") data class Typed(val via: InviteMethod) : InviteCandidate {
        override val name: String get() = via.display
    }

    val name: String

    val id: String get() = when (this) {
        is Known -> "u:" + known.id
        is Contact -> "m:" + via.value.lowercase(Locale.ROOT)
        is Typed -> "m:" + via.value.lowercase(Locale.ROOT)
    }
    val detail: String? get() = when (this) {
        is Known -> known.groups.takeIf { it.isNotEmpty() }?.let(KnownPeopleText::groups)
        is Contact -> via.display
        is Typed -> null
    }
    val method: InviteMethod? get() = when (this) {
        is Known -> null
        is Contact -> via
        is Typed -> via
    }
    val imageUrl: String? get() = (this as? Known)?.known?.person?.imageUrl
}

@Serializable internal data class InviteOutcome(val candidate: InviteCandidate, val result: Result, val memberId: String? = null) {
    @Serializable sealed interface Result {
        @Serializable @SerialName("invited") data object Invited : Result
        @Serializable @SerialName("emailSent") data class EmailSent(val email: String) : Result
        @Serializable @SerialName("needsText") data class NeedsText(val phone: String) : Result
        @Serializable @SerialName("textSent") data object TextSent : Result
        @Serializable @SerialName("already") data class Already(val message: String) : Result
        @Serializable @SerialName("failed") data class Failed(val message: String) : Result
        @Serializable @SerialName("withdrawn") data object Withdrawn : Result
    }

    val id: String get() = candidate.id
    val phone: String? get() = (candidate.method as? InviteMethod.Phone)?.value

    val section: InviteOutcomeSection get() = when (result) {
        Result.Invited, is Result.EmailSent, Result.TextSent, Result.Withdrawn -> InviteOutcomeSection.Invited
        is Result.NeedsText -> InviteOutcomeSection.NeedsText
        is Result.Already, is Result.Failed -> InviteOutcomeSection.NotSent
    }

    val detail: String get() = when (result) {
        Result.Invited -> appString(R.string.invite_result_invited)
        is Result.EmailSent -> appString(R.string.group_invite_person_email_sent, result.email)
        is Result.NeedsText -> PhoneNumbers.display(result.phone)
        Result.TextSent -> appString(R.string.invite_result_text_sent)
        is Result.Already -> result.message
        is Result.Failed -> result.message
        Result.Withdrawn -> appString(R.string.invite_result_withdrawn)
    }

    val isProblem: Boolean get() = result is Result.Failed

    companion object {
        fun of(candidate: InviteCandidate, member: FamilyMember): InviteOutcome {
            val method = candidate.method
            val result = when {
                method is InviteMethod.Phone && member.person == null -> Result.NeedsText(method.value)
                method is InviteMethod.Email && member.person == null -> Result.EmailSent(method.value)
                else -> Result.Invited
            }
            return InviteOutcome(candidate, result, member.id)
        }

        fun failure(candidate: InviteCandidate, error: Throwable, hasPersonal: Boolean): Result {
            val api = error as? ApiException
            val method = candidate.method
            if (api?.statusCode == 404 && api.code == "account_not_found" && method is InviteMethod.Phone) return Result.NeedsText(method.value)
            if (api?.statusCode == 409 && api.code != "member_limit") return Result.Already(familyError(api, hasPersonal))
            return Result.Failed(familyError(error, hasPersonal))
        }
    }
}

internal enum class InviteOutcomeSection { Invited, NeedsText, NotSent }

internal object InviteText {
    fun notOnImpoYet(contact: String?): String =
        if (contact.isNullOrEmpty()) appString(R.string.invite_not_on_impo_yet) else appString(R.string.invite_not_on_impo_yet_contact, contact)

    fun pendingLine(member: FamilyMember, note: InviteTextNote?): String = notOnImpoYet(note?.phone?.let(PhoneNumbers::display) ?: member.contact)

    fun short(group: String, code: GroupCode) = FamilyText.inviteMessage(group, code)

    fun recipient(typed: InviteCandidate?, query: String, selection: List<InviteCandidate>): String? {
        val chosen = if (query.isBlank()) selection.singleOrNull() else typed
        return (chosen?.method as? InviteMethod.Phone)?.value
    }
}

internal fun pendingInviteTitle(member: FamilyMember, note: InviteTextNote?): String =
    note?.name?.takeIf { it.isNotBlank() } ?: member.person?.name?.trim()?.takeIf { it.isNotEmpty() } ?: member.contact?.takeIf { it.isNotBlank() } ?: member.displayName

internal fun pendingInviteNote(vm: AppViewModel, state: AppState, group: Family, member: FamilyMember): InviteTextNote? =
    vm.inviteTextNotes.note(state.account?.id.orEmpty(), group.id, member.id)

internal object KnownPeopleText {
    fun groups(names: List<String>): String {
        val shown = if (names.size > 2) names.take(2) + appString(R.string.invite_known_more, names.size - 2) else names
        return appString(R.string.invite_known_groups, interfaceList(shown))
    }
}

internal data class DeviceContact(val id: String, val name: String, val methods: List<Method>, val thumbnail: String? = null) {
    data class Method(val method: InviteMethod?, val raw: String, val label: String?, val mobile: Boolean)
    data class Raw(val value: String, val label: String?, val mobile: Boolean = false)

    val preferred: Method? get() = methods.firstOrNull { it.method?.isPhone == true && it.mobile }
        ?: methods.firstOrNull { it.method?.isPhone == true } ?: methods.firstOrNull { it.method != null }

    val needsChoice: Boolean get() {
        val phones = methods.filter { it.method?.isPhone == true }
        return phones.size > 1 && phones.count { it.mobile } != 1
    }

    val phones: List<Method> get() = methods.filter { it.method?.isPhone == true }

    fun candidate(method: InviteMethod): InviteCandidate = InviteCandidate.Contact(name, method, thumbnail)

    fun matches(query: String): Boolean {
        val text = query.trim()
        if (text.isEmpty()) return true
        if (nameMatches(name, text)) return true
        val digits = text.filter(Char::isDigit)
        return methods.any { method ->
            (digits.length >= 3 && method.raw.filter(Char::isDigit).contains(digits)) || method.raw.contains(text, ignoreCase = true)
        }
    }

    companion object {
        fun of(id: String, displayName: String?, phones: List<Raw>, emails: List<Raw>, thumbnail: String?, region: String): DeviceContact? {
            val methods = (phones.map { phone ->
                Method(PhoneNumbers.e164(region, phone.value)?.let(InviteMethod::Phone), phone.value, phone.label, phone.mobile)
            } + emails.map { email ->
                val raw = email.value.trim()
                Method((PersonInviteInput.parse(raw, region) as? InviteContact.Email)?.let { InviteMethod.Email(it.value) }, raw, email.label, false)
            }).distinctBy { it.method?.value ?: it.raw }
            if (methods.isEmpty()) return null
            val name = displayName?.trim().orEmpty().ifEmpty { methods.first().raw }
            return DeviceContact(id, name, methods, thumbnail)
        }
    }
}

internal fun nameMatches(name: String, query: String): Boolean {
    fun fold(value: String) = Normalizer.normalize(value, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase(Locale.ROOT)
    return fold(name).contains(fold(query.trim()))
}

internal object InvitePicking {
    const val KNOWN_SHOWN = 5
    const val CONTACTS_SHOWN = 50

    fun typed(query: String, region: String): InviteCandidate? = PersonInviteInput.parse(query, region)?.let { InviteCandidate.Typed(InviteMethod.of(it)) }

    fun known(people: List<KnownPerson>, activeMembers: Set<String>, query: String): List<KnownPerson> {
        val text = query.trim()
        return people.filter { it.id !in activeMembers && (text.isEmpty() || nameMatches(it.person.name, text)) }
    }

    fun <T> shown(items: List<T>, showsAll: Boolean, limit: Int): List<T> = if (showsAll || items.size <= limit) items else items.take(limit)

    fun hidesContacts(query: String, canRead: Boolean, matching: Int): Boolean = query.isNotBlank() && canRead && matching == 0

    fun noOneFound(query: String, typed: InviteCandidate?, known: Int, matching: Int): Boolean =
        query.isNotBlank() && typed == null && known == 0 && matching == 0

    fun places(group: Family, state: AppState): Int = (state.family?.takeIf { it.id.equals(group.id, ignoreCase = true) } ?: group).placesLeft

    fun activeMembers(group: Family, state: AppState): Set<String> {
        if (state.family?.id?.equals(group.id, ignoreCase = true) != true) return emptySet()
        return state.familyMembers.filter { !it.isPending }.mapNotNull { it.person?.userId }.toSet()
    }

    fun pendingPeople(group: Family, state: AppState): Set<String> {
        if (state.family?.id?.equals(group.id, ignoreCase = true) != true) return emptySet()
        return state.familyPendingInvites.mapNotNull { it.person?.userId }.toSet()
    }

    fun add(selection: List<InviteCandidate>, candidate: InviteCandidate, places: Int, activeMembers: Set<String>): Added = when {
        selection.any { it.id == candidate.id } -> Added(selection, null)
        selection.size >= places -> Added(selection, appString(R.string.invite_group_full))
        candidate is InviteCandidate.Known && candidate.known.id in activeMembers -> Added(selection, null)
        else -> Added(selection + candidate, null)
    }

    fun toggle(selection: List<InviteCandidate>, candidate: InviteCandidate, places: Int, activeMembers: Set<String>): Added =
        if (selection.any { it.id == candidate.id }) Added(selection.filter { it.id != candidate.id }, null) else add(selection, candidate, places, activeMembers)

    fun selectedContact(selection: List<InviteCandidate>, contact: DeviceContact): Boolean = selection.any { candidate ->
        candidate is InviteCandidate.Contact && contact.methods.any { it.method == candidate.via }
    }

    fun withoutContact(selection: List<InviteCandidate>, contact: DeviceContact): List<InviteCandidate> = selection.filterNot { candidate ->
        candidate is InviteCandidate.Contact && contact.methods.any { it.method == candidate.via }
    }

    fun pickedOnce(selection: List<InviteCandidate>, picked: List<DeviceContact>, places: Int, activeMembers: Set<String>): Added {
        var result = Added(selection, null)
        for (device in picked) {
            val method = device.preferred?.method ?: continue
            val next = add(result.selection, device.candidate(method), places, activeMembers)
            result = Added(next.selection, next.notice ?: result.notice)
        }
        return result
    }

    data class Added(val selection: List<InviteCandidate>, val notice: String?)
}

internal object WaitingInvite {
    const val KEPT = 50

    fun opened(previous: List<String>, id: String): List<String>? =
        if (id in previous) null else (previous + id).takeLast(KEPT)
}

internal suspend fun sendPickedInvites(vm: AppViewModel, group: Family, candidates: List<InviteCandidate>): List<InviteOutcome> {
    if (candidates.isEmpty()) return emptyList()
    val account = vm.state.value.account ?: return emptyList()
    val outcomes = mutableListOf<InviteOutcome>()
    for (candidate in candidates) {
        if (vm.state.value.account?.requestScope != account.requestScope) return outcomes
        try {
            val member = when (candidate) {
                is InviteCandidate.Known -> vm.inviteKnownPerson(group.id, candidate.known.id)
                is InviteCandidate.Contact -> vm.inviteFamilyMember(group.id, candidate.via.contact, awaitAccount = candidate.via.isPhone)
                is InviteCandidate.Typed -> vm.inviteFamilyMember(group.id, candidate.via.contact, awaitAccount = candidate.via.isPhone)
            }
            outcomes += InviteOutcome.of(candidate, member)
            val phone = candidate.method as? InviteMethod.Phone
            if (phone != null && member.isPending && vm.state.value.account?.requestScope == account.requestScope && vm.state.value.mayInvite(group.id)) withContext(Dispatchers.IO) {
                vm.inviteTextNotes.remember(account.id, group.id, member.id, candidate.name, phone.value)
            }
        } catch (_: AccountChangedException) {
            return outcomes
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            outcomes += InviteOutcome(candidate, InviteOutcome.failure(candidate, failure, vm.state.value.personalSetUp))
        }
    }
    vm.refreshFamily()
    return outcomes
}

internal suspend fun reusableInviteCode(vm: AppViewModel, state: AppState, groupId: String): GroupCode {
    val account = state.account ?: throw AccountChangedException()
    fun checkAccess() {
        if (vm.state.value.account?.requestScope != account.requestScope || !vm.state.value.mayInvite(groupId)) throw AccountChangedException()
    }
    checkAccess()
    vm.keptInviteCodes.shown(account.id, groupId)?.let { return it }
    val fresh = try { vm.requestFamilyCode(groupId, reset = false) }
    catch (failure: Exception) {
        if (refusesKeptState(failure)) vm.keptInviteCodes.refused(account.id, groupId)
        throw failure
    }
    checkAccess()
    check(fresh.isCurrent())
    vm.keptInviteCodes.keep(account.id, groupId, fresh)
    return fresh
}
