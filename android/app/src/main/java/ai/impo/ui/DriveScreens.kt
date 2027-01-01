package ai.impo.ui

import ai.impo.FamilyText
import ai.impo.R
import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.client.ApiException
import ai.impo.client.DRIVE_RESOURCE
import ai.impo.client.DeliveredFile
import ai.impo.client.DriveDocumentKind
import ai.impo.client.isVideo
import ai.impo.data.FileStillRules
import ai.impo.client.DriveFilter
import ai.impo.client.DriveFileReference
import ai.impo.client.DriveFolderStep
import ai.impo.client.DriveItem
import ai.impo.client.DriveItemDetail
import ai.impo.client.DriveLink
import ai.impo.client.DriveListQuery
import ai.impo.client.DriveListing
import ai.impo.client.DriveSource
import ai.impo.client.DriveLocation
import ai.impo.client.DriveModel
import ai.impo.client.DrivePerson
import ai.impo.client.DriveRules
import ai.impo.client.DriveSkill
import ai.impo.client.DriveSkills
import ai.impo.client.DriveUndo
import ai.impo.client.DriveUploadFile
import ai.impo.client.DriveVersion
import ai.impo.client.DriveWriting
import ai.impo.client.ImpoClient
import ai.impo.client.MessageAuthor
import ai.impo.client.TaskActivityTime
import ai.impo.client.createDriveFolder
import ai.impo.client.driveItem
import ai.impo.client.driveItems
import ai.impo.client.familyInstant
import ai.impo.client.hideDriveItem
import ai.impo.client.moveDriveItem
import ai.impo.client.renameDriveItem
import ai.impo.client.restoreDriveVersion
import ai.impo.client.sendWaitsForConnection
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.DriveReveal
import ai.impo.data.DriveWritingSpace
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal const val DRIVE_SHOWN_CHARACTERS = 200_000

private const val DRIVE_PHOTO_PICKS = 20

private sealed interface DriveNaming {
    data object Folder : DriveNaming
    data object Document : DriveNaming
    data class Rename(val item: DriveItem) : DriveNaming
}

internal fun driveItemGone(error: Throwable): Boolean = (error as? ApiException)?.statusCode.let { it == 404 || it == 403 }

internal fun driveItemName(item: DriveItem): String = if (item.isChatFiles) appString(R.string.drive_chat_files) else item.name

internal fun driveStepName(step: DriveFolderStep): String = if (step.isChatFiles) appString(R.string.drive_chat_files) else step.name

internal fun driveTitle(inGroup: Boolean): String = appString(if (inGroup) R.string.drive_title_group else R.string.drive_title)

internal fun driveFilterLabel(filter: DriveFilter): String = when (filter) {
    DriveFilter.All -> appString(R.string.drive_filter_all)
    DriveFilter.Photos -> appString(R.string.drive_filter_photos)
    DriveFilter.Files -> appString(R.string.drive_filter_files)
    is DriveFilter.Person -> filter.name
}

internal fun drivePerson(author: MessageAuthor?, agent: String): String = when {
    author == null -> agent
    author.self -> appString(R.string.drive_me)
    author.isFormerMember -> FamilyText.formerMember
    else -> author.name
}

