package ai.impo.ui

import ai.impo.data.*
import ai.impo.photos.*
import ai.impo.PhotoLifeLine
import ai.impo.PhotoLifeText
import androidx.compose.ui.res.pluralStringResource
import ai.impo.appString
import ai.impo.FamilyText
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.span
import ai.impo.summary
import ai.impo.label
import androidx.compose.ui.res.stringResource
import ai.impo.R
import ai.impo.client.*
import ai.impo.nativebridge.ComposerVoice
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
        PageHeader(stringResource(R.string.common_photo_recap), back = onBack)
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
            pickNote = if (picked.size < uris.size) appString(R.string.my_photos_1_s_of_the_2, uris.size - picked.size, PhotoCount.text(uris.size)) else null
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
                PhotoAccess.None -> pickNote = appString(R.string.my_photos_impo_cant_read_your_photos)
                PhotoAccess.Limited -> {
                    val selected = PhotoAssets.selected(context)
                    pickNote = if (selected.isEmpty()) appString(R.string.my_photos_no_photos_are_selected_for) else null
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
                vm.app.appReview.sent()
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
    var lastProgress by remember(index, state.account?.contextScope) { mutableStateOf(progress) }
    var recapCompleted by remember(index, state.account?.contextScope) { mutableStateOf<java.util.UUID?>(null) }
    NoteReviewError(progress.takeIf { it == PhotoProgress.Failed })
    val recapBusy = turningOn || checking || sheet != null || confirmDelete || placeNotice || picking != null || asking
    ReviewAfter(recapCompleted, busy = recapBusy || progress == PhotoProgress.Failed)
    ReviewPhotoProfile(life.view?.profile, recapBusy)
    LaunchedEffect(progress) {
        if (access.canRead && lastProgress is PhotoProgress.Reading && progress is PhotoProgress.UpToDate && progress.count > 0) {
            recapCompleted = java.util.UUID.randomUUID()
        }
        if (progress == PhotoProgress.NeedsAccess) { search.denied(); sheet = null }
        if (progress.usable && !lastProgress.usable && access.canRead) { search.load(index); life.loadSummary() }
        lastProgress = progress
    }

    Column(Modifier.testTag("mine"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!shown.isEnabled) {
            PaperCard {
                Icon(ImpoIcons.Smartphone, null, Modifier.size(24.dp), tint = LocalImpoColors.current.iconStrong)
                Text(stringResource(R.string.common_photo_recap), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, color = Ink)
                MutedText(MyPhotosText.INTRO)
                if (state.profile.photoModels) {
                    Text(stringResource(R.string.my_photos_which_photos), style = MaterialTheme.typography.titleSmall, color = Ink)
                    PhotoChoices(options, enabled = false, onSelect = { range ->
                        if (range == MyPhotosRange.chosen) scope.launch { index.setOptions(options.copy(range = MyPhotosRange.chosen)) }
                        else scope.launch { index.setOptions(options.copy(range = range)) }
                    }, onPick = null)
                    PeopleToggle(options.people) { on -> scope.launch { index.setOptions(options.copy(people = on)) } }
                    Meta(stringResource(R.string.my_photos_next_android_asks_which_photos))
                    pickNote?.let { Meta(it) }
                    PrimaryCapsule(if (turningOn) stringResource(R.string.my_photos_starting) else if (options.range == MyPhotosRange.chosen) stringResource(R.string.my_photos_choose_photos) else stringResource(R.string.common_continue), {
                        withConsent { if (index.current.options.range == MyPhotosRange.chosen) pick(PickMode.Replace) else scope.launch { turnOn() } }
                    }, Modifier.testTag("mine.connect"), enabled = !turningOn)
                } else {
                    MutedText(stringResource(R.string.my_photos_photo_models_arent_available_from), Modifier.testTag("mine.unavailable"))
                    TextButton({ scope.launch { checking = true; vm.recheckPhotoModels(); checking = false } }, Modifier.testTag("mine.unavailable.check"), enabled = !checking) {
                        Text(if (checking) stringResource(R.string.my_photos_checking) else stringResource(R.string.my_photos_check_again))
                    }
                }
            }
        } else {
            if (progress !is PhotoProgress.UpToDate || life.summary == null || life.pending != null || access == PhotoAccess.Limited)
                StatusCard(vm, state, index, life, progress, access, shown, onOpenSettings = { openPhotoSettings(context) })
            if (progress.usable) {
                AnalyzedCard(life) { group ->
                    sheet = PhotoSheet(group.title, emptyList(), group.sampleAssetIDs,
                        if (group.photoCount > group.sampleAssetIDs.size) appString(R.string.my_photos_the_newest_1_s_of, group.sampleAssetIDs.size, group.photoCount) else null)
                }
                ProfileCard(life, profileExpanded, { profileExpanded = !profileExpanded }, onTurnOn = { withConsent { scope.launch { life.prepare(); life.turnOn() } } }) { statement ->
                    val photos = life.photos(statement)
                    sheet = PhotoSheet(statement.text, life.evidenceText(statement), photos, if (photos.isEmpty()) appString(R.string.my_photos_the_photos_behind_this_are) else null)
                }
                GroupsCard(life) { group, moments, start ->
                    sheet = PhotoSheet(group.title, listOf(PhotoLifeEvidenceBuilder.text(group, moments)), group.sampleAssetIDs,
                        if (group.photoCount > group.sampleAssetIDs.size) appString(R.string.my_photos_the_newest_1_s_of, group.sampleAssetIDs.size, group.photoCount) else null, start)
                }
                PeopleCard(search) { number, person -> search.search("", index, listOf(person.id), appString(R.string.my_photos_person_1_s, number + 1)) }
                AskCard(life, question, { question = it; questionRevision++ }, ::send)
                SearchCard(index, search, onOpen = { match, matches ->
                    sheet = PhotoSheet(search.title, listOfNotNull(match.reason, if (match.duplicates > 0) appString(R.string.my_photos_1_s_more_of_the, match.duplicates) else null), matches.map { it.id }, null, match.id)
                })
            }
            PaperCard(Modifier.testTag("mine.settings")) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { settingsOpen = !settingsOpen }, verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.my_photos_photo_settings), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Ink)
                    Text(if (settingsOpen) stringResource(R.string.my_photos_hide) else stringResource(R.string.my_photos_show), style = MaterialTheme.typography.labelLarge, color = Forest)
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
                        Meta(stringResource(R.string.my_photos_places_foursquare_os_places_apache), Modifier.weight(1f))
                        TextButton({ placeNotice = true }, Modifier.testTag("mine.places.notice")) { Text(stringResource(R.string.my_photos_notice)) }
                    }
                    TextButton({ life.indexUnavailable(); scope.launch { index.disable() } }, Modifier.testTag("mine.disable")) { Text(stringResource(R.string.my_photos_turn_off_and_stop_reading)) }
                    Meta(stringResource(R.string.my_photos_turning_off_stops_reading_and))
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
                if (consentFailed) Text(stringResource(R.string.my_photos_couldnt_save_try_again), Modifier.testTag("mine.photoConsent.error"), color = LocalImpoColors.current.destructive, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            TextButton({
                consentSaving = true; consentFailed = false
                vm.setPhotoConsent(true) { saved ->
                    consentSaving = false
                    if (saved) { val then = afterConsent; asking = false; afterConsent = null; then?.invoke() } else consentFailed = true
                }
            }, Modifier.testTag("mine.photoConsent.allow"), enabled = !consentSaving) { Text(if (consentSaving) stringResource(R.string.common_saving) else stringResource(R.string.common_allow)) }
        },
        dismissButton = { TextButton({ asking = false; afterConsent = null }, Modifier.testTag("mine.photoConsent.notNow"), enabled = !consentSaving) { Text(stringResource(R.string.common_not_now)) } })
    if (confirmDelete) {
        val others = otherSources(life)
        AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text(stringResource(R.string.my_photos_delete_the_profile_impo_wrote_question)) },
            text = { Text(if (others.isEmpty()) stringResource(R.string.my_photos_the_profile_and_the_text)
                else stringResource(R.string.my_photos_the_profile_and_the_text_every)) },
            confirmButton = { TextButton({ confirmDelete = false; if (others.isEmpty()) life.turnOff() else life.eraseEverywhere() }) { Text(stringResource(R.string.my_photos_delete_profile), color = LocalImpoColors.current.destructive) } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.common_cancel)) } })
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
        ChoiceOption(chosen, stringResource(R.string.my_photos_choose_photos), stringResource(R.string.my_photos_only_the_photos_and_videos), "mine.range.chosen") { onSelect(MyPhotosRange.chosen) }
        if (chosen && enabled) Column(Modifier.padding(start = 30.dp)) {
            Text(stringResource(R.string.my_photos_1_s_chosen, PhotoCount.text(options.chosen.size)), Modifier.testTag("mine.range.count"), style = MaterialTheme.typography.labelMedium, color = Ink)
            if (onPick != null) Row {
                TextButton({ onPick(PickMode.Add) }, Modifier.testTag("mine.range.add")) { Text(stringResource(R.string.my_photos_add_photos)) }
                TextButton({ onPick(PickMode.Replace) }, Modifier.testTag("mine.range.change")) { Text(stringResource(R.string.my_photos_choose_again)) }
            }
        }
        ChoiceOption(!chosen, stringResource(R.string.my_photos_or_read_automatically), null, "mine.range.automatic") { if (chosen) onSelect(MyPhotosRange.recent) }
        Column(Modifier.padding(start = 30.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(MyPhotosRange.recent to stringResource(R.string.my_photos_3_months), MyPhotosRange.year to stringResource(R.string.my_photos_1_year), MyPhotosRange.all to stringResource(R.string.my_photos_all_photos)).forEach { (range, label) ->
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
            Text(stringResource(R.string.my_photos_group_people), style = MaterialTheme.typography.bodyLarge, color = Ink)
            Meta(stringResource(R.string.my_photos_impo_recognizes_faces_on_this))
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
                line(stringResource(R.string.my_photos_impo_cant_read_your_photos_short), if (life.pending == PhotoLifeModel.Pending.Withdrawal)
                    stringResource(R.string.my_photos_allow_access_in_settings_to)
                    else stringResource(R.string.my_photos_allow_access_in_settings_to_continue))
                TextButton(onOpenSettings) { Text(stringResource(R.string.my_photos_open_settings)) }
            }
            is PhotoProgress.Downloading -> bar(stringResource(R.string.my_photos_downloading_photo_models), "${progress.percent}%", progress.percent / 100f)
            is PhotoProgress.Reading -> {
                ReadingPhoto(index, shown, life.summary?.groups.orEmpty())
                line(progress.waiting ?: stringResource(R.string.my_photos_reading_your_photos_on_this), if (progress.total > 0) stringResource(R.string.my_photos_1_s_of_2_s, progress.done, progress.total) else stringResource(R.string.my_photos_getting_ready))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (progress.done > 0) Meta(stringResource(R.string.my_photos_you_can_already_search_and), Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                    TextButton({ scope.launch { index.pause() } }, Modifier.testTag("mine.pause")) { Text(stringResource(R.string.common_pause)) }
                }
            }
            is PhotoProgress.Paused -> {
                line(stringResource(R.string.my_photos_paused), stringResource(R.string.my_photos_1_s_read_so_far, PhotoCount.text(progress.count)))
                TextButton({ scope.launch { index.resume() } }, Modifier.testTag("mine.resume")) { Text(stringResource(R.string.common_resume)) }
            }
            is PhotoProgress.Unfinished -> {
                line(stringResource(R.string.my_photos_not_finished), stringResource(R.string.my_photos_1_s_read_so_far_reading, PhotoCount.text(progress.count)))
                TextButton({ scope.launch { index.continueIfNeeded() } }, Modifier.testTag("mine.continue")) { Text(stringResource(R.string.common_continue)) }
            }
            is PhotoProgress.UpToDate -> if (life.summary == null) line(stringResource(R.string.my_photos_1_s_read_on_this, PhotoCount.text(progress.count)), coverage(shown.options, life))
            PhotoProgress.Failed -> {
                // Every failure says what it is and what helps; the code is for support.
                val notice = PhotoFailureNotice.of(shown.failure)
                line(notice.title, notice.detail)
                notice.code?.let { Meta(stringResource(R.string.my_photos_code_1_s, it), Modifier.testTag("mine.failure.code")) }
                if (debugMode) shown.failure?.detail?.let { Meta(it, Modifier.testTag("mine.failure.detail")) }
                Row {
                    if (notice.offersCellular) TextButton({ scope.launch { index.allowCellular() } }, Modifier.testTag("mine.cellular")) { Text(stringResource(R.string.my_photos_use_mobile_data)) }
                    TextButton({ scope.launch { index.enable() } }, Modifier.testTag("mine.retry")) { Text(stringResource(R.string.common_try_again)) }
                }
            }
        }
        // What waits for a connection is said here too: this card is always on screen.
        life.pending?.takeIf { progress != PhotoProgress.NeedsAccess }?.let { Meta(it.text, Modifier.testTag("mine.pending")) }
        if (access == PhotoAccess.Limited && progress != PhotoProgress.NeedsAccess) Row(verticalAlignment = Alignment.CenterVertically) {
            Meta(stringResource(R.string.my_photos_impo_reads_only_the_photos), Modifier.weight(1f))
            // Android asks again with the same prompt: the person selects more there, or allows all.
            TextButton({ scope.launch { PhotoPermissions.requester.request(MediaStoreLibrarySource.requiredPermissions()); index.libraryChanged() } }, Modifier.testTag("mine.more")) { Text(stringResource(R.string.my_photos_choose_more)) }
        }
    }
}

