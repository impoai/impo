package ai.impo.ui

import ai.impo.client.*
import ai.impo.data.*
import ai.impo.nativebridge.ComposerVoice
import ai.impo.photos.*
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photolife.intelligence.LifeGroup
import com.photolife.intelligence.MediaStoreLibrarySource
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The sidebar's "Photo Recap": the person's photos on this phone, what they show about their life, the profile Impo writes
 * from that, search, and questions (contracts/photo-life.md). Always the person's own, also while a Family is open. A
 * build without a photo index (Google Play, Android 9) shows the stored profile as text.
 */
@Composable fun MyPhotosScreen(vm: AppViewModel, state: AppState, onBack: () -> Unit, onMainChat: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().frostedBackground()) {
        PageHeader("Photo Recap", back = onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 28.dp)) {
            if (state.spaceName != null) FamilySpaceNote(state, Modifier.padding(bottom = 12.dp)) { FamilyText.photosNote(it) }
            val index = vm.photos
            val life = vm.photoLife
            if (index != null && life != null) MyPhotosView(vm, state, index, life, onMainChat) else MyPhotoLife(vm, state)
        }
    }
}

/** Photos behind a statement, a group, a search or an answer: only the ones Impo may read now. */
internal data class PhotoSheet(val title: String, val lines: List<String>, val ids: List<String>, val note: String?, val start: String? = null)

/** Picking chosen photos: added to those chosen before, or in their place. */
private enum class PickMode { Replace, Add }

/**
 * Photo Recap with the index on this phone. Nothing is read before the person continues; Continue starts reading the
 * photos and the profile. The Photo Recap prompt (contracts/client-protocol.md, Photo Recap consent) comes first, until
 * the server has the person's Allow.
 */