internal fun driveWhen(value: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String? =
    familyInstant(value)?.let { taskActivityLabel(TaskActivityTime.of(it, now, zone)) }

internal fun driveDetail(item: DriveItem, agent: String, time: String? = driveWhen(item.updatedAt)): String {
    if (item.isChatFiles) return appString(R.string.drive_everything_sent_in_chat)
    if (item.isFolder) {
        val count = item.childCount ?: 0
        return listOfNotNull(appQuantity(R.plurals.drive_items, count, count), time).joinToString(" · ")
    }
    val parts = mutableListOf(drivePerson(item.createdBy, agent))
    time?.let(parts::add)
    item.currentVersion?.let { parts += fileSizeLabel(it.sizeBytes) }
    item.versionCount?.takeIf { it > 1 }?.let { parts += appString(R.string.drive_version_lower, it) }
    return parts.joinToString(" · ")
}

internal fun driveVersionAuthor(version: DriveVersion, agent: String): String {
    val asked = version.requestedBy
    val who = when {
        version.impo && asked != null -> appString(R.string.drive_agent_for, agent, drivePerson(asked, agent))
        version.impo -> agent
        else -> drivePerson(version.author, agent)
    }
    return if (version.restoredFromVersionId == null) who else who + " · " + appString(R.string.drive_undid)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun DriveScreen(vm: AppViewModel, state: AppState, back: () -> Unit, openChat: () -> Unit, embeddedGo: ((String) -> Unit)? = null) {
    val scope = state.account?.contextScope
    val context = LocalContext.current
    val coroutines = rememberCoroutineScope()
    val model = remember(scope) { DriveModel() }
    val page by model.page.collectAsState()
    var folders by remember(scope) { mutableStateOf(listOf<DriveFolderStep>()) }
    var filter by remember(scope) { mutableStateOf<DriveFilter>(DriveFilter.All) }
    var naming by remember(scope) { mutableStateOf<DriveNaming?>(null) }
    var moving by remember(scope) { mutableStateOf<DriveItem?>(null) }
    var hiding by remember(scope) { mutableStateOf<DriveItem?>(null) }
    var versionsOf by remember(scope) { mutableStateOf<DriveItem?>(null) }
    var opened by remember(scope) { mutableStateOf<Pair<String, DriveItem?>?>(null) }
    var pendingEditing by remember(scope) { mutableStateOf<DriveEditing?>(null) }
    var discardingPending by remember(scope) { mutableStateOf<DriveWriting?>(null) }
    var newEditor by remember(scope) { mutableStateOf<DriveEditing?>(null) }
    var notice by remember(scope) { mutableStateOf<String?>(null) }
    var pulling by remember(scope) { mutableStateOf(false) }
    var skillsTab by remember(scope) { mutableStateOf(false) }
    var skillsFailed by remember(scope) { mutableStateOf(false) }
    var pullingSkills by remember(scope) { mutableStateOf(false) }
    var saveCopy by remember(scope) { mutableStateOf<Pair<DeliveredFile, File>?>(null) }
    var savingCopy by remember(scope) { mutableStateOf(false) }
    var highlighted by remember(scope) { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val opener = remember(scope) { DriveOpener() }
    val uploadJobs by vm.driveUploads.collectAsState()
    val location = DriveLocation(folders.lastOrNull()?.id, filter)
    val uploads = uploadJobs.filter { it.owner == scope && it.skill == skillsTab && (it.skill || it.parentId == location.parentId) }
    val agent = state.profile.agentName
    val download: suspend (DeliveredFile) -> File = { vm.downloadFile(it) }
    val writingSpace = state.account?.let { DriveWritingSpace.of(it) }
    val writings by vm.driveWriting.state.collectAsState()
    val saves by vm.driveWriting.saving.collectAsState()
    val spaceWritings = writingSpace?.let { writings[it] }.orEmpty().values.associateBy { it.itemId }
    val pendingDocuments = if (filter == DriveFilter.All || filter == DriveFilter.Files) spaceWritings.values.filter {
        it.parentId == location.parentId && it.hasLocalText && it.isNew && page.items.none { item -> item.id == it.itemId }
    }.sortedBy { it.name } else emptyList()
    fun status(itemId: String): String? = spaceWritings[itemId]?.let { it.rowWritingStatus(writingSpace != null && (writingSpace to it.key) in saves) }
    fun talk(item: DriveItem, toAgent: Boolean) {
        val owner = scope ?: return
        val writing = spaceWritings[item.id]
        val version = item.currentVersion?.id.takeUnless { writing?.hasLocalText == true }
        if (vm.discussDriveFile(owner, DriveFileReference(item.id, version, item.name), null, toAgent)) openChat()
    }
    val canComment = state.groupChat && !state.groupWaiting

    suspend fun refresh() {
        val source = vm.driveSource() ?: return
        model.refresh(source::fetch, source::keep)
    }
    suspend fun refreshSkills() {
        val owner = scope ?: return
        skillsFailed = !vm.refreshDriveSkills(owner)
    }
    fun goBack() {
        if (skillsTab || folders.isEmpty()) { back(); return }
        folders = folders.dropLast(1)
        filter = DriveFilter.All
        notice = null
        highlighted = null
    }
    suspend fun reveal(asked: DriveReveal) {
        skillsTab = false
        notice = null
        filter = DriveFilter.All
        val kept = DriveRules.kept(vm.state.value.drivePages, asked.itemId)
        highlighted = null
        if (asked.folder) kept?.takeIf { it.isFolder }?.let { folders = listOf(DriveFolderStep(it.id, it.name, it.system)) }
        else if (kept != null && kept.parentId == null) { folders = emptyList(); highlighted = kept.id }
        val source = vm.driveSource() ?: return
        try {
            val detail = asked.detail ?: source.client.driveItem(asked.itemId)
            if (!source.current()) return
            val item = detail.item
            if (asked.folder && item.isFolder) { folders = detail.path + DriveFolderStep(item.id, item.name, item.system); highlighted = null }
            else { folders = detail.path; highlighted = item.id }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (!source.current()) return
            highlighted = null
            val gone = driveItemGone(error)
            if (gone) folders = emptyList()
            notice = if (gone) appString(R.string.drive_file_gone) else DriveRules.failure(error, appString(R.string.drive_couldnt_load))
        }
    }
    fun change(work: suspend (ImpoClient) -> Unit) {
        val source = vm.driveSource() ?: return
        notice = null
        coroutines.launch {
            try { work(source.client) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (source.current()) notice = DriveRules.failure(error, appString(R.string.drive_save_failed)) }
            if (source.current()) vm.driveChanged()
        }
    }
    fun read(uris: List<Uri>, photos: Boolean, skill: Boolean = false) {
        val owner = scope ?: return
        if (uris.isEmpty()) return
        val parentId = folders.lastOrNull()?.id
        val appContext = context.applicationContext
        notice = null
        coroutines.launch {
            val files = mutableListOf<DriveUploadFile>()
            try {
                for (uri in uris) {
                    try {
                        val draft = readDraft(appContext, uri, photos)
                        if (skill && !draft.name.endsWith(".md", ignoreCase = true)) {
                            draft.prepared?.file?.delete()
                            notice = appString(R.string.drive_skills_choose_markdown)
                            continue
                        }
                        val type = if (skill) "text/markdown" else draft.type
                        files += DriveUploadFile(draft.name, type, draft.bytes, draft.prepared?.file)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { notice = (error as? IllegalArgumentException)?.message ?: appString(R.string.attachment_picker_couldnt_open_that_file_try) }
                }
                if (vm.state.value.account?.contextScope != owner) return@launch
                vm.uploadToDrive(files, parentId, skill)
                files.clear()
            } finally { files.forEach { it.source?.delete() } }
        }
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(DRIVE_PHOTO_PICKS)) { uris -> read(uris, photos = true) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> read(uris, photos = false) }
    val skillsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        read(uris, photos = false, skill = true)
    }
    val copyPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data?.takeIf { result.resultCode == android.app.Activity.RESULT_OK }
        val copy = saveCopy
        saveCopy = null
        if (uri != null && copy != null && vm.state.value.account?.contextScope == scope) coroutines.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri) ?: throw java.io.IOException()
                    output.use { stream -> copy.second.inputStream().use { it.copyTo(stream) } }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notice = appString(R.string.drive_download_failed, copy.first.name) }
        }
    }
    fun saveDownload(file: DeliveredFile) {
        if (savingCopy || saveCopy != null) return
        val source = vm.driveSource()?.takeIf { it.scope == scope } ?: return
        savingCopy = true
        notice = null
        coroutines.launch {
            try {
                val stored = download(file)
                if (!source.current()) return@launch
                saveCopy = file to stored
                copyPicker.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    type = file.mediaType.ifBlank { "application/octet-stream" }
                    putExtra(android.content.Intent.EXTRA_TITLE, file.name)
                })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                saveCopy = null
                if (source.current()) notice = appString(R.string.drive_download_failed, file.name)
            } finally { savingCopy = false }
        }
    }

    BackHandler(enabled = LocalTabVisible.current && (embeddedGo == null || folders.isNotEmpty() && !skillsTab)) { goBack() }
    DisposableEffect(vm, scope) { val release = vm.show(DRIVE_RESOURCE, load = false); onDispose { release() } }
    LaunchedEffect(scope, location) {
        model.show(location, vm.keptDrive(location.key))
        refresh()
    }
    LaunchedEffect(scope, skillsTab) { if (skillsTab) refreshSkills() }
    LaunchedEffect(scope) {
        vm.driveChanges.collect {
            if (skillsTab) refreshSkills()
            refresh()
        }
    }
    LaunchedEffect(scope) {
        vm.driveReveal.collect { asked ->
            if (asked == null) return@collect
            vm.driveReveal.value = null
            if (asked.scope == scope) reveal(asked)
        }
    }
    val shownAt = page.items.indexOfFirst { it.id == highlighted }
    val prefixRows = pendingDocuments.size + if (uploads.isNotEmpty()) 1 else 0
    LaunchedEffect(highlighted, shownAt, prefixRows, skillsTab) {
        if (shownAt >= 0 && !skillsTab) list.animateScrollToItem(shownAt + prefixRows)
    }
    LaunchedEffect(highlighted, shownAt >= 0, page.answered, page.nextCursor) {
        if (highlighted != null && shownAt < 0 && page.answered && page.nextCursor != null) vm.driveSource()?.let { model.loadMore(it::fetch) }
    }

    ImageViewerHost(scope) {
        val viewer = LocalImageViewer.current
        fun open(item: DriveItem) {
            notice = null
            if (item.isFolder) {
                folders = folders + DriveFolderStep(item.id, item.name, item.system)
                filter = DriveFilter.All
                highlighted = null
                return
            }
            val file = item.currentVersion?.deliveredFile ?: return
            if (DriveRules.documentKind(file) == DriveDocumentKind.Image || file.isVideo) opener.open(file, coroutines, download, DriveRules.photos(page.items), viewer)
            else opened = item.id to item
        }
        Column(Modifier.fillMaxSize().testTag("drive.page")) {
            val title = folders.lastOrNull()?.takeUnless { skillsTab }?.let(::driveStepName) ?: driveTitle(state.activeFamily != null)
            val newSkill = { if (scope != null && vm.draftNewSkill(scope)) openChat() }
            val atTop = folders.isEmpty() || skillsTab
            PageHeader(title, back = if (embeddedGo != null && atTop) null else ({ goBack() }), space = state.spaceName.takeIf { embeddedGo == null }) {
                if (skillsTab) DriveSkillsAddMenu(newSkill, { skillsPicker.launch(arrayOf("text/markdown", "text/plain", "application/octet-stream")) })
                else DriveAddMenu(
                    folder = { naming = DriveNaming.Folder },
                    document = { naming = DriveNaming.Document },
                    photos = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    files = { filePicker.launch(arrayOf("*/*")) },
                )
            }
            DriveTabs(skillsTab, state.activeFamily != null) {
                if (it != skillsTab) notice = null
                skillsTab = it
            }
            if (embeddedGo != null && folders.isEmpty() && !skillsTab && filter == DriveFilter.All) {
                val family = state.activeFamily != null
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    @Composable fun RowScope.shortcut(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, route: String) {
                        TextButton({ embeddedGo(route) }, Modifier.weight(1f).heightIn(min = 44.dp).testTag("drive."+route)) {
                            Icon(icon, null, Modifier.size(18.dp), tint = Forest)
                            Spacer(Modifier.width(6.dp))
                            Text(title, style = MaterialTheme.typography.labelLarge, color = Forest, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    shortcut(stringResource(R.string.circle_photos), ImpoIcons.Image, if (family) "family-photos" else "my-photos")
                    if (family) shortcut(stringResource(R.string.circle_links), ImpoIcons.Link2, "shared-links")
                }
            }
            val skills = state.driveSkills
            if (!skillsTab) DriveChips(filter, state.activeFamily != null, DriveRules.people(driveMembers(state), page.items)) { filter = it }
            (notice ?: opener.error)?.let { message ->
                Text(message, Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 8.dp).testTag("drive.notice"),
                    style = MaterialTheme.typography.labelMedium, color = Muted)
            }
            if (skillsTab) {
                val listed = skills?.skills.orEmpty()
                DriveSkillsContent(skills, skillsFailed, pullingSkills, Modifier.weight(1f), uploadRows = { DriveUploadRows(vm, uploads) }, newSkill = newSkill, refresh = {
                    pullingSkills = true
                    coroutines.launch { try { refreshSkills() } finally { pullingSkills = false } }
                }) { index, skill ->
                    val item = skill.item
                    DriveRow(item, agent, opener.opening, false, driveRowShape(index, listed.size), index < listed.lastIndex, download,
                        open = { notice = null; opened = item.id to item }, versions = { versionsOf = item }, rename = { naming = DriveNaming.Rename(item) },
                        move = { moving = item }, hide = { hiding = item }, skill = skill,
                        showInFiles = { vm.revealInDrive(item.id, folder = false) },
                        downloadCopy = item.skillFile()?.let { file -> { saveDownload(file) } },
                        writingStatus = status(item.id), ask = { talk(item, true) }, comment = if (canComment) ({ talk(item, false) }) else null)
                }
                return@Column
            }
            if (page.items.isEmpty() && pendingDocuments.isEmpty() && uploads.isEmpty()) {
                Column(Modifier.fillMaxWidth().weight(1f).padding(24.dp).testTag("drive.empty"), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                    when {
                        page.failed -> {
                            Text(stringResource(R.string.drive_couldnt_load), style = MaterialTheme.typography.bodyLarge, color = Ink)
                            SecondaryCapsule(stringResource(R.string.common_try_again), { coroutines.launch { refresh() } }, fill = false)
                        }
                        !page.answered -> ImpoLoadingIndicator(Modifier.size(28.dp))
                        else -> {
                            Icon(ImpoIcons.Folder, null, Modifier.size(32.dp), tint = Muted)
                            Text(stringResource(R.string.drive_nothing_here_yet), style = MaterialTheme.typography.titleMedium, color = Ink)
                            if (folders.isEmpty() && filter == DriveFilter.All) Text(stringResource(R.string.drive_chat_files_show_up_here),
                                style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center)
                        }
                    }
                }
            } else {
                PullToRefreshBox(isRefreshing = pulling, onRefresh = { pulling = true; coroutines.launch { try { refresh() } finally { pulling = false } } },
                    modifier = Modifier.weight(1f)) {
                    val items = page.items
                    LazyColumn(Modifier.fillMaxSize().frostedScrollEdges(), state = list, contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 32.dp)) {
                        if (uploads.isNotEmpty()) item(key = "uploading") { DriveUploadRows(vm, uploads) }
                        items(pendingDocuments, key = { "local:${it.key}" }) { entry ->
                            DrivePendingRow(entry.name, status(entry.itemId), edit = {
                                pendingEditing = DriveEditing(entry, entry.draft ?: entry.unsaved ?: "", null, entry.draft != null || entry.refusal != null)
                            }, discard = { discardingPending = entry })
                        }
                        itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                            DriveRow(item, agent, opener.opening, item.id == highlighted, driveRowShape(index, items.size), index < items.lastIndex, download,
                                open = { open(item) }, versions = { versionsOf = item }, rename = { naming = DriveNaming.Rename(item) },
                                move = { moving = item }, hide = { hiding = item },
                                showInFiles = if (filter == DriveFilter.All || item.isFolder) null else ({ vm.revealInDrive(item.id, folder = false) }),
                                downloadCopy = item.currentVersion?.deliveredFile?.let { file -> { saveDownload(file) } },
                                writingStatus = status(item.id), ask = if (!item.isFolder) ({ talk(item, true) }) else null,
                                comment = if (!item.isFolder && canComment) ({ talk(item, false) }) else null)
                        }
                        page.nextCursor?.let { cursor ->
                            item(key = "more") {
                                Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                                    if (page.loadingMore) ImpoLoadingIndicator(Modifier.size(22.dp))
                                    else TextButton({ coroutines.launch { vm.driveSource()?.let { model.loadMore(it::fetch) } } }) {
                                        Text(stringResource(R.string.parity_load_more))
                                    }
                                }
                                LaunchedEffect(cursor, page.answered) { vm.driveSource()?.let { model.loadMore(it::fetch) } }
                            }
                        }
                    }
                }
            }
        }
        versionsOf?.let { item -> DriveVersionsSheet(vm, item, agent, close = { versionsOf = null }, changed = vm::driveChanged) }
        pendingEditing?.let { editing ->
            if (writingSpace != null) DriveWritingEditor(vm, writingSpace, editing, null, canComment, agent, close = { pendingEditing = null })
        }
        discardingPending?.let { writing ->
            AlertDialog(onDismissRequest = { discardingPending = null }, title = { Text(stringResource(R.string.cowrite_discard_text)) },
                confirmButton = { TextButton({
                    discardingPending = null
                    if (writingSpace != null && runCatching { vm.driveWriting.put(writingSpace, writing.discard()) }.isSuccess) vm.resumeDriveWriting()
                }) { Text(stringResource(R.string.cowrite_discard)) } },
                dismissButton = { TextButton({ discardingPending = null }) { Text(stringResource(R.string.common_cancel)) } })
        }
        opened?.let { (id, item) ->
            if (scope != null) androidx.compose.runtime.key(id) {
                DriveItemViewer(vm, id, item, item?.name.orEmpty(), scope, openChat, close = { opened = null },
                    openFolder = { vm.revealInDrive(it, folder = true) })
            }
        }
    }

    naming?.let { choice ->
        val folder = choice is DriveNaming.Folder
        DriveNameDialog(
            title = stringResource(when (choice) {
                DriveNaming.Folder -> R.string.drive_new_folder
                DriveNaming.Document -> R.string.cowrite_new_document
                is DriveNaming.Rename -> R.string.drive_rename
            }),
            confirm = stringResource(if (folder || choice == DriveNaming.Document) R.string.drive_create else R.string.common_save),
            initial = (choice as? DriveNaming.Rename)?.item?.name.orEmpty(),
            dismiss = { naming = null },
            validate = if (choice == DriveNaming.Document) ::driveDocumentName else DriveRules::validName,
        ) { name ->
            naming = null
            val parentId = folders.lastOrNull()?.id
            when (choice) {
                DriveNaming.Folder -> change { it.createDriveFolder(UUID.randomUUID().toString(), name, parentId) }
                DriveNaming.Document -> newEditor = DriveEditing(DriveWriting(DriveWriting.newId(), name, parentId), "", null)
                is DriveNaming.Rename -> change { it.renameDriveItem(choice.item.id, name) }
            }
        }
    }
    hiding?.let { item ->
        AlertDialog(onDismissRequest = { hiding = null }, title = { Text(stringResource(R.string.drive_hide_title, driveItemName(item))) },
            text = { Text(stringResource(R.string.drive_hide_body)) },
            confirmButton = { TextButton({ hiding = null; change { it.hideDriveItem(item.id) } }, Modifier.testTag("drive.hide.confirm")) {
                Text(stringResource(R.string.drive_hide), color = LocalImpoColors.current.destructive)
            } },
            dismissButton = { TextButton({ hiding = null }) { Text(stringResource(R.string.common_cancel)) } })
    }
    moving?.let { item -> DriveMoveSheet(vm, item, state.activeFamily != null, close = { moving = null }) }
    newEditor?.let { editing ->
        if (writingSpace != null) DriveWritingEditor(vm, writingSpace, editing, null, canComment, agent, close = { newEditor = null })
    }
}