/** "Aug 2024 to Nov 2026 · from 3 months back, then every new photo": what the index covers. */
private fun coverage(options: MyPhotosOptions, life: PhotoLifeModel): String? {
    val span = when (options.range) {
        MyPhotosRange.chosen -> appString(R.string.my_photos_only_the_photos_you_chose)
        MyPhotosRange.recent -> appString(R.string.my_photos_from_3_months_back_then)
        MyPhotosRange.year -> appString(R.string.my_photos_from_1_year_back_then)
        MyPhotosRange.all -> null
    }
    val library = life.summary?.library
    val first = library?.firstDay; val last = library?.lastDay
    if (first == null || last == null) return span?.let { it.replaceFirstChar(Char::uppercase) + "." }
    return listOfNotNull(if (first == last) first else appString(R.string.my_photos_1_s_to_2_s, first, last), span).joinToString(" · ")
}

@Composable private fun AskCard(life: PhotoLifeModel, question: String, onQuestion: (String) -> Unit, send: () -> Unit) {
    val asked = life.asked
    PaperCard(Modifier.testTag("mine.ask")) {
        Text(stringResource(R.string.my_photos_ask_about_your_life), style = MaterialTheme.typography.titleMedium, color = Ink)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Sage).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(question, onQuestion, Modifier.weight(1f).testTag("mine.ask.field"), placeholder = { Text(stringResource(R.string.my_photos_where_did_i_eat_in_question)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
            TextButton(send, enabled = question.isNotBlank() && asked?.working != true && !life.checking) { Text(stringResource(R.string.my_photos_ask)) }
        }
        life.outgoing?.let { row ->
            val replyFailed = row.delivery.phase == "accepted" && asked?.failed != null
            Box(Modifier.padding(start = 36.dp)) {
                DeliveryMark(row.delivery, { life.retryAsk() }, dismiss = { life.dismissFailedQuestion(row.delivery.clientId) },
                    failureReason = asked?.failed, replyFailed = replyFailed) {
                    Text(row.delivery.text, style = MaterialTheme.typography.bodyMedium, color = Ink)
                }
            }
        }
        when {
            // The account or this phone's registration is being read again: the tap is never left unanswered.
            life.checking -> Row(Modifier.testTag("mine.ask.checking"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Forest); Meta(stringResource(R.string.my_photos_checking_your_account))
            }
            asked?.failed != null && life.outgoing == null -> Meta(asked.failed, Modifier.testTag("mine.ask.failed"))
            asked?.working == true -> Meta(stringResource(R.string.my_photos_sending_to_main_chat))
            else -> Meta(stringResource(R.string.my_photos_impo_answers_in_your_own))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun SearchCard(index: MyPhotosIndex, search: MyPhotosSearch, onOpen: (PhotoSearchPage.Match, List<PhotoSearchPage.Match>) -> Unit) {
    val focus = LocalFocusManager.current
    PaperCard(Modifier.testTag("mine.search")) {
        Text(stringResource(R.string.common_search), style = MaterialTheme.typography.titleMedium, color = Ink)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Sage).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(search.query, { search.query = it }, Modifier.weight(1f).testTag("mine.search.field"), placeholder = { Text(stringResource(R.string.my_photos_beach_birthday_cake_tokyo_in)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); search.search(search.query, index) }),
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
            if (search.matches != null || search.query.isNotEmpty()) TextButton({ focus.clearFocus(); search.clear(index) }, Modifier.testTag("mine.search.clear")) { Text(stringResource(R.string.my_photos_clear)) }
        }
        if (search.searching && search.matches == null) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Forest)
        search.note?.let { Meta(it) }
        val matches = search.matches
        if (!matches.isNullOrEmpty()) {
            Meta(listOfNotNull((if (matches.size == search.total) appString(R.string.photo_search_results, PhotoCount.text(search.total), search.title) else appString(R.string.photo_search_partial_results, matches.size, PhotoCount.text(search.total), search.title)), search.reading?.let { appString(R.string.photo_search_read_as, it) }).joinToString(" · "),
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
            if (search.canLoadMore) TextButton({ search.more(index) }, Modifier.testTag("mine.search.more")) { Text(stringResource(R.string.my_photos_show_more)) }
            else if (search.searching) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Forest)
        } else if (matches == null && search.facets.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                search.facets.take(12).forEach { facet -> Chip(facet.title) { focus.clearFocus(); search.query = facet.title; search.search(facet.title, index) } }
            }
        }
        Meta(stringResource(R.string.my_photos_search_runs_on_this_phone))
    }
}

