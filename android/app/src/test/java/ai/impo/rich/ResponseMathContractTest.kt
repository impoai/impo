package ai.impo.rich

import ai.impo.ui.ResponseBlockKind
import ai.impo.ui.plainResponseText
import ai.impo.ui.responseBlocks
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** contracts/response-math.md: every client renders the same formulas from the same sources. */
class ResponseMathContractTest {
    private fun squash(tex: String) = tex.replace(Regex("\\s+"), " ").trim()
    // Markwon's math extension reads $$…$$ inline; literal dollars arrive escaped.
    private val inlineMath = Regex("(?<!\\\\)\\$\\$(.+?)(?<!\\\\)\\$\\$")

    @Test fun matchesAllSharedPlatformCases() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "contracts/fixtures/response-math.json").isFile }
        val cases = Json.parseToJsonElement(File(root, "contracts/fixtures/response-math.json").readText()).jsonObject.getValue("cases").jsonArray
        for (value in cases) {
            val case = value.jsonObject
            val name = case.getValue("name").jsonPrimitive.content
            val source = case.getValue("source").jsonPrimitive.content
            val formulas = responseBlocks(source).flatMap { block ->
                when (block.kind) {
                    ResponseBlockKind.MATH -> listOf(true to squash(block.text.removePrefix("$$").removeSuffix("$$")))
                    ResponseBlockKind.CODE -> emptyList()
                    else -> inlineMath.findAll(block.text).map { false to squash(it.groupValues[1]) }.toList()
                }
            }
            val expected = case.getValue("formulas").jsonArray.map {
                it.jsonObject.getValue("display").jsonPrimitive.boolean to squash(it.jsonObject.getValue("tex").jsonPrimitive.content)
            }
            assertEquals(name, expected, formulas)
            val plain = plainResponseText(source)
            case.getValue("text").jsonArray.forEach { assertTrue("$name: $plain", plain.contains(it.jsonPrimitive.content)) }
        }
    }
}