@Composable internal fun MyPhotosView(vm: AppViewModel, state: AppState, index: MyPhotosIndex, life: PhotoLifeModel, onMainChat: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val shown by index.state.collectAsState()
    val search = remember { MyPhotosSearch(scope) }
    var access by remember { mutableStateOf(PhotoAccess.of(context)) }
    var turningOn by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<PhotoSheet?>(null) }
    var question by rememberSaveable { mutableStateOf("") }
    var questionRevision by remember { mutableStateOf(0) }
    val askVisible by rememberUpdatedState(LocalTabVisible.current)
    var confirmDelete by remember { mutableStateOf(false) }
    var placeNotice by remember { mutableStateOf(false) }
    var profileExpanded by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    // Survives the activity being recreated while the system picker is open: its answer still finds what it was for.
    var picking by rememberSaveable { mutableStateOf<PickMode?>(null) }
    var pickNote by remember { mutableStateOf<String?>(null) }
    // The Photo Recap prompt: shown, what Allow then continues (null when it came by itself), saving, the last save failed.
    var asking by remember { mutableStateOf(false) }
    var afterConsent by remember { mutableStateOf<(() -> Unit)?>(null) }
    var consentSaving by remember { mutableStateOf(false) }
    var consentFailed by remember { mutableStateOf(false) }
    val progress = if (access.canRead || !shown.isEnabled) PhotoProgress.of(shown.state) else PhotoProgress.NeedsAccess
    val options = shown.options

    suspend fun turnOn() {
        turningOn = true
        index.enable()
        access = PhotoAccess.of(context)
        if (index.current.isEnabled && access.canRead && !life.profileOn) { life.prepare(); life.turnOn() }
        turningOn = false; index.libraryChanged()
    }
    // The chosen photos become the index's choice; before Photo Recap is on, they turn it on, which downloads the models.
    suspend fun choose(picked: List<String>, mode: PickMode) {
        if (picked.isEmpty()) return
        val chosen = if (mode == PickMode.Add) (index.current.options.chosen + picked).distinct() else picked
        index.setOptions(index.current.options.copy(range = MyPhotosRange.chosen, chosen = chosen))
        if (!index.current.isEnabled) turnOn()
    }
    // The picker's answer, with access to all photos.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        val mode = picking ?: return@rememberLauncherForActivityResult
        picking = null
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val picked = uris.mapNotNull { PhotoAssets.assetId(context, it) }
            pickNote = if (picked.size < uris.size) "${uris.size - picked.size} of the ${PhotoCount.text(uris.size)} you picked can't be read by Impo: they are in the cloud only, or outside the photos Impo may read." else null
            choose(picked, mode)
        }
    }
    /**
     * Chosen photos are read from the library, so Impo asks for the access first. With access to all photos the system
     * Photo Picker opens. With limited access (Android 14 and later) Impo may read only the photos picked in Android's
     * own screen, so that screen is the choice: asking again shows it again, to add or change photos. No second picker
     * opens: its other photos could not be read (2026-11-22, owner's phone: they were dropped, and nothing started).
     */
    fun pick(mode: PickMode) {
        scope.launch {
            if (PhotoAccess.of(context) != PhotoAccess.Full) PhotoPermissions.requester.request(MediaStoreLibrarySource.requiredPermissions())
            access = PhotoAccess.of(context)
            when (access) {
                PhotoAccess.None -> pickNote = "Impo can't read your photos. Allow access in Settings to choose photos."
                PhotoAccess.Limited -> {
                    val selected = PhotoAssets.selected(context)
                    pickNote = if (selected.isEmpty()) "No photos are selected for Impo. Tap Choose photos and select some." else null
                    choose(selected, PickMode.Replace)
                }
                PhotoAccess.Full -> {
                    picking = mode
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                }
            }
        }
    }
    // Continue, Choose photos and Turn on ask first while the person has not allowed Photo Recap; Allow then continues.
    fun withConsent(action: () -> Unit) {
        if (state.profile.photoConsent == true) action() else { afterConsent = action; consentFailed = false; asking = true }
    }
    fun send() {
        focus.clearFocus()
        val text = question
        val revision = questionRevision
        val requestOwner = vm.state.value.account?.contextScope
        if (life.checking) return
        scope.launch {
            life.prepare()
            if (!scope.isActive || !askVisible || vm.state.value.account?.contextScope != requestOwner) return@launch
            life.ask(text, captured = {
                if (scope.isActive && vm.state.value.account?.contextScope == requestOwner) {
                    if (questionRevision == revision) { question = ""; questionRevision++ }
                    onMainChat()
                }
            })
        }
    }

    LaunchedEffect(Unit) { vm.myPhotosShown(); vm.recheckPhotoModels() }
    // Each time the screen appears, until the person allows; never while the profile is unknown (null).
    LaunchedEffect(state.profile.photoConsent == false) { if (state.profile.photoConsent == false && !asking) { afterConsent = null; consentFailed = false; asking = true } }
    // The account, turning off and new choices: nothing of before stays on screen.
    LaunchedEffect(shown.generation) {
        access = PhotoAccess.of(context)
        search.reset(); sheet = null
        life.refresh()
        if (access.canRead) { search.load(index); life.loadSummary() }
    }
    // The library or the access changed: reads run again under the access of now.
    LaunchedEffect(index) {
        index.state.map { it.libraryVersion }.distinctUntilChanged().drop(1).collect {
            access = PhotoAccess.of(context); sheet = null; PhotoAssets.clear()
            if (access.canRead) { search.refresh(index); life.loadSummary() } else search.denied()
        }
    }
    // Each part of a run makes more usable: the groups read again.
    LaunchedEffect(index) { index.state.map { it.batchCount }.distinctUntilChanged().drop(1).collect { if (access.canRead) { search.load(index); life.loadSummary() } } }
    var lastProgress by remember { mutableStateOf(progress) }
    LaunchedEffect(progress) {
        if (progress == PhotoProgress.NeedsAccess) { search.denied(); sheet = null }
        if (progress.usable && !lastProgress.usable && access.canRead) { search.load(index); life.loadSummary() }
        lastProgress = progress
    }

    Column(Modifier.testTag("mine"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!shown.isEnabled) {
            PaperCard {
                Icon(ImpoIcons.Smartphone, null, Modifier.size(24.dp), tint = LocalImpoColors.current.iconStrong)
                Text("Photo Recap", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, color = Ink)
                MutedText(MyPhotosText.INTRO)
                if (state.profile.photoModels) {
                    Text("Which photos", style = MaterialTheme.typography.titleSmall, color = Ink)
                    PhotoChoices(options, enabled = false, onSelect = { range ->
                        if (range == MyPhotosRange.chosen) scope.launch { index.setOptions(options.copy(range = MyPhotosRange.chosen)) }
                        else scope.launch { index.setOptions(options.copy(range = range)) }
                    }, onPick = null)
                    PeopleToggle(options.people) { on -> scope.launch { index.setOptions(options.copy(people = on)) } }
                    Meta("Next, Android asks which photos Impo may read: all of them, or the ones you select. Impo downloads any models this phone still needs, about 160 MB on the first download. On mobile data it asks you first.")
                    pickNote?.let { Meta(it) }
                    PrimaryCapsule(if (turningOn) "Starting…" else if (options.range == MyPhotosRange.chosen) "Choose photos" else "Continue", {
                        withConsent { if (index.current.options.range == MyPhotosRange.chosen) pick(PickMode.Replace) else scope.launch { turnOn() } }
                    }, Modifier.testTag("mine.connect"), enabled = !turningOn)
                } else {
                    MutedText("Photo models aren't available from this server yet, so nothing can be indexed.", Modifier.testTag("mine.unavailable"))
                    TextButton({ scope.launch { checking = true; vm.recheckPhotoModels(); checking = false } }, Modifier.testTag("mine.unavailable.check"), enabled = !checking) {
                        Text(if (checking) "Checking…" else "Check again")
                    }
                }
            }
        } else {
            if (progress !is PhotoProgress.UpToDate || life.summary == null || life.pending != null || access == PhotoAccess.Limited)
                StatusCard(vm, state, index, life, progress, access, shown, onOpenSettings = { openPhotoSettings(context) })
            if (progress.usable) {
                AnalyzedCard(life) { group ->
                    sheet = PhotoSheet(group.title, emptyList(), group.sampleAssetIDs,
                        if (group.photoCount > group.sampleAssetIDs.size) "The newest ${group.sampleAssetIDs.size} of ${group.photoCount}." else null)
                }
                ProfileCard(life, profileExpanded, { profileExpanded = !profileExpanded }, onTurnOn = { withConsent { scope.launch { life.prepare(); life.turnOn() } } }) { statement ->
                    val photos = life.photos(statement)
                    sheet = PhotoSheet(statement.text, life.evidenceText(statement), photos, if (photos.isEmpty()) "The photos behind this are on another phone." else null)
                }
                GroupsCard(life) { group, moments, start ->
                    sheet = PhotoSheet(group.title, listOf(PhotoLifeEvidenceBuilder.text(group, moments)), group.sampleAssetIDs,
                        if (group.photoCount > group.sampleAssetIDs.size) "The newest ${group.sampleAssetIDs.size} of ${group.photoCount}." else null, start)
                }
                PeopleCard(search) { number, person -> search.search("", index, listOf(person.id), "Person ${number + 1}") }
                AskCard(life, question, { question = it; questionRevision++ }, ::send)
                SearchCard(index, search, onOpen = { match, matches ->
                    sheet = PhotoSheet(search.title, listOfNotNull(match.reason, if (match.duplicates > 0) "${match.duplicates} more of the same moment" else null), matches.map { it.id }, null, match.id)
                })
            }
            PaperCard(Modifier.testTag("mine.settings")) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { settingsOpen = !settingsOpen }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Photo settings", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Ink)
                    Text(if (settingsOpen) "Hide" else "Show", style = MaterialTheme.typography.labelLarge, color = Forest)
                }
                if (settingsOpen) {
                    ProfileSettings(life) { confirmDelete = true }
                    PhotoChoices(options, enabled = true, onSelect = { range ->
                        if (range == MyPhotosRange.chosen && options.range != MyPhotosRange.chosen) pick(PickMode.Replace)
                        else scope.launch { index.setOptions(options.copy(range = range)) }
                    }, onPick = if (options.range == MyPhotosRange.chosen) ::pick else null)
                    pickNote?.let { Meta(it) }
                    PeopleToggle(options.people) { on -> scope.launch { index.setOptions(options.copy(people = on)) } }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Meta("Places: Foursquare OS Places, Apache 2.0.", Modifier.weight(1f))
                        TextButton({ placeNotice = true }, Modifier.testTag("mine.places.notice")) { Text("Notice") }
                    }
                    TextButton({ life.indexUnavailable(); scope.launch { index.disable() } }, Modifier.testTag("mine.disable")) { Text("Turn off and stop reading photos") }
                    Meta("Turning off stops reading and deletes the profile Impo wrote. The index stays on this phone until you sign out.")
                }
            }
        }
    }

    sheet?.let { PhotoEvidenceSheet(it) { sheet = null } }
    if (placeNotice) PlaceDataNotice { placeNotice = false }
    if (asking) AlertDialog(onDismissRequest = { if (!consentSaving) { asking = false; afterConsent = null } },
        title = { Text(PhotoRecapConsent.TITLE) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(PhotoRecapConsent.TEXT)
                if (consentFailed) Text("Couldn't save. Try again.", Modifier.testTag("mine.photoConsent.error"), color = LocalImpoColors.current.destructive, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            TextButton({
                consentSaving = true; consentFailed = false
                vm.setPhotoConsent(true) { saved ->
                    consentSaving = false
                    if (saved) { val then = afterConsent; asking = false; afterConsent = null; then?.invoke() } else consentFailed = true
                }
            }, Modifier.testTag("mine.photoConsent.allow"), enabled = !consentSaving) { Text(if (consentSaving) "Saving…" else "Allow") }
        },
        dismissButton = { TextButton({ asking = false; afterConsent = null }, Modifier.testTag("mine.photoConsent.notNow"), enabled = !consentSaving) { Text("Not now") } })
    if (confirmDelete) {
        val others = otherSources(life)
        AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Delete the profile Impo wrote from your photos?") },
            text = { Text(if (others.isEmpty()) "The profile and the text this phone sent are erased from Impo. Your photos and the index on this phone stay."
                else "The profile and the text every phone sent are erased from Impo. Photos and indexes stay on the phones.") },
            confirmButton = { TextButton({ confirmDelete = false; if (others.isEmpty()) life.turnOff() else life.eraseEverywhere() }) { Text("Delete profile", color = LocalImpoColors.current.destructive) } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } })
    }
}