private fun DriveItem.skillFile() = currentVersion?.deliveredFile?.copy(name = name, mediaType = "text/markdown")

@Composable private fun DriveTabs(skills: Boolean, inGroup: Boolean, select: (Boolean) -> Unit) {
    val tabs = listOf("files" to driveTitle(inGroup), "skills" to stringResource(R.string.drive_skills))
    SegmentedControl(tabs, if (skills) "skills" else "files", Modifier.padding(horizontal = 18.dp, vertical = 4.dp), tag = { "drive.tab.$it" }) {
        select(it == "skills")
    }
}

@Composable private fun DriveSkillsAddMenu(newSkill: () -> Unit, upload: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        GlassCircleButton(ImpoIcons.Plus, stringResource(R.string.drive_skills_new), { menu = true }, Modifier.testTag("drive.skills.add"))
        DropdownMenu(menu, { menu = false }, containerColor = Paper) {
            DriveMenuItem(stringResource(R.string.drive_skills_new), ImpoIcons.SquarePen, "drive.skills.new") { menu = false; newSkill() }
            DriveMenuItem(stringResource(R.string.drive_skills_upload), ImpoIcons.Upload, "drive.skills.upload") { menu = false; upload() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun DriveSkillsContent(skills: DriveSkills?, failed: Boolean, pulling: Boolean, modifier: Modifier,
    uploadRows: @Composable () -> Unit, newSkill: () -> Unit, refresh: () -> Unit, row: @Composable (Int, DriveSkill) -> Unit) {
    PullToRefreshBox(isRefreshing = pulling, onRefresh = refresh, modifier = modifier.testTag("drive.skills")) {
        val listed = skills?.skills.orEmpty()
        LazyColumn(Modifier.fillMaxSize().frostedScrollEdges(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 32.dp)) {
            item(key = "uploading") { uploadRows() }
            if (listed.isEmpty()) item(key = "empty") {
                Column(Modifier.fillParentMaxHeight(.85f).fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                    when {
                        skills != null -> {
                            Icon(ImpoIcons.FileCode, null, Modifier.size(32.dp), tint = Muted)
                            Text(stringResource(R.string.drive_skills_empty), style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center)
                            SecondaryCapsule(stringResource(R.string.drive_skills_new), newSkill, Modifier.testTag("drive.skills.empty.new"), fill = false)
                        }
                        failed -> {
                            Text(stringResource(R.string.drive_skills_load_failed), style = MaterialTheme.typography.bodyLarge, color = Ink)
                            SecondaryCapsule(stringResource(R.string.common_try_again), refresh, fill = false)
                        }
                        else -> ImpoLoadingIndicator(Modifier.size(28.dp))
                    }
                }
            }
            itemsIndexed(listed, key = { _, skill -> skill.item.id }) { index, skill -> row(index, skill) }
        }
    }
}

@Composable private fun DriveUploadRows(vm: AppViewModel, jobs: List<ai.impo.data.DriveUploadJob>) {
    if (jobs.any { it.busy }) DriveUploading()
    jobs.filterNot { it.busy }.forEach { job ->
        Column(Modifier.fillMaxWidth().padding(12.dp).testTag("drive.upload.failed"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(job.file.name, style = MaterialTheme.typography.titleMedium, color = Ink)
            Text(stringResource(R.string.drive_upload_failed), style = MaterialTheme.typography.labelMedium, color = LocalImpoColors.current.destructive)
            Row {
                TextButton({ vm.retryDriveUpload(job.id) }) { Text(stringResource(R.string.common_retry)) }
                TextButton({ vm.dismissDriveUpload(job.id) }) { Text(stringResource(R.string.common_remove)) }
            }
        }
    }
}

@Composable private fun DriveUploading() {
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ImpoLoadingIndicator(Modifier.size(18.dp), stringResource(R.string.common_uploading))
        Text(stringResource(R.string.common_uploading), style = MaterialTheme.typography.bodyMedium, color = Muted)
    }
}

private fun driveMembers(state: AppState) = state.familyMembers.filter { !it.isPending }.mapNotNull { it.person }

private fun driveRowShape(index: Int, count: Int): Shape {
    val top = if (index == 0) 22.dp else 0.dp
    val bottom = if (index == count - 1) 22.dp else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable private fun DriveAddMenu(folder: () -> Unit, document: () -> Unit, photos: () -> Unit, files: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        GlassCircleButton(ImpoIcons.Plus, stringResource(R.string.drive_add), { open = true }, Modifier.testTag("drive.add"))
        DropdownMenu(open, { open = false }, containerColor = Paper) {
            DriveMenuItem(stringResource(R.string.cowrite_new_document), ImpoIcons.SquarePen, "drive.add.document") { open = false; document() }
            DriveMenuItem(stringResource(R.string.drive_new_folder), ImpoIcons.Folder, "drive.add.folder") { open = false; folder() }
            DriveMenuItem(stringResource(R.string.drive_upload_photos), ImpoIcons.Image, "drive.add.photos") { open = false; photos() }
            DriveMenuItem(stringResource(R.string.drive_upload_files), ImpoIcons.Upload, "drive.add.files") { open = false; files() }
        }
    }
}

@Composable private fun DrivePendingRow(name: String, status: String?, edit: () -> Unit, discard: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = edit).semantics(mergeDescendants = true) {}
            .testTag("drive.file.pending").padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FileTypeTile(name, "text/markdown")
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(status.orEmpty(), style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            IconButton({ menu = true }, Modifier.size(44.dp).testTag("drive.pending.menu")) {
                Icon(ImpoIcons.Ellipsis, stringResource(R.string.drive_more_actions, name), Modifier.size(18.dp), tint = LocalImpoColors.current.icon)
            }
            DropdownMenu(menu, { menu = false }, containerColor = Paper) {
                DriveMenuItem(stringResource(R.string.cowrite_discard), ImpoIcons.Trash2, "drive.pending.discard", destructive = true) { menu = false; discard() }
            }
        }
    }
}

@Composable internal fun DriveMenuItem(label: String, icon: ImageVector, tag: String, destructive: Boolean = false, onClick: () -> Unit) {
    val color = if (destructive) LocalImpoColors.current.destructive else Ink
    DropdownMenuItem(text = { Text(label, color = color) }, onClick = onClick, leadingIcon = { Icon(icon, null, Modifier.size(20.dp), tint = color) },
        modifier = Modifier.testTag(tag))
}

@Composable private fun DriveChips(filter: DriveFilter, family: Boolean, people: List<DrivePerson>, choose: (DriveFilter) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(DriveFilter.All, DriveFilter.Photos, DriveFilter.Files).forEach { option ->
            ChoiceChip(driveFilterLabel(option), filter == option, Modifier.testTag("drive.filter.${option.key}")) { choose(option) }
        }
        if (family) DrivePersonChip(filter as? DriveFilter.Person, people, choose)
    }
}