@Composable private fun PeopleCard(search: MyPhotosSearch, onPerson: (Int, com.photolife.intelligence.Person) -> Unit) {
    if (search.people.isEmpty()) return
    PaperCard {
        if (search.people.isNotEmpty()) {
            Meta(stringResource(R.string.my_photos_people))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                search.people.forEachIndexed { number, person ->
                    Column(Modifier.clickable { onPerson(number, person) }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Thumbnail(person.bestFace?.assetID, Modifier.size(56.dp).clip(CircleShape))
                        Meta("${person.photoCount}")
                    }
                }
            }
            Meta(stringResource(R.string.my_photos_grouped_on_this_phone_impo))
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
        Text(stringResource(R.string.my_photos_about_you_from_your_photos), style = MaterialTheme.typography.titleMedium, color = Ink)
        if (!life.profileOn) {
            MutedText(MyPhotosText.PROFILE_OFF)
            PrimaryCapsule(if (life.phase == PhotoLifeModel.Phase.Working) stringResource(R.string.my_photos_turning_on) else if (life.checking) stringResource(R.string.my_photos_checking_your_account) else stringResource(R.string.my_photos_turn_on),
                onTurnOn, Modifier.testTag("mine.profile.on"), enabled = life.phase != PhotoLifeModel.Phase.Working && !life.checking)
            (life.phase as? PhotoLifeModel.Phase.Failed)?.let { Meta(it.text) }
        } else {
            if (count == 0) Meta(when (life.view?.profile?.status) {
                "failed" -> stringResource(R.string.my_photos_couldnt_write_your_profile_try)
                "pending", "running" -> stringResource(R.string.my_photos_writing_your_profile)
                else -> stringResource(R.string.my_photos_what_your_photos_show_about)
            })
            lines.forEach { StatementRow(it, life.photos(it), onStatement) }
            if (count > 5) TextButton(toggle, Modifier.testTag("mine.profile.expand")) {
                Text(if (expanded) stringResource(R.string.my_photos_show_less) else stringResource(R.string.my_photos_show_all_1_s_statements, count))
            }
            Meta(stringResource(R.string.my_photos_written_by_ai_from_evidence))
        }
    }
}

