package ai.impo.ui

import ai.impo.BuildConfig
import ai.impo.client.FAMILY_LIBRARY_RESOURCE
import ai.impo.client.FamilyGeo
import ai.impo.client.FamilyLibraryImage
import ai.impo.client.FamilyLibraryPage
import ai.impo.client.FamilyLibraryPhoto
import ai.impo.client.FamilyLibraryStatus
import ai.impo.client.FamilyMapBounds
import ai.impo.client.FamilyPhotoSharing
import ai.impo.client.FamilyPhotoSharingText
import ai.impo.client.FamilyPhotoText
import ai.impo.client.FamilyPhotosLink
import ai.impo.client.ImpoClient
import ai.impo.client.familyPhotoPeople
import ai.impo.client.familyPhotosOf
import ai.impo.client.removeFamilyLibraryPhoto
import ai.impo.data.ApiTransport
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.FamilyLibrarySharer
import ai.impo.data.FamilyPlaces
import ai.impo.data.FamilyPlacesSource
import ai.impo.photoScope
import ai.impo.photos.PhotoAccess
import ai.impo.photos.PhotoAssets
import ai.impo.photos.PhotoPermissions
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.photolife.intelligence.MediaStoreLibrarySource
import kotlinx.coroutines.launch

/** Thumbnails on a map at most; the grid shows every photo read. */
private const val MapLimit = 100

/** The Family's shared photos as the page read them: still reading, the newest 500 (and whether there are more), or a failure. */
private sealed interface LibraryLoad {
    data object Loading : LibraryLoad
    data class Loaded(val page: FamilyLibraryPage) : LibraryLoad
    data object Failed : LibraryLoad
}

/** The photo sheet opened from the page: the photo tapped and the photos shown then, which a later read does not change. */
private data class OpenedPhotos(val id: String, val photos: List<FamilyLibraryPhoto>)

/**
 * A Family's Photos page, opened from the sidebar row where Personal lists Photo Recap (contracts/family-everyday.md,
 * Shared photos; iOS FamilyPhotosPage): the person's own choice at the top, then the photos its people share, on a map
 * and as a grid, for everyone or one member. The impo.ai build on Android 10 or later shares from this phone, as an
 * iPhone does; the Google Play build has no photo library (Play allows a chat app only the Photo Picker), so its top
 * card says where sharing is.
 */
