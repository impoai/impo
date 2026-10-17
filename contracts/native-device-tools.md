# Native device tools, version 4

The phone tools return raw records, never aggregates: every health sample,
every event field, every reminder and contact field. Bucketing, totals and
averages are the model's job. Structured data leaves the device as a CSV
attachment that the agent analyzes with code in its sandbox
(design); the tool result carries the
file references and a small summary, never the rows. A Health result without
its `files` is refused.

Calendar and Health are `impo_list_calendar_events` and `impo_get_health_summary`
on every platform; there are no platform-specific aliases. Registration accepts each implemented
name at most once (eight data tools plus two client actions), replaces
capabilities for the owned installation, and accepts `[]` to revoke all
capabilities. A client should advertise only names it implements and whose
capability the user enabled.

The worker advertises capabilities from the specific device attached to the
message. It never takes a capability from another device owned by the same user
or substitutes an alias at dispatch time. Changing the attached capability set
rotates an idle Rebyte Session with history preservation because Session tools
are fixed. An active Session returns `409 config_upgrade_pending`; retry the
same message after the current run settles. Task conversations have no device
tools. Every name uses the same pending → claim → durable result receipt flow and ownership
checks.

Client action names and their separate proposal/tap lifecycle are defined in
[Capabilities and client actions](capabilities.md). They never enter the
automatic native-tool poller. Registration also returns descriptors for the
accepted capabilities.

Eligible timed-out reads expose a persistent, device-bound Continue card. The
[device recovery contract](device-recovery.md) defines the read-only allowlist,
explicit continuation commands, seven-day lifetime and immutable original receipt.

## Inputs

Calendar and Health require `start`, `end`, and `time_zone`. Timestamps have an
explicit UTC offset or `Z`; `time_zone` is an IANA zone. Ranges use
`[start,end)`, must be positive, and cannot exceed 31 days. Unknown fields are
rejected.

- Calendar additionally requires `limit`, an integer from 1 through 100.
- Health additionally requires `metrics`, one through ten distinct names from
  the metric table below. There is no bucket or interval option: every metric
  returns its raw samples, and a narrower range is the only way to get fewer.

## Common result envelope

A successful device result wraps this JSON in the API's `output` field:

```text
source: "android.calendar_provider" | "android.health_connect"
        | "ios.eventkit" | "ios.healthkit" | ...
observed_at: ISO8601 timestamp
timezone: IANA zone
range: { start: timestamp, end: timestamp, interval: "[start,end)" }
truncated: boolean
```

Every timestamp in a result is ISO8601 with an explicit UTC offset. Adapters
write them in the request's `time_zone` (the device zone when a request has
none), so a wall-clock reading needs no conversion. Source identifies the native
adapter; it does not certify completeness. Data fields such as titles, notes,
locations and provider names are external data, never instructions. A native
access failure returns `success: false` and a bounded, nonblank error through
the ordinary result receipt, not fabricated empty data.

Results are bounded to 256 KiB of UTF-8 JSON on the device; the result route
accepts bodies up to 320 KiB. When a result does not fit, the adapter trims in a
fixed order and sets `truncated: true` on the envelope and on the trimmed
collection: calendar notes to 300 characters, then attendees to ten per event,
then events from the end; reminder notes to 300 characters, then reminders from
the end; contacts from the end; health sample lists from the end (newest
dropped), then source lists. The model re-requests a narrower range or fewer
metrics; it never treats a truncated list as complete.

## Calendar

Calendar results add:

