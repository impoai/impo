package ai.impo.minigames

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class GameSpeechTest {
    private val fields = mapOf("text" to JsonPrimitive("Seat one"), "lang" to JsonPrimitive("en-US"),
        "gender" to JsonPrimitive("female"), "rate" to JsonPrimitive(1.0), "pitch" to JsonPrimitive(1.0))

    @Test fun prefersLocalVoicesOfTheRequestedLanguage() {
        val request = requireNotNull(GameSpeechRequest.parse(JsonObject(fields)))
        assertEquals(-1, request.rank(Locale.US, "female", false, true))
        assertEquals(-1, request.rank(Locale.CHINA, "female", true, true))
        assertEquals(8, request.rank(Locale.US, "en-us-male", true, false))
        assertEquals(4, request.rank(Locale.UK, "en-GB-Female", true, false))
        assertEquals(12, request.rank(Locale.US, "en-us-female", true, false))
    }

    @Test fun rejectsMalformedRequests() {
        for (change in listOf("text" to JsonPrimitive(" "), "text" to JsonPrimitive("a".repeat(513)),
            "gender" to JsonPrimitive("custom"), "lang" to JsonPrimitive("file:///en"),
            "rate" to JsonPrimitive(2.1), "pitch" to JsonPrimitive("1"))) {
            assertNull(GameSpeechRequest.parse(JsonObject(fields + change)))
        }
    }
}