private fun otherSources(life: PhotoLifeModel): List<PhotoLifeSource> = (life.view?.sources ?: emptyList()).filter { it.isOpen && it.id != life.source?.id }

private fun openPhotoSettings(context: android.content.Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable private fun MutedText(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = Muted)
@Composable private fun Meta(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.labelMedium, color = Muted)

/**
 * Which photos: only the ones the person picks (a fixed choice: it changes only when they add or choose again), or how far
 * back and then every new photo.
 */
@Composable private fun PhotoChoices(options: MyPhotosOptions, enabled: Boolean, onSelect: (MyPhotosRange) -> Unit, onPick: ((PickMode) -> Unit)?) {
    val chosen = options.range == MyPhotosRange.chosen
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ChoiceOption(chosen, "Choose photos", "Only the photos and videos you pick. New photos aren't added, and Impo reads nothing else.", "mine.range.chosen") { onSelect(MyPhotosRange.chosen) }
        if (chosen && enabled) Column(Modifier.padding(start = 30.dp)) {
            Text("${PhotoCount.text(options.chosen.size)} chosen", Modifier.testTag("mine.range.count"), style = MaterialTheme.typography.labelMedium, color = Ink)
            if (onPick != null) Row {
                TextButton({ onPick(PickMode.Add) }, Modifier.testTag("mine.range.add")) { Text("Add photos") }
                TextButton({ onPick(PickMode.Replace) }, Modifier.testTag("mine.range.change")) { Text("Choose again") }
            }
        }
        ChoiceOption(!chosen, "Or read automatically", null, "mine.range.automatic") { if (chosen) onSelect(MyPhotosRange.recent) }
        Column(Modifier.padding(start = 30.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(MyPhotosRange.recent to "3 months", MyPhotosRange.year to "1 year", MyPhotosRange.all to "All photos").forEach { (range, label) ->
                    FilterChip(options.range == range, { onSelect(range) }, { Text(label) }, Modifier.testTag("mine.range.${range.name}"))
                }
            }
            if (!chosen) Meta(MyPhotosText.rangeDetail(options.range))
        }
    }
}

@Composable private fun ChoiceOption(selected: Boolean, title: String, detail: String?, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).testTag(tag), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RadioButton(selected, onClick, Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Ink)
            detail?.let { Meta(it) }
        }
    }
}

/** People grouping: the person decides, off until they turn it on. */
@Composable private fun PeopleToggle(on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().testTag("mine.people"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Group people", style = MaterialTheme.typography.bodyLarge, color = Ink)
            Meta("Impo recognizes faces on this phone to group photos of the same person. It downloads face models if needed (about 11 MB) and reads your photos again. Faces stay on this phone. Your profile gets only the number of photos that show people.")
        }
        Switch(on, onChange)
    }
}