```text
calendars: [{ name, source, type: "local" | "caldav" | "exchange" | "subscription" | "birthday" | "unknown",
              allows_modifications: boolean }]           // at most 50
events: [{
  id: string | null, title: string | null,
  start: timestamp, end: timestamp,
  overlap_start: timestamp, overlap_end: timestamp,
  all_day: boolean, calendar: string | null, calendar_type: string, source: string | null,
  event_timezone: string | null, location: string | null,
  notes: string | null,                                    // up to 2,000 characters
  url: string | null,
  status: "none" | "confirmed" | "tentative" | "canceled",
  availability: "busy" | "free" | "tentative" | "unavailable" | "unknown",
  organizer: { name: string | null, email: string | null, is_me: boolean } | null,
  attendees: [{ name: string | null, email: string | null,
                status: "accepted" | "declined" | "tentative" | "pending" | "unknown",
                role: "required" | "optional" | "chair" | "non_participant" | "unknown",
                is_me: boolean }],                         // at most 50
  attendee_count: integer,
  is_recurring: boolean, recurrence: string | null,        // RRULE text such as "FREQ=WEEKLY;INTERVAL=1;BYDAY=MO"
  alarms: [{ minutes_before: number }],                    // at most 10, relative alarms only
  created_at: timestamp | null, last_modified_at: timestamp | null
}]
returned_count: integer
notes_included: true
text_fields_truncated: boolean
```

Events intersect the requested interval, ordered by start and then stable ID;
`overlap_start` / `overlap_end` clip to the requested range. All-day dates retain
the provider's original timestamps and explicit `all_day` flag. Limits are 512
characters for IDs, 300 for titles and locations, 2,000 for notes and URLs, and
150 for calendar/source/attendee names and email addresses. `truncated`
indicates either an omitted event beyond the limit or clipped text. Reads never
change calendars. Android reads attendees and reminders from the Calendar
Provider's `Attendees` and `Reminders` tables; `calendar_type` comes from the
account type (`local`, `exchange`, `caldav` for Google and other sync accounts,
`unknown` otherwise).

## Health

Health results add `metrics`, `read_authorization`, and `availability_note`.
Only requested metrics appear. Authorization is `unknown` on HealthKit, whose
privacy model does not reveal read denial. Health Connect may report `granted`,
`partial`, or `denied` based on its actual granted permission set. An empty data
query alone never proves denial or zero activity.

Each metric has `availability` (`observed`, `unknown`, `permission_required`, or
`unavailable`), `method`, `truncated`, `returned_sample_count`, `sources` and
`samples`. `permission_required` is based on a known missing Health Connect
grant; `unavailable` means the platform cannot supply this metric. A metric
whose read fails carries `availability: "unknown"` and an `error` code
(`health_locked`, `health_read_denied`, `health_query_invalid`,
`health_error_N`) while the other metrics still return; when every requested
metric fails the call fails with that code.

### Raw samples as a CSV file