/** Profile maintenance and sync details stay available in Photo settings. */
@Composable private fun ProfileSettings(life: PhotoLifeModel, onDelete: () -> Unit) {
    val shown = life.statements
    val view = life.view?.profile
    PhotoLifeProfileLine.text(view?.status ?: "none", view?.stale ?: false, shown.summary != null || shown.fields.isNotEmpty(), shown.hidden, life.pending?.text)?.let { Meta(it) }
    if (life.suspended) Meta(stringResource(R.string.my_photos_your_photos_changed_checking_what))
    PhotoLifeProfileLine.coverage(life.source?.coverage, life.summary?.library?.indexed)?.let { Meta(it) }
    (life.phase as? PhotoLifeModel.Phase.Failed)?.let { Meta(it.text) }
    otherSources(life).forEach { source ->
        Meta(stringResource(R.string.my_photos_another_phone_also_contributed) + (source.syncedAt?.let(::day)?.let { stringResource(R.string.my_photos_last_synced_1_s, it) } ?: "") + stringResource(R.string.my_photos_it_may_have_changed_since))
    }
    if (life.profileOn) Row(verticalAlignment = Alignment.CenterVertically) {
        if (view?.status == "failed" || (view?.status == "ready" && view.stale == false))
            TextButton({ life.requestProfile() }, Modifier.testTag("mine.profile.update")) { Text(if (view.status == "failed") stringResource(R.string.common_try_again) else stringResource(R.string.common_update)) }
        TextButton(onDelete, Modifier.testTag("mine.profile.delete")) { Text(stringResource(R.string.my_photos_delete_profile), color = LocalImpoColors.current.destructive) }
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
        stringResource(R.string.my_photos_trips) to PhotoRecapPresentation.trips(summary.groups),
        stringResource(R.string.my_photos_what_you_do) to summary.groups.filter { it.kind == LifeGroup.Kind.interest },
        stringResource(R.string.my_photos_where) to summary.groups.filter { it.kind == LifeGroup.Kind.city || it.kind == LifeGroup.Kind.country },
        stringResource(R.string.my_photos_food) to summary.groups.filter { it.kind == LifeGroup.Kind.food || it.kind == LifeGroup.Kind.cuisine },
        stringResource(R.string.my_photos_in_your_photos) to summary.groups.filter { it.kind == LifeGroup.Kind.label },
    ).filter { it.second.isNotEmpty() }
    if (sections.isEmpty()) return
    val moments = maxOf(1, summary.library.indexed - summary.library.screenshots)
    val columns = PhotoRecapPresentation.columns(LocalDensity.current.fontScale)
    PaperCard(Modifier.testTag("mine.groups")) {
        Text(stringResource(R.string.my_photos_what_your_photos_show), style = MaterialTheme.typography.titleMedium, color = Ink)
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
                                Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(Sage).semantics { contentDescription = if (tile.id != null) appString(R.string.my_photos_photo_from_1_s, group.title) else appString(R.string.my_photos_1_s_more_photos_from, tile.more, group.title) }.clickable { onGroup(group, moments, tile.id) }, contentAlignment = Alignment.Center) {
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
    Text(stringResource(R.string.my_photos_read_on_this_phone), style = MaterialTheme.typography.titleMedium, color = Ink)
    if (id == null) {
        Meta(stringResource(R.string.my_photos_waiting_for_the_first_photos))
        return
    }
    if (reading == null) {
        Meta(if (checked) stringResource(R.string.my_photos_this_photo_is_no_longer) else stringResource(R.string.my_photos_reading_photo_details))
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
    Meta(stringResource(R.string.my_photos_just_read))
    reading?.lines?.forEach { line ->
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(when (line.field) {
                PhotoRecapPresentation.Field.Place -> R.string.photo_detail_place
                PhotoRecapPresentation.Field.When -> R.string.photo_detail_when
                PhotoRecapPresentation.Field.Shows -> R.string.photo_detail_sees
                PhotoRecapPresentation.Field.Food -> R.string.photo_detail_food
                PhotoRecapPresentation.Field.Trip -> R.string.photo_detail_trip
            }), style = MaterialTheme.typography.labelSmall, color = Muted)
            Text(line.value, style = MaterialTheme.typography.bodyMedium, color = Ink)
        }
    }
}

