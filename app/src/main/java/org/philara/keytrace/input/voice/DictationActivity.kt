package org.philara.keytrace.input.voice

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import org.philara.keytrace.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The visible surface of the system recognition service: a small floating
 * panel that records via [DictationSession] (auto-stops on a pause),
 * transcribes through the shared engine, and reports one [DictationEvent].
 * The microphone rules require a foreground surface; this activity is it.
 */
class DictationActivity : ComponentActivity() {

    private var transcribing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ActiveDictation.isActive()) {
            finish()
            return
        }
        val session = DictationSession(cacheDir)
        ActiveDictation.setStopper { session.stop() }
        var phase by mutableStateOf(DictationPhase.Listening)
        transcribing = false
        setContent {
            BackHandler {
                if (transcribing) finish() else session.stop()
            }
            DictationPanel(
                phase = phase,
                elapsedMs = { session.elapsedMs() },
                onStop = { if (transcribing) finish() else session.stop() }
            )
        }
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) { session.record() }
            transcribing = true
            withContext(Dispatchers.Main) { phase = DictationPhase.Transcribing }
            val event = when (outcome) {
                is DictationOutcome.Clip -> {
                    val text = try {
                        withContext(Dispatchers.IO) {
                            val engine = SpeechEngineProvider.get(this@DictationActivity)
                            VoiceTranscript.stripNonSpeech(
                                engine.transcribe(outcome.clip.wav.absolutePath)
                            )
                        }
                    } catch (_: Exception) {
                        null
                    }
                    withContext(Dispatchers.IO) { outcome.clip.wav.delete() }
                    if (text.isNullOrEmpty()) DictationEvent.NoSpeech
                    else DictationEvent.Done(text)
                }
                DictationOutcome.NoSpeech -> DictationEvent.NoSpeech
                DictationOutcome.MicUnavailable -> DictationEvent.Failed
            }
            ActiveDictation.finish(event)
            finish()
        }
    }

    override fun onDestroy() {
        // Backing out mid-dictation cancels it. finish() is idempotent, so a
        // delivery that already happened makes this a no-op.
        ActiveDictation.finish(DictationEvent.Cancelled)
        super.onDestroy()
    }
}

private enum class DictationPhase { Listening, Transcribing }

@Composable
private fun DictationPanel(
    phase: DictationPhase,
    elapsedMs: () -> Long,
    onStop: () -> Unit
) {
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(phase) {
        while (phase == DictationPhase.Listening) {
            elapsed = elapsedMs()
            delay(200)
        }
    }
    MaterialTheme(colorScheme = darkColorScheme()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
                modifier = Modifier.padding(horizontal = 32.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (phase == DictationPhase.Listening) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.dictation_listening),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp
                        )
                        Text(
                            text = formatSeconds(elapsed),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                            Icon(
                                imageVector = Icons.Default.Stop,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.dictation_stop))
                        }
                    } else {
                        CircularProgressIndicator(modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.voice_transcribing),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }
    }
}

private fun formatSeconds(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(total / 60, total % 60)
}
