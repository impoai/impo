package ai.impo.nativebridge

import ai.impo.client.*
import ai.impo.client.UploadedAttachment
import java.nio.file.Files
import java.time.Instant
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import org.junit.Test

class DeviceDataTest {
    private val root = Files.createTempDirectory("impo-native-test").toFile()
    private val arguments = buildJsonObject {
        put("start", "2026-09-01T00:00:00Z"); put("end", "2026-09-02T00:00:00Z"); put("time_zone", "UTC"); put("limit", 25)
    }
    @After fun clean() { root.deleteRecursively() }
    @Test fun intervalOverlapUsesHalfOpenBoundaries() {
        val input = DeviceDataInput.parse(arguments, false)
        assertFalse(input.overlaps(input.end, input.end))
        assertTrue(input.overlaps(input.start, input.start))
        assertTrue(input.overlaps(input.start.minusSeconds(1), input.start.plusSeconds(1)))
        assertFalse(input.overlaps(input.start.minusSeconds(1), input.start))
        assertFalse(input.overlaps(input.end, input.start))
    }
    @Test fun inputsRejectInvalidDatesZonesRangesAndUnknownFields() {
        val cases = listOf(
            arguments + ("start" to JsonPrimitive("2026-02-30T00:00:00Z")),
            arguments + ("start" to JsonPrimitive("2026-09-01T24:00:00Z")),
            arguments + ("start" to JsonPrimitive("2026-09-01T00:00:00")),
            arguments + ("end" to arguments.getValue("start")),
            arguments + ("end" to JsonPrimitive("2026-10-03T00:00:00Z")),
            arguments + ("time_zone" to JsonPrimitive("invented/zone")),
            arguments + ("limit" to JsonPrimitive(101)),
            arguments + ("limit" to JsonPrimitive(1.5)),
            arguments + ("limit" to JsonPrimitive("1")),
            arguments + ("write" to JsonPrimitive(true)),
        )
        for (value in cases) assertThrows(RuntimeException::class.java) { DeviceDataInput.parse(JsonObject(value), false) }
    }
    private fun health(metrics: List<String>, extra: Map<String, JsonElement> = emptyMap(), end: String = "2026-09-02T00:00:00Z") = DeviceDataInput.parse(JsonObject(
        arguments - "limit" + ("end" to JsonPrimitive(end)) + ("metrics" to JsonArray(metrics.map(::JsonPrimitive))) + extra), true)
    @Test fun healthRequiresDistinctKnownMetricsAndNoInterval() {
        val eleven = HealthMetrics.names.take(11)
        for (values in listOf(emptyList(), listOf("steps", "steps"), listOf("unsupported"), eleven)) {
            assertThrows(RuntimeException::class.java) { health(values) }
        }
        assertEquals(30, HealthMetrics.names.size)
        assertEquals(listOf("steps", "sleep"), health(listOf("steps", "sleep")).metrics)
        assertEquals(10, health(HealthMetrics.names.take(10)).metrics.size)
        // Android-unavailable names are accepted and answered as unavailable by the adapter, not rejected.
        assertEquals(listOf("wrist_temperature"), health(listOf("wrist_temperature")).metrics)
        // Version 3 has no buckets: an interval is an unknown field.
        assertThrows(RuntimeException::class.java) { health(listOf("heart_rate"), extra = mapOf("interval" to JsonPrimitive("5m"))) }
        assertEquals(30, HealthMetrics.names.size)
    }
    @Test fun timestampsUseTheRequestZone() {
        val input = DeviceDataInput.parse(JsonObject(arguments - "limit" + mapOf(
            "start" to JsonPrimitive("2026-09-01T03:30:00Z"), "end" to JsonPrimitive("2026-09-01T10:00:00Z"),
            "time_zone" to JsonPrimitive("Asia/Shanghai"), "metrics" to JsonArray(listOf(JsonPrimitive("heart_rate"))))), true)
        assertEquals("2026-09-01T11:30:00.000+08:00", input.timestamp(input.start))
        assertEquals("2026-09-01T11:30:00.000+08:00", input.range["start"]!!.jsonPrimitive.content)
        assertEquals("2026-09-01T03:30:00.000Z", DeviceDataInput.parse(arguments, false).let { it.timestamp(input.start) })
    }
    @Test fun receiptReplayDoesNotNeedAnotherNativeRead() {
        val store = NativeReceiptStore(root, "a")
        val invocation = DeviceInvocation("invocation", "call", "device-a", "2026-09-02T00:00:00Z", "impo_list_calendar_events", arguments)
        val claim = ToolClaim("execution", invocation.expiresAt)
        val result = DeviceResult("device-a", "execution", true, buildJsonObject { put("events", JsonArray(emptyList())) })
        assertNull(store.load(invocation, claim))
        store.save(invocation, claim, result)
        assertEquals(result, NativeReceiptStore(root, "a").load(invocation, claim))
        assertEquals(result, store.load(invocation.copy(input = JsonObject(arguments.entries.reversed().associate { it.toPair() })), claim))
        store.save(invocation, claim, result)
        assertNull(NativeReceiptStore(root, "b").load(invocation, claim))
        assertThrows(IllegalArgumentException::class.java) { store.load(invocation, claim.copy(executionId = "other")) }
        assertThrows(IllegalArgumentException::class.java) { store.load(invocation.copy(deviceId = "other"), claim) }
        assertThrows(IllegalArgumentException::class.java) { store.load(invocation.copy(input = JsonObject(arguments + ("limit" to JsonPrimitive(1)))), claim) }
        assertThrows(IllegalArgumentException::class.java) { store.save(invocation, claim, result.copy(output = JsonNull)) }
    }
    @Test fun budgetShortensNotesAndAttendeesBeforeDroppingEvents() {
        val events = List(20) { buildJsonObject { put("id", it); put("notes", "n".repeat(2000)); put("attendees", JsonArray(List(50) { JsonPrimitive("a") })) } }
        val output = buildJsonObject { put("source", "android.calendar_provider"); put("events", JsonArray(events)); put("returned_count", 20); put("truncated", false); put("text_fields_truncated", false) }
        val notesOnly = DeviceOutputBudget.bound(output, 9000)
        assertTrue(notesOnly["truncated"]!!.jsonPrimitive.boolean); assertTrue(notesOnly["text_fields_truncated"]!!.jsonPrimitive.boolean)
        assertEquals(20, notesOnly["events"]!!.jsonArray.size)
        assertEquals(300, notesOnly["events"]!!.jsonArray.first().jsonObject["notes"]!!.jsonPrimitive.content.length)
        assertEquals(10, notesOnly["events"]!!.jsonArray.first().jsonObject["attendees"]!!.jsonArray.size)
        val dropped = DeviceOutputBudget.bound(output, 3000)
        assertTrue(dropped["events"]!!.jsonArray.size in 1..19)
        assertEquals(dropped["events"]!!.jsonArray.size, dropped["returned_count"]!!.jsonPrimitive.int)
    }
    @Test fun multibyteOutputBudgetPreservesCountsAndMarksTruncation() {
        val events = List(100) { buildJsonObject { put("title", "漢".repeat(300)); put("id", it) } }
        val bounded = DeviceOutputBudget.bound(buildJsonObject {
            put("source", "android.calendar_provider"); put("events", JsonArray(events)); put("returned_count", 100); put("truncated", false)
        }, 4000)
        assertTrue(bounded.toString().toByteArray().size <= 4000)
        assertTrue(bounded["truncated"]!!.jsonPrimitive.boolean)
        assertEquals(bounded["events"]!!.jsonArray.size, bounded["returned_count"]!!.jsonPrimitive.int)
        assertTrue(bounded["events"]!!.jsonArray.isNotEmpty())
    }
    private fun csvInput() = health(listOf("heart_rate", "sleep"), end = "2026-09-03T00:00:00Z").let { DeviceDataInput(it.start, it.end, "Asia/Shanghai", metrics = it.metrics) }
    private fun row(metric: String, offsetSeconds: Long, value: Double? = 60.0, source: String = "com.apple.health", end: Long = offsetSeconds, stage: String = "") =
        HealthCsvRow(metric, Instant.parse("2026-09-01T00:00:00Z").plusSeconds(offsetSeconds), Instant.parse("2026-09-01T00:00:00Z").plusSeconds(end), value,
            unit = if (stage.isEmpty()) "beats/min" else "", stage = stage, sourceName = source, sourceId = source)