@Composable private fun AnalyzedCard(life: PhotoLifeModel, onYear: (LifeGroup) -> Unit) {
    val summary = life.summary ?: return
    PaperCard(Modifier.testTag("mine.analyzed")) {
        Text(stringResource(R.string.my_photos_analyzed_on_your_phone), style = MaterialTheme.typography.titleMedium, color = Ink)
        Text(ai.impo.interfaceInteger(summary.library.indexed), style = MaterialTheme.typography.displayMedium, color = Ink)
        Text(stringResource(R.string.photo_read_on_this_phone), style = MaterialTheme.typography.bodyMedium, color = Ink)
        val first = summary.library.firstDay; val last = summary.library.lastDay
        if (first != null && last != null) Meta(if (first == last) first else stringResource(R.string.my_photos_1_s_to_2_s, first, last))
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
                    ImpoLoadingIndicator(Modifier.size(20.dp), label = stringResource(R.string.my_photos_loading_photos))
                    Meta(stringResource(R.string.my_photos_loading_photos_short))
                }
                list.isEmpty() -> {
                    MutedText(if (sheet.ids.isEmpty()) sheet.note ?: stringResource(R.string.my_photos_no_photos_to_show) else stringResource(R.string.my_photos_these_photos_are_no_longer), Modifier.testTag("evidence.empty"))
                    if (sheet.ids.isNotEmpty()) TextButton({ reload++ }) { Text(stringResource(R.string.common_try_again)) }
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
        .getOrDefault(appString(R.string.my_photos_places_foursquare_os_places_apache_license)) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink,
        modifier = Modifier.testTag("mine.places.notice.sheet")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 28.dp)) {
            Text(stringResource(R.string.my_photos_place_data), style = MaterialTheme.typography.titleMedium, color = Ink)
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
    ReviewPhotoProfile(state.photoLife?.profile, confirmDelete || "photoLife" in state.busy)
    NoteReviewError(state.errors["photoLife"])
    Column(Modifier.testTag("photoLife"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Sage).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.my_photos_your_life_in_photos), style = MaterialTheme.typography.titleMedium, color = Ink)
            Text(if (ai.impo.BuildConfig.DISTRIBUTION == "play") stringResource(R.string.my_photos_impo_reads_your_photos_in)
                else stringResource(R.string.my_photos_impo_reads_your_photos_in_the),
                style = MaterialTheme.typography.bodyMedium, color = Ink)
        }
        val life = state.photoLife
        val shown = life?.let { PhotoLifeText.shown(it) }
        when {
            shown == null && "photoLife" in state.busy -> Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) { ImpoLoadingIndicator() }
            shown == null -> Text(state.errors["photoLife"] ?: stringResource(R.string.my_photos_couldnt_load_your_profile_check), style = MaterialTheme.typography.bodyMedium, color = Muted)
            shown.empty -> Text(stringResource(R.string.my_photos_nothing_here_yet_in_impo), Modifier.testTag("photoLife.empty"), style = MaterialTheme.typography.bodyLarge, color = Muted)
            else -> PaperCard {
                Text(stringResource(R.string.my_photos_about_you_from_your_photos), style = MaterialTheme.typography.titleMedium, color = Ink)
                shown.state?.let { Text(it, Modifier.testTag("photoLife.state"), style = MaterialTheme.typography.labelMedium, color = Muted) }
                shown.summary?.let { PhotoLifeStatementRow(it, MaterialTheme.typography.bodyLarge) }
                if (all || (shown.summary == null && shown.count <= 3)) shown.sections.forEach { section ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(section.title, style = MaterialTheme.typography.labelMedium, color = Muted)
                        section.statements.forEach { PhotoLifeStatementRow(it, MaterialTheme.typography.bodyMedium) }
                    }
                } else if (shown.count > 0) Text(shown.sections.joinToString(" · ") { appString(R.string.my_photos_1_s_2_s, it.title, it.statements.size) }, style = MaterialTheme.typography.labelMedium, color = Muted)
                if (shown.count > 3 || (shown.summary != null && shown.count > 0)) TextButton({ all = !all }, Modifier.testTag("photoLife.expand")) {
                    Text(if (all) stringResource(R.string.my_photos_show_less) else pluralStringResource(R.plurals.photo_show_statements, shown.count, shown.count))
                }
                shown.sources.forEach { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
                Text(stringResource(R.string.my_photos_written_by_ai_from_evidence_the),
                    style = MaterialTheme.typography.labelMedium, color = Muted)
                TextButton({ confirmDelete = true }, Modifier.testTag("photoLife.delete")) { Text(stringResource(R.string.my_photos_delete_profile), color = LocalImpoColors.current.destructive) }
            }
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text(stringResource(R.string.my_photos_delete_the_profile_impo_wrote_question)) },
        text = { Text(stringResource(R.string.my_photos_the_profile_and_the_text_your)) },
        confirmButton = { TextButton({ confirmDelete = false; vm.erasePhotoLife() }) { Text(stringResource(R.string.my_photos_delete_profile), color = LocalImpoColors.current.destructive) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.common_cancel)) } })
}