@Composable internal fun FamilySharedPhotosScreen(vm: AppViewModel, state: AppState, onBack: () -> Unit) {
    val source = rememberFamilyPlaces(vm, state)
    val familyName = state.spaceName ?: state.family?.name ?: "your group"
    val sharing = FamilyPhotoSharing.of(state.family?.photoSharing)
    val libraryClient = rememberFamilyLibraryClient(vm, state)
    var load by remember(source?.scope) { mutableStateOf<LibraryLoad>(LibraryLoad.Loading) }
    var member by remember(source?.scope) { mutableStateOf<String?>(null) }
    var opened by remember(source?.scope) { mutableStateOf<OpenedPhotos?>(null) }
    val scope = rememberCoroutineScope()
    suspend fun read() {
        val current = source ?: run { load = LibraryLoad.Failed; return }
        load = try {
            val page = current.library()
            if (member != null && page.photos.none { it.person.userId == member }) member = null
            LibraryLoad.Loaded(page)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        // A read that fails keeps what the page shows.
        catch (_: Exception) { if (load is LibraryLoad.Loaded) load else LibraryLoad.Failed }
    }
    BackHandler(onBack = onBack)
    DisposableEffect(vm) { val release = vm.show(FAMILY_LIBRARY_RESOURCE, load = false); onDispose { release() } }
    LaunchedEffect(source?.scope) { read() }
    LaunchedEffect(source?.scope) { vm.familyPlacesChanges.collect { if (it == FAMILY_LIBRARY_RESOURCE) read() } }

    val all = (load as? LibraryLoad.Loaded)?.page?.photos.orEmpty()
    val shown = familyPhotosOf(all, member)
    Column(Modifier.fillMaxSize().frostedBackground().testTag("family.photos.page")) {
        PlacesHeader(ai.impo.client.FeatureNames.photoRecap, null, back = onBack)
        LazyVerticalGrid(GridCells.Adaptive(92.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Only once the Family is read, so the card never shows another Family's choice or "off" for a moment.
            if (state.family != null) item(span = { GridItemSpan(maxLineSpan) }, key = "sharing") {
                Box(Modifier.padding(bottom = 20.dp)) {
                    val sharer = vm.familyLibrary
                    if (sharer != null) OwnSharingCard(vm, state, sharer, libraryClient, familyName) else ElsewhereCard(familyName, sharing)
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "eyebrow") { Eyebrow("Shared in $familyName", Modifier.padding(bottom = 8.dp)) }
            when (val current = load) {
                LibraryLoad.Loading -> item(span = { GridItemSpan(maxLineSpan) }, key = "loading") {
                    Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) { ImpoLoadingIndicator(Modifier.size(28.dp)) }
                }
                LibraryLoad.Failed -> item(span = { GridItemSpan(maxLineSpan) }, key = "failed") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlacesNote("Couldn't load the group's photos.", Modifier.weight(1f))
                        PlacesSecondaryButton("Try again") { scope.launch { load = LibraryLoad.Loading; read() } }
                    }
                }
                is LibraryLoad.Loaded -> if (current.page.photos.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                    PlacesNote("No one in $familyName shares photos yet.")
                } else {
                    val people = familyPhotoPeople(all)
                    if (people.size > 1) item(span = { GridItemSpan(maxLineSpan) }, key = "people") {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PersonChip("Everyone", member == null) { member = null }
                            people.forEach { person -> PersonChip(if (person.self) "You" else person.displayName, member == person.userId) { member = person.userId } }
                        }
                    }
                    val located = shown.filter { it.located }.take(MapLimit)
                    if (located.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }, key = "map-${member ?: "all"}") {
                        PhotosStaticMap(source, located, Modifier.fillMaxWidth().padding(bottom = 8.dp).height(280.dp).clip(RoundedCornerShape(14.dp)).testTag("family.photos.map")) { opened = OpenedPhotos(it, shown) }
                    }
                    items(shown, key = { it.id }) { photo ->
                        FamilyThumbnail(source, photo.thumbnail, 320, Modifier.aspectRatio(1f).clip(RoundedCornerShape(6.dp))
                            .clickable(role = Role.Button) { opened = OpenedPhotos(photo.id, shown) }.semantics { contentDescription = FamilyPhotoText.caption(photo) }
                            .testTag("family.photos.photo"))
                    }
                    if (current.page.truncated) item(span = { GridItemSpan(maxLineSpan) }, key = "truncated") { PlacesNote("The newest 500 photos.", Modifier.padding(top = 8.dp)) }
                }
            }
        }
    }
    // Remove is offered on the person's own photos while they share chosen photos: a range would share it again.
    // It deletes the Family's copy from any of their phones (`DELETE /family/library/{id}`); the photo stays on the phone.
    val remove: (suspend (FamilyLibraryPhoto) -> Unit)? = libraryClient?.takeIf { sharing == FamilyPhotoSharing.Chosen }?.let { client ->
        { photo -> client.removeFamilyLibraryPhoto(photo.id); vm.familyLibrary?.sync(); read() }
    }
    opened?.let { (id, photos) -> FamilyPhotosSheet(source, "Shared in $familyName", photos, id, remove) { opened = null } }
}

