package ai.impo.ui

import ai.impo.client.ProtocolJson
import java.io.File
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Test

class GroupSearchTest {
    @Serializable private data class Case(val query: String, val name: String, val people: List<String>, val matches: Boolean)

    @Test fun matchesSharedGroupSearchCases() {
        val fixture = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .map { File(it, "contracts/fixtures/group-search.json") }
            .first(File::isFile)
        ProtocolJson.decodeFromString<List<Case>>(fixture.readText()).forEach { case ->
            assertEquals(case.toString(), case.matches, GroupListRules.matches(case.query, case.name, case.people))
        }
    }
}