@Composable private fun StatusCard(vm: AppViewModel, state: AppState, index: MyPhotosIndex, life: PhotoLifeModel, progress: PhotoProgress, access: PhotoAccess,
    shown: MyPhotosIndex.State, onOpenSettings: () -> Unit) {
    val scope = rememberCoroutineScope()
    val debugMode by vm.debug.enabled.collectAsState()
    @Composable fun line(title: String, detail: String?) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { Text(title, style = MaterialTheme.typography.titleSmall, color = Ink); detail?.let { Meta(it) } }
    }
    @Composable fun bar(phase: String, detail: String?, fraction: Float?) {
        Column(Modifier.testTag("mine.progress"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row { Text("$phase…", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Ink); detail?.let { Meta(it) } }
            if (fraction != null) LinearProgressIndicator({ fraction.coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), color = Forest)
            else LinearProgressIndicator(Modifier.fillMaxWidth(), color = Forest)
        }
    }
    PaperCard(Modifier.testTag("mine.status")) {
        when (progress) {
            PhotoProgress.Off -> {}
            PhotoProgress.NeedsAccess -> {
                line("Impo can't read your photos.", if (life.pending == PhotoLifeModel.Pending.Withdrawal)
                    "Allow access in Settings to continue. What Impo wrote about your photos is hidden here, and is deleted from Impo as soon as this phone is online."
                    else "Allow access in Settings to continue. What Impo wrote about your photos is withdrawn until then.")
                TextButton(onOpenSettings) { Text("Open Settings") }
            }
            is PhotoProgress.Downloading -> bar("Downloading photo models", "${progress.percent}%", progress.percent / 100f)
            is PhotoProgress.Reading -> {
                ReadingPhoto(index, shown, life.summary?.groups.orEmpty())
                line(progress.waiting ?: "Reading your photos on this phone", if (progress.total > 0) "${progress.done} of ${progress.total}" else "Getting ready…")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (progress.done > 0) Meta("You can already search and ask about what's read so far.", Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                    TextButton({ scope.launch { index.pause() } }, Modifier.testTag("mine.pause")) { Text("Pause") }
                }
            }
            is PhotoProgress.Paused -> {
                line("Paused", "${PhotoCount.text(progress.count)} read so far. New photos aren't read while paused.")
                TextButton({ scope.launch { index.resume() } }, Modifier.testTag("mine.resume")) { Text("Resume") }
            }
            is PhotoProgress.Unfinished -> {
                line("Not finished", "${PhotoCount.text(progress.count)} read so far. Reading stopped when Impo left the screen; it continues while Impo is open.")
                TextButton({ scope.launch { index.continueIfNeeded() } }, Modifier.testTag("mine.continue")) { Text("Continue") }
            }
            is PhotoProgress.UpToDate -> if (life.summary == null) line("${PhotoCount.text(progress.count)} read on this phone", coverage(shown.options, life))
            PhotoProgress.Failed -> {
                // Every failure says what it is and what helps; the code is for support.
                val notice = PhotoFailureNotice.of(shown.failure)
                line(notice.title, notice.detail)
                notice.code?.let { Meta("Code: $it", Modifier.testTag("mine.failure.code")) }
                if (debugMode) shown.failure?.detail?.let { Meta(it, Modifier.testTag("mine.failure.detail")) }
                Row {
                    if (notice.offersCellular) TextButton({ scope.launch { index.allowCellular() } }, Modifier.testTag("mine.cellular")) { Text("Use mobile data") }
                    TextButton({ scope.launch { index.enable() } }, Modifier.testTag("mine.retry")) { Text("Try again") }
                }
            }
        }
        // What waits for a connection is said here too: this card is always on screen.
        life.pending?.takeIf { progress != PhotoProgress.NeedsAccess }?.let { Meta(it.text, Modifier.testTag("mine.pending")) }
        if (access == PhotoAccess.Limited && progress != PhotoProgress.NeedsAccess) Row(verticalAlignment = Alignment.CenterVertically) {
            Meta("Impo reads only the photos you selected.", Modifier.weight(1f))
            // Android asks again with the same prompt: the person selects more there, or allows all.
            TextButton({ scope.launch { PhotoPermissions.requester.request(MediaStoreLibrarySource.requiredPermissions()); index.libraryChanged() } }, Modifier.testTag("mine.more")) { Text("Choose more") }
        }
    }
}

/** "Aug 2024 to Nov 2026 · from 3 months back, then every new photo": what the index covers. */
private fun coverage(options: MyPhotosOptions, life: PhotoLifeModel): String? {
    val span = when (options.range) {
        MyPhotosRange.chosen -> "only the photos you chose"
        MyPhotosRange.recent -> "from 3 months back, then every new photo"
        MyPhotosRange.year -> "from 1 year back, then every new photo"
        MyPhotosRange.all -> null
    }
    val library = life.summary?.library
    val first = library?.firstDay; val last = library?.lastDay
    if (first == null || last == null) return span?.let { it.replaceFirstChar(Char::uppercase) + "." }
    return listOfNotNull(if (first == last) first else "$first to $last", span).joinToString(" · ")
}