@Composable private fun DrivePersonChip(selected: DriveFilter.Person?, people: List<DrivePerson>, choose: (DriveFilter) -> Unit) {
    val colors = LocalImpoColors.current
    val chosen = selected?.let { DrivePerson(it.id, it.name) }
    val listed = if (chosen == null || chosen in people) people else listOf(chosen) + people
    val content = if (selected != null) colors.onForest else colors.ink
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.heightIn(min = 48.dp).clip(CircleShape).background(if (selected != null) colors.forest else colors.sage)
            .clickable(enabled = listed.isNotEmpty(), role = Role.Button) { open = true }
            .semantics { this.selected = selected != null }.padding(horizontal = 16.dp).testTag("drive.filter.person"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(selected?.name ?: stringResource(R.string.drive_by_person), style = MaterialTheme.typography.bodyLarge,
                color = if (listed.isEmpty()) content.copy(alpha = .5f) else content)
            Icon(ImpoIcons.ChevronDown, null, Modifier.size(13.dp), tint = content)
        }
        DropdownMenu(open, { open = false }, containerColor = Paper) {
            listed.forEach { person ->
                DropdownMenuItem(text = { Text(person.name, color = Ink) }, onClick = { open = false; choose(DriveFilter.Person(person.id, person.name)) },
                    modifier = Modifier.testTag("drive.filter.person.option"))
            }
        }
    }
}

