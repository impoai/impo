package ai.impo.nativebridge

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlin.reflect.KClass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Read-only adapters. Permission dialogs are launched only by explicit screen actions. */
class DeviceDataAdapter(private val context: Context) {
    private val contacts = ContactsAdapter(context)
    val contactsGranted get() = contacts.granted
    val calendarGranted get() = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
    val healthStatus get() = HealthConnectClient.getSdkStatus(context)
    val healthAvailable get() = healthStatus == HealthConnectClient.SDK_AVAILABLE
    val healthPermissions: Set<String> get() = metricPermissions.values.toSet()
    fun healthPermissionContract() = PermissionController.createRequestPermissionResultContract()
    suspend fun grantedHealthPermissions(): Set<String> = if (healthAvailable)
        HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions() else emptySet()

    suspend fun enabledTools(calendarEnabled: Boolean, healthEnabled: Boolean, contactsEnabled: Boolean = false): List<String> = buildList {
        if (calendarEnabled && calendarGranted) add(CALENDAR_TOOL)
        if (healthEnabled && healthAvailable && grantedHealthPermissions().any { it in healthPermissions }) add(HEALTH_TOOL)
        if (contactsEnabled && contactsGranted) add(CONTACTS_TOOL)
    }

    /** Health results are CSV attachments, so a health call needs the owned [uploader]; without one it fails with `upload_failed`. */
    suspend fun execute(toolName: String, input: JsonElement, uploader: DeviceFileUploader? = null): JsonObject = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (toolName == CONTACTS_TOOL) {
            return@withContext try { contacts.search(input) }
            catch (_: SecurityException) { error("permission_revoked") }
        }
        val health = toolName == HEALTH_TOOL
        require(health || toolName == CALENDAR_TOOL) { "unsupported_tool" }
        val arguments = DeviceDataInput.parse(input, health)
        try { DeviceOutputBudget.bound(if (health) healthSummary(arguments, uploader) else calendarEvents(arguments)) }
        catch (_: SecurityException) { error("permission_revoked") }
    }

    private fun envelope(input: DeviceDataInput, source: String, truncated: Boolean = false) = buildJsonObject {
        put("source", source); put("observed_at", input.timestamp(Instant.now())); put("timezone", input.timeZone)
        put("range", input.range); put("truncated", truncated)
    }.toMutableMap()

    // MARK: Calendar

    private class CalendarInfo(val name: String?, val source: String?, val type: String, val allowsModifications: Boolean, val owner: String?)

    private fun calendars(): Map<Long, CalendarInfo> {
        val projection = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.OWNER_ACCOUNT)
        val result = linkedMapOf<Long, CalendarInfo>()
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, projection, null, null, "${CalendarContract.Calendars._ID} ASC")?.use { cursor ->
            while (cursor.moveToNext()) {
                val accountType = cursor.getStringOrNull(3).orEmpty().lowercase()
                val type = when {
                    accountType == CalendarContract.ACCOUNT_TYPE_LOCAL -> "local"
                    accountType.contains("exchange") || accountType.contains("eas") -> "exchange"
                    accountType.contains("google") || accountType.contains("caldav") || accountType.contains("dav") -> "caldav"
                    accountType.isEmpty() -> "unknown"
                    else -> "unknown"
                }
                result[cursor.getLong(0)] = CalendarInfo(cursor.getStringOrNull(1), cursor.getStringOrNull(2), type,
                    cursor.getInt(4) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR, cursor.getStringOrNull(5))
            }
        }
        return result
    }

    private fun calendarEvents(input: DeviceDataInput): JsonObject {
        check(calendarGranted) { "permission_required" }
        val calendars = calendars()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, input.start.toEpochMilli()); ContentUris.appendId(it, input.end.toEpochMilli())
        }.build()
        val projection = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME, CalendarContract.Instances.OWNER_ACCOUNT,
            CalendarContract.Instances.EVENT_TIMEZONE, CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION, CalendarContract.Instances.STATUS, CalendarContract.Instances.AVAILABILITY,
            CalendarContract.Instances.ORGANIZER, CalendarContract.Instances.RRULE, CalendarContract.Instances.RDATE,
            CalendarContract.Instances.HAS_ALARM, CalendarContract.Instances.CALENDAR_ID)
        val events = mutableListOf<JsonObject>()
        var more = false; var textTruncated = false
        context.contentResolver.query(uri, projection, null, null, "${CalendarContract.Instances.BEGIN} ASC, ${CalendarContract.Instances.EVENT_ID} ASC")?.use { cursor ->
            while (cursor.moveToNext()) {
                val start = Instant.ofEpochMilli(cursor.getLong(2)); val end = Instant.ofEpochMilli(cursor.getLong(3))
                if (!input.overlaps(start, end)) continue
                if (events.size >= input.limit) { more = true; break }
                fun text(index: Int, max: Int): JsonElement {
                    if (cursor.isNull(index)) return JsonNull
                    val raw = cursor.getString(index)
                    if (raw.length > max || raw.contains('\u0000')) textTruncated = true
                    return JsonPrimitive(raw.replace("\u0000", "").take(max))
                }
                val eventId = cursor.getLong(0)
                val calendar = calendars[cursor.getLong(16)]
                val owner = cursor.getStringOrNull(6) ?: calendar?.owner
                val organizer = cursor.getStringOrNull(12)
                val attendees = attendees(eventId, owner)
                events.add(buildJsonObject {
                    put("id", text(0, 512)); put("title", text(1, 300)); put("start", input.timestamp(start)); put("end", input.timestamp(end))
                    put("overlap_start", input.timestamp(maxOf(start, input.start))); put("overlap_end", input.timestamp(minOf(end, input.end)))
                    put("all_day", cursor.getInt(4) != 0); put("calendar", text(5, 150)); put("calendar_type", calendar?.type ?: "unknown")
                    put("source", calendar?.source?.let { JsonPrimitive(it.take(150)) } ?: text(6, 150))
                    put("event_timezone", text(7, 100)); put("location", text(8, 300))
                    put("notes", text(9, 2000))
                    put("url", JsonNull) // The Calendar Provider has no URL column.
                    put("status", when (cursor.getIntOrNull(10)) {
                        CalendarContract.Events.STATUS_CONFIRMED -> "confirmed"; CalendarContract.Events.STATUS_TENTATIVE -> "tentative"
                        CalendarContract.Events.STATUS_CANCELED -> "canceled"; else -> "none"
                    })
                    put("availability", when (cursor.getIntOrNull(11)) {
                        CalendarContract.Events.AVAILABILITY_BUSY -> "busy"; CalendarContract.Events.AVAILABILITY_FREE -> "free"
                        CalendarContract.Events.AVAILABILITY_TENTATIVE -> "tentative"; else -> "unknown"
                    })
                    put("organizer", if (organizer.isNullOrBlank()) JsonNull else buildJsonObject {
                        put("name", JsonNull); put("email", organizer.take(150)); put("is_me", owner != null && organizer.equals(owner, ignoreCase = true))
                    })
                    put("attendees", JsonArray(attendees.first)); put("attendee_count", attendees.second)
                    val rrule = cursor.getStringOrNull(13)
                    put("is_recurring", !rrule.isNullOrBlank() || !cursor.getStringOrNull(14).isNullOrBlank())
                    put("recurrence", rrule?.takeIf { it.isNotBlank() }?.let { JsonPrimitive(it.take(300)) } ?: JsonNull)
                    put("alarms", JsonArray(if (cursor.getIntOrNull(15) == 1) alarms(eventId) else emptyList()))
                    // The Instances table does not expose creation or modification times.
                    put("created_at", JsonNull); put("last_modified_at", JsonNull)
                })
            }
        } ?: error("calendar_unavailable")
        check(calendarGranted) { "permission_revoked" }
        return JsonObject(envelope(input, "android.calendar_provider", more || textTruncated).apply {
            put("calendars", JsonArray(calendars.values.take(50).map { calendar -> buildJsonObject {
                put("name", calendar.name?.take(150)); put("source", calendar.source?.take(150)); put("type", calendar.type); put("allows_modifications", calendar.allowsModifications)
            } }))
            put("events", JsonArray(events)); put("returned_count", JsonPrimitive(events.size)); put("notes_included", JsonPrimitive(true))
            put("text_fields_truncated", JsonPrimitive(textTruncated))
        })
    }

    /** Attendees of one returned event, bounded to 50; the second value is the full count. */
    private fun attendees(eventId: Long, owner: String?): Pair<List<JsonObject>, Int> {
        val projection = arrayOf(CalendarContract.Attendees.ATTENDEE_NAME, CalendarContract.Attendees.ATTENDEE_EMAIL,
            CalendarContract.Attendees.ATTENDEE_STATUS, CalendarContract.Attendees.ATTENDEE_RELATIONSHIP, CalendarContract.Attendees.ATTENDEE_TYPE)
        val result = mutableListOf<JsonObject>(); var count = 0
        CalendarContract.Attendees.query(context.contentResolver, eventId, projection)?.use { cursor ->
            while (cursor.moveToNext()) {
                count++
                if (result.size >= 50) continue
                val email = cursor.getStringOrNull(1)
                result.add(buildJsonObject {
                    put("name", cursor.getStringOrNull(0)?.take(150)); put("email", email?.take(150))
                    put("status", when (cursor.getIntOrNull(2)) {
                        CalendarContract.Attendees.ATTENDEE_STATUS_ACCEPTED -> "accepted"; CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED -> "declined"
                        CalendarContract.Attendees.ATTENDEE_STATUS_TENTATIVE -> "tentative"; CalendarContract.Attendees.ATTENDEE_STATUS_INVITED -> "pending"
                        else -> "unknown"
                    })
                    put("role", when {
                        cursor.getIntOrNull(3) == CalendarContract.Attendees.RELATIONSHIP_ORGANIZER -> "chair"
                        cursor.getIntOrNull(4) == CalendarContract.Attendees.TYPE_REQUIRED -> "required"
                        cursor.getIntOrNull(4) == CalendarContract.Attendees.TYPE_OPTIONAL -> "optional"
                        else -> "unknown"
                    })
                    put("is_me", owner != null && email != null && email.equals(owner, ignoreCase = true))
                })
            }
        }
        return result to count
    }

    private fun alarms(eventId: Long): List<JsonObject> {
        val result = mutableListOf<JsonObject>()
        CalendarContract.Reminders.query(context.contentResolver, eventId, arrayOf(CalendarContract.Reminders.MINUTES, CalendarContract.Reminders.METHOD))?.use { cursor ->
            while (cursor.moveToNext() && result.size < 10) {
                val minutes = cursor.getIntOrNull(0) ?: continue
                result.add(buildJsonObject { put("minutes_before", if (minutes == CalendarContract.Reminders.MINUTES_DEFAULT) 10 else minutes) })
            }
        }
        return result
    }

    // MARK: Health

    /**
     * Reads every raw record for the requested metrics, writes them to CSV part files, uploads the parts as owned
     * attachments and returns only file descriptors and counts (client-side data analysis design). Nothing is aggregated.
     */
    private suspend fun healthSummary(input: DeviceDataInput, uploader: DeviceFileUploader?): JsonObject {
        val available = healthAvailable
        val client = if (available) HealthConnectClient.getOrCreate(context) else null
        val grants = client?.permissionController?.getGrantedPermissions().orEmpty()
        val failures = linkedMapOf<String, String>()
        val unavailable = mutableListOf<String>()
        val permissionMissing = mutableListOf<String>()
        val rowsByMetric = linkedMapOf<String, List<HealthCsvRow>>()
        for (metric in input.metrics) {
            currentCoroutineContext().ensureActive()
            rowsByMetric[metric] = try {
                when {
                    metric in HealthMetrics.androidUnavailable || !available -> { unavailable += metric; emptyList() }
                    metricPermissions[metric] !in grants -> { permissionMissing += metric; emptyList() }
                    metric == "sleep" -> sleepRows(checkNotNull(client), input)
                    else -> rawRows(checkNotNull(client), input, metric)
                }
            } catch (_: UnsupportedOperationException) { unavailable += metric; emptyList() }
            catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
            catch (failure: Exception) {
                // One failing read must not void the other metrics; the code names the failure for the model and for support.
                failures[metric] = healthErrorCode(failure); emptyList()
            }
        }
        if (failures.size == input.metrics.size && failures.isNotEmpty()) error(failures.values.first())
        // Revocation after the read must not cause a successful receipt with stale access.
        val after = client?.permissionController?.getGrantedPermissions().orEmpty()
        check(input.metrics.none { metricPermissions[it] in grants && metricPermissions[it] !in after }) { "permission_revoked" }
        val grantedCount = input.metrics.count { metricPermissions[it] in after }

        val parts = HealthCsv.write(HealthCsv.merged(rowsByMetric.values.toList()), input, File(context.cacheDir, "device-data"))
        val files = HealthCsv.upload(parts, uploader)
        val allRows = rowsByMetric.values.flatten()
        return JsonObject(envelope(input, "android.health_connect", false).apply {
            put("files", JsonArray(files))
            put("summary", HealthCsv.summary(input, rowsByMetric.mapValues { it.value.size }, allRows, unavailable, failures + permissionMissing.associateWith { "permission_required" }))
            put("read_authorization", JsonPrimitive(when {
                !available -> "unavailable"; grantedCount == input.metrics.size -> "granted"; grantedCount == 0 -> "denied"; else -> "partial"
            }))
            put("availability_note", JsonPrimitive("The CSV holds every raw record Health Connect returned, ascending by start, with its source; analyze it with code. Zero rows means unknown availability, not zero activity: records may be unsynced, outside the granted history window, or unreadable."))
        })
    }

    /** A short, data-free code from the exception class; never its message, which can carry paths or values. */
    private fun healthErrorCode(failure: Exception): String = when (failure) {
        is SecurityException -> "health_read_denied"
        is IllegalArgumentException -> "health_query_invalid"
        else -> "health_error_" + (failure::class.simpleName ?: "unknown").replace(Regex("[^A-Za-z0-9]"), "_").take(40)
    }

    /** Every page of one record type intersecting the range, ascending; there is no row cap, the CSV parts bound the size. */
    private suspend fun <T : Record> readAll(client: HealthConnectClient, type: KClass<T>, input: DeviceDataInput): List<T> {
        val records = mutableListOf<T>()
        var token: String? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val response = client.readRecords(ReadRecordsRequest(type, TimeRangeFilter.between(input.start, input.end), ascendingOrder = true, pageSize = 1000, pageToken = token))
            records += response.records
            token = response.pageToken
            if (token.isNullOrEmpty() || response.records.isEmpty()) return records
        }
    }

    private fun row(metric: String, record: Record, start: Instant, end: Instant, value: Double?, unit: String = HealthMetrics.units[metric] ?: "",
                    stage: String = "", systolic: Double? = null, diastolic: Double? = null, activity: String = "", durationS: Long? = null): HealthCsvRow {
        val origin = record.metadata.dataOrigin.packageName
        return HealthCsvRow(metric, start, end, value, unit, stage, systolic, diastolic, activity, durationS, null, null,
            sourceName = origin.take(150), sourceId = origin.take(256), device = record.metadata.device?.model?.take(100) ?: "")
    }

    private suspend fun rawRows(client: HealthConnectClient, input: DeviceDataInput, metric: String): List<HealthCsvRow> {
        val rows = mutableListOf<HealthCsvRow>()
        suspend fun <T : Record> each(type: KClass<T>, render: (T) -> Unit) { readAll(client, type, input).forEach(render) }
        when (metric) {
            "steps" -> each(StepsRecord::class) { rows += row(metric, it, it.startTime, it.endTime, it.count.toDouble()) }
            "active_energy" -> each(ActiveCaloriesBurnedRecord::class) { rows += row(metric, it, it.startTime, it.endTime, it.energy.inKilocalories) }
            "basal_energy" -> each(BasalMetabolicRateRecord::class) { rows += row(metric, it, it.time, it.time, it.basalMetabolicRate.inKilocaloriesPerDay) }
            "distance" -> each(DistanceRecord::class) { rows += row(metric, it, it.startTime, it.endTime, it.distance.inMeters) }
            "flights_climbed" -> each(FloorsClimbedRecord::class) { rows += row(metric, it, it.startTime, it.endTime, it.floors) }
            "exercise_minutes" -> each(ExerciseSessionRecord::class) { rows += row(metric, it, it.startTime, it.endTime, Duration.between(it.startTime, it.endTime).toMillis() / 60_000.0) }
            "water" -> each(HydrationRecord::class) { rows += row(metric, it, it.startTime, it.endTime, it.volume.inMilliliters) }
            "dietary_energy" -> each(NutritionRecord::class) { record -> record.energy?.let { rows += row(metric, record, record.startTime, record.endTime, it.inKilocalories) } }
            "heart_rate" -> each(HeartRateRecord::class) { record -> record.samples.sortedBy { it.time }.forEach { rows += row(metric, record, it.time, it.time, it.beatsPerMinute.toDouble()) } }
            "resting_heart_rate" -> each(RestingHeartRateRecord::class) { rows += row(metric, it, it.time, it.time, it.beatsPerMinute.toDouble()) }
            "heart_rate_variability" -> each(HeartRateVariabilityRmssdRecord::class) { rows += row(metric, it, it.time, it.time, it.heartRateVariabilityMillis, unit = "ms (rmssd)") }
            "respiratory_rate" -> each(RespiratoryRateRecord::class) { rows += row(metric, it, it.time, it.time, it.rate) }
            "oxygen_saturation" -> each(OxygenSaturationRecord::class) { rows += row(metric, it, it.time, it.time, it.percentage.value) }
            "body_temperature" -> each(BodyTemperatureRecord::class) { rows += row(metric, it, it.time, it.time, it.temperature.inCelsius) }
            "walking_speed" -> each(SpeedRecord::class) { record -> record.samples.sortedBy { it.time }.forEach { rows += row(metric, record, it.time, it.time, it.speed.inMetersPerSecond) } }
            "blood_pressure" -> each(BloodPressureRecord::class) { rows += row(metric, it, it.time, it.time, null, systolic = it.systolic.inMillimetersOfMercury, diastolic = it.diastolic.inMillimetersOfMercury) }
            "blood_glucose" -> each(BloodGlucoseRecord::class) { rows += row(metric, it, it.time, it.time, it.level.inMilligramsPerDeciliter) }
            "body_mass" -> each(WeightRecord::class) { rows += row(metric, it, it.time, it.time, it.weight.inKilograms) }
            "body_fat_percentage" -> each(BodyFatRecord::class) { rows += row(metric, it, it.time, it.time, it.percentage.value) }
            "vo2_max" -> each(Vo2MaxRecord::class) { rows += row(metric, it, it.time, it.time, it.vo2MillilitersPerMinuteKilogram) }
            "workouts" -> each(ExerciseSessionRecord::class) { rows += row(metric, it, it.startTime, it.endTime, null, unit = "",
                activity = exerciseNames[it.exerciseType] ?: "other_workout", durationS = Duration.between(it.startTime, it.endTime).seconds) }
            else -> error("unsupported_metric")
        }
        // Record types come back ascending by start; inner heart-rate and speed samples are sorted inside their record.
        rows.sortBy { it.start }
        return rows
    }

    private suspend fun sleepRows(client: HealthConnectClient, input: DeviceDataInput): List<HealthCsvRow> {
        val rows = mutableListOf<HealthCsvRow>()
        fun add(record: SleepSessionRecord, start: Instant, end: Instant, stage: String) {
            if (!input.overlaps(start, end) || start == end) return
            rows += row("sleep", record, start, end, null, unit = "", stage = stage)
        }
        readAll(client, SleepSessionRecord::class, input).forEach { record ->
            if (record.stages.isEmpty()) add(record, record.startTime, record.endTime, "unknown")
            else record.stages.sortedBy { it.startTime }.forEach { stage -> add(record, stage.startTime, stage.endTime, when (stage.stage) {
                SleepSessionRecord.STAGE_TYPE_AWAKE, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> "awake"
                SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED -> "in_bed"
                SleepSessionRecord.STAGE_TYPE_SLEEPING -> "asleep_unspecified"
                SleepSessionRecord.STAGE_TYPE_LIGHT -> "asleep_light"
                SleepSessionRecord.STAGE_TYPE_DEEP -> "asleep_deep"
                SleepSessionRecord.STAGE_TYPE_REM -> "asleep_rem"
                else -> "unknown"
            }) }
        }
        rows.sortBy { it.start }
        return rows
    }

    private fun Cursor.getStringOrNull(index: Int): String? = if (isNull(index)) null else getString(index)
    private fun Cursor.getIntOrNull(index: Int): Int? = if (isNull(index)) null else getInt(index)

    companion object {
        const val CALENDAR_TOOL = "impo_list_calendar_events"
        const val HEALTH_TOOL = "impo_get_health_summary"
        const val CONTACTS_TOOL = "impo_search_contacts"
        private val metricPermissions: Map<String, String> = mapOf(
            "steps" to StepsRecord::class, "active_energy" to ActiveCaloriesBurnedRecord::class, "basal_energy" to BasalMetabolicRateRecord::class,
            "distance" to DistanceRecord::class, "flights_climbed" to FloorsClimbedRecord::class, "exercise_minutes" to ExerciseSessionRecord::class,
            "water" to HydrationRecord::class, "dietary_energy" to NutritionRecord::class,
            "heart_rate" to HeartRateRecord::class, "resting_heart_rate" to RestingHeartRateRecord::class,
            "heart_rate_variability" to HeartRateVariabilityRmssdRecord::class, "respiratory_rate" to RespiratoryRateRecord::class,
            "oxygen_saturation" to OxygenSaturationRecord::class, "body_temperature" to BodyTemperatureRecord::class, "walking_speed" to SpeedRecord::class,
            "blood_pressure" to BloodPressureRecord::class, "blood_glucose" to BloodGlucoseRecord::class, "body_mass" to WeightRecord::class,
            "body_fat_percentage" to BodyFatRecord::class, "vo2_max" to Vo2MaxRecord::class, "sleep" to SleepSessionRecord::class,
            "workouts" to ExerciseSessionRecord::class,
        ).mapValues { HealthPermission.getReadPermission(it.value) }
        /** Lower snake case names of the `EXERCISE_TYPE_*` constants, read once by reflection. */
        private val exerciseNames: Map<Int, String> = ExerciseSessionRecord::class.java.fields
            .filter { it.name.startsWith("EXERCISE_TYPE_") && it.type == Int::class.javaPrimitiveType }
            .associate { it.getInt(null) to it.name.removePrefix("EXERCISE_TYPE_").lowercase() }
    }
}