@Composable private fun AskCard(life: PhotoLifeModel, question: String, onQuestion: (String) -> Unit, send: () -> Unit) {
    val asked = life.asked
    PaperCard(Modifier.testTag("mine.ask")) {
        Text("Ask about your life", style = MaterialTheme.typography.titleMedium, color = Ink)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Sage).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(question, onQuestion, Modifier.weight(1f).testTag("mine.ask.field"), placeholder = { Text("Where did I eat in March?") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
            TextButton(send, enabled = question.isNotBlank() && asked?.working != true && !life.checking) { Text("Ask") }
        }
        life.outgoing?.let { row ->
            Text(row.delivery.text, style = MaterialTheme.typography.bodyMedium, color = Ink)
            if (row.delivery.sending) Meta("Sending…")
            OutgoingDeliveryStatus(row.delivery) { life.retryAsk() }
        }
        when {
            // The account or this phone's registration is being read again: the tap is never left unanswered.
            life.checking -> Row(Modifier.testTag("mine.ask.checking"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Forest); Meta("Checking your account…")
            }
            asked?.failed != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                Meta(asked.failed, Modifier.weight(1f).testTag("mine.ask.failed"))
                TextButton({ life.retryAsk() }, Modifier.testTag("mine.ask.retry"), enabled = !life.checking) { Text(if (life.outgoing?.delivery?.phase == "accepted") "Reload reply" else "Retry message") }
            }
            asked?.working == true -> Meta("Sending to Main Chat…")
            else -> Meta("Impo answers in your own Main Chat, using the photos indexed on this phone.")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun SearchCard(index: MyPhotosIndex, search: MyPhotosSearch, onOpen: (PhotoSearchPage.Match, List<PhotoSearchPage.Match>) -> Unit) {
    val focus = LocalFocusManager.current
    PaperCard(Modifier.testTag("mine.search")) {
        Text("Search", style = MaterialTheme.typography.titleMedium, color = Ink)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Sage).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(search.query, { search.query = it }, Modifier.weight(1f).testTag("mine.search.field"), placeholder = { Text("Beach, birthday cake, Tokyo in March…") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); search.search(search.query, index) }),
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
            if (search.matches != null || search.query.isNotEmpty()) TextButton({ focus.clearFocus(); search.clear(index) }, Modifier.testTag("mine.search.clear")) { Text("Clear") }
        }
        if (search.searching && search.matches == null) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Forest)
        search.note?.let { Meta(it) }
        val matches = search.matches
        if (!matches.isNullOrEmpty()) {
            Meta(listOfNotNull("${if (matches.size == search.total) "" else "${matches.size} of "}${PhotoCount.text(search.total)} for “${search.title}”", search.reading?.let { "read as $it" }).joinToString(" · "),
                Modifier.testTag("mine.search.count"))
            // Three a row; the grid is part of the page's scroll.
            matches.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    row.forEach { match ->
                        Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(8.dp)).clickable { onOpen(match, matches) }) {
                            Thumbnail(match.id, Modifier.fillMaxSize(), side = 240)
                            match.reason?.let { Text(it, Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color.Black.copy(alpha = .45f)).padding(4.dp),
                                color = Color.White, fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (search.canLoadMore) TextButton({ search.more(index) }, Modifier.testTag("mine.search.more")) { Text("Show more") }
            else if (search.searching) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Forest)
        } else if (matches == null && search.facets.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                search.facets.take(12).forEach { facet -> Chip(facet.title) { focus.clearFocus(); search.query = facet.title; search.search(facet.title, index) } }
            }
        }
        Meta("Search runs on this phone and sends nothing.")
    }
}

@Composable private fun PeopleCard(search: MyPhotosSearch, onPerson: (Int, com.photolife.intelligence.Person) -> Unit) {
    if (search.people.isEmpty()) return
    PaperCard {
        if (search.people.isNotEmpty()) {
            Meta("People")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                search.people.forEachIndexed { number, person ->
                    Column(Modifier.clickable { onPerson(number, person) }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Thumbnail(person.bestFace?.assetID, Modifier.size(56.dp).clip(CircleShape))
                        Meta("${person.photoCount}")
                    }
                }
            }
            Meta("Grouped on this phone. Impo doesn't know who they are and sends no faces.")
        }
    }
}

@Composable private fun Chip(label: String, onClick: () -> Unit) {
    Text(label, Modifier.clip(CircleShape).background(Sage).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelMedium, color = Ink)
}

@Composable private fun ProfileCard(life: PhotoLifeModel, expanded: Boolean, toggle: () -> Unit, onTurnOn: () -> Unit, onStatement: (PhotoLifeStatement) -> Unit) {
    val shown = life.statements
    val lines = PhotoRecapPresentation.statements(shown.summary, shown.fields.map { it.statements }, expanded)
    val count = shown.fields.sumOf { it.statements.size }.takeIf { it > 0 } ?: listOfNotNull(shown.summary).size
    PaperCard(Modifier.testTag("mine.profile")) {
        Text("About you, from your photos", style = MaterialTheme.typography.titleMedium, color = Ink)
        if (!life.profileOn) {
            MutedText(MyPhotosText.PROFILE_OFF)
            PrimaryCapsule(if (life.phase == PhotoLifeModel.Phase.Working) "Turning on…" else if (life.checking) "Checking your account…" else "Turn on",
                onTurnOn, Modifier.testTag("mine.profile.on"), enabled = life.phase != PhotoLifeModel.Phase.Working && !life.checking)
            (life.phase as? PhotoLifeModel.Phase.Failed)?.let { Meta(it.text) }
        } else {
            if (count == 0) Meta(when (life.view?.profile?.status) {
                "failed" -> "Couldn't write your profile. Try again in Photo settings."
                "pending", "running" -> "Writing your profile…"
                else -> "What your photos show about you appears here as they are read."
            })
            lines.forEach { StatementRow(it, life.photos(it), onStatement) }
            if (count > 5) TextButton(toggle, Modifier.testTag("mine.profile.expand")) {
                Text(if (expanded) "Show less" else "Show all $count statements")
            }
            Meta("Written by AI from evidence; tap a line to see its photos.")
        }
    }
}

