package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.data.AccountPhotos
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewModelScope
import com.clerk.api.Clerk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal sealed interface AccountPhotoChange {
    class Upload(val jpeg: ByteArray) : AccountPhotoChange
    data object Remove : AccountPhotoChange
}

internal sealed interface AccountPhotoStep {
    val change: AccountPhotoChange
    data class Change(override val change: AccountPhotoChange) : AccountPhotoStep
    data class Refresh(override val change: AccountPhotoChange) : AccountPhotoStep
}

internal sealed interface AccountPhotoPhase {
    data object Idle : AccountPhotoPhase
    data object Preparing : AccountPhotoPhase
    data class Running(val step: AccountPhotoStep) : AccountPhotoPhase
    data class Failed(val step: AccountPhotoStep) : AccountPhotoPhase
}

internal class AccountPhotoState {
    var phase: AccountPhotoPhase = AccountPhotoPhase.Idle
        private set

    val isBusy: Boolean get() = phase == AccountPhotoPhase.Preparing || phase is AccountPhotoPhase.Running
    val canRetry: Boolean get() = phase is AccountPhotoPhase.Failed

    fun prepare(): Boolean {
        if (isBusy) return false
        phase = AccountPhotoPhase.Preparing
        return true
    }

    fun prepared(jpeg: ByteArray?): AccountPhotoStep? {
        if (phase != AccountPhotoPhase.Preparing) return null
        if (jpeg == null) { phase = AccountPhotoPhase.Idle; return null }
        return AccountPhotoStep.Change(AccountPhotoChange.Upload(jpeg)).also { phase = AccountPhotoPhase.Running(it) }
    }

    fun remove(): AccountPhotoStep? {
        if (isBusy) return null
        return AccountPhotoStep.Change(AccountPhotoChange.Remove).also { phase = AccountPhotoPhase.Running(it) }
    }

    fun refreshAfterChange() {
        val running = phase as? AccountPhotoPhase.Running ?: return
        if (running.step is AccountPhotoStep.Change) phase = AccountPhotoPhase.Running(AccountPhotoStep.Refresh(running.step.change))
    }

    fun failed() {
        val running = phase as? AccountPhotoPhase.Running ?: return
        phase = AccountPhotoPhase.Failed(running.step)
    }

    fun retry(): AccountPhotoStep? {
        val failed = phase as? AccountPhotoPhase.Failed ?: return null
        phase = AccountPhotoPhase.Running(failed.step)
        return failed.step
    }

    fun finish() { phase = AccountPhotoPhase.Idle }
}

internal object AccountPhotoEditor {
    data class Shown(val phase: AccountPhotoPhase = AccountPhotoPhase.Idle, val saved: Boolean = false, val error: String? = null) {
        val busy: Boolean get() = phase == AccountPhotoPhase.Preparing || phase is AccountPhotoPhase.Running
        val canRetry: Boolean get() = phase is AccountPhotoPhase.Failed
    }

    private val shown = MutableStateFlow(Shown())
    val state = shown.asStateFlow()
    private var login: String? = null
    private var generation = 0
    private var photo = AccountPhotoState()

    fun bind(key: String?) {
        if (login == key) return
        login = key
        generation++
        photo = AccountPhotoState()
        shown.value = Shown()
    }

    fun savedShown() { shown.value = shown.value.copy(saved = false) }

