/*
 * Voice messages (NIP-A0): a small player for recordings in posts and chats, drawn with the
 * recording's waveform when it came with one, and the sheet for recording a new one. Recordings
 * are AAC in an .m4a file, as NIP-A0 asks, and stop at a minute. A recording waits in the app's
 * cache only until it's handed over; one that can't be sent is held in memory to try again.
 */
package app.struthio.nostr.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.struthio.nostr.R
import app.struthio.nostr.str
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors

/**
 * Plays a recording from a web address, or from bytes fetched by [load] (a decrypted chat file,
 * which never touches the disk). The player is made, prepared and released on a thread of its own:
 * releasing one still fetching waits for the server, which on a bad network is long enough for
 * Android to call the app unresponsive (as with videos, see NetVideoView).
 */
@Composable
fun VoicePlayer(
    url: String?,
    seconds: Int?,
    waveform: List<Int>,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    load: (suspend () -> ByteArray)? = null,
) {
    val scope = rememberCoroutineScope()
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var position by remember { mutableIntStateOf(0) }
    var length by remember { mutableIntStateOf((seconds ?: 0) * 1000) }
    val worker = remember { Executors.newSingleThreadExecutor { Thread(it, "voice") } }
    DisposableEffect(Unit) {
        onDispose {
            val done = player
            player = null
            // Never played: nothing to release, and no thread to start just to say so.
            if (done != null) worker.execute { runCatching { done.release() } }
            worker.shutdown()
        }
    }
    LaunchedEffect(playing) {
        while (playing) {
            position = runCatching { player?.currentPosition }.getOrNull() ?: position
            delay(100)
        }
    }
    // Music and podcasts pause while a recording plays, and it pauses for a call or another player.
    val audio = LocalContext.current.getSystemService(AudioManager::class.java)
    DisposableEffect(playing) {
        val focus = if (playing) {
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener { change ->
                    if (change < 0) {
                        runCatching { player?.pause() }
                        playing = false
                    }
                }
                .build()
                .also { audio?.requestAudioFocus(it) }
        } else {
            null
        }
        onDispose { focus?.let { audio?.abandonAudioFocusRequest(it) } }
    }
    // Like videos, a recording stops when its screen is left or the app goes to the background.
    val active = LocalScreenActive.current
    LaunchedEffect(active) { if (!active && playing) runCatching { player?.pause() }.also { playing = false } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && playing) runCatching { player?.pause() }.also { playing = false }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    /** Starts the first play: fetches if needed, then prepares on the worker thread. */
    fun begin() {
        loading = true
        scope.launch {
            val bytes = load?.let { runCatching { it() }.getOrNull() ?: run { loading = false; failed = true; return@launch } }
            // Made on the main thread, so its callbacks come back here.
            val mp = MediaPlayer()
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setOnPreparedListener {
                if (player !== mp) return@setOnPreparedListener
                length = mp.duration.takeIf { it > 0 } ?: length
                loading = false
                mp.start()
                playing = true
            }
            mp.setOnCompletionListener {
                playing = false
                position = 0
            }
            mp.setOnErrorListener { _, _, _ ->
                loading = false
                playing = false
                failed = true
                true
            }
            player = mp
            worker.execute {
                try {
                    if (bytes != null) mp.setDataSource(BytesSource(bytes)) else mp.setDataSource(url ?: error("no address"))
                    mp.prepareAsync()
                } catch (_: Exception) {
                    scope.launch { loading = false; failed = true }
                }
            }
        }
    }

    Row(modifier.padding(top = 10.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilledTonalIconButton(
            onClick = {
                val mp = player
                when {
                    failed -> Unit
                    mp == null -> begin()
                    playing -> { runCatching { mp.pause() }; playing = false }
                    !loading -> { runCatching { mp.start() }; playing = true }
                }
            },
            enabled = !failed,
        ) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) str(R.string.pause) else str(R.string.play_voice_message))
            }
        }
        Waveform(waveform, if (length > 0) position.toFloat() / length else 0f, tint, Modifier.weight(1f).height(32.dp))
        Text(
            if (failed) str(R.string.could_not_play) else clock(if (playing || position > 0) position / 1000 else length / 1000),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Minutes and seconds, like 0:42. */
private fun clock(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)

/**
 * A recording's shape as bars, the played part in [tint]. Without a waveform from the sender, an
 * even row of bars still shows how far along it is.
 */
@Composable
private fun Waveform(levels: List<Int>, progress: Float, tint: Color, modifier: Modifier) {
    val rest = MaterialTheme.colorScheme.outlineVariant
    val bars = remember(levels) { squeeze(levels.ifEmpty { List(BARS) { 30 } }, BARS) }
    Canvas(modifier) {
        val step = size.width / bars.size
        val width = (step * 0.6f).coerceAtLeast(1f)
        bars.forEachIndexed { i, level ->
            val h = (size.height * (level.coerceIn(0, 100) / 100f)).coerceAtLeast(3f)
            drawRoundRect(
                if ((i + 0.5f) / bars.size <= progress) tint else rest,
                topLeft = Offset(i * step, (size.height - h) / 2),
                size = Size(width, h),
                cornerRadius = CornerRadius(width / 2),
            )
        }
    }
}

/** How many bars a waveform is drawn with. */
private const val BARS = 40

/** [levels] brought to [count] values, taking the loudest in each stretch so peaks survive. */
internal fun squeeze(levels: List<Int>, count: Int): List<Int> {
    if (levels.size <= count) return levels
    return List(count) { i ->
        val from = i * levels.size / count
        val to = ((i + 1) * levels.size / count).coerceAtLeast(from + 1)
        levels.subList(from, to).max()
    }
}

/** Audio held in memory, read by MediaPlayer as if it were a file. */
private class BytesSource(private val data: ByteArray) : MediaDataSource() {
    /** Copies from [position] into [buffer], or says the end was reached. */
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= data.size) return -1
        val n = minOf(size.toLong(), data.size - position).toInt()
        System.arraycopy(data, position.toInt(), buffer, offset, n)
        return n
    }

    /** The recording's length in bytes. */
    override fun getSize() = data.size.toLong()

    /** Nothing to let go of: the bytes are just memory. */
    override fun close() = Unit
}