/** Profile maintenance and sync details stay available in Photo settings. */
@Composable private fun ProfileSettings(life: PhotoLifeModel, onDelete: () -> Unit) {
    val shown = life.statements
    val view = life.view?.profile
    PhotoLifeProfileLine.text(view?.status ?: "none", view?.stale ?: false, shown.summary != null || shown.fields.isNotEmpty(), shown.hidden, life.pending?.text)?.let { Meta(it) }
    if (life.suspended) Meta("Your photos changed. Checking what still stands…")
    PhotoLifeProfileLine.coverage(life.source?.coverage, life.summary?.library?.indexed)?.let { Meta(it) }
    (life.phase as? PhotoLifeModel.Phase.Failed)?.let { Meta(it.text) }
    otherSources(life).forEach { source ->
        Meta("Another phone also contributed" + (source.syncedAt?.let(::day)?.let { ", last synced $it" } ?: "") + ". It may have changed since.")
    }
    if (life.profileOn) Row(verticalAlignment = Alignment.CenterVertically) {
        if (view?.status == "failed" || (view?.status == "ready" && view.stale == false))
            TextButton({ life.requestProfile() }, Modifier.testTag("mine.profile.update")) { Text(if (view.status == "failed") "Try again" else "Update") }
        TextButton(onDelete, Modifier.testTag("mine.profile.delete")) { Text("Delete profile", color = LocalImpoColors.current.destructive) }
    }
}

private fun day(iso: String): String? = runCatching {
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(java.time.Instant.parse(iso))
}.getOrNull()

/** One statement; a tap shows the evidence it rests on and, on this phone, the photos behind it. */
@Composable private fun StatementRow(item: PhotoLifeStatement, ids: List<String>, onTap: (PhotoLifeStatement) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onTap(item) }.padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(item.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Ink)
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            PhotoRecapPresentation.statementThumbnails(ids).forEach { id -> Thumbnail(id, Modifier.size(36.dp).clip(RoundedCornerShape(6.dp))) }
        }
        if (ids.isEmpty()) Text("›", style = MaterialTheme.typography.bodyLarge, color = Muted)
    }
}