    fun prepare(vm: AppViewModel, cache: File, load: suspend () -> ByteArray?) {
        val key = AccountPhotos.key(vm.state.value.account) ?: return
        bind(key)
        if (!photo.prepare()) return
        publish()
        val started = generation
        vm.viewModelScope.launch {
            val jpeg = try { load() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            if (!current(vm, key, started)) return@launch
            val step = photo.prepared(jpeg)
            if (step == null) { publish(error = appString(R.string.account_photo_couldnt_open)); return@launch }
            publish()
            perform(vm, step, key, started, cache)
        }
    }

    fun remove(vm: AppViewModel, cache: File) {
        val key = AccountPhotos.key(vm.state.value.account) ?: return
        bind(key)
        val step = photo.remove() ?: return
        start(vm, step, key, cache)
    }

    fun retry(vm: AppViewModel, cache: File) {
        val key = AccountPhotos.key(vm.state.value.account) ?: return
        if (key != login) return
        val step = photo.retry() ?: return
        start(vm, step, key, cache)
    }

    private fun start(vm: AppViewModel, step: AccountPhotoStep, key: String, cache: File) {
        publish()
        val started = generation
        vm.viewModelScope.launch { perform(vm, step, key, started, cache) }
    }

    private fun current(vm: AppViewModel, key: String, started: Int) =
        generation == started && login == key && AccountPhotos.key(vm.state.value.account) == key

    private fun publish(saved: Boolean = false, error: String? = null) { shown.value = Shown(photo.phase, saved, error) }

    private suspend fun perform(vm: AppViewModel, step: AccountPhotoStep, key: String, started: Int, cache: File) {
        val user = AccountPhotos.user(vm.state.value.account)
        if (user == null || !current(vm, key, started)) return
        try {
            val change = step.change
            if (step is AccountPhotoStep.Change) {
                when (change) {
                    is AccountPhotoChange.Upload -> AccountPhotos.upload(user, change.jpeg, cache)
                    AccountPhotoChange.Remove -> AccountPhotos.remove(user)
                }
                if (!current(vm, key, started)) return
                photo.refreshAfterChange()
                publish()
            }
            val image = AccountPhotos.imageUrl(AccountPhotos.refresh(user))
            if (!current(vm, key, started)) return
            check(if (change is AccountPhotoChange.Upload) image != null else image == null)
            photo.finish()
            publish(saved = true)
            if (vm.state.value.family != null) vm.refreshFamily()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (!current(vm, key, started)) return
            photo.failed()
            publish(error = appString(R.string.account_photo_couldnt_update))
        }
    }
}

@Composable internal fun ownImageUrl(state: AppState): String? {
    val account = state.account?.takeIf { AccountPhotos.configured && !it.development } ?: return null
    val user by Clerk.userFlow.collectAsState()
    return AccountPhotos.imageUrl(user?.takeIf { it.id == account.id })
}

internal data class OwnFace(val name: String, val imageUrl: String?)

internal val LocalOwnFace = compositionLocalOf<OwnFace?> { null }

@Composable internal fun ownFace(state: AppState): OwnFace? = if (state.account == null) null
    else OwnFace(state.profile.displayName.trim().ifEmpty { stringResource(R.string.common_account) }, ownImageUrl(state))

@Composable internal fun personImageUrl(state: AppState, serverUrl: String?, self: Boolean): String? {
    if (!self || AccountPhotos.key(state.account) == null) return serverUrl
    return ownImageUrl(state)
}

@Composable internal fun AccountPhotoSection(vm: AppViewModel, state: AppState) {
    val key = AccountPhotos.key(state.account)
    val check = key == null && AccountPhotoCheck.enabled(state.account)
    if (key == null && !check) return
    val context = LocalContext.current
    val cache = context.cacheDir
    val image = if (check) null else ownImageUrl(state)
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf<ImageBitmap?>(null) }
    val shown by AccountPhotoEditor.state.collectAsState()
    LaunchedEffect(key) { AccountPhotoEditor.bind(key) }
    var choosing by remember { mutableStateOf(false) }
    var notice by remember(key) { mutableStateOf<String?>(null) }
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    var cropping by rememberSaveable { mutableStateOf<String?>(null) }
    var croppingFile by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { notice = null; croppingFile = null; cropping = uri.toString() }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val path = shot ?: return@rememberLauncherForActivityResult
        shot = null
        val file = File(path)
        if (!saved || !file.exists() || file.length() == 0L) { file.delete(); return@rememberLauncherForActivityResult }
        notice = null
        croppingFile = path
        cropping = Uri.fromFile(file).toString()
    }
    cropping?.let { source ->
        val uri = Uri.parse(source)
        fun close(): String? {
            val file = croppingFile
            cropping = null
            croppingFile = null
            return file
        }
        PhotoCropDialog(uri,
            cancel = { close()?.let { File(it).delete() } },
            failed = { close()?.let { File(it).delete() }; notice = appString(R.string.account_photo_couldnt_open) },
            done = { size, square ->
                val file = close()
                val load: suspend () -> ByteArray? = {
                    try { withContext(Dispatchers.Default) { PhotoCropImage.jpeg(context.contentResolver, uri, size, square) } }
                    catch (_: OutOfMemoryError) { null }
                    finally { file?.let { withContext(Dispatchers.IO) { File(it).delete() } } }
                }
                if (!check) AccountPhotoEditor.prepare(vm, cache, load)
                else scope.launch {
                    checking = true
                    val shown = try { AccountPhotoCheck.save(cache, load) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
                    checking = false
                    if (shown == null) notice = appString(R.string.account_photo_couldnt_open) else checked = shown.asImageBitmap()
                }
            })
    }
    val withCamera = rememberCameraPermission { notice = appString(R.string.attachment_picker_allow_camera) }
    fun takePhoto() {
        notice = null
        if (!hasCamera(context)) { notice = appString(R.string.attachment_picker_this_device_has_no_camera); return }
        val file = File(File(cache, "camera").apply { mkdirs() }, "account-${UUID.randomUUID()}.jpg")
        shot = file.absolutePath
        try { camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file)) }
        catch (_: android.content.ActivityNotFoundException) { shot = null; notice = appString(R.string.attachment_picker_no_camera_app_is_available) }
    }
    FormSection(appString(R.string.account_photo_your_photo)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val changePhoto = appString(R.string.account_photo_change)
            Box(Modifier.size(72.dp).clickable(enabled = !shown.busy && !checking, role = Role.Button) { notice = null; choosing = true }
                .semantics { contentDescription = changePhoto }.testTag("settings.account.photo.tap")) {
                checked?.let { Image(it, null, Modifier.size(72.dp).clip(CircleShape).testTag("settings.account.photo"), contentScale = ContentScale.Crop) }
                    ?: PersonAvatar(state.profile.displayName.trim().ifEmpty { appString(R.string.common_account) }, image, 72.dp, Modifier.testTag("settings.account.photo"))
                PictureEditBadge(outside = 2.dp)
            }
            Column(Modifier.weight(1f)) {
                Box {
                    FormButton(appString(R.string.account_photo_change), { notice = null; choosing = true }, Modifier.testTag("settings.account.photo.change"), enabled = !shown.busy && !checking)
                    DropdownMenu(choosing, { choosing = false }) {
                        DropdownMenuItem(text = { Text(appString(R.string.account_photo_choose)) }, leadingIcon = { Icon(ImpoIcons.Image, null) },
                            onClick = { choosing = false; notice = null; picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            modifier = Modifier.testTag("settings.account.photo.choose"))
                        DropdownMenuItem(text = { Text(appString(R.string.chat_take_a_photo)) }, leadingIcon = { Icon(ImpoIcons.Camera, null) },
                            onClick = { choosing = false; withCamera(::takePhoto) }, modifier = Modifier.testTag("settings.account.photo.camera"))
                    }
                }
                if (image != null) FormButton(appString(R.string.account_photo_remove), { notice = null; AccountPhotoEditor.remove(vm, cache) },
                    Modifier.testTag("settings.account.photo.remove"), enabled = !shown.busy, color = LocalImpoColors.current.destructive)
            }
        }
        if (shown.busy || checking) {
            val title = if (checking) appString(R.string.account_photo_preparing) else when (val phase = shown.phase) {
                AccountPhotoPhase.Preparing -> appString(R.string.account_photo_preparing)
                is AccountPhotoPhase.Running -> if (phase.step is AccountPhotoStep.Change && phase.step.change is AccountPhotoChange.Upload) appString(R.string.common_uploading)
                    else appString(R.string.common_saving)
                else -> appString(R.string.common_saving)
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("settings.account.photo.progress"), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ImpoLoadingIndicator(Modifier.size(16.dp), title)
                Text(title, style = MaterialTheme.typography.labelMedium, color = Muted)
            }
        }
        SavedCheck(shown.saved, { AccountPhotoEditor.savedShown() }, Modifier.padding(bottom = 12.dp), tag = "settings.account.photo.saved")
        (notice ?: shown.error)?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = Apricot,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("settings.account.photo.error"))
        }
        if (shown.canRetry) FormButton(appString(R.string.common_retry), { AccountPhotoEditor.retry(vm, cache) }, Modifier.testTag("settings.account.photo.retry"), enabled = !shown.busy)
    }
}