/** The open Family's client for the person's own sharing: every read and write names that Family (`Impo-Owner`). */
@Composable private fun rememberFamilyLibraryClient(vm: AppViewModel, state: AppState): ImpoClient? {
    val account = state.account; val familyId = state.family?.id
    return remember(account?.requestScope, account?.baseUrl, familyId) {
        if (account == null || familyId == null) null else runCatching { ApiTransport.client(account.baseUrl, vm.auth.tokenProvider(account), owner = familyId) }.getOrNull()
    }
}

/** Whose chosen photos wait on this phone: the account (server and person); the Family names its queue. */
private fun accountScope(state: AppState): String? = state.account?.let { photoScope(it.baseUrl, it.development, it.id) }

private tailrec fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }

/**
 * Keeps the Family's copy of the person's photos current while Impo is open (iOS InstantApp's sharing task): chosen
 * photos upload, a range follows the library, whichever page shows. The signed-in app calls it once; it does nothing in
 * a build without the photo library.
 */
@Composable internal fun FamilyLibrarySharing(vm: AppViewModel, state: AppState) {
    val sharer = vm.familyLibrary ?: return
    val context = LocalContext.current
    // Foreground is the activity's, not a tab's or a screen's.
    val lifecycle = (context.activity() as? ComponentActivity)?.lifecycle ?: LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val range = FamilyPhotoSharing.of(state.family?.photoSharing)
    val familyId = state.family?.id?.takeIf { state.familyVisible && range != FamilyPhotoSharing.Off }
    val client = rememberFamilyLibraryClient(vm, state)
    val account = accountScope(state)
    LaunchedEffect(client, account, familyId, range, foreground) { sharer.use(if (familyId != null && foreground) client else null, account, familyId) }
    DisposableEffect(sharer) { onDispose { sharer.use(null, null, null) } }
}

/** How a pick changes chosen photos: they start, more are added, they are chosen again, or a range turns into them. */
private enum class FamilyPick { Start, Add, Replace, Switch }

/**
 * The person's own choice, laid out like starting Photo Recap (iOS FamilyPhotosPage): off, Choose photos first, then "or
 * share automatically" with how far back, what the Family will see, and what Android asks; once on, the progress, the
 * choice and Stop sharing. Android's picker cannot open with the shared photos selected, so chosen photos get "Add
 * photos" and "Choose again" (as Photo Recap), and Remove on the photo sheet.
 */
