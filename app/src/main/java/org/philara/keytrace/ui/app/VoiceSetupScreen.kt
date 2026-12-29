package org.philara.keytrace.ui.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.philara.keytrace.R
import org.philara.keytrace.input.voice.SpeechAbi
import org.philara.keytrace.input.voice.SpeechModelState
import org.philara.keytrace.input.voice.SpeechModelStore
import org.philara.keytrace.input.voice.VoiceInputController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Snapshot of everything voice typing needs, shared by the Settings row and the setup page. */
internal data class VoiceStatus(
    /** null while the native-library probe is still running off the main thread. */
    val supported: Boolean?,
    val hasMic: Boolean,
    val model: SpeechModelState
) {
    val ready: Boolean get() = supported == true && hasMic && model is SpeechModelState.Ready
}

/**
 * Mic permission and model state, re-read on every resume so the status is
 * right after the user comes back from system settings.
 */
@Composable
internal fun rememberVoiceStatus(): VoiceStatus {
    val context = LocalContext.current
    val store = remember { SpeechModelStore.getInstance(context) }
    val modelState by store.state.collectAsState()
    var hasMic by remember { mutableStateOf(hasMicPermission(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMic = hasMicPermission(context)
                store.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Probe the native library off the main thread: SpeechAbi.isSupported()
    // does a blocking dlopen that must not run during composition. Show nothing
    // voice-specific until the result is known.
    val supported by produceState<Boolean?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { SpeechAbi.isSupported() }
    }
    return VoiceStatus(
        supported = supported,
        hasMic = hasMic,
        model = modelState
    )
}

private fun hasMicPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

/** Detail page: the two setup steps for voice typing, in order. */
@Composable
fun VoiceSetupScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val store = remember { SpeechModelStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val status = rememberVoiceStatus()
    // The native-library probe runs off the main thread; until it is known
    // whether this device supports the speech engine, show nothing voice-specific.
    val supported = status.supported ?: return Unit
    val activity = LocalActivity.current
    // What earlier requests showed. Before the first request the rationale
    // flag is false too, so a fresh install would otherwise look like a
    // permanent denial (U2); and a dialog dismissed with Back also reports
    // denied with no rationale, so one such result is not proof (R1R-7).
    var memory by remember { mutableStateOf(MicPermissionRecord.load(context)) }
    fun update(next: MicPermissionMemory) {
        if (next == memory) return
        memory = next
        MicPermissionRecord.save(context, next)
    }
    // An observer added to a resumed screen gets ON_RESUME at once, so this
    // also records a denial made before the page was first shown (including
    // via CompanionApp's own launcher when opened from the keyboard), and a
    // grant made in system settings.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                update(
                    memory.onResume(
                        granted = hasMicPermission(context),
                        rationaleAvailable = shouldShowMicRationale(activity)
                    )
                )
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // The permission dialog pauses the activity, so the resume re-read in
    // rememberVoiceStatus picks up the answer.
    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        update(memory.afterRequest(granted, shouldShowMicRationale(activity)))
    }
    // The system file picker: the user selects the four model files
    // (encoder, decoder, joiner, tokens) they downloaded themselves.
    // KeyTrace holds no INTERNET permission, so importing files is the only
    // way a speech model can ever arrive.
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            VoiceInputController.getInstance(context).importModels(uris)
        }
    }
    val hasMic = status.hasMic
    val ready = status.ready
    val permissionAction = micAction(hasMic, memory.blocked)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        item {
            CompanionCard(
                containerColor = if (ready) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                }
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsIcon(
                        icon = if (supported) Icons.Default.Mic else Icons.Default.MicOff,
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(
                        text = stringResource(R.string.voice_engine_line),
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = when {
                        !supported -> stringResource(R.string.set_voice_unsupported)
                        ready -> stringResource(R.string.set_voice_ready)
                        else -> stringResource(R.string.set_voice_intro)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (supported) {
            item {
                SettingsGroup(title = stringResource(R.string.set_voice_step_mic)) {
                    SetupStepTile(
                        icon = Icons.Default.Mic,
                        title = stringResource(R.string.voice_permission_title),
                        body = when {
                            hasMic -> stringResource(R.string.set_mic_allowed)
                            permissionAction == VoiceMicAction.OpenAppSettings ->
                                stringResource(R.string.voice_permission_denied_body)
                            else -> stringResource(R.string.voice_permission_body)
                        },
                        done = hasMic,
                        action = when (permissionAction) {
                            VoiceMicAction.Allowed -> null
                            VoiceMicAction.AllowMic -> {
                                {
                                    Button(
                                        onClick = {
                                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    ) {
                                        Text(stringResource(R.string.voice_allow_mic))
                                    }
                                }
                            }
                            VoiceMicAction.OpenAppSettings -> {
                                {
                                    Button(
                                        onClick = {
                                            update(memory.afterOpeningSettings())
                                            context.startActivity(appSettingsIntent(context))
                                        }
                                    ) {
                                        Text(stringResource(R.string.voice_settings_action))
                                    }
                                }
                            }
                        }
                    )
                }
            }

            item {
                SettingsGroup(title = stringResource(R.string.set_voice_step_model)) {
                    ModelStepTile(
                        model = status.model,
                        onImport = { importLauncher.launch(arrayOf("*/*")) },
                        onCancel = { store.cancelImport() },
                        onDelete = { scope.launch { store.delete() } }
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelStepTile(
    model: SpeechModelState,
    onImport: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    when (model) {
        is SpeechModelState.Ready -> SetupStepTile(
            icon = Icons.Default.UploadFile,
            title = stringResource(R.string.set_model_title),
            body = stringResource(R.string.set_model_installed),
            done = true,
            action = {
                OutlinedButton(onClick = onDelete) {
                    Text(stringResource(R.string.set_model_delete))
                }
            }
        )
        is SpeechModelState.Importing -> SetupStepTile(
            icon = Icons.Default.UploadFile,
            title = stringResource(R.string.voice_importing_title),
            body = stringResource(R.string.voice_importing_body, (model.fraction * 100).toInt()),
            done = false,
            extra = {
                LinearProgressIndicator(
                    progress = { model.fraction },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            action = {
                TextButton(onClick = onCancel) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
        is SpeechModelState.Missing, is SpeechModelState.Failed -> SetupStepTile(
            icon = Icons.Default.UploadFile,
            title = stringResource(R.string.voice_import_title),
            body = stringResource(R.string.voice_import_body),
            done = false,
            extra = if (model is SpeechModelState.Failed) {
                {
                    Text(
                        text = stringResource(model.messageRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            } else {
                null
            },
            action = {
                Button(onClick = onImport) {
                    Text(stringResource(R.string.voice_import_action))
                }
            }
        )
    }
}

/** Which microphone action the voice setup screen should show. */
internal enum class VoiceMicAction {
    /** The mic permission is granted. */
    Allowed,
    /** Ask the user to grant it via the system dialog. */
    AllowMic,
    /** The dialog will no longer appear; send the user to system settings. */
    OpenAppSettings
}

/**
 * What the setup screen has learned from earlier permission requests.
 * [ambiguousDenials]: denials without a rationale in a row since the last
 * grant or rationale; one of them may be a dialog dismissed with Back.
 * [rationaleSeen]: the last result was a denial that left a rationale, so the
 * system will show the dialog once more and a denial without one after it is
 * final. [blocked]: the system has stopped showing the dialog, as far as the
 * screen can tell. [sentToSettings]: the screen opened the app's settings
 * page and has not yet seen the user come back.
 */
internal data class MicPermissionMemory(
    val ambiguousDenials: Int = 0,
    val rationaleSeen: Boolean = false,
    val blocked: Boolean = false,
    val sentToSettings: Boolean = false
)

/**
 * The memory after a permission request returns. Denied with no rationale is
 * ambiguous: it is what a permanent denial returns, but also what a dialog
 * dismissed with Back returns on Android 11+, whether on a fresh install or
 * after a one-time grant expired or was auto-reset. So only a second such
 * result in a row counts as blocked (R1R-7, R2R-4). Right after a denial that
 * left a rationale it is not ambiguous: Back keeps the rationale, so losing
 * it means the user denied for good.
 */
internal fun MicPermissionMemory.afterRequest(granted: Boolean, rationaleAvailable: Boolean): MicPermissionMemory =
    when {
        granted -> MicPermissionMemory()
        rationaleAvailable -> MicPermissionMemory(rationaleSeen = true)
        rationaleSeen -> MicPermissionMemory(blocked = true)
        else -> (ambiguousDenials + 1).let { MicPermissionMemory(ambiguousDenials = it, blocked = it >= 2) }
    }

/** The memory as the screen opens the app's settings page. */
internal fun MicPermissionMemory.afterOpeningSettings(): MicPermissionMemory = copy(sentToSettings = true)

/**
 * The memory when the screen resumes. A rationale means the system recorded a
 * denial and will still show the dialog; a grant (say, in system settings)
 * means any earlier block no longer applies. Coming back from the settings
 * page without a grant, the user may have reset the permission to "Ask every
 * time", which nothing here can see; so the block lifts with one ambiguous
 * result already counted, and the next request decides with at most one
 * dead tap (R2R-4).
 */
internal fun MicPermissionMemory.onResume(granted: Boolean, rationaleAvailable: Boolean): MicPermissionMemory =
    when {
        granted -> MicPermissionMemory()
        rationaleAvailable -> MicPermissionMemory(rationaleSeen = true)
        sentToSettings -> MicPermissionMemory(ambiguousDenials = 1)
        else -> this
    }

/**
 * Pure decision logic for [VoiceMicAction], so it can be tested without the
 * UI or a device (U2). A fresh install shows "Allow microphone"; once the
 * system has stopped showing the dialog ([MicPermissionMemory.blocked]),
 * requestPermission() returns denied without a dialog, so the screen offers
 * "Open app settings" instead of a button that does nothing.
 */
internal fun micAction(hasMic: Boolean, blocked: Boolean): VoiceMicAction =
    when {
        hasMic -> VoiceMicAction.Allowed
        blocked -> VoiceMicAction.OpenAppSettings
        else -> VoiceMicAction.AllowMic
    }

/** This app's entry in system settings, where a denied permission can be granted. */
internal fun appSettingsIntent(context: Context): Intent =
    Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)
    )

private fun shouldShowMicRationale(activity: Activity?): Boolean =
    activity != null &&
        ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)

/**
 * Persists [MicPermissionMemory] across visits. `shouldShowRequestPermissionRationale`
 * is also false before the first request, so without this record a fresh
 * install would jump straight to "Open app settings" (U2); without the blocked
 * flag each visit after a permanent denial would need a dead tap first. The
 * settings jump is recorded too, since changing a permission there can end
 * the process before the screen sees the user come back.
 *
 * Older versions stored a `mic_permission_asked` flag, set by any result
 * including a grant. It can't tell an ambiguous denial from a grant, so it is
 * read as no ambiguous denials (at worst one extra dead tap) and dropped on
 * the next save; `mic_permission_blocked` keeps its key and meaning.
 */
internal object MicPermissionRecord {
    private const val PREFS = "voice_setup_prefs"
    private const val KEY_LEGACY_ASKED = "mic_permission_asked"
    private const val KEY_AMBIGUOUS = "mic_permission_ambiguous_denials"
    private const val KEY_RATIONALE = "mic_permission_rationale_seen"
    private const val KEY_BLOCKED = "mic_permission_blocked"
    private const val KEY_SENT_TO_SETTINGS = "mic_permission_sent_to_settings"

    fun load(context: Context): MicPermissionMemory {
        val prefs = prefs(context)
        return MicPermissionMemory(
            ambiguousDenials = prefs.getInt(KEY_AMBIGUOUS, 0),
            rationaleSeen = prefs.getBoolean(KEY_RATIONALE, false),
            blocked = prefs.getBoolean(KEY_BLOCKED, false),
            sentToSettings = prefs.getBoolean(KEY_SENT_TO_SETTINGS, false)
        )
    }

    fun save(context: Context, memory: MicPermissionMemory) {
        prefs(context).edit {
            remove(KEY_LEGACY_ASKED)
            putInt(KEY_AMBIGUOUS, memory.ambiguousDenials)
            putBoolean(KEY_RATIONALE, memory.rationaleSeen)
            putBoolean(KEY_BLOCKED, memory.blocked)
            putBoolean(KEY_SENT_TO_SETTINGS, memory.sentToSettings)
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