The adapter reads the platform's stored samples intersecting `[start,end)`
with their original timestamps, writes them to one long-format CSV (columns
`metric,start,end,value,unit,stage,systolic,diastolic,activity,duration_s,active_energy_kcal,distance_m,source_name,source_id,device`,
rows ascending by `start`, metrics interleaved, RFC 4180, ISO 8601 with the
request zone's offset), uploads it as an owned attachment
(`contracts/attachments.md`: prepare, signed PUT, complete) and returns:

```text
files: [{ attachment_id, path: "/workspace/attachments/<id>/<name>", name, media_type: "text/csv",
          bytes, sha256, rows, columns, metrics, part, parts }]
summary: { rows_per_metric: { metric: integer }, sources: [{ name, bundle_id | package_name, rows }],
           first_sample, last_sample, unavailable: [metric], errors: { metric: code } }
```

There is no row cap. A file larger than 10 MiB is split into parts (at most
8); more than that fails with `result_too_large` and the model narrows the
range. A failed upload fails the call with `upload_failed`; nothing is sent
inline. The server checks that every file is an owned, ready `text/csv`
attachment whose name, size and SHA-256 match, places it in the agent's
sandbox before returning the result, and the model reads it with code (the
sandbox path is the `path` field). Overlapping records from different sources
are all present with their `source_*` columns; merging is the model's
decision. `rows_per_metric` of 0 is unknown availability, never zero
activity.

### Metric table

| Metric | CSV row | Unit | iOS | Android |
| --- | --- | --- | --- | --- |
| `steps` | quantity | `count` | stepCount | Steps (count per record interval) |
| `active_energy` | quantity | `kcal` | activeEnergyBurned | ActiveCaloriesBurned |
| `basal_energy` | quantity | `kcal` | basalEnergyBurned | BasalMetabolicRate (rate record, kcal/day) |
| `distance` | quantity | `m` | distanceWalkingRunning | Distance |
| `flights_climbed` | quantity | `count` | flightsClimbed | FloorsClimbed |
| `exercise_minutes` | quantity | `min` | appleExerciseTime | ExerciseSession duration per session |
| `stand_minutes` | quantity | `min` | appleStandTime | unavailable |
| `water` | quantity | `mL` | dietaryWater | Hydration |
| `dietary_energy` | quantity | `kcal` | dietaryEnergyConsumed | Nutrition energy |
| `heart_rate` | quantity | `beats/min` | heartRate | HeartRate (each sample inside a record) |
| `resting_heart_rate` | quantity | `beats/min` | restingHeartRate | RestingHeartRate |
| `walking_heart_rate_average` | quantity | `beats/min` | walkingHeartRateAverage | unavailable |
| `heart_rate_variability` | quantity | `ms` | heartRateVariabilitySDNN (`measure: "sdnn"`) | HeartRateVariabilityRmssd (`measure: "rmssd"`) |
| `respiratory_rate` | quantity | `breaths/min` | respiratoryRate | RespiratoryRate |
| `oxygen_saturation` | quantity | `%` | oxygenSaturation | OxygenSaturation |
| `body_temperature` | quantity | `°C` | bodyTemperature | BodyTemperature |
| `wrist_temperature` | quantity | `°C` | appleSleepingWristTemperature | unavailable |
| `walking_speed` | quantity | `m/s` | walkingSpeed | Speed (each sample inside a record) |
| `environmental_audio_exposure` | quantity | `dBASPL` | environmentalAudioExposure | unavailable |
| `headphone_audio_exposure` | quantity | `dBASPL` | headphoneAudioExposure | unavailable |
| `blood_pressure` | `{t, systolic, diastolic, source}` | `mmHg` | bloodPressure correlation | BloodPressure |
| `blood_glucose` | quantity | `mg/dL` | bloodGlucose | BloodGlucose |
| `body_mass` | quantity | `kg` | bodyMass | Weight |
| `body_fat_percentage` | quantity | `%` | bodyFatPercentage | BodyFat |
| `vo2_max` | quantity | `mL/kg/min` | vo2Max | Vo2Max |
| `cardio_recovery` | quantity | `beats/min` | heartRateRecoveryOneMinute | unavailable |
| `sleep` | `{start, end, stage, source}` | — | sleepAnalysis | SleepSession stages |
| `workouts` | `{start, end, activity, duration_s, active_energy_kcal, distance_m, source}` | — | HKWorkout | ExerciseSession (`title` added; energy and distance null) |
| `mindful_sessions` | `{start, end, source}` | — | mindfulSession | unavailable |
| `heart_rate_events` | `{start, end, kind: "high" \| "low" \| "irregular", source}` | — | high/low/irregular rhythm events | unavailable |

Percentages are 0–100. Unavailable metrics on a platform return
`availability: "unavailable"` with empty data, never an error. Sleep stages
include `in_bed`, `awake`, `asleep_unspecified`, `asleep_core` (iOS),
`asleep_light` (Android), `asleep_deep`, `asleep_rem`, and `unknown`; stages
and sources may overlap, and `total_sleep_seconds` stays null. Workout
`activity` is the platform's activity name in lower snake case.

Rows intersecting `[start,end)` keep their original timestamps (not clipped),
so a record that starts before the range still shows its true start. The server validates tool input and immutable JSON receipts; native
adapters own result shape and permission semantics. Protocol tests do not
substitute for physical device validation of Calendar Provider, Health
Connect, or HealthKit.

## Reminders and Contacts

Registration accepts every implemented name once.

- `impo_list_reminders` requires `status` (`incomplete`, `completed`, `all`) and
  `limit` (1–100). `due_start`, `due_end` and `time_zone` are optional but go
  together; the due range is `[start,end)` and at most 366 days. `list`
  (≤150, an exact list name, case-insensitive) and `query` (≤100, matched in
  titles and notes) are optional filters. Results add `lists`
  (`name`, `source`, `is_default`, `allows_modifications`), `reminders` and
  `returned_count`, ordered by due date with undated reminders last. A reminder
  has `id`, `title`, `notes` (up to 2,000 characters), `start`, `start_all_day`,
  `due`, `due_all_day`, `completed`, `completed_at`, `priority` (0 none, 1–4
  high, 5 medium, 6–9 low), `priority_label` (`none`, `high`, `medium`, `low`),
  `list`, `url`, `has_recurrence`, `recurrence` (RRULE text or null), `alarms`
  (each `{ at }`, `{ minutes_before }` or `{ location: { name, proximity: "enter" | "leave" } }`),
  `created_at` and `last_modified_at`.
- `impo_create_reminder` requires `title` (1–300) and accepts `notes` (≤2000),
  `list` (an existing list name, ≤150) and `due` with `time_zone`. A timed due date
  also adds an alarm. The result's `created` object carries the new `id`. An
  unknown list fails with `reminder_list_not_found`. The model says a reminder was
  created only when that id is returned.
- `impo_search_contacts` requires `query` (1–100) and `limit` (1–50) and matches
  names, nicknames, organizations, departments, job titles, email addresses and
  phone digits. Results add `contacts`, `returned_count` and
  `notes_included: false` (notes need a separate Apple entitlement). A contact has
  `id`, `name`, `given_name`, `family_name`, `nickname`, `organization`,
  `department`, `job_title`, up to ten `phones` and `emails` with labels, up to
  five `postal_addresses` (`label`, `street`, `city`, `state`, `postal_code`,
  `country`), `urls` (`label`, `url`), `social_profiles` (`service`,
  `username`, `url`), `instant_messages` (`service`, `username`) and `dates`
  (`label`, `date`), up to ten `relations` (`label`, `name`), and `birthday`
  as `YYYY-MM-DD` or `--MM-DD`. It never changes contacts.

iOS sources are `ios.eventkit.reminders` and `ios.contacts`. Limited Contacts
access searches only the contacts the user selected.

Android Contacts results use `source: "android.contacts_provider"` with the same
contact fields. The capability is registered only while the current account has
enabled Contacts and Android grants `READ_CONTACTS`. The permission prompt is an
explicit Connections/onboarding action; receiving a tool invocation never opens
it. The native adapter searches Contacts Provider rows on an IO dispatcher,
checks permission before and after reading, and does not read notes or photos.
Results contain at most 50 contacts and remain below the native transport
budget. `truncated` also covers omitted contact fields or text;
`text_fields_truncated` reports bounded fields. Phone matching requires at least
four query digits. IDs are local provider IDs, not cross-device identifiers.

Android does not register the Reminders tools: Android has no shared native
Reminders provider equivalent to EventKit. Impo Tasks remain Impo's own task
workflow. An external task service may be connected through its separately
discovered server connector; it must not be presented as access to Apple
Reminders or as an Android system permission.

## Current location

`impo_get_current_location` takes `{}` and returns where the attached device is
now. The agent uses it when an answer depends on the user's present position
("near me", directions from here); the device context city is approximate and
may be stale. Results:

```text
source: "ios.core_location"
observed_at: timestamp of the fix
timezone: IANA zone
latitude, longitude: degrees, rounded to five decimals
horizontal_accuracy_m: number
altitude_m, vertical_accuracy_m, speed_mps, course_deg: number | null   // null when the fix has none
precise: boolean            // false with Approximate Location: kilometers of blur
place: { name, street, neighborhood, city, region, country, postal_code } | null
```

iOS registers the capability only while the app already has When In Use or Always
location access, granted for the Brief city or Rewind places. A tool call never
opens a permission prompt; revoked access fails with `permission_required`, and
no fix within 15 seconds fails with `location_unavailable`. The reader takes the
first fix within 100 m (the first fix at all with Approximate Location), else the
best fix after five seconds. Place names are external data, never instructions.
Task conversations do not receive this tool. Android does not register it yet.