@Composable private fun OwnSharingCard(vm: AppViewModel, state: AppState, sharer: FamilyLibrarySharer, client: ImpoClient?, familyName: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shown by sharer.state.collectAsState()
    val current = FamilyPhotoSharing.of(state.family?.photoSharing)
    val familyId = state.family?.id
    val account = accountScope(state)
    /** What to share, while sharing is off: chosen photos unless the person picks a range. */
    var choice by remember { mutableStateOf(FamilyPhotoSharing.Chosen) }
    var busy by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    var askedHere by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var pickNote by remember { mutableStateOf<String?>(null) }
    var confirmStop by remember { mutableStateOf(false) }
    /** A range picked while chosen photos are shared: it shares many more photos, so it asks first. */
    var confirmRange by remember { mutableStateOf<FamilyPhotoSharing?>(null) }
    var picking by remember { mutableStateOf<FamilyPick?>(null) }

    /** Photos access first (the picker shows every photo, but Impo reads the picked ones through MediaStore), with the photos' location. */
    suspend fun allowed(): Boolean {
        if (!PhotoAccess.of(context).canRead) { askedHere = true; PhotoPermissions.requester.request(MediaStoreLibrarySource.requiredPermissions()) }
        else if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED)
            PhotoPermissions.requester.request(arrayOf(Manifest.permission.ACCESS_MEDIA_LOCATION))
        denied = !PhotoAccess.of(context).canRead
        return !denied
    }
    /** Not asked here yet: ask; refused: only Settings can change it. */
    suspend fun allow() {
        if (!askedHere || PhotoAccess.of(context).canRead) { askedHere = true; PhotoPermissions.requester.request(MediaStoreLibrarySource.requiredPermissions()) }
        else openAppSettings(context)
        denied = !PhotoAccess.of(context).canRead
        if (!denied) sharer.sync()
    }
    suspend fun share(range: FamilyPhotoSharing) {
        busy = true
        try { if (allowed()) failed = !vm.setFamilyPhotoSharing(range) } finally { busy = false }
    }
    /**
     * The picker's answer. Off: the picked photos are queued, then chosen photos turn on and the sharer uploads them. On:
     * the new ones are queued (Choose again also removes the others); from a range, what is shared stays and the picked
     * ones join, as iOS opens its picker with everything shared selected. Cancel answers nothing and changes nothing.
     */
    suspend fun chose(mode: FamilyPick, uris: List<Uri>) {
        val client = client ?: return; val account = account ?: return; val familyId = familyId ?: return
        busy = true
        try {
            val mapped = uris.mapNotNull { PhotoAssets.assetId(context, it) }.distinct()
            val readable = FamilyLibrarySharer.readable(context, mapped, photosOnly = true)
            val picked = mapped.filter { it in readable }
            pickNote = FamilyPhotoSharingText.skipped(uris.size, picked.size)
            if (picked.isEmpty()) return
            when (mode) {
                FamilyPick.Start -> {
                    sharer.queueFirst(picked, account, familyId)
                    failed = !vm.setFamilyPhotoSharing(FamilyPhotoSharing.Chosen)
                    if (failed) sharer.queueFirst(emptyList(), account, familyId)
                }
                FamilyPick.Switch -> {
                    if (!vm.setFamilyPhotoSharing(FamilyPhotoSharing.Chosen)) { failed = true; return }
                    sharer.choose(picked, replace = false, client, account, familyId); failed = false
                }
                FamilyPick.Add, FamilyPick.Replace -> { sharer.choose(picked, replace = mode == FamilyPick.Replace, client, account, familyId); failed = false }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        finally { busy = false }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        val mode = picking ?: return@rememberLauncherForActivityResult
        picking = null
        if (uris.isNotEmpty()) scope.launch { chose(mode, uris) }
    }
    fun pick(mode: FamilyPick) {
        scope.launch {
            if (!allowed()) return@launch
            picking = mode
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }
    /** The choice while sharing: chosen photos open the picker first; a range after chosen photos asks first. */
    fun select(range: FamilyPhotoSharing) {
        if (range == current) return
        if (range == FamilyPhotoSharing.Chosen) pick(FamilyPick.Switch)
        else if (current == FamilyPhotoSharing.Chosen) confirmRange = range
        else scope.launch { share(range) }
    }

    PaperCard(Modifier.testTag("family.photos.sharing")) {
        if (current == FamilyPhotoSharing.Off) {
            Text("Share your photos with $familyName", style = MaterialTheme.typography.headlineMedium, color = Ink)
            Text(FamilyPhotoSharingText.intro(familyName), style = MaterialTheme.typography.bodyMedium, color = Muted)
            Text("Which photos", style = MaterialTheme.typography.titleSmall, color = Ink)
            SharingChoices(choice, enabled = !busy, onSelect = { choice = it }, chosenLine = null, onPick = null)
            UploadNote(familyName, chosen = choice == FamilyPhotoSharing.Chosen)
            SharingMeta(FamilyPhotoSharingText.access(choice == FamilyPhotoSharing.Chosen))
            pickNote?.let { SharingMeta(it) }
            PrimaryCapsule(if (busy) "Starting…" else if (choice == FamilyPhotoSharing.Chosen) "Choose photos" else "Share photos", {
                if (choice == FamilyPhotoSharing.Chosen) pick(FamilyPick.Start) else scope.launch { share(choice) }
            }, Modifier.testTag("family.photos.share"), enabled = !busy)
        } else {
            Text("Shared with $familyName", style = MaterialTheme.typography.headlineMedium, color = Ink)
            FamilyPhotoSharingText.statusLine(shown.status, shown.limited, chosen = current == FamilyPhotoSharing.Chosen)?.let {
                Text(it, Modifier.testTag("family.photos.status"), style = MaterialTheme.typography.bodyMedium, color = Ink)
            }
        }
        if (denied || (current != FamilyPhotoSharing.Off && shown.status == FamilyLibraryStatus.NeedsAccess)) Row(verticalAlignment = Alignment.CenterVertically) {
            SharingMeta("Impo can't see your photos.", Modifier.weight(1f))
            TextButton({ scope.launch { allow() } }, Modifier.testTag("family.photos.access")) { Text(if (askedHere && denied) "Settings" else "Allow") }
        }
        if (current != FamilyPhotoSharing.Off) {
            // Chosen photos outside a limited access: they wait until the person lets Impo read them.
            if (current == FamilyPhotoSharing.Chosen && shown.unreadable > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                SharingMeta(FamilyPhotoSharingText.unreadable(shown.unreadable), Modifier.weight(1f))
                TextButton({ scope.launch { PhotoPermissions.requester.request(MediaStoreLibrarySource.requiredPermissions()); sharer.sync() } },
                    Modifier.testTag("family.photos.unreadable")) { Text("Allow") }
            }
            Text("Which photos", style = MaterialTheme.typography.titleSmall, color = Ink)
            SharingChoices(current, enabled = !busy, onSelect = ::select,
                chosenLine = if (current == FamilyPhotoSharing.Chosen) FamilyPhotoSharingText.chosenLine(shown.status) else null,
                onPick = if (current == FamilyPhotoSharing.Chosen) ::pick else null, familyName = familyName)
            UploadNote(familyName, chosen = current == FamilyPhotoSharing.Chosen)
            pickNote?.let { SharingMeta(it) }
        }
        if (failed) SharingMeta("Couldn't change your photos. Check the connection and try again.", Modifier.testTag("family.photos.failed"))
        if (current != FamilyPhotoSharing.Off) TextButton({ confirmStop = true }, Modifier.testTag("family.photos.stop"), enabled = !busy) {
            Text("Stop sharing", color = LocalImpoColors.current.destructive)
        }
    }

    if (confirmStop) AlertDialog(onDismissRequest = { confirmStop = false }, title = { Text("Stop sharing your photos?") },
        text = { Text(FamilyPhotoSharingText.stopMessage(familyName)) },
        confirmButton = { TextButton({
            confirmStop = false
            scope.launch { busy = true; try { failed = !vm.setFamilyPhotoSharing(FamilyPhotoSharing.Off) } finally { busy = false } }
        }) { Text("Stop sharing", color = LocalImpoColors.current.destructive) } },
        dismissButton = { TextButton({ confirmStop = false }) { Text("Cancel") } })
    confirmRange?.let { range ->
        AlertDialog(onDismissRequest = { confirmRange = null }, title = { Text("Share photos automatically?") },
            text = { Text(FamilyPhotoSharingText.automaticWarning(range, familyName)) },
            confirmButton = { TextButton({ confirmRange = null; scope.launch { share(range) } }) { Text(FamilyPhotoSharingText.automaticAction(range)) } },
            dismissButton = { TextButton({ confirmRange = null }) { Text("Cancel") } })
    }
}

/**
 * Which photos (iOS PhotoChoicePicker): only the ones the person picks (fixed: it changes only when they add, choose
 * again or remove), or how far back and then every new photo.
 */
@Composable private fun SharingChoices(selection: FamilyPhotoSharing, enabled: Boolean, onSelect: (FamilyPhotoSharing) -> Unit, chosenLine: String?,
    onPick: ((FamilyPick) -> Unit)?, familyName: String = "") {
    val chosen = selection == FamilyPhotoSharing.Chosen
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SharingChoice(chosen, "Choose photos", FamilyPhotoSharingText.INTRO_CHOSEN, "family.photos.range.chosen", enabled) { onSelect(FamilyPhotoSharing.Chosen) }
        if (chosen && (chosenLine != null || onPick != null)) Column(Modifier.padding(start = 30.dp)) {
            chosenLine?.let { Text(it, Modifier.testTag("family.photos.range.count"), style = MaterialTheme.typography.labelMedium, color = Ink) }
            if (onPick != null) {
                Row {
                    TextButton({ onPick(FamilyPick.Add) }, Modifier.testTag("family.photos.range.add"), enabled = enabled) { Text("Add photos") }
                    TextButton({ onPick(FamilyPick.Replace) }, Modifier.testTag("family.photos.range.change"), enabled = enabled) { Text("Choose again") }
                }
                SharingMeta("Choose again shares only the photos you pick then; the others are removed from $familyName.")
            }
        }
        SharingChoice(!chosen, "Or share automatically", null, "family.photos.range.automatic", enabled) { if (chosen) onSelect(FamilyPhotoSharing.Recent) }
        Column(Modifier.padding(start = 30.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // No chip is selected while chosen photos are: a tap on one switches to it.
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(FamilyPhotoSharing.Recent to "3 months", FamilyPhotoSharing.Year to "1 year", FamilyPhotoSharing.All to "All photos").forEach { (range, label) ->
                    FilterChip(selection == range, { onSelect(range) }, { Text(label) }, Modifier.testTag("family.photos.range.${range.raw}"), enabled = enabled)
                }
            }
            if (!chosen) SharingMeta(FamilyPhotoSharingText.rangeDetail(selection))
        }
    }
}

@Composable private fun SharingChoice(selected: Boolean, title: String, detail: String?, tag: String, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick).semantics { this.selected = selected }.testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RadioButton(selected, onClick, Modifier.size(22.dp), enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Ink)
            detail?.let { SharingMeta(it) }
        }
    }
}