    @Test fun csvLinesQuoteFieldsFormatNumbersAndUseTheRequestZone() {
        val input = csvInput()
        val line = HealthCsv.line(row("heart_rate", 90, 62.0, source = "Watch, \"Series 9\""), input)
        assertEquals("heart_rate,2026-09-01T08:01:30.000+08:00,2026-09-01T08:01:30.000+08:00,62,beats/min,,,,,,,,\"Watch, \"\"Series 9\"\"\",\"Watch, \"\"Series 9\"\"\",\r\n", line)
        assertEquals("0.000001", HealthCsv.number(1e-6)); assertEquals("1234567", HealthCsv.number(1234567.0)); assertEquals("", HealthCsv.number(Double.NaN))
        val sleep = HealthCsv.line(row("sleep", 0, null, end = 600, stage = "asleep_deep"), input)
        assertTrue(sleep.startsWith("sleep,2026-09-01T08:00:00.000+08:00,2026-09-01T08:10:00.000+08:00,,,asleep_deep,"))
        assertEquals("the two quoted commas are not separators", HealthCsv.columns.size, line.trimEnd().split(",").size - 2)
        assertEquals("health-multi-2026-09-01-2026-09-03", HealthCsv.baseName(input))
        assertEquals("health-heart_rate-2026-09-01-2026-09-02", HealthCsv.baseName(health(listOf("heart_rate")).let { DeviceDataInput(it.start, it.end, "UTC", metrics = it.metrics) }))
    }