@Composable private fun DriveRow(item: DriveItem, agent: String, opening: String?, highlighted: Boolean, shape: Shape, divider: Boolean,
    download: suspend (DeliveredFile) -> File, open: () -> Unit, versions: () -> Unit, rename: () -> Unit, move: () -> Unit, hide: () -> Unit,
    skill: DriveSkill? = null, showInFiles: (() -> Unit)? = null, downloadCopy: (() -> Unit)? = null, writingStatus: String? = null,
    ask: (() -> Unit)? = null, comment: (() -> Unit)? = null) {
    val name = skill?.command ?: driveItemName(item)
    val detail = skill?.description ?: driveDetail(item, agent)
    val colors = LocalImpoColors.current
    Column(Modifier.fillMaxWidth().clip(shape).background(if (highlighted) colors.sage else colors.card).semantics { selected = highlighted }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 60.dp).clickable(role = Role.Button, onClick = open).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)
                .testTag(if (skill != null) "drive.skill" else if (item.isFolder) "drive.folder" else "drive.file"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (skill == null) DriveItemIcon(item, download) else FileTypeTile(item.name, "text/markdown")
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted,
                        maxLines = if (skill == null) 1 else 3, overflow = TextOverflow.Ellipsis)
                    writingStatus?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                if (item.fileId != null && opening == item.fileId) ImpoLoadingIndicator(Modifier.size(18.dp))
            }
            DriveItemMenu(item, name, agent, versions, rename, move, hide, showInFiles, downloadCopy, ask, comment)
        }
        if (divider) HorizontalDivider(Modifier.padding(start = 66.dp), color = Border)
    }
}

@Composable private fun DriveItemMenu(item: DriveItem, name: String, agent: String, versions: () -> Unit, rename: () -> Unit, move: () -> Unit, hide: () -> Unit,
    showInFiles: (() -> Unit)?, downloadCopy: (() -> Unit)?, ask: (() -> Unit)?, comment: (() -> Unit)?) {
    val place = DriveRules.changesPlace(item)
    val hides = DriveRules.showsHide(item)
    var open by remember { mutableStateOf(false) }
    if (item.isFolder && !place && !hides) Spacer(Modifier.size(44.dp))
    else Box {
        IconButton({ open = true }, Modifier.size(44.dp).testTag("drive.item.menu")) {
            Icon(ImpoIcons.Ellipsis, stringResource(R.string.drive_more_actions, name), Modifier.size(18.dp), tint = QuietIcon)
        }
        DropdownMenu(open, { open = false }, containerColor = Paper) {
            if (ask != null) DriveMenuItem(stringResource(R.string.cowrite_ask, agent), ImpoIcons.Sparkles, "drive.item.ask") { open = false; ask() }
            if (comment != null) DriveMenuItem(stringResource(R.string.cowrite_comment), ImpoIcons.MessageCircle, "drive.item.comment") { open = false; comment() }
            if (!item.isFolder) DriveMenuItem(stringResource(R.string.drive_versions), ImpoIcons.History, "drive.item.versions") { open = false; versions() }
            if (place) {
                DriveMenuItem(stringResource(R.string.drive_rename), ImpoIcons.Pencil, "drive.item.rename") { open = false; rename() }
                DriveMenuItem(stringResource(R.string.drive_move), ImpoIcons.ArrowRight, "drive.item.move") { open = false; move() }
            }
            if (hides) DriveMenuItem(stringResource(R.string.drive_hide), ImpoIcons.EyeOff, "drive.item.hide", destructive = true) { open = false; hide() }
            if (showInFiles != null) DriveMenuItem(stringResource(R.string.drive_show_in_files), ImpoIcons.Folder, "drive.item.showInFiles") { open = false; showInFiles() }
            if (downloadCopy != null) DriveMenuItem(stringResource(R.string.drive_download), ImpoIcons.Download, "drive.item.download") { open = false; downloadCopy() }
        }
    }
}