/** What leaves the phone and who sees it, stated before anything is uploaded. */
@Composable private fun UploadNote(familyName: String, chosen: Boolean) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Sage).padding(12.dp).testTag("family.photos.upload"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(ImpoIcons.Share, null, Modifier.size(18.dp).padding(top = 2.dp), tint = Forest)
        Text(FamilyPhotoSharingText.upload(familyName, chosen), style = MaterialTheme.typography.bodySmall, color = Ink)
    }
}

@Composable private fun SharingMeta(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.labelMedium, color = Muted)

private fun openAppSettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/**
 * A build that reads no photo library (Google Play, whose policy allows a chat app only the Photo Picker; Android 9):
 * where sharing one's own photos is, or the choice the person made on another phone (`photoSharing`).
 */
@Composable private fun ElsewhereCard(familyName: String, range: FamilyPhotoSharing) {
    val apk = BuildConfig.DISTRIBUTION == "apk"
    PaperCard(Modifier.testTag("family.photos.upload")) {
        val sharing = range != FamilyPhotoSharing.Off
        Text(if (sharing) "Shared with $familyName" else "Share your photos with $familyName", style = MaterialTheme.typography.headlineMedium, color = Ink)
        Text(if (sharing) FamilyPhotoSharingText.elsewhere(range, apk) else FamilyPhotoSharingText.intro(familyName), style = MaterialTheme.typography.bodyMedium, color = Muted)
        if (!sharing) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Sage).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(ImpoIcons.Smartphone, null, Modifier.size(18.dp).padding(top = 2.dp), tint = Forest)
            Text(FamilyPhotoSharingText.elsewhere(FamilyPhotoSharing.Off, apk), style = MaterialTheme.typography.bodySmall, color = Ink)
        }
    }
}