/** Shown when a recording couldn't be sent: it's still here, to send again or throw away. */
@Composable
fun UnsentVoice(onRetry: () -> Unit, onDiscard: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            str(R.string.voice_message_not_sent),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        TextButton(onDiscard) { Text(str(R.string.discard)) }
        TextButton(onRetry) { Text(str(R.string.retry)) }
    }
}

/** A finished recording: the .m4a file's bytes, how long it is, and its waveform (0 to 100). */
class Recording(val bytes: ByteArray, val seconds: Int, val waveform: List<Int>)

/**
 * A sheet for recording a voice message: asks for the microphone, records up to a minute while
 * showing the levels, and hands the recording to [onSend]. Nothing is kept if it's dismissed.
 */
@Composable
fun VoiceRecorderSheet(onDismiss: () -> Unit, onSend: (Recording) -> Unit) {
    val context = LocalContext.current
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    // Once refused for good, Android stops showing the question, so the button opens Zino's settings instead.
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        refused = !it
    }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.RECORD_AUDIO) }
    // Coming back from settings, the answer may have changed.
    val owner = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            }
        }
        owner.addObserver(observer)
        onDispose { owner.removeObserver(observer) }
    }
    val file = remember { File(context.cacheDir, "voice.m4a") }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var started by remember { mutableStateOf(0L) }
    var elapsed by remember { mutableIntStateOf(0) }
    val levels = remember { mutableStateListOf<Int>() }
    var done by remember { mutableStateOf(false) }

    /** Ends the recording, keeping the file. */
    fun stop() {
        val r = recorder ?: return
        recorder = null
        runCatching { r.stop() }.onFailure { file.delete() }
        r.release()
        done = file.exists() && file.length() > 0
    }

    /** Starts a fresh recording, replacing any before it. */
    fun start() {
        file.delete()
        levels.clear()
        done = false
        val r = MediaRecorder(context)
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(64_000)
            r.setAudioSamplingRate(44_100)
            r.setMaxDuration(MAX_SECONDS * 1000)
            r.setOutputFile(file)
            r.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stop() }
            r.prepare()
            r.start()
            recorder = r
            started = System.currentTimeMillis()
        } catch (_: Exception) {
            r.release()
        }
    }
    // The level is sampled ten times a second; that's also the waveform sent with it.
    LaunchedEffect(recorder) {
        while (recorder != null) {
            val amp = runCatching { recorder?.maxAmplitude }.getOrNull() ?: 0
            levels += (amp * 100 / 32767).coerceIn(0, 100)
            elapsed = ((System.currentTimeMillis() - started) / 1000).toInt()
            delay(100)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            recorder?.let { runCatching { it.stop() }; it.release() }
            file.delete()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(str(R.string.voice_message), style = MaterialTheme.typography.titleMedium)
            if (!allowed) {
                Text(str(R.string.zino_needs_the_microphone_to_record), style = MaterialTheme.typography.bodyMedium)
                Button({
                    if (refused) {
                        val settings = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
                        runCatching { context.startActivity(settings) }
                    } else {
                        ask.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }) { Text(if (refused) str(R.string.open_app_settings) else str(R.string.allow_microphone)) }
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledIconButton({ if (recorder != null) stop() else start() }, Modifier.size(56.dp)) {
                    Icon(if (recorder != null) Icons.Rounded.Stop else Icons.Rounded.Mic, if (recorder != null) str(R.string.stop_recording) else str(R.string.record))
                }
                Waveform(levels.toList(), if (recorder != null) 1f else 0f, MaterialTheme.colorScheme.primary, Modifier.weight(1f).height(40.dp))
                Text(clock(elapsed) + " / " + clock(MAX_SECONDS), style = MaterialTheme.typography.labelMedium)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onDismiss) { Text(str(R.string.cancel)) }
                Button(
                    {
                        val bytes = file.readBytes()
                        file.delete()
                        onSend(Recording(bytes, elapsed.coerceAtLeast(1), squeeze(levels.toList(), 100)))
                    },
                    enabled = done && recorder == null,
                    modifier = Modifier.padding(start = 8.dp),
                ) { Text(str(R.string.send)) }
            }
        }
    }
}

/** NIP-A0 asks for voice messages of about a minute at most. */
private const val MAX_SECONDS = 60