    @Test fun csvPartsStreamRowsAscendingSplitAtTheByteLimitAndHashEachPart() {
        val input = csvInput()
        val heart = (0 until 300).map { row("heart_rate", it * 60L) }
        val sleep = listOf(row("sleep", 30, null, end = 3600, stage = "asleep_core"), row("sleep", 7000, null, end = 9000, stage = "awake"))
        val parts = HealthCsv.write(HealthCsv.merged(listOf(heart, sleep)), input, root, partBytes = 8000, maxParts = 8)
        assertTrue(parts.size in 3..6)
        assertEquals(302, parts.sumOf { it.rows })
        assertEquals((1..parts.size).toList(), parts.map { it.part })
        assertTrue(parts.all { it.bytes <= 8000 && it.file.length() == it.bytes })
        assertEquals("health-multi-2026-09-01-2026-09-03-part1.csv", parts.first().name)
        var previous = ""
        for (part in parts) {
            val lines = part.file.readText(Charsets.UTF_8).split("\r\n").filter { it.isNotEmpty() }
            assertEquals(HealthCsv.columns.joinToString(","), lines.first())
            assertEquals(part.rows, lines.size - 1)
            for (line in lines.drop(1)) { val start = line.split(",")[1]; assertTrue("$start after $previous", start >= previous); previous = start }
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(part.file.readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals(digest, part.sha256)
        }
        assertTrue(parts.first().metrics.containsAll(listOf("heart_rate", "sleep")))
        assertThrows(IllegalStateException::class.java) { HealthCsv.write(HealthCsv.merged(listOf(heart)), input, root, partBytes = 2000, maxParts = 2) }.also { assertEquals("result_too_large", it.message) }
    }

    @Test fun uploadsEveryPartAsAnOwnedAttachmentAndReportsFilesNotSamples() = runBlocking {
        val input = csvInput()
        val parts = HealthCsv.write(HealthCsv.merged(listOf((0 until 20).map { row("heart_rate", it * 60L) })), input, root)
        val calls = mutableListOf<Triple<String, String, Int>>()
        val files = HealthCsv.upload(parts) { id, name, mediaType, bytes -> calls += Triple(name, mediaType, bytes.size); UploadedAttachment(id, name, mediaType, bytes.size.toLong(), "ready") }
        assertEquals(1, files.size); assertEquals(1, calls.size)
        assertEquals("text/csv", calls.single().second); assertEquals("health-multi-2026-09-01-2026-09-03.csv", calls.single().first)
        val file = files.single()
        assertEquals("/workspace/attachments/${file["attachment_id"]!!.jsonPrimitive.content}/health-multi-2026-09-01-2026-09-03.csv", file["path"]!!.jsonPrimitive.content)
        assertEquals(20, file["rows"]!!.jsonPrimitive.int); assertEquals(1, file["parts"]!!.jsonPrimitive.int)
        assertEquals(HealthCsv.columns, file["columns"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse(file.containsKey("samples")); assertFalse(file.toString().contains("\"t\":"))
        assertFalse("temporary files are deleted after upload", parts.single().file.exists())
        val again = HealthCsv.write(HealthCsv.merged(listOf((0 until 5).map { row("heart_rate", it * 60L) })), input, root)
        val failed = assertThrows(IllegalStateException::class.java) { runBlocking { HealthCsv.upload(again) { _, _, _, _ -> throw java.io.IOException("offline") } } }
        assertEquals("upload_failed", failed.message); assertFalse(again.single().file.exists())
        val mismatch = HealthCsv.write(HealthCsv.merged(listOf((0 until 5).map { row("heart_rate", it * 60L) })), input, root)
        assertEquals("upload_failed", assertThrows(IllegalStateException::class.java) { runBlocking { HealthCsv.upload(mismatch) { id, name, type, _ -> UploadedAttachment(id, name, type, 1, "ready") } } }.message)
        assertEquals("upload_failed", assertThrows(IllegalStateException::class.java) { runBlocking { HealthCsv.upload(HealthCsv.write(emptySequence(), input, root), null) } }.message)
    }

    @Test fun summaryCountsRowsAndSourcesWithoutSamples() {
        val input = csvInput()
        val rows = listOf(row("heart_rate", 0), row("heart_rate", 60, source = "com.fitbit.FitbitMobile"), row("sleep", 30, null, end = 600, stage = "asleep_core"))
        val summary = HealthCsv.summary(input, mapOf("heart_rate" to 2, "sleep" to 1, "body_mass" to 0), rows, listOf("stand_minutes"), mapOf("body_mass" to "health_read_denied"))
        assertEquals(0, summary["rows_per_metric"]!!.jsonObject["body_mass"]!!.jsonPrimitive.int)
        assertEquals("2026-09-01T08:00:00.000+08:00", summary["first_sample"]!!.jsonPrimitive.content)
        assertEquals("2026-09-01T08:01:00.000+08:00", summary["last_sample"]!!.jsonPrimitive.content)
        assertEquals(listOf("com.apple.health", "com.fitbit.FitbitMobile"), summary["sources"]!!.jsonArray.map { it.jsonObject["package_name"]!!.jsonPrimitive.content })
        assertEquals(2, summary["sources"]!!.jsonArray.first().jsonObject["rows"]!!.jsonPrimitive.int)
        assertEquals("stand_minutes", summary["unavailable"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("health_read_denied", summary["errors"]!!.jsonObject["body_mass"]!!.jsonPrimitive.content)
        val empty = HealthCsv.summary(input, mapOf("steps" to 0), emptyList(), emptyList(), emptyMap())
        assertEquals(JsonNull, empty["first_sample"]); assertEquals(0, empty["sources"]!!.jsonArray.size)
    }
}