@Composable private fun PersonChip(title: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    Box(Modifier.heightIn(min = 36.dp).clip(CircleShape).background(if (selected) colors.forest else colors.sage)
        .clickable(role = Role.Button, onClick = onClick).semantics { this.selected = selected }.padding(horizontal = 12.dp).testTag("family.photos.person"),
        contentAlignment = Alignment.Center) {
        Text(title, style = MaterialTheme.typography.bodySmall, color = if (selected) colors.onForest else colors.ink, maxLines = 1)
    }
}

/** A Family photo's thumbnail, read with the viewer's own access and kept in memory while the app runs (iOS FamilyThumbnail). */
@Composable internal fun FamilyThumbnail(source: FamilyPlacesSource?, image: FamilyLibraryImage, maximumPixels: Int, modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop) {
    val bitmap by produceState<Bitmap?>(null, source?.scope, image.fileId, maximumPixels) {
        val current = source ?: return@produceState
        value = try { FamilyPlaces.thumbnail(current, image.fileId, maximumPixels) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
    Box(modifier.background(Sage), contentAlignment = Alignment.Center) {
        val current = bitmap
        if (current != null) Image(current.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = contentScale)
        else Icon(ImpoIcons.Image, null, Modifier.size(20.dp), tint = Muted.copy(alpha = .5f))
    }
}

/** A photo standing on the map above its place: its thumbnail framed in white. */
@Composable private fun PhotoPin(source: FamilyPlacesSource?, photo: FamilyLibraryPhoto, modifier: Modifier, onClick: () -> Unit) {
    FamilyThumbnail(source, photo.thumbnail, 160, modifier.size(44.dp).shadow(2.dp, RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))
        .border(2.dp, Color.White, RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = FamilyPhotoText.caption(photo) })
}

/** Where photos were taken; each photo stands above its point, so the view leaves room above the northernmost one. */
private fun photosBounds(photos: List<FamilyLibraryPhoto>): FamilyMapBounds? {
    val fit = FamilyGeo.fit(photos.mapNotNull { photo -> photo.latitude?.let { latitude -> photo.longitude?.let { latitude to it } } }, leastMetres = 1500.0) ?: return null
    val height = fit.north - fit.south; val width = fit.east - fit.west
    return FamilyMapBounds((fit.south - height * .05).coerceAtLeast(-85.0), fit.west - width * .1, (fit.north + height * .4).coerceAtMost(85.0), fit.east + width * .1)
}

@Composable private fun PhotosStaticMap(source: FamilyPlacesSource?, photos: List<FamilyLibraryPhoto>, modifier: Modifier, onSelect: (String) -> Unit) {
    val bounds = remember(photos) { photosBounds(photos) } ?: return
    FamilyStaticMap(bounds, modifier, padding = 8.dp) { project ->
        photos.forEach { photo ->
            val latitude = photo.latitude ?: return@forEach; val longitude = photo.longitude ?: return@forEach
            key(photo.id) { PhotoPin(source, photo, Modifier.atPoint(project(latitude, longitude))) { onSelect(photo.id) } }
        }
    }
}

/**
 * A Family photo link drawn as the photos (contracts/reply-parts.md, Family photo links; iOS FamilyPhotosCard): a row
 * of thumbnails under the link's label; tapping one opens them large with a map of where they were taken.
 */
@Composable internal fun FamilyPhotosCard(label: String, link: FamilyPhotosLink) {
    val (load, source) = rememberPlacesLoad(link) { places ->
        // In the order the answer named them.
        val found = places.libraryPhotos(link.ids).associateBy { it.id }
        link.ids.mapNotNull { found[it] }
    }
    var opened by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("reply.photos"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium, color = Ink)
        when (load) {
            PlacesLoad.Loading -> Box(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(14.dp)).background(Sage), contentAlignment = Alignment.Center) {
                ImpoLoadingIndicator(Modifier.size(24.dp), "Loading photos")
            }
            PlacesLoad.Failed -> PlacesNote("Couldn't load these photos.")
            is PlacesLoad.Loaded -> if (load.value.isEmpty()) PlacesNote("These photos are no longer shared.") else {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    load.value.forEach { photo ->
                        FamilyThumbnail(source, photo.thumbnail, 320, Modifier.size(96.dp).clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { opened = photo.id }.semantics { contentDescription = FamilyPhotoText.caption(photo) }
                            .testTag("reply.photos.photo"))
                    }
                }
                Text(FamilyPhotoText.summary(load.value), style = MaterialTheme.typography.labelMedium, color = Muted)
            }
        }
    }
    val photos = (load as? PlacesLoad.Loaded)?.value
    opened?.let { id -> if (photos != null) FamilyPhotosSheet(source, label, photos, id, remove = null) { opened = null } }
}

