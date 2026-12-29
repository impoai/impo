package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.TestAppCatalog
import java.io.File
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

class FileTypesTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    private val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
        .first { File(it, "contracts/file-types.json").isFile }

    private fun fixtures() =
        Json.parseToJsonElement(File(root, "contracts/fixtures/file-types.json").readText()).jsonObject

    @Test fun matchesSharedTableAndLookupCases() {
        val table = Json.parseToJsonElement(File(root, "contracts/file-types.json").readText()).jsonObject
        val expected = table.getValue("types").jsonArray
        assertEquals(expected.size, FileTypes.types.size)
        expected.zip(FileTypes.types).forEach { (entry, actual) -> assertType(entry.jsonObject, actual) }
        assertType(table.getValue("fallback").jsonObject, FileTypes.fallback)

        for (entry in fixtures().getValue("cases").jsonArray) {
            val case = entry.jsonObject
            val name = case.getValue("name").jsonPrimitive.content
            val mediaType = case.getValue("mediaType").jsonPrimitive.content
            assertEquals("$name ($mediaType)", case.getValue("type").jsonPrimitive.content, FileTypes.resolve(name, mediaType).id)
        }
    }

    @Test fun formatsSharedDecimalSizesInTheInterfaceLocale() {
        for (entry in fixtures().getValue("chatSizeCases").jsonArray) {
            val case = entry.jsonObject
            val bytes = case.getValue("bytes").jsonPrimitive.long
            assertEquals("$bytes bytes", case.getValue("en-US").jsonPrimitive.content, fileSizeLabel(bytes))
        }
        AppLocale.catalog = TestAppCatalog(Locale.GERMANY)
        assertEquals("1,0 kB", fileSizeLabel(1000))
    }

    private fun assertType(expected: JsonObject, actual: FileType) {
        val id = expected.getValue("id").jsonPrimitive.content
        val rgb = expected.getValue("color").jsonPrimitive.content.removePrefix("#").toLong(16)
        assertEquals(id, actual.id)
        assertEquals("$id color", 0xFF000000 or rgb, actual.color)
        assertEquals("$id icon", expected.getValue("icon").jsonPrimitive.content, actual.icon().name)
        assertEquals("$id extensions", expected.strings("extensions"), actual.extensions)
        assertEquals("$id media types", expected.strings("mediaTypes"), actual.mediaTypes)
    }

    private fun JsonObject.strings(key: String): List<String> =
        this[key]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
}