@Composable private fun ReviewPhotoProfile(profile: PhotoLifeProfile?, busy: Boolean) {
    var before by remember(LocalReviewScreen.current) { mutableStateOf(profile) }
    var finished by remember(LocalReviewScreen.current) { mutableStateOf<String?>(null) }
    LaunchedEffect(profile?.status, profile?.generatedAt) {
        val pending = before?.status in setOf("pending", "running")
        if (pending && profile?.status == "ready" && !profile.stale && profile.generatedAt != before?.generatedAt) {
            finished = profile.generatedAt
        }
        before = profile
    }
    NoteReviewError(profile?.status?.takeIf { it == "failed" })
    ReviewAfter(finished, busy = busy || profile?.status == "failed")
}

@Composable private fun PhotoLifeStatementRow(line: PhotoLifeLine, style: androidx.compose.ui.text.TextStyle) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(line.text, style = style, color = Ink)
        line.evidence.forEach { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
    }
}


/** A Family keeps its active space while this route reads the person's own Main Chat. */
@Composable internal fun PhotoMainChatScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    val session = vm.photoChat.collectAsState().value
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
    val activeDrive = LocalDriveLinks.current
    val drive = remember(state.activeFamily, activeDrive) {
        if (state.activeFamily == null) activeDrive else DriveLinks(open = { _, _ -> }, show = {}, scope = { vm.state.value.account?.contextScope })
    }
    Column(Modifier.fillMaxSize().frostedBackground()) {
        PageHeader(stringResource(R.string.common_main_chat), back = back)
        CompositionLocalProvider(LocalPhotoLinks provides links, LocalDriveLinks provides drive) {
            ConversationBody(conversation, Modifier.weight(1f), state.profile.agentName, vm::downloadPhotoChatFile, mainChat = true, reading = reading, devices = vm.devices,
                photo = photo, photoReplyFailed = photo?.delivery?.phase == "accepted" && vm.photoLife?.asked?.failed != null, reload = vm::reloadPhotoChat,
                notices = { ComposerNotices(conversation, state.errors["photoChat"], { vm.retryPhotoChat() }, vm::reloadPhotoChat) },
                loadOlder = vm::olderPhotoChat, retryPending = { vm.retryPhotoChat() }, dismissOutgoing = { id -> if (id.startsWith("photos-ask:")) vm.photoLife?.dismissFailedQuestion(id) else vm.dismissPhotoChatFailure(id) }, retryOutgoing = { id -> if (id.startsWith("photos-ask:")) vm.photoLife?.retryAsk() else vm.retryPhotoChat(id) }) {
                if (vm.photoChat.value === session && vm.state.value.account?.id == account) vm.sendPhotoChat(it)
            }
        }
        ServerVoiceComposer(vm, question, { question = it; editRevision++ }, conversation.sending, session != null && !conversation.loading && conversation.deliveryRecovery == null,
            { text -> val revision = editRevision; vm.sendPhotoChatCaptured(text) { if (vm.photoChat.value === session && revision == editRevision) { question = ""; editRevision++ } } }, vm::cancelPhotoChat, "photoChat", session, ComposerVoice.MAIN_CHAT, { vm.photoChat.value === session && vm.state.value.account?.id == account },
            // Family's native dictation/uploads must never receive this personal conversation's input.
            allowVoice = false, allowAttachments = false, placeholder = stringResource(R.string.my_photos_message_your_agent), clearOnSend = false)
    }
    sheet?.let { PhotoEvidenceSheet(it) { sheet = null } }
}