@Composable private fun DriveItemIcon(item: DriveItem, download: suspend (DeliveredFile) -> File) {
    val version = item.currentVersion
    var thumbnail by remember(version?.fileId) { mutableStateOf<ImageBitmap?>(null) }
    val file = version?.deliveredFile?.takeUnless { item.isFolder }
    val source = LocalVideoSource.current
    val photo = DriveRules.isPhoto(item)
    if (file != null && (photo || (source != null && FileStillRules.canMake(file)))) LaunchedEffect(file.fileId, source) {
        thumbnail = try {
            val local = if (photo || source == null) download(thumbnailSource(file)) else source.still(file, download)
            withContext(Dispatchers.IO) { decodeDeliveredImage(local, 160).asImageBitmap() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }
    val preview = thumbnail
    if (preview == null && !item.isFolder) {
        FileTypeTile(item.name, version?.mediaType.orEmpty())
    } else {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Sage), contentAlignment = Alignment.Center) {
            if (preview != null) Image(preview, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (preview != null && file?.isVideo == true) VideoMark(null, compact = true)
            if (preview == null) Icon(if (item.isChatFiles) ImpoIcons.MessageCircle else ImpoIcons.Folder, null, Modifier.size(20.dp), tint = LocalImpoColors.current.iconStrong)
        }
    }
}

@Composable private fun DriveNameDialog(title: String, confirm: String, initial: String, dismiss: () -> Unit,
    validate: (String) -> String? = DriveRules::validName, save: (String) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    val valid = validate(draft)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) },
        text = {
            OutlinedTextField(draft, { draft = it }, label = { Text(stringResource(R.string.drive_name)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("drive.name"))
        },
        confirmButton = { TextButton({ valid?.let(save) }, enabled = valid != null, modifier = Modifier.testTag("drive.name.save")) { Text(confirm) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.common_cancel)) } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun DriveMoveSheet(vm: AppViewModel, item: DriveItem, inGroup: Boolean, close: () -> Unit) {
    var path by remember(item.id) { mutableStateOf(listOf<DriveFolderStep>()) }
    val parentId = path.lastOrNull()?.id
    val location = DriveLocation(parentId)
    val model = remember(item.id, parentId) { DriveModel().apply { show(location, vm.keptDrive(location.key)) } }
    val page by model.page.collectAsState()
    var attempt by remember(parentId) { mutableIntStateOf(0) }
    var denied by remember(parentId) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember(parentId) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun dismiss() { if (!saving) close() }
    suspend fun fetchDestination(source: DriveSource, query: DriveListQuery): DriveListing {
        try { return source.fetch(query) }
        catch (failure: ApiException) {
            if (driveItemGone(failure)) denied = true
            throw failure
        }
    }
    LaunchedEffect(model, attempt) {
        val source = vm.driveSource() ?: return@LaunchedEffect
        model.refresh({ query -> fetchDestination(source, query) }, source::keep)
        if (model.page.value.answered && !model.page.value.failed) denied = false
    }
    ModalBottomSheet(onDismissRequest = ::dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink,
        modifier = Modifier.testTag("drive.move")) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (path.isEmpty()) Spacer(Modifier.width(48.dp))
                else IconButton({ path = path.dropLast(1) }, Modifier.size(48.dp), enabled = !saving) { Icon(ImpoIcons.ChevronLeft, stringResource(R.string.common_back), Modifier.size(18.dp)) }
                Text(path.lastOrNull()?.let(::driveStepName) ?: driveTitle(inGroup), Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(::dismiss, enabled = !saving) { Text(stringResource(R.string.common_cancel)) }
            }
            ErrorNotice(error)
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 120.dp)) {
                if (!page.answered && !page.failed && page.items.isEmpty()) item {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { ImpoLoadingIndicator(Modifier.size(24.dp)) }
                }
                if (page.failed || denied) item {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.drive_couldnt_load), color = Ink)
                        SecondaryCapsule(stringResource(R.string.common_try_again), { attempt++ }, fill = false)
                    }
                }
                if (!denied) {
                    items(page.items.filter { it.isFolder && it.id != item.id }, key = { it.id }) { folder ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = !saving, role = Role.Button) { path = path + DriveFolderStep(folder.id, folder.name, folder.system) }
                            .padding(horizontal = 20.dp).testTag("drive.move.folder"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(if (folder.isChatFiles) ImpoIcons.MessageCircle else ImpoIcons.Folder, null, Modifier.size(20.dp), tint = QuietIcon)
                            Text(driveItemName(folder), style = MaterialTheme.typography.bodyLarge, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (page.nextCursor != null && page.answered) item {
                        TextButton({
                            scope.launch { vm.driveSource()?.let { source -> model.loadMore { query -> fetchDestination(source, query) } } }
                        }, enabled = !saving && !page.loadingMore) {
                            Text(stringResource(if (page.loadingMore) R.string.common_loading else R.string.parity_load_more))
                        }
                    }
                }
            }
            PrimaryCapsule(stringResource(if (saving) R.string.common_saving else R.string.drive_move_here), {
                val source = vm.driveSource() ?: return@PrimaryCapsule
                saving = true
                error = null
                scope.launch {
                    try {
                        source.client.moveDriveItem(item.id, parentId)
                        if (source.current()) { vm.driveChanged(); close() }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { if (source.current()) error = DriveRules.failure(failure, appString(R.string.drive_save_failed)) }
                    finally { saving = false }
                }
            }, Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("drive.move.here"),
                enabled = !saving && !denied && parentId != item.parentId)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun DriveVersionsSheet(vm: AppViewModel, item: DriveItem, agent: String, close: () -> Unit, changed: () -> Unit) {
    val context = LocalContext.current
    val coroutines = rememberCoroutineScope()
    var detail by remember(item.id) { mutableStateOf<DriveItemDetail?>(null) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var working by remember(item.id) { mutableStateOf(false) }
    var notice by remember(item.id) { mutableStateOf<String?>(null) }
    val opener = remember(item.id) { DriveOpener() }
    val viewer = LocalImageViewer.current
    val download: suspend (DeliveredFile) -> File = { vm.downloadFile(it) }
    suspend fun load() {
        val source = vm.driveSource() ?: return
        try {
            val loaded = source.client.driveItem(item.id)
            if (!source.current()) return
            detail = loaded
            failed = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (!source.current()) return
            if ((error as? ApiException)?.statusCode == 404) { close(); changed(); return }
            failed = detail == null
        }
    }
    fun restore(undo: DriveUndo) {
        val source = vm.driveSource() ?: return
        if (working) return
        working = true
        notice = null
        coroutines.launch {
            try { source.client.restoreDriveVersion(item.id, UUID.randomUUID().toString(), undo) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (source.current()) notice = if (DriveRules.isConflict(error)) appString(R.string.drive_conflict) else DriveRules.failure(error, appString(R.string.drive_save_failed))
            } finally { working = false }
            if (source.current()) { load(); changed() }
        }
    }
    LaunchedEffect(item.id) { load() }
    LaunchedEffect(item.id) { vm.driveChanges.collect { load() } }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink,
        modifier = Modifier.testTag("drive.versions")) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(close) { Text(stringResource(R.string.common_done)) }
                Text(stringResource(R.string.drive_versions), Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), textAlign = TextAlign.Center)
                Spacer(Modifier.width(64.dp))
            }
            (notice ?: opener.error)?.let { message ->
                Text(message, Modifier.padding(horizontal = 20.dp, vertical = 4.dp).testTag("drive.versions.notice"), style = MaterialTheme.typography.labelMedium, color = Muted)
            }
            val shown = detail
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 120.dp)) {
                when {
                    shown != null -> {
                        item(key = "name") { Eyebrow(driveItemName(shown.item), Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
                        items(shown.versions, key = { it.id }) { version ->
                            DriveVersionRow(version, shown.item.currentVersion, agent, working, opener.opening,
                                open = { opener.open(version.deliveredFile, coroutines, download, viewer = viewer) }, undo = ::restore)
                        }
                    }
                    failed -> item {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.drive_couldnt_load), color = Ink)
                            SecondaryCapsule(stringResource(R.string.common_try_again), { coroutines.launch { load() } }, fill = false)
                        }
                    }
                    else -> item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { ImpoLoadingIndicator(Modifier.size(24.dp)) } }
                }
            }
        }
    }
    opener.document?.let { document -> DriveDocumentDialog(document) { opener.document = null } }
}

@Composable private fun DriveVersionRow(version: DriveVersion, current: DriveVersion?, agent: String, working: Boolean, opening: String?,
    open: () -> Unit, undo: (DriveUndo) -> Unit) {
    val colors = LocalImpoColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("drive.version"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.drive_version, version.number), style = MaterialTheme.typography.titleMedium, color = Ink)
            if (version.id == current?.id) Text(stringResource(R.string.drive_current), Modifier.clip(CircleShape).background(colors.forest).padding(horizontal = 8.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium, color = colors.onForest)
        }
        Text(listOfNotNull(driveVersionAuthor(version, agent), driveWhen(version.createdAt), fileSizeLabel(version.sizeBytes)).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = Muted)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(open, Modifier.testTag("drive.version.open")) { Text(stringResource(R.string.common_open), color = colors.forest) }
            DriveRules.undo(version, current)?.let { change ->
                TextButton({ undo(change) }, Modifier.testTag("drive.version.undo"), enabled = !working) { Text(stringResource(R.string.drive_undo), color = colors.forest) }
            }
            if (opening == version.fileId) ImpoLoadingIndicator(Modifier.size(18.dp))
        }
        HorizontalDivider(Modifier.padding(top = 4.dp), color = Border)
    }
}

internal class DriveDocument(val file: DeliveredFile, val stored: File, val kind: DriveDocumentKind)

internal class DriveOpener {
    var opening by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var document by mutableStateOf<DriveDocument?>(null)
    fun open(file: DeliveredFile, scope: CoroutineScope, download: suspend (DeliveredFile) -> File,
        photos: List<DeliveredFile> = emptyList(), viewer: ImageViewer? = null) {
        val kind = DriveRules.documentKind(file)
        error = null
        if ((kind == DriveDocumentKind.Image || file.isVideo) && viewer != null) {
            val images = if (photos.any { it.fileId == file.fileId }) photos else listOf(file)
            viewer(images, images.indexOfFirst { it.fileId == file.fileId }.coerceAtLeast(0), emptyList(), download)
            return
        }
        if (opening != null) return
        opening = file.fileId
        scope.launch {
            try {
                val stored = download(file)
                document = DriveDocument(file, stored, kind)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = appString(R.string.drive_open_failed, file.name) }
            finally { opening = null }
        }
    }
}

@Composable internal fun DriveDocumentDialog(document: DriveDocument, close: () -> Unit) {
    val context = LocalContext.current
    DriveDocumentFrame(document.file.name, close, share = { shareDriveFile(context, document) }) { DriveDocumentBody(document) }
}

@Composable internal fun DriveDocumentFrame(title: String, close: () -> Unit, share: (() -> Unit)? = null, toolbar: (@Composable RowScope.() -> Unit)? = null,
    closeLabel: Int = R.string.common_done, status: @Composable () -> Unit = {}, content: @Composable BoxScope.() -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("drive.document"), color = Paper, contentColor = Ink) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(close, Modifier.testTag("drive.document.close")) { Text(stringResource(closeLabel)) }
                    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (toolbar != null) toolbar()
                    else if (share == null) Spacer(Modifier.size(48.dp))
                    else IconButton(share, Modifier.size(48.dp).testTag("drive.document.share")) {
                        Icon(ImpoIcons.Share, stringResource(R.string.common_share), Modifier.size(18.dp))
                    }
                }
                status()
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center, content = content)
            }
        }
    }
}

