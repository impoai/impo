package ai.impo.nativebridge

import ai.impo.client.UploadedAttachment
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.math.BigDecimal
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Health data leaves the device as CSV attachments (client-side data analysis design):
 * raw rows in ascending start order, metrics interleaved, no aggregation. The tool result
 * names the files and counts rows; no sample ever travels inline.
 */
data class HealthCsvRow(
    val metric: String, val start: Instant, val end: Instant, val value: Double? = null, val unit: String = "",
    val stage: String = "", val systolic: Double? = null, val diastolic: Double? = null,
    val activity: String = "", val durationS: Long? = null, val activeEnergyKcal: Double? = null, val distanceM: Double? = null,
    val sourceName: String = "", val sourceId: String = "", val device: String = "",
)

/** One written part: the temporary file plus everything the result reports about it. */
data class HealthCsvPart(val file: File, val name: String, val bytes: Long, val sha256: String, val rows: Int, val metrics: List<String>, val part: Int)

/** Uploads one file through the owned attachment path (prepare → PUT → complete); injected by the coordinator. */
fun interface DeviceFileUploader {
    suspend fun upload(id: String, name: String, mediaType: String, bytes: ByteArray): UploadedAttachment
}

object HealthCsv {
    const val MEDIA_TYPE = "text/csv"
    const val PART_BYTES = 10L * 1024 * 1024
    const val MAX_PARTS = 8
    val columns: List<String> = listOf("metric", "start", "end", "value", "unit", "stage", "systolic", "diastolic",
        "activity", "duration_s", "active_energy_kcal", "distance_m", "source_name", "source_id", "device")
    private val header = columns.joinToString(",") + "\r\n"
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /** `health-<metric|multi>-<start date>-<end date>.csv` with the dates read in the request zone. */
    fun baseName(input: DeviceDataInput): String {
        val metric = if (input.metrics.size == 1) input.metrics.single() else "multi"
        val start = dateFormatter.format(input.start.atZone(input.zone)); val end = dateFormatter.format(input.end.atZone(input.zone))
        return "health-$metric-$start-$end"
    }

    fun partName(baseName: String, part: Int, parts: Int) = if (parts == 1) "$baseName.csv" else "$baseName-part$part.csv"

    /** RFC 4180: quote when the field holds a comma, quote, CR or LF; double the quotes inside. */
    fun field(value: String): String =
        if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + value.replace("\"", "\"\"") + "\"" else value

    /** Plain decimal without exponent; integers without `.0`; empty for null or non-finite. */
    fun number(value: Double?): String {
        if (value == null || !value.isFinite()) return ""
        val decimal = BigDecimal(value.toString()).stripTrailingZeros()
        return if (decimal.scale() <= 0) decimal.toPlainString() else decimal.toPlainString()
    }

    fun line(row: HealthCsvRow, input: DeviceDataInput): String = listOf(
        row.metric, input.timestamp(row.start), input.timestamp(row.end), number(row.value), row.unit, row.stage,
        number(row.systolic), number(row.diastolic), row.activity, row.durationS?.toString() ?: "", number(row.activeEnergyKcal), number(row.distanceM),
        row.sourceName, row.sourceId, row.device,
    ).joinToString(",", transform = ::field) + "\r\n"

    /** Merges per-metric lists (each already ascending by start) into one ascending stream without a global sort. */
    fun merged(lists: List<List<HealthCsvRow>>): Sequence<HealthCsvRow> = sequence {
        val cursors = lists.map { it.iterator() }.filter { it.hasNext() }.toMutableList()
        val heads = cursors.map { it.next() }.toMutableList()
        while (heads.isNotEmpty()) {
            var best = 0
            for (i in 1 until heads.size) if (heads[i].start < heads[best].start) best = i
            yield(heads[best])
            if (cursors[best].hasNext()) heads[best] = cursors[best].next() else { cursors.removeAt(best); heads.removeAt(best) }
        }
    }

