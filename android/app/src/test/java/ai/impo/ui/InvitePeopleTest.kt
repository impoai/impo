package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.TestAppCatalog
import ai.impo.client.ApiException
import ai.impo.client.Family
import ai.impo.client.FamilyMember
import ai.impo.client.FamilyPerson
import ai.impo.client.GroupCode
import ai.impo.client.InviteTextNote
import ai.impo.client.KnownPerson
import ai.impo.client.ProtocolJson
import ai.impo.data.Account
import ai.impo.data.AppState
import java.io.IOException
import java.util.Locale
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

class InvitePeopleTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    private val bob = KnownPerson(FamilyPerson("bob", "Bob", "https://impo.ai/f/bob.jpg"), listOf("The Lins"))
    private val cy = KnownPerson(FamilyPerson("cy", "Cy Young"), emptyList())
    private val phone = InviteCandidate.Contact("Dee", InviteMethod.Phone("+14155550100"))
    private val email = InviteCandidate.Typed(InviteMethod.Email("Dee@Example.com"))
    private val alice = FamilyPerson("alice", "Alice", self = true)

    private fun contact(name: String, vararg phones: Pair<String, Boolean>, emails: List<String> = emptyList()) =
        DeviceContact.of(name, name, phones.map { DeviceContact.Raw(it.first, if (it.second) "Mobile" else "Home", it.second) },
            emails.map { DeviceContact.Raw(it, "Home") }, null, "US")

    @Test fun candidatesShareAnIdForTheSameNumberOrEmail() {
        assertEquals("u:bob", InviteCandidate.Known(bob).id)
        assertEquals("m:+14155550100", phone.id)
        assertEquals(phone.id, InviteCandidate.Typed(InviteMethod.Phone("+14155550100")).id)
        assertEquals("m:dee@example.com", email.id)
        assertEquals("In The Lins with you", InviteCandidate.Known(bob).detail)
        assertNull(InviteCandidate.Known(cy).detail)
        assertEquals("🇺🇸 +1 415 555 0100", phone.detail)
        assertEquals("dee@example.com", InviteCandidate.Typed(InviteMethod.Email("dee@example.com")).name)
        assertNull(email.detail)
        assertEquals("https://impo.ai/f/bob.jpg", InviteCandidate.Known(bob).imageUrl)
    }

    @Test fun aChosenListSurvivesBeingSaved() {
        val chosen = listOf(InviteCandidate.Known(bob), phone, email)
        assertEquals(chosen, ProtocolJson.decodeFromString<List<InviteCandidate>>(ProtocolJson.encodeToString(chosen)))
        val outcomes = listOf(InviteOutcome(phone, InviteOutcome.Result.NeedsText("+14155550100"), "m1"), InviteOutcome(email, InviteOutcome.Result.Withdrawn))
        assertEquals(outcomes, ProtocolJson.decodeFromString<List<InviteOutcome>>(ProtocolJson.encodeToString(outcomes)))
    }

    @Test fun eachInviteIsRoutedByWhatTheServerFound() {
        val noAccount = FamilyMember("m1", "pending", contact = "••••0100", delivery = "text")
        val account = FamilyMember("m2", "pending", person = FamilyPerson("dee", "Dee"), delivery = "app")
        assertEquals(InviteOutcome(phone, InviteOutcome.Result.NeedsText("+14155550100"), "m1"), InviteOutcome.of(phone, noAccount))
        assertEquals(InviteOutcome.Result.Invited, InviteOutcome.of(phone, account).result)
        assertEquals(InviteOutcome.Result.EmailSent("Dee@Example.com"), InviteOutcome.of(email, noAccount).result)
        assertEquals(InviteOutcome.Result.Invited, InviteOutcome.of(email, account).result)
        assertEquals(InviteOutcome.Result.Invited, InviteOutcome.of(InviteCandidate.Known(bob), account).result)
    }

    @Test fun failuresSayWhyAndAnUnknownNumberCanStillBeTexted() {
        val missing = ApiException(404, "account_not_found", "No Impo account uses this phone number yet.")
        assertEquals(InviteOutcome.Result.NeedsText("+14155550100"), InviteOutcome.failure(phone, missing, true))
        assertTrue(InviteOutcome.failure(email, missing, true) is InviteOutcome.Result.Failed)
        assertEquals(InviteOutcome.Result.Already("That person is already in the group or has an invite."),
            InviteOutcome.failure(phone, ApiException(409, "already_member", "They already have an invite to this group."), true))
        assertEquals(InviteOutcome.Result.Failed("A group can have up to 100 members and invites."),
            InviteOutcome.failure(phone, ApiException(409, "member_limit", "Full"), true))
        assertEquals(InviteOutcome.Result.Failed("Too many invitations. Wait a while and try again."), InviteOutcome.failure(phone,
            ApiException(429, "rate_limited", "Too many invitations. Wait a while and try again.", true, retryAfter = "60",
                serverMessage = "Too many invitations. Wait a while and try again."), true))
        assertEquals(InviteOutcome.Result.Failed("This is no longer available."), InviteOutcome.failure(InviteCandidate.Known(bob),
            ApiException(404, "not_found", "Not found"), true))
        assertEquals(InviteOutcome.Result.Failed("Couldn't reach Impo. Check your connection and try again."),
            InviteOutcome.failure(phone, IOException("offline"), true))
    }

    @Test fun resultsFallIntoThreeSectionsWithTheirOwnLines() {
        fun outcome(result: InviteOutcome.Result) = InviteOutcome(phone, result, "m1")
        assertEquals(InviteOutcomeSection.Invited, outcome(InviteOutcome.Result.Invited).section)
        assertEquals(InviteOutcomeSection.Invited, outcome(InviteOutcome.Result.EmailSent("a@b.co")).section)
        assertEquals(InviteOutcomeSection.Invited, outcome(InviteOutcome.Result.TextSent).section)
        assertEquals(InviteOutcomeSection.Invited, outcome(InviteOutcome.Result.Withdrawn).section)
        assertEquals(InviteOutcomeSection.NeedsText, outcome(InviteOutcome.Result.NeedsText("+14155550100")).section)
        assertEquals(InviteOutcomeSection.NotSent, outcome(InviteOutcome.Result.Already("x")).section)
        assertEquals(InviteOutcomeSection.NotSent, outcome(InviteOutcome.Result.Failed("x")).section)
        assertEquals("Gets an invite in Impo", outcome(InviteOutcome.Result.Invited).detail)
        assertEquals("Invitation email sent to a@b.co.", outcome(InviteOutcome.Result.EmailSent("a@b.co")).detail)
        assertEquals("🇺🇸 +1 415 555 0100", outcome(InviteOutcome.Result.NeedsText("+14155550100")).detail)
        assertEquals("Text sent. Waiting for them to join.", outcome(InviteOutcome.Result.TextSent).detail)
        assertEquals("Invite withdrawn", outcome(InviteOutcome.Result.Withdrawn).detail)
        assertTrue(outcome(InviteOutcome.Result.Failed("x")).isProblem)
        assertFalse(outcome(InviteOutcome.Result.Already("x")).isProblem)
        assertEquals("+14155550100", outcome(InviteOutcome.Result.Invited).phone)
        assertNull(InviteOutcome(email, InviteOutcome.Result.Invited).phone)
    }

    @Test fun aTextAddressesOnlyOneExplicitNumber() {
        assertNull(InviteText.recipient(null, "", emptyList()))
        assertNull(InviteText.recipient(null, "Ada", listOf(phone)))
        assertNull(InviteText.recipient(email, "Dee@Example.com", listOf(phone)))
        assertNull(InviteText.recipient(null, "", listOf(phone, email)))
        assertEquals("+14155550100", InviteText.recipient(phone, "+14155550100", listOf(email)))
        assertEquals("+14155550100", InviteText.recipient(null, "", listOf(phone)))
    }

    @Test fun theTextNamesTheGroupWithLinkAndCode() {
        val code = GroupCode("ABCD-2345", "https://impo.ai/join/ABCD-2345", "2026-12-26T12:00:00.000Z")
        assertEquals("Download or open Impo\nhttps://impo.ai/join/ABCD-2345\nJoin “The Lins” with code ABCD-2345", InviteText.short("The Lins", code))
        assertEquals("Not on Impo yet", InviteText.notOnImpoYet(null))
        assertEquals("Not on Impo yet", InviteText.notOnImpoYet(""))
        assertEquals("••••0100 · Not on Impo yet", InviteText.notOnImpoYet("••••0100"))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals("下载或打开应诺\nhttps://impo.ai/join/ABCD-2345\n加入「林家」的入群码是 ABCD-2345", InviteText.short("林家", code))
        assertEquals("••••0100 · 还没用应诺", InviteText.notOnImpoYet("••••0100"))
    }

    @Test fun pendingTextInvitesUseTheNameAndNumberThisPhoneKept() {
        val held = FamilyMember("m1", "pending", contact = "••••0100", delivery = "text")
        val note = InviteTextNote("Dee", "+14155550100")
        assertEquals("Dee", pendingInviteTitle(held, note))
        assertEquals("••••0100", pendingInviteTitle(held, null))
        assertEquals("Bob", pendingInviteTitle(FamilyMember("m2", "pending", person = FamilyPerson("bob", "Bob"), contact = "b•••@example.com"), null))
        assertEquals("🇺🇸 +1 415 555 0100 · Not on Impo yet", InviteText.pendingLine(held, note))
        assertEquals("••••0100 · Not on Impo yet", InviteText.pendingLine(held, null))
    }

    @Test fun knownPeopleNameAtMostTwoGroups() {
        assertEquals("In The Lins with you", KnownPeopleText.groups(listOf("The Lins")))
        assertEquals("In The Lins and Book club with you", KnownPeopleText.groups(listOf("The Lins", "Book club")))
        assertEquals("In The Lins, Book club and 2 more with you", KnownPeopleText.groups(listOf("The Lins", "Book club", "Choir", "Team")))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals("和你同在 林家、读书会、另外 1 个", KnownPeopleText.groups(listOf("林家", "读书会", "合唱团")))
    }

    @Test fun aContactUsesItsMobileNumberAndAsksOnlyWhenItCannotTell() {
        val one = contact("Ann", "(415) 555-0100" to false, "(415) 555-0101" to true)!!
        assertEquals("(415) 555-0101", one.preferred?.raw)
        assertEquals(InviteMethod.Phone("+14155550101"), one.preferred?.method)
        assertFalse(one.needsChoice)
        val two = contact("Ben", "(415) 555-0100" to true, "(415) 555-0101" to true)!!
        assertTrue(two.needsChoice)
        assertEquals("(415) 555-0100", two.preferred?.raw)
        val none = contact("Cat", "(415) 555-0100" to false, "(415) 555-0101" to false)!!
        assertTrue(none.needsChoice)
        assertFalse(contact("Dan", "(415) 555-0100" to false)!!.needsChoice)
        assertEquals(2, two.phones.size)
    }

    @Test fun aContactWithOnlyAnUnusableNumberStaysListed() {
        val broken = contact("Eve", "12" to true)!!
        assertNull(broken.preferred?.method)
        assertEquals("12", broken.methods.single().raw)
        val mail = contact("Fay", "12" to true, emails = listOf(" Fay@Example.com "))!!
        assertEquals(InviteMethod.Email("fay@example.com"), mail.preferred?.method)
        assertNull(contact("Nobody"))
        assertEquals("(415) 555-0100", DeviceContact.of("x", "  ", listOf(DeviceContact.Raw("(415) 555-0100", null)), emptyList(), null, "US")?.name)
        assertEquals(1, contact("Gus", "(415) 555-0100" to true, "+1 415 555 0100" to false)!!.methods.size)
    }

    @Test fun contactsMatchNamesWithoutAccentsAndNumbersByDigits() {
        val jose = contact("José Núñez", "(415) 555-0123" to true, emails = listOf("jose@example.com"))!!
        assertTrue(jose.matches(""))
        assertTrue(jose.matches("jose"))
        assertTrue(jose.matches("NUÑ"))
        assertTrue(jose.matches("555 01"))
        assertTrue(jose.matches("example.COM"))
        assertFalse(jose.matches("98"))
        assertFalse(jose.matches("maria"))
        assertTrue(nameMatches("Zoë", "zoe"))
    }

    @Test fun choosingStopsAtThePlacesLeftAndNeverAddsAMember() {
        val known = InviteCandidate.Known(bob)
        var added = InvitePicking.add(emptyList(), known, places = 2, activeMembers = emptySet())
        assertEquals(listOf(known), added.selection)
        added = InvitePicking.add(added.selection, known, 2, emptySet())
        assertEquals(listOf(known), added.selection)
        assertNull(added.notice)
        added = InvitePicking.add(added.selection, phone, 2, emptySet())
        added = InvitePicking.add(added.selection, email, 2, emptySet())
        assertEquals(listOf(known, phone), added.selection)
        assertEquals("This group is full.", added.notice)
        assertEquals(listOf(phone), InvitePicking.toggle(added.selection, known, 2, emptySet()).selection)
        assertTrue(InvitePicking.add(emptyList(), known, 5, setOf("bob")).selection.isEmpty())
    }

    @Test fun contactRowsFollowTheNumberThatWasChosen() {
        val ben = contact("Ben", "(415) 555-0100" to true, "(415) 555-0101" to true)!!
        val second = ben.candidate(InviteMethod.Phone("+14155550101"))
        val other = InviteCandidate.Contact("Zed", InviteMethod.Phone("+14155550199"))
        assertFalse(InvitePicking.selectedContact(listOf(other), ben))
        assertTrue(InvitePicking.selectedContact(listOf(second), ben))
        assertTrue(InvitePicking.selectedContact(listOf(phone), ben))
        assertEquals(listOf(other), InvitePicking.withoutContact(listOf(second, other), ben))
        val picked = InvitePicking.pickedOnce(emptyList(), listOf(ben, contact("Eve", "12" to true)!!), 5, emptySet())
        assertEquals(listOf("m:+14155550100"), picked.selection.map { it.id })
    }

    @Test fun theListsShowAFewUntilShowAllOrASearch() {
        val people = (1..7).map { KnownPerson(FamilyPerson("p$it", "Person $it")) }
        assertEquals(5, InvitePicking.shown(people, showsAll = false, limit = InvitePicking.KNOWN_SHOWN).size)
        assertEquals(7, InvitePicking.shown(people, showsAll = true, limit = InvitePicking.KNOWN_SHOWN).size)
        assertEquals(listOf("cy"), InvitePicking.known(listOf(bob, cy), emptySet(), " young ").map { it.id })
        assertEquals(listOf("cy"), InvitePicking.known(listOf(bob, cy), setOf("bob"), "").map { it.id })
        assertTrue(InvitePicking.hidesContacts("ann", canRead = true, matching = 0))
        assertFalse(InvitePicking.hidesContacts("ann", canRead = false, matching = 0))
        assertFalse(InvitePicking.hidesContacts(" ", canRead = true, matching = 0))
        assertTrue(InvitePicking.noOneFound("zz", null, 0, 0))
        assertFalse(InvitePicking.noOneFound("zz", null, 1, 0))
        assertFalse(InvitePicking.noOneFound("4155550100", InvitePicking.typed("4155550100", "US"), 0, 0))
        assertEquals(InviteCandidate.Typed(InviteMethod.Phone("+14155550100")), InvitePicking.typed("(415) 555-0100", "US"))
        assertEquals(InviteCandidate.Typed(InviteMethod.Email("dee@example.com")), InvitePicking.typed("Dee@Example.com", "US"))
        assertNull(InvitePicking.typed("Dee", "US"))
    }

    @Test fun placesComeFromTheOpenGroupAndItsMembers() {
        val group = Family("g1", "The Lins", "owner", alice, members = 3, pending = 1)
        val account = Account("alice", "Alice", "a@example.com", "https://api.impo.ai", false, "sess_1")
        val members = listOf(FamilyMember("o", "active", "owner", alice), FamilyMember("b", "active", person = bob.person))
        val pending = listOf(FamilyMember("p", "pending", person = cy.person))
        val open = AppState(account = account, family = group.copy(members = 9, pending = 2), familyMembers = members, familyPendingInvites = pending)
        assertEquals(90, InvitePicking.places(group, open))
        assertEquals(97, InvitePicking.places(group, AppState(account = account)))
        assertEquals(setOf("alice", "bob"), InvitePicking.activeMembers(group, open))
        assertEquals(setOf("cy"), InvitePicking.pendingPeople(group, open))
        assertTrue(InvitePicking.activeMembers(group.copy(id = "g2"), open).isEmpty())
    }

    @Test fun aWaitingInviteOpensOncePerAccount() {
        assertEquals(listOf("i1"), WaitingInvite.opened(emptyList(), "i1"))
        assertNull(WaitingInvite.opened(listOf("i1"), "i1"))
        val full = (1..WaitingInvite.KEPT).map { "i$it" }
        assertEquals(full.drop(1) + "new", WaitingInvite.opened(full, "new"))
    }

    @Test fun theCreatePageInvitesOnlyCheckedPeople() {
        assertEquals(listOf(InviteCandidate.Known(cy)), chosenInvitees(listOf(bob, cy), setOf("cy")))
        assertTrue(chosenInvitees(listOf(bob), emptySet()).isEmpty())
    }

    @Test fun invitesAloneMakeTheAllSetPage() {
        assertFalse(GroupSetupOutcome("g1", null, null).hasNews)
        assertTrue(GroupSetupOutcome("g1", null, null, listOf(InviteOutcome(phone, InviteOutcome.Result.Invited, "m1"))).hasNews)
    }

    @Test fun anInvitationShowsItsExpiryDate() {
        assertEquals("Expires Dec 26, 2026", invitationExpiry("2026-12-26T12:00:00.000Z"))
        assertNull(invitationExpiry(null))
    }
}