@Composable internal fun DriveDocumentBody(document: DriveDocument) = when (document.kind) {
    DriveDocumentKind.Pdf -> DrivePdf(document.stored)
    DriveDocumentKind.Image -> DriveImage(document.stored)
    DriveDocumentKind.Other -> ExternalDocument(document)
    DriveDocumentKind.Html -> if (document.file.sizeBytes > 10L * 1024 * 1024) ExternalDocument(document) else DriveText(document)
    else -> DriveText(document)
}

@Composable private fun ExternalDocument(document: DriveDocument) {
    val context = LocalContext.current
    var noViewer by remember(document.file.fileId) { mutableStateOf(false) }
    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FileTypeTile(document.file.name, document.file.mediaType)
        Text(stringResource(if (noViewer) R.string.drive_no_file_viewer else R.string.drive_preview_unavailable),
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = Muted)
        SecondaryCapsule(stringResource(R.string.common_open), { noViewer = !openDelivered(context, document.file, document.stored) }, fill = false)
    }
}

@Composable private fun DriveImage(file: File) {
    var bitmap by remember(file) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(file) { mutableStateOf(false) }
    LaunchedEffect(file) {
        val decoded = withContext(Dispatchers.IO) { runCatching { decodeDeliveredImage(file, 2048).asImageBitmap() }.getOrNull() }
        if (decoded == null) failed = true else bitmap = decoded
    }
    val shown = bitmap
    when {
        shown != null -> Image(shown, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        failed -> Text(stringResource(R.string.drive_couldnt_open_this_file), style = MaterialTheme.typography.bodyLarge, color = Muted)
        else -> ImpoLoadingIndicator(Modifier.size(28.dp))
    }
}

@Composable private fun DriveText(document: DriveDocument) {
    val whole = document.kind == DriveDocumentKind.Html
    var loaded by remember(document.stored) { mutableStateOf<Pair<String, Boolean>?>(null) }
    var failed by remember(document.stored) { mutableStateOf(false) }
    LaunchedEffect(document.stored) {
        val read = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = if (whole) document.stored.readBytes() else document.stored.inputStream().use { stream ->
                    val prefix = ByteArray(4 * (DRIVE_SHOWN_CHARACTERS + 1))
                    var offset = 0
                    while (offset < prefix.size) {
                        val count = stream.read(prefix, offset, prefix.size - offset)
                        if (count < 0) break
                        offset += count
                    }
                    prefix.copyOf(offset)
                }
                driveShownText(bytes, whole)
            }.getOrNull()
        }
        if (read == null) failed = true else loaded = read
    }
    val text = loaded
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            failed -> Text(stringResource(R.string.drive_couldnt_open_this_file), style = MaterialTheme.typography.bodyLarge, color = Muted)
            text == null -> ImpoLoadingIndicator(Modifier.size(28.dp))
            document.kind == DriveDocumentKind.Html -> AndroidView(
                factory = { context -> android.webkit.WebView(context).apply {
                    loadIsolatedHtml(driveHtmlPreview(text.first, document.file.name), scripts = false)
                } },
                modifier = Modifier.fillMaxSize(), onRelease = { it.stopLoading(); it.destroy() })
            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (document.kind == DriveDocumentKind.Markdown) RichResponse(text.first, showActions = false)
                else SelectionContainer { Text(text.first, style = MaterialTheme.typography.bodyLarge, color = Ink, modifier = Modifier.fillMaxWidth()) }
                if (text.second) Text(stringResource(R.string.drive_showing_the_beginning), style = MaterialTheme.typography.labelMedium, color = Muted)
            }
        }
    }
}

internal fun driveHtmlPreview(html: String, title: String): String {
    val policy = "default-src 'none'; script-src 'none'; img-src data:; font-src data:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'"
    val viewport = "<meta name=viewport content='width=device-width,initial-scale=1'>"
    val document = """<!doctype html>$viewport<meta http-equiv="Content-Security-Policy" content="$policy"><style>html{color-scheme:light dark}body{margin:12px;font:17px system-ui}canvas,svg,img{max-width:100%}</style>$html"""
    return """<!doctype html>$viewport<meta http-equiv="Content-Security-Policy" content="$policy; frame-src about:"><style>html,body,iframe{margin:0;width:100%;height:100%;border:0}</style><iframe title="${htmlAttribute(title)}" sandbox="" srcdoc="${htmlAttribute(document)}"></iframe>"""
}

internal fun driveShownText(bytes: ByteArray, whole: Boolean, limit: Int = DRIVE_SHOWN_CHARACTERS): Pair<String, Boolean> {
    val decoded = String(bytes, Charsets.UTF_8)
    if (whole || decoded.length <= limit) return decoded to false
    val cut = decoded.take(limit).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
    return cut to true
}

private class DrivePdfPages(file: File) : Closeable {
    private val renderer: PdfRenderer = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).let { descriptor ->
        try { PdfRenderer(descriptor) } catch (error: Exception) { descriptor.close(); throw error }
    }
    private var closed = false
    val count: Int = renderer.pageCount

    @Synchronized fun ratio(index: Int): Float? = if (closed) null else renderer.openPage(index).use { it.height.toFloat() / it.width.coerceAtLeast(1) }

    @Synchronized fun render(index: Int, width: Int): Bitmap? {
        if (closed) return null
        return renderer.openPage(index).use { page ->
            val height = (width * page.height.toFloat() / page.width.coerceAtLeast(1)).toInt().coerceIn(1, width * 4)
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.WHITE)
                page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        renderer.close()
    }
}

@Composable private fun DrivePdf(file: File) {
    var pages by remember(file) { mutableStateOf<DrivePdfPages?>(null) }
    var failed by remember(file) { mutableStateOf(false) }
    DisposableEffect(file) {
        val opened = runCatching { DrivePdfPages(file) }.getOrNull()
        pages = opened
        failed = opened == null
        onDispose { pages = null; opened?.close() }
    }
    val shown = pages
    BoxWithConstraints(Modifier.fillMaxSize()) {
        when {
            failed -> Text(stringResource(R.string.drive_couldnt_open_this_file), Modifier.align(Alignment.Center), style = MaterialTheme.typography.bodyLarge, color = Muted)
            shown == null -> ImpoLoadingIndicator(Modifier.size(28.dp).align(Alignment.Center))
            else -> {
                val width = with(LocalDensity.current) { (maxWidth - 24.dp).roundToPx() }.coerceIn(1, 1600)
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(shown.count) { index -> DrivePdfPage(shown, index, width) }
                }
            }
        }
    }
}

@Composable private fun DrivePdfPage(pages: DrivePdfPages, index: Int, width: Int) {
    var bitmap by remember(pages, index, width) { mutableStateOf<ImageBitmap?>(null) }
    var ratio by remember(pages, index) { mutableStateOf<Float?>(null) }
    LaunchedEffect(pages, index, width) {
        if (ratio == null) ratio = withContext(Dispatchers.IO) { runCatching { pages.ratio(index) }.getOrNull() }
        bitmap = withContext(Dispatchers.IO) { runCatching { pages.render(index, width)?.asImageBitmap() }.getOrNull() }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(1f / (ratio ?: 1.4142f).coerceIn(.25f, 4f)).background(androidx.compose.ui.graphics.Color.White), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillWidth) } ?: ImpoLoadingIndicator(Modifier.size(22.dp))
    }
}

internal fun shareDriveFile(context: Context, document: DriveDocument) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", document.stored)
    val share = Intent(Intent.ACTION_SEND).setType(document.file.mediaType.ifBlank { "application/octet-stream" }).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(share, document.file.name))
}