    /**
     * Streams rows into part files under [directory]: the text never sits in memory as a whole. Each part
     * starts with the header and closes before [partBytes]; more than [maxParts] parts is `result_too_large`.
     */
    fun write(rows: Sequence<HealthCsvRow>, input: DeviceDataInput, directory: File, partBytes: Long = PART_BYTES, maxParts: Int = MAX_PARTS): List<HealthCsvPart> {
        directory.mkdirs()
        val base = baseName(input)
        val parts = mutableListOf<HealthCsvPart>()
        var writer: PartWriter? = null
        fun open(): PartWriter { val index = parts.size + 1; return PartWriter(File(directory, "$base-part$index-${UUID.randomUUID()}.csv"), index).also { it.write(header) } }
        fun close() { writer?.let { parts += it.finish() }; writer = null }
        try {
            writer = open()
            for (row in rows) {
                val line = line(row, input)
                val current = writer!!
                if (current.bytes + line.toByteArray(Charsets.UTF_8).size > partBytes && current.rows > 0) {
                    close()
                    if (parts.size >= maxParts) error("result_too_large")
                    writer = open()
                }
                writer!!.write(line, row.metric)
            }
            close()
        } catch (failure: Throwable) {
            writer?.file?.delete(); parts.forEach { it.file.delete() }
            throw failure
        }
        val total = parts.size
        return parts.map { it.copy(name = partName(base, it.part, total)) }
    }

    private class PartWriter(val file: File, val part: Int) {
        private val digest = MessageDigest.getInstance("SHA-256")
        private val stream = DigestOutputStream(FileOutputStream(file), digest)
        private val writer = BufferedWriter(OutputStreamWriter(stream, Charsets.UTF_8))
        var bytes = 0L; var rows = 0
        private val metrics = linkedSetOf<String>()
        fun write(text: String, metric: String? = null) {
            writer.write(text); bytes += text.toByteArray(Charsets.UTF_8).size
            if (metric != null) { rows += 1; metrics += metric }
        }
        fun finish(): HealthCsvPart {
            writer.flush(); writer.close()
            return HealthCsvPart(file, file.name, bytes, digest.digest().joinToString("") { "%02x".format(it) }, rows, metrics.toList(), part)
        }
    }

    /** Uploads every part with a fresh attachment id and deletes the temporary files; any failure is `upload_failed`. */
    suspend fun upload(parts: List<HealthCsvPart>, uploader: DeviceFileUploader?): List<JsonObject> {
        try {
            if (uploader == null) error("upload_failed")
            return parts.map { part ->
                val id = UUID.randomUUID().toString()
                val uploaded = try { uploader.upload(id, part.name, MEDIA_TYPE, part.file.readBytes()) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { error("upload_failed") }
                if (uploaded.id != id || uploaded.status != "ready" || uploaded.sizeBytes != part.bytes) error("upload_failed")
                buildJsonObject {
                    put("attachment_id", uploaded.id); put("path", "/workspace/attachments/${uploaded.id}/${part.name}"); put("name", part.name)
                    put("media_type", MEDIA_TYPE); put("bytes", part.bytes); put("sha256", part.sha256); put("rows", part.rows)
                    put("columns", JsonArray(columns.map(::JsonPrimitive))); put("metrics", JsonArray(part.metrics.map(::JsonPrimitive)))
                    put("part", part.part); put("parts", parts.size)
                }
            }
        } finally { parts.forEach { it.file.delete() } }
    }

    /** The result's `summary`: counts and coverage, never samples. */
    fun summary(input: DeviceDataInput, rowsPerMetric: Map<String, Int>, rows: Collection<HealthCsvRow>, unavailable: List<String>, errors: Map<String, String>): JsonObject = buildJsonObject {
        put("rows_per_metric", JsonObject(rowsPerMetric.mapValues { JsonPrimitive(it.value) }))
        val bySource = rows.groupingBy { it.sourceName to it.sourceId }.eachCount()
        put("sources", JsonArray(bySource.entries.sortedByDescending { it.value }.map { (key, count) ->
            buildJsonObject { put("name", key.first); put("package_name", key.second); put("rows", count) } }))
        val first = rows.minOfOrNull { it.start }; val last = rows.maxOfOrNull { it.start }
        put("first_sample", first?.let { JsonPrimitive(input.timestamp(it)) } ?: JsonNull)
        put("last_sample", last?.let { JsonPrimitive(input.timestamp(it)) } ?: JsonNull)
        put("unavailable", JsonArray(unavailable.map(::JsonPrimitive)))
        put("errors", JsonObject(errors.mapValues { JsonPrimitive(it.value) }))
    }
}