@Composable private fun GroupsCard(life: PhotoLifeModel, onGroup: (LifeGroup, Int, String?) -> Unit) {
    val summary = life.summary ?: return
    val sections = listOf(
        "Trips" to PhotoRecapPresentation.trips(summary.groups),
        "What you do" to summary.groups.filter { it.kind == LifeGroup.Kind.interest },
        "Where" to summary.groups.filter { it.kind == LifeGroup.Kind.city || it.kind == LifeGroup.Kind.country },
        "Food" to summary.groups.filter { it.kind == LifeGroup.Kind.food || it.kind == LifeGroup.Kind.cuisine },
        "In your photos" to summary.groups.filter { it.kind == LifeGroup.Kind.label },
    ).filter { it.second.isNotEmpty() }
    if (sections.isEmpty()) return
    val moments = maxOf(1, summary.library.indexed - summary.library.screenshots)
    val columns = PhotoRecapPresentation.columns(LocalDensity.current.fontScale)
    PaperCard(Modifier.testTag("mine.groups")) {
        Text("What your photos show", style = MaterialTheme.typography.titleMedium, color = Ink)
        sections.forEach { (title, list) ->
            Text(title, style = MaterialTheme.typography.titleSmall, color = Ink)
            list.take(24).forEach { group ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onGroup(group, moments, null) }, verticalAlignment = Alignment.CenterVertically) {
                        Text(group.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Ink)
                        Meta(PhotoCount.text(group.photoCount))
                    }
                    PhotoRecapPresentation.grid(group.sampleAssetIDs, group.photoCount, columns = columns).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            row.forEach { tile ->
                                Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(Sage).semantics { contentDescription = if (tile.id != null) "Photo from ${group.title}" else "${tile.more} more photos from ${group.title}" }.clickable { onGroup(group, moments, tile.id) }, contentAlignment = Alignment.Center) {
                                    if (tile.id != null) Thumbnail(tile.id, Modifier.fillMaxSize(), side = 240)
                                    else Text("+${tile.more}", style = MaterialTheme.typography.titleLarge, color = Ink)
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

/** The batch has finished: this is the latest photo read, never a guessed in-flight photo. */
@Composable private fun ReadingPhoto(index: MyPhotosIndex, shown: MyPhotosIndex.State, groups: List<LifeGroup>) {
    val id = shown.recentlyIndexed.firstOrNull()
    var reading by remember(id, shown.generation, shown.libraryVersion) { mutableStateOf<PhotoRecapPresentation.Reading?>(null) }
    var checked by remember(id, shown.generation, shown.libraryVersion) { mutableStateOf(false) }
    LaunchedEffect(id, shown.generation, shown.libraryVersion, groups) {
        if (id != null) reading = runCatching { index.reading(id, groups) }.getOrNull()
        checked = true
    }
    Text("Read on this phone", style = MaterialTheme.typography.titleMedium, color = Ink)
    if (id == null) {
        Meta("Waiting for the first photos…")
        return
    }
    if (reading == null) {
        Meta(if (checked) "This photo is no longer available." else "Reading photo details…")
        return
    }
    Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(RoundedCornerShape(14.dp))) {
        Thumbnail(id, Modifier.fillMaxSize(), side = 640)
        Canvas(Modifier.fillMaxSize().padding(12.dp)) {
            val arm = 24.dp.toPx(); val stroke = 2.dp.toPx()
            listOf(Offset.Zero, Offset(size.width, 0f), Offset(0f, size.height), Offset(size.width, size.height)).forEach { p ->
                drawLine(Color.White, p, Offset(if (p.x == 0f) arm else size.width - arm, p.y), stroke)
                drawLine(Color.White, p, Offset(p.x, if (p.y == 0f) arm else size.height - arm), stroke)
            }
        }
    }
    Meta("Just read")
    reading?.lines?.forEach { line ->
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(line.label, style = MaterialTheme.typography.labelSmall, color = Muted)
            Text(line.value, style = MaterialTheme.typography.bodyMedium, color = Ink)
        }
    }
}

@Composable private fun AnalyzedCard(life: PhotoLifeModel, onYear: (LifeGroup) -> Unit) {
    val summary = life.summary ?: return
    PaperCard(Modifier.testTag("mine.analyzed")) {
        Text("Analyzed on your phone", style = MaterialTheme.typography.titleMedium, color = Ink)
        Text("%,d".format(summary.library.indexed), style = MaterialTheme.typography.displayMedium, color = Ink)
        Text("photos read on this phone", style = MaterialTheme.typography.bodyMedium, color = Ink)
        val first = summary.library.firstDay; val last = summary.library.lastDay
        if (first != null && last != null) Meta(if (first == last) first else "$first to $last")
        PhotoRecapPresentation.years(summary.groups).forEach { row ->
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { onYear(row.group) }, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(row.year.toString(), style = MaterialTheme.typography.titleSmall, color = Ink)
                row.ids.forEach { id -> Thumbnail(id, Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(8.dp))) }
                repeat(3 - row.ids.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** One photo of the library by its id, as a square; empty while it loads or when it is not readable. */
@Composable private fun Thumbnail(id: String?, modifier: Modifier, side: Int = 160) {
    val context = LocalContext.current
    var image by remember(id, side) { mutableStateOf<Bitmap?>(null) }
    var visible by remember { mutableStateOf(false) }
    // The page can contain many groups. Keep only visible bitmaps in composition; the shared cache stays bounded.
    LaunchedEffect(id, side, visible) { image = if (visible) id?.let { PhotoAssets.thumbnail(context, it, side) } else null }
    Box(modifier.background(Sage).onGloballyPositioned { coordinates ->
        val bounds = coordinates.boundsInWindow()
        visible = bounds.width > 0f && bounds.height > 0f
    }) {
        image?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun PhotoEvidenceSheet(sheet: PhotoSheet, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var assets by remember(sheet) { mutableStateOf<List<PhotoAssets.Asset>?>(null) }
    var selected by remember(sheet) { mutableStateOf<String?>(null) }
    var reload by remember(sheet) { mutableIntStateOf(0) }
    LaunchedEffect(sheet, reload) {
        assets = null
        val readable = if (PhotoAccess.of(context).canRead) PhotoAssets.readable(context, sheet.ids) else emptyList()
        assets = readable
        selected = sheet.start?.takeIf { id -> readable.any { it.id == id } } ?: readable.firstOrNull()?.id
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(sheet.title, style = MaterialTheme.typography.titleMedium, color = Ink)
            sheet.lines.forEach { MutedText(it) }
            if (sheet.ids.isNotEmpty()) sheet.note?.let { Meta(it) }
            val list = assets
            val chosen = list?.firstOrNull { it.id == selected }
            if (chosen != null) {
                val ratio = if (chosen.width > 0 && chosen.height > 0) chosen.width.toFloat() / chosen.height else 1f
                Thumbnail(chosen.id, Modifier.fillMaxWidth().aspectRatio(ratio.coerceIn(.4f, 2.5f)).clip(RoundedCornerShape(14.dp)), side = 1080)
                chosen.taken?.let { Meta(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.LONG, FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(it)) }
            }
            when {
                list == null -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ImpoLoadingIndicator(Modifier.size(20.dp), label = "Loading photos")
                    Meta("Loading photos…")
                }
                list.isEmpty() -> {
                    MutedText(if (sheet.ids.isEmpty()) sheet.note ?: "No photos to show." else "These photos are no longer on this phone, or Impo may no longer read them.", Modifier.testTag("evidence.empty"))
                    if (sheet.ids.isNotEmpty()) TextButton({ reload++ }) { Text("Try again") }
                }
                else -> {
                    list.chunked(4).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            row.forEach { asset ->
                                val border = if (asset.id == selected) Modifier.border(BorderStroke(2.dp, Forest), RoundedCornerShape(8.dp)) else Modifier
                                Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(8.dp)).then(border).clickable { selected = asset.id }) {
                                    Thumbnail(asset.id, Modifier.fillMaxSize())
                                }
                            }
                            repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

/** The attribution, the changes and the licence of the place data (assets/PlaceDataLicenses.txt). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun PlaceDataNotice(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val text = remember { runCatching { context.assets.open("PlaceDataLicenses.txt").bufferedReader().use { it.readText() } }
        .getOrDefault("Places: Foursquare OS Places, Apache License 2.0 (http://www.apache.org/licenses/LICENSE-2.0).") }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink,
        modifier = Modifier.testTag("mine.places.notice.sheet")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 28.dp)) {
            Text("Place data", style = MaterialTheme.typography.titleMedium, color = Ink)
            Spacer(Modifier.height(8.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, color = Ink)
        }
    }
}

/**
 * Photo Recap without a photo index on this phone (a Google Play build, or Android 9) (contracts/photo-life.md): the stored
 * profile as statements with their evidence as text, when each phone last synced, and Delete profile. No photo opens here.
 */
@Composable private fun MyPhotoLife(vm: AppViewModel, state: AppState) {
    LaunchedEffect(state.account?.id) { vm.refreshPhotoLife() }
    var all by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Column(Modifier.testTag("photoLife"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Sage).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Your life in photos", style = MaterialTheme.typography.titleMedium, color = Ink)
            Text(if (ai.impo.BuildConfig.DISTRIBUTION == "play") "Impo reads your photos in the Impo app on a phone that holds them, where they stay, and writes what they show about your life. This version of Impo from Google Play has no photo index: connecting photos, searching them and asking with photos are in Impo on iPhone or in Impo for Android from impo.ai."
                else "Impo reads your photos in the Impo app on a phone that holds them, where they stay, and writes what they show about your life. Searching photos on this phone needs Android 10 or later; here you see the profile.",
                style = MaterialTheme.typography.bodyMedium, color = Ink)
        }
        val life = state.photoLife
        val shown = life?.let { PhotoLifeText.shown(it) }
        when {
            shown == null && "photoLife" in state.busy -> Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) { ImpoLoadingIndicator() }
            shown == null -> Text(state.errors["photoLife"] ?: "Couldn't load your profile. Check your connection.", style = MaterialTheme.typography.bodyMedium, color = Muted)
            shown.empty -> Text("Nothing here yet. In Impo on a phone with your photos, open Photo Recap and tap Continue.", Modifier.testTag("photoLife.empty"), style = MaterialTheme.typography.bodyLarge, color = Muted)
            else -> PaperCard {
                Text("About you, from your photos", style = MaterialTheme.typography.titleMedium, color = Ink)
                shown.state?.let { Text(it, Modifier.testTag("photoLife.state"), style = MaterialTheme.typography.labelMedium, color = Muted) }
                shown.summary?.let { PhotoLifeStatementRow(it, MaterialTheme.typography.bodyLarge) }
                if (all || (shown.summary == null && shown.count <= 3)) shown.sections.forEach { section ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(section.title, style = MaterialTheme.typography.labelMedium, color = Muted)
                        section.statements.forEach { PhotoLifeStatementRow(it, MaterialTheme.typography.bodyMedium) }
                    }
                } else if (shown.count > 0) Text(shown.sections.joinToString(" · ") { "${it.title} ${it.statements.size}" }, style = MaterialTheme.typography.labelMedium, color = Muted)
                if (shown.count > 3 || (shown.summary != null && shown.count > 0)) TextButton({ all = !all }, Modifier.testTag("photoLife.expand")) {
                    Text(if (all) "Show less" else "Show all ${shown.count} ${if (shown.count == 1) "statement" else "statements"}")
                }
                shown.sources.forEach { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
                Text("Written by AI from evidence. The photos behind each statement open in Impo on the phone that holds them; what changed on a phone since it last synced is not here yet.",
                    style = MaterialTheme.typography.labelMedium, color = Muted)
                TextButton({ confirmDelete = true }, Modifier.testTag("photoLife.delete")) { Text("Delete profile", color = LocalImpoColors.current.destructive) }
            }
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Delete the profile Impo wrote from your photos?") },
        text = { Text("The profile and the text your phones sent are erased from Impo. Photos and indexes stay on the phones.") },
        confirmButton = { TextButton({ confirmDelete = false; vm.erasePhotoLife() }) { Text("Delete profile", color = LocalImpoColors.current.destructive) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } })
}

@Composable private fun PhotoLifeStatementRow(line: PhotoLifeLine, style: androidx.compose.ui.text.TextStyle) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(line.text, style = style, color = Ink)
        line.evidence.forEach { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
    }
}


/** A Family keeps its active space while this route reads the person's own Main Chat. */
@Composable internal fun PhotoMainChatScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    val session by vm.photoChat.collectAsState()
    val base = session?.state?.collectAsState()?.value ?: ConversationState()
    val photo = vm.photoLife?.outgoing
    val conversation = if (photo == null) base else base.copy(outgoing = base.outgoing + photo)
    var question by remember(session) { mutableStateOf("") }
    var editRevision by remember(session) { mutableStateOf(0) }
    var sheet by remember { mutableStateOf<PhotoSheet?>(null) }
    val reading = rememberSessionReading(vm, state, conversation.conversationId, session)
    val account = state.account?.id
    val deviceAccount = state.account?.dataKey
    val links = remember(account, deviceAccount) { PhotoLinks({ deviceAccount?.let { vm.devices.deviceIdFor(it) } }) { label, ids -> sheet = PhotoSheet(label, emptyList(), ids, null) } }
    Column(Modifier.fillMaxSize().frostedBackground()) {
        PageHeader("Main Chat", back = back)
        CompositionLocalProvider(LocalPhotoLinks provides links) {
            ConversationBody(conversation, Modifier.weight(1f), state.profile.assistantName, vm::downloadPhotoChatFile, reading = reading,
                below = { PhotoReplyRecovery(vm.photoLife, it) },
                loadOlder = vm::olderPhotoChat, retryPending = vm::retryPhotoChat, retryOutgoing = { id -> if (id.startsWith("photos-ask:")) vm.photoLife?.retryAsk() else vm.retryPhotoChat() }, send = vm::sendPhotoChat)
        }
        ComposerNotices(conversation, state.errors["photoChat"], vm::retryPhotoChat, vm::reloadPhotoChat)
        ServerVoiceComposer(vm, question, { question = it; editRevision++ }, conversation.sending, session != null && !conversation.loading && conversation.deliveryRecovery == null,
            { text -> val revision = editRevision; vm.sendPhotoChatCaptured(text) { if (vm.photoChat.value === session && revision == editRevision) { question = ""; editRevision++ } } }, vm::cancelPhotoChat, "photoChat", session, ComposerVoice.MAIN_CHAT, { vm.photoChat.value === session && vm.state.value.account?.id == account },
            // Family's native dictation/uploads must never receive this personal conversation's input.
            allowVoice = false, allowAttachments = false, placeholder = "Message your agent…", clearOnSend = false)
    }
    sheet?.let { PhotoEvidenceSheet(it) { sheet = null } }
}

@Composable internal fun PhotoReplyRecovery(life: PhotoLifeModel?, messageId: String) {
    val delivery = life?.outgoing?.delivery ?: return
    if (delivery.phase == "accepted" && life.asked?.failed != null && messageId in setOf(delivery.clientId, delivery.serverMessageId)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { life.retryAsk() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reload reply") }
        }
    }
}