private val driveUploadId = Regex("upload_[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)

internal fun isDriveUpload(fileId: String): Boolean = driveUploadId.matches(fileId)

internal class DriveLinks(
    val open: (DriveLink, String) -> Unit,
    val show: (DriveLink) -> Unit,
    val scope: () -> String? = { null },
    val showChatFile: (suspend (String) -> Boolean)? = null,
    val openReply: (DriveLink, String) -> Unit = open,
    val replyStatus: (DriveLink) -> DriveLinkStatus? = { null },
)

internal val LocalDriveLinks = compositionLocalOf<DriveLinks?> { null }

private class DriveLinkOpen(val scope: String, val link: DriveLink, val label: String, val fromReply: Boolean)

internal enum class DriveLinkStatus(val label: Int, val tag: String) {
    Loading(R.string.common_loading, "drive.link.loading"),
    Unavailable(R.string.drive_file_gone, "drive.link.gone"),
    TemporaryFailure(R.string.drive_couldnt_load, "drive.link.error"),
    Failed(R.string.drive_couldnt_load, "drive.link.error"),
}

internal fun driveLinkFailure(error: Exception): DriveLinkStatus = when {
    driveItemGone(error) -> DriveLinkStatus.Unavailable
    sendWaitsForConnection(error) -> DriveLinkStatus.TemporaryFailure
    else -> DriveLinkStatus.Failed
}

private data class DriveLinkFeedback(val scope: String, val page: Any, val link: DriveLink, val status: DriveLinkStatus)

internal class DriveLinkHost(private val vm: AppViewModel, private val currentPage: () -> Any,
    private val openChat: () -> Unit, private val go: () -> Unit) {
    private var opened by mutableStateOf<DriveLinkOpen?>(null)
    private var image by mutableStateOf<DeliveredFile?>(null)
    private var feedback by mutableStateOf<DriveLinkFeedback?>(null)
    private var error by mutableStateOf<Pair<String, String>?>(null)
    val links = DriveLinks(open = { link, label -> open(link, label, fromReply = false) }, show = ::show,
        openReply = { link, label -> open(link, label, fromReply = true) }, scope = { vm.state.value.account?.contextScope },
        showChatFile = { fileId -> vm.revealChatFile(fileId).also { if (it) go() } },
        replyStatus = { link -> feedback?.takeIf {
            it.scope == vm.state.value.account?.contextScope && it.page == currentPage() && it.link == link
        }?.status })

    fun notice(scope: String?): String? = error?.takeIf { it.first == scope }?.second
    fun clearNotice() { error = null }

    private fun folder(itemId: String) { if (vm.revealInDrive(itemId, folder = true)) go() }

    private fun show(link: DriveLink) {
        clearNotice()
        val scope = vm.state.value.account?.contextScope ?: return
        opened = null
        feedback = DriveLinkFeedback(scope, currentPage(), link, DriveLinkStatus.Loading)
    }

    private suspend fun reveal(request: DriveLinkFeedback) {
        fun stillRequested() = feedback === request && currentPage() == request.page && vm.state.value.account?.contextScope == request.scope
        val source = vm.driveSource()?.takeIf { it.scope == request.scope && it.current() }
        if (source == null) {
            if (stillRequested()) feedback = request.copy(status = DriveLinkStatus.TemporaryFailure)
            return
        }
        val detail = try {
            source.client.driveItem(request.link.itemId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (stillRequested() && source.current()) feedback = request.copy(status = driveLinkFailure(error))
            return
        }
        currentCoroutineContext().ensureActive()
        if (stillRequested() && source.current()) {
            feedback = null
            if (vm.revealInDrive(detail.item.id, folder = false, detail = detail)) go()
        }
    }

    private fun open(link: DriveLink, label: String, fromReply: Boolean) {
        clearNotice()
        val shown = vm.state.value
        val scope = shown.account?.contextScope ?: return
        feedback = null
        val kept = DriveRules.kept(shown.drivePages, link.itemId)
        if (kept?.isFolder == true) { folder(kept.id); return }
        val file = kept?.let { DriveRules.linkFile(it, emptyList(), link.versionId) }
        if (file != null && (DriveRules.documentKind(file) == DriveDocumentKind.Image || file.isVideo)) {
            image = file
            return
        }
        opened = DriveLinkOpen(scope, link, label, fromReply)
    }

    @Composable fun Dialogs(scope: String?) {
        val page = currentPage()
        val request = feedback
        LaunchedEffect(scope, page, request) {
            if (request == null || feedback !== request) return@LaunchedEffect
            if (request.scope != scope || request.page != page) {
                feedback = null
            } else if (request.status == DriveLinkStatus.Loading) {
                reveal(request)
            }
        }
        ImageViewerHost(scope) {
            val viewer = LocalImageViewer.current
            val asked = image
            LaunchedEffect(asked) {
                if (asked == null) return@LaunchedEffect
                image = null
                viewer?.invoke(listOf(asked), 0, emptyList()) { vm.downloadFile(it) }
            }
        }
        val open = opened ?: return
        if (open.scope != scope) {
            LaunchedEffect(open) { if (opened === open) opened = null }
            return
        }
        androidx.compose.runtime.key(open) {
            val close: () -> Unit = { if (opened === open) opened = null }
            val unavailable: () -> Unit = {
                if (opened === open) {
                    if (open.fromReply) feedback = DriveLinkFeedback(open.scope, currentPage(), open.link, DriveLinkStatus.Unavailable)
                    else error = open.scope to appString(R.string.drive_file_gone)
                    close()
                }
            }
            if (open.link.versionId == null) {
                DriveItemViewer(vm, open.link.itemId, null, open.label, open.scope, openChat, close, ::folder, unavailable)
            } else DriveLinkDialog(vm, open, close, unavailable, image = { close(); image = it }) { id ->
                close()
                folder(id)
            }
        }
    }
}

@Composable internal fun rememberDriveLinkHost(vm: AppViewModel, page: Any, openChat: () -> Unit, go: () -> Unit): DriveLinkHost {
    val currentPage by rememberUpdatedState(page)
    val latestChat by rememberUpdatedState(openChat)
    val latest by rememberUpdatedState(go)
    return remember(vm) { DriveLinkHost(vm, { currentPage }, { latestChat() }) { latest() } }
}

@Composable private fun DriveLinkDialog(vm: AppViewModel, open: DriveLinkOpen, close: () -> Unit, unavailable: () -> Unit, image: (DeliveredFile) -> Unit, folder: (String) -> Unit) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf<DriveDocument?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        val source = vm.driveSource()?.takeIf { it.scope == open.scope }
        if (source == null) { close(); return@LaunchedEffect }
        failed = false
        suspend fun present(file: DeliveredFile): Boolean {
            val kind = DriveRules.documentKind(file)
            if (kind == DriveDocumentKind.Image || file.isVideo) {
                image(file)
                return false
            }
            val stored = vm.downloadFile(file)
            if (!source.current()) return false
            shown = DriveDocument(file, stored, kind)
            return true
        }
        try {
            val kept = DriveRules.kept(vm.state.value.drivePages, open.link.itemId)?.takeIf { !it.isFolder }
            val keptFile = kept?.let { DriveRules.linkFile(it, emptyList(), open.link.versionId) }
            if (keptFile != null && shown?.file?.fileId != keptFile.fileId && !present(keptFile)) return@LaunchedEffect
            val detail = source.client.driveItem(open.link.itemId)
            if (!source.current()) return@LaunchedEffect
            if (detail.item.isFolder) { folder(detail.item.id); return@LaunchedEffect }
            val file = DriveRules.linkFile(detail.item, detail.versions, open.link.versionId)
            if (file == null) { unavailable(); return@LaunchedEffect }
            if (shown == null) present(file)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (!source.current()) return@LaunchedEffect
            if (driveItemGone(error)) unavailable()
            else if (shown == null) failed = true
        }
    }
    val document = shown
    DriveDocumentFrame(open.label.ifBlank { document?.file?.name.orEmpty() }, close, share = document?.let { { shareDriveFile(context, it) } }) {
        when {
            document != null -> DriveDocumentBody(document)
            failed -> Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.drive_couldnt_open_this_file), style = MaterialTheme.typography.bodyLarge, color = Muted, textAlign = TextAlign.Center)
                SecondaryCapsule(stringResource(R.string.common_try_again), { attempt++ }, fill = false)
            }
            else -> ImpoLoadingIndicator(Modifier.size(28.dp))
        }
    }
}