/**
 * The photos large (iOS FamilyPhotosSheet): a map of where they were taken (when any has a place) and each photo with
 * who, when and where. Tapping a photo on the map scrolls to it. With [remove], the person's own photos have Remove;
 * a removed photo leaves the list at once.
 */
@Composable private fun FamilyPhotosSheet(source: FamilyPlacesSource?, label: String, all: List<FamilyLibraryPhoto>, selected: String,
    remove: (suspend (FamilyLibraryPhoto) -> Unit)?, close: () -> Unit) {
    var removed by remember { mutableStateOf(emptySet<String>()) }
    var removing by remember { mutableStateOf<String?>(null) }
    var removeFailed by remember { mutableStateOf<String?>(null) }
    val photos = all.filter { it.id !in removed }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize().testTag("reply.photos.sheet"), color = Paper) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                PlacesHeader(ai.impo.client.FeatureNames.photoRecap, null, back = close)
                val list = rememberLazyListState(initialFirstVisibleItemIndex = photos.indexOfFirst { it.id == selected }.coerceAtLeast(0) + 1)
                val scope = rememberCoroutineScope()
                val located = remember(photos) { photos.filter { it.located }.take(MapLimit) }
                if (located.isNotEmpty()) {
                    val mapState = remember { FamilyMapState() }
                    LaunchedEffect(mapState, located) { photosBounds(located)?.let { mapState.show(it, animate = false) } }
                    FamilyLiveMap(mapState, Modifier.fillMaxWidth().height(260.dp)) {
                        located.forEach { photo ->
                            val latitude = photo.latitude ?: return@forEach; val longitude = photo.longitude ?: return@forEach
                            key(photo.id) {
                                PhotoPin(source, photo, Modifier.onMap(mapState, latitude, longitude)) {
                                    scope.launch { list.animateScrollToItem(photos.indexOf(photo) + 1) }
                                }
                            }
                        }
                    }
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    item(key = "label") { Text(label, style = MaterialTheme.typography.titleLarge, color = Ink) }
                    itemsIndexed(photos, key = { _, photo -> photo.id }) { _, photo ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FamilyThumbnail(source, photo.thumbnail, 1280, Modifier.fillMaxWidth()
                                .aspectRatio(photo.thumbnail.width.toFloat() / maxOf(1, photo.thumbnail.height)).clip(RoundedCornerShape(14.dp)), ContentScale.Fit)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(FamilyPhotoText.caption(photo), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Muted)
                                if (photo.person.self && remove != null) TextButton({
                                    scope.launch {
                                        removing = photo.id; removeFailed = null
                                        try { remove(photo); removed = removed + photo.id }
                                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                        catch (_: Exception) { removeFailed = photo.id }
                                        finally { removing = null }
                                    }
                                }, Modifier.semantics { contentDescription = "Remove from the group" }.testTag("family.photos.remove"), enabled = removing == null) {
                                    Text(if (removing == photo.id) "Removing…" else "Remove")
                                }
                            }
                            if (removeFailed == photo.id) Text("Couldn't remove this photo. Try again.", style = MaterialTheme.typography.labelMedium, color = Muted)
                        }
                    }
                }
            }
        }
    }
}
