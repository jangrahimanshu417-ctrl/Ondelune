package com.ondelune.player.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.OutputMode
import com.ondelune.player.library.Album
import com.ondelune.player.library.Library
import com.ondelune.player.library.LibraryRepository
import com.ondelune.player.library.Track
import com.ondelune.player.library.rememberAlbumArt
import com.ondelune.player.library.toMediaItem
import com.ondelune.player.playback.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Snapshot of the player for the interface. */
class NowPlaying {
    var isPlaying by mutableStateOf(false)
    var mediaId by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var album by mutableStateOf("")
    var durationMs by mutableLongStateOf(0L)

    fun update(player: Player) {
        isPlaying = player.isPlaying
        mediaId = player.currentMediaItem?.mediaId
        val md = player.mediaMetadata
        title = md.title?.toString() ?: ""
        artist = md.artist?.toString() ?: ""
        album = md.albumTitle?.toString() ?: ""
        val d = player.duration
        durationMs = if (d > 0) d else 0L
    }
}

@Composable
private fun rememberMediaController(): MediaController? {
    val context = LocalContext.current
    var controller by remember { mutableStateOf<MediaController?>(null) }
    DisposableEffect(Unit) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener(
            { controller = runCatching { future.get() }.getOrNull() },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            controller = null
            MediaController.releaseFuture(future)
        }
    }
    return controller
}

@Composable
private fun rememberNowPlaying(controller: MediaController?): NowPlaying {
    val state = remember { NowPlaying() }
    DisposableEffect(controller) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                state.update(player)
            }
        }
        controller?.let {
            it.addListener(listener)
            state.update(it)
        }
        onDispose { controller?.removeListener(listener) }
    }
    return state
}

@Composable
private fun TiltSensor(motion: DeckMotion) {
    val context = LocalContext.current
    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val x = (event.values[0] / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f)
                motion.tiltX += (x - motion.tiltX) * 0.15f
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
    }
}

@Composable
fun OndeluneRoot(tabletop: Boolean) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.READ_MEDIA_AUDIO] == true) granted = true
    }
    LaunchedEffect(Unit) {
        val wanted = mutableListOf<String>()
        if (!granted) wanted += Manifest.permission.READ_MEDIA_AUDIO
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            wanted += Manifest.permission.POST_NOTIFICATIONS
        }
        if (wanted.isNotEmpty()) launcher.launch(wanted.toTypedArray())
    }

    var skinIndex by remember { mutableIntStateOf(Prefs.skinIndex.coerceIn(0, Skins.size - 1)) }
    val skin = Skins[skinIndex]
    var showIntro by remember { mutableStateOf(!Prefs.introSeen) }

    val library by produceState<Library?>(initialValue = null, granted) {
        if (granted) value = withContext(Dispatchers.IO) { LibraryRepository.load(context) }
    }

    val controller = rememberMediaController()
    val now = rememberNowPlaying(controller)
    val motion = remember { DeckMotion() }
    val status by AudioBus.status.collectAsState()

    DeckDriver(motion, now.isPlaying, now.durationMs) { controller?.currentPosition ?: 0L }
    TiltSensor(motion)

    var panel by remember { mutableStateOf<PanelKind?>(null) }
    var peekAlbum by remember { mutableStateOf<Album?>(null) }
    var railMode by remember { mutableStateOf(RailMode.ALBUMS) }
    val view = LocalView.current

    val currentTrack: Track? = now.mediaId?.toLongOrNull()?.let { library?.byId?.get(it) }
    val art = rememberAlbumArt(currentTrack?.albumId, currentTrack?.uri)

    fun playTracks(tracks: List<Track>, start: Int) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        c.setMediaItems(tracks.map { it.toMediaItem() }, start.coerceIn(0, tracks.size - 1), 0L)
        c.prepare()
        c.play()
    }

    fun togglePlay() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) {
            library?.albums?.firstOrNull()?.let { playTracks(it.tracks, 0) }
            return
        }
        if (c.isPlaying) c.pause() else c.play()
    }

    val deck = DeckActions(
        onScrubStart = {
            motion.scrubbing = true
            motion.scrubOffsetMs = 0L
            motion.velocity = 0f
        },
        onScrub = { delta ->
            motion.rotation = (motion.rotation + delta) % 360f
            // One full turn of the record moves 8 seconds.
            motion.scrubOffsetMs += (delta / 360f * 8000f).toLong()
            if (kotlin.math.abs(delta) > 6f) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        },
        onScrubEnd = {
            val c = controller
            if (c != null && c.mediaItemCount > 0) {
                val target = (motion.positionMs + motion.scrubOffsetMs).coerceIn(0L, now.durationMs.coerceAtLeast(0L))
                c.seekTo(target)
            }
            motion.scrubbing = false
            motion.scrubOffsetMs = 0L
        },
        onTap = { togglePlay() },
    )

    val title = if (currentTrack != null) currentTrack.title else if (now.title.isNotEmpty()) now.title else "Drop the needle"
    val subtitle = when {
        currentTrack != null -> "${currentTrack.artist} · ${currentTrack.album}"
        now.artist.isNotEmpty() -> now.artist
        library == null && !granted -> "Allow access to your music to begin"
        library?.isEmpty == true -> "No music found on this phone yet"
        else -> "Pick a record below"
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(skin.bgTop, skin.bgBottom))),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val wide = maxWidth >= 600.dp
            val topBar: @Composable () -> Unit = {
                TopBar(skin, status, onOutput = { panel = PanelKind.OUTPUT }, onSkins = { panel = PanelKind.SKINS })
            }
            val rail: @Composable (Modifier) -> Unit = { m ->
                val lib = library
                if (lib != null && !lib.isEmpty) {
                    SleeveRail(
                        library = lib,
                        skin = skin,
                        mode = railMode,
                        onModeChange = { railMode = it },
                        playingAlbumId = currentTrack?.albumId,
                        onPlayAlbum = { playTracks(it.tracks, 0) },
                        onPeekAlbum = { peekAlbum = it; panel = PanelKind.PEEK },
                        onPlayTrack = { list, i -> playTracks(list, i) },
                        modifier = m,
                    )
                } else {
                    EmptyLibrary(skin, granted, m) {
                        launcher.launch(arrayOf(Manifest.permission.READ_MEDIA_AUDIO))
                    }
                }
            }
            val controls: @Composable (Boolean) -> Unit = { big ->
                TransportControls(
                    skin = skin,
                    isPlaying = now.isPlaying,
                    big = big,
                    onPrev = { controller?.seekToPrevious() },
                    onPlayPause = { togglePlay() },
                    onNext = { controller?.seekToNext() },
                )
            }
            val seek: (Float) -> Unit = { f ->
                controller?.let { c -> if (now.durationMs > 0) c.seekTo((now.durationMs * f).toLong()) }
            }

            when {
                tabletop -> TabletopLayout(skin, art, motion, deck, title, subtitle, now.durationMs, seek, topBar, controls, rail)
                wide -> ListeningRoomLayout(skin, art, motion, deck, title, subtitle, now.durationMs, seek, topBar, controls, rail)
                else -> CompactLayout(skin, art, motion, deck, title, subtitle, now.durationMs, seek, topBar, controls, rail)
            }
        }

        GlassSheet(visible = panel != null, skin = skin, onDismiss = { panel = null }) {
            when (panel) {
                PanelKind.OUTPUT -> OutputPanelContent(status, skin) { mode ->
                    Prefs.outputMode = mode
                    AudioBus.setMode(mode)
                }
                PanelKind.SKINS -> SkinPanelContent(skinIndex) { i ->
                    skinIndex = i
                    Prefs.skinIndex = i
                    view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                }
                PanelKind.PEEK -> peekAlbum?.let { album ->
                    PeekPanelContent(album, skin) { index ->
                        playTracks(album.tracks, index)
                        panel = null
                    }
                }
                null -> Unit
            }
        }

        if (showIntro) {
            IntroOverlay(skin) {
                showIntro = false
                Prefs.introSeen = true
            }
        }
    }
}

enum class PanelKind { OUTPUT, SKINS, PEEK }

class DeckActions(
    val onScrubStart: () -> Unit,
    val onScrub: (Float) -> Unit,
    val onScrubEnd: () -> Unit,
    val onTap: () -> Unit,
)

@Composable
private fun DeckView(modifier: Modifier, skin: Skin, art: androidx.compose.ui.graphics.ImageBitmap?, motion: DeckMotion, deck: DeckActions) {
    Turntable(
        modifier = modifier,
        skin = skin,
        art = art,
        motion = motion,
        onScrubStart = deck.onScrubStart,
        onScrub = deck.onScrub,
        onScrubEnd = deck.onScrubEnd,
        onTapDeck = deck.onTap,
    )
}

@Composable
private fun TopBar(skin: Skin, status: com.ondelune.player.audio.OutputStatus, onOutput: () -> Unit, onSkins: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Ondelune",
            color = skin.text,
            fontFamily = FontFamily.Serif,
            fontSize = 22.sp,
            letterSpacing = 0.5.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        Pill("Deck", skin) { onSkins() }
        Spacer(Modifier.width(8.dp))
        val label = status.track?.shortLabel()?.takeIf { it.isNotEmpty() } ?: if (status.mode == OutputMode.BIT_PERFECT) "Bit-perfect" else "Enhanced"
        Pill(label, skin, lamp = if (status.bitPerfectActive) LampGreen else skin.accent) { onOutput() }
    }
}

@Composable
private fun CompactLayout(
    skin: Skin,
    art: androidx.compose.ui.graphics.ImageBitmap?,
    motion: DeckMotion,
    deck: DeckActions,
    title: String,
    subtitle: String,
    durationMs: Long,
    seek: (Float) -> Unit,
    topBar: @Composable () -> Unit,
    controls: @Composable (Boolean) -> Unit,
    rail: @Composable (Modifier) -> Unit,
) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        topBar()
        DeckView(Modifier.fillMaxWidth().padding(horizontal = 14.dp).aspectRatio(1.08f), skin, art, motion, deck)
        Spacer(Modifier.height(12.dp))
        VuStrip(Modifier.fillMaxWidth().padding(horizontal = 40.dp).height(46.dp), skin, motion)
        Spacer(Modifier.height(12.dp))
        NowPlayingText(skin, title, subtitle, center = true, modifier = Modifier.padding(horizontal = 24.dp))
        ProgressLine(skin, motion, durationMs, seek, Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 6.dp))
        controls(false)
        Spacer(Modifier.height(10.dp))
        rail(Modifier.fillMaxWidth().weight(1f))
    }
}

@Composable
private fun ListeningRoomLayout(
    skin: Skin,
    art: androidx.compose.ui.graphics.ImageBitmap?,
    motion: DeckMotion,
    deck: DeckActions,
    title: String,
    subtitle: String,
    durationMs: Long,
    seek: (Float) -> Unit,
    topBar: @Composable () -> Unit,
    controls: @Composable (Boolean) -> Unit,
    rail: @Composable (Modifier) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        topBar()
        DeckView(Modifier.fillMaxWidth().weight(0.56f).padding(horizontal = 24.dp, vertical = 6.dp), skin, art, motion, deck)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                NowPlayingText(skin, title, subtitle, center = false)
                ProgressLine(skin, motion, durationMs, seek, Modifier.fillMaxWidth().padding(top = 6.dp, end = 24.dp))
            }
            controls(true)
        }
        rail(Modifier.fillMaxWidth().weight(0.44f))
    }
}

@Composable
private fun TabletopLayout(
    skin: Skin,
    art: androidx.compose.ui.graphics.ImageBitmap?,
    motion: DeckMotion,
    deck: DeckActions,
    title: String,
    subtitle: String,
    durationMs: Long,
    seek: (Float) -> Unit,
    topBar: @Composable () -> Unit,
    controls: @Composable (Boolean) -> Unit,
    rail: @Composable (Modifier) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().weight(1f)) {
            topBar()
            DeckView(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp, vertical = 8.dp), skin, art, motion, deck)
        }
        Column(Modifier.fillMaxWidth().weight(1f).padding(top = 18.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    NowPlayingText(skin, title, subtitle, center = false)
                    ProgressLine(skin, motion, durationMs, seek, Modifier.fillMaxWidth().padding(top = 6.dp, end = 20.dp))
                }
                controls(true)
            }
            rail(Modifier.fillMaxWidth().weight(1f))
        }
    }
}

@Composable
private fun EmptyLibrary(skin: Skin, granted: Boolean, modifier: Modifier, onAsk: () -> Unit) {
    Column(modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(
            if (granted) "Your crate is empty. Copy some music onto the phone, SD card or a USB drive and reopen the app."
            else "Ondelune needs permission to read the music on this phone.",
            color = skin.textMuted,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
        )
        if (!granted) {
            Spacer(Modifier.height(12.dp))
            Pill("Allow access", skin, selected = true) { onAsk() }
        }
    }
}

/** First-launch cinematic: the smoked dust cover lifts away from the deck. */
@Composable
private fun IntroOverlay(skin: Skin, onDone: () -> Unit) {
    val lift = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        delay(600)
        lift.animateTo(1f, tween(1500, easing = FastOutSlowInEasing))
        fade.animateTo(0f, tween(450))
        onDone()
    }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = fade.value }
            .background(Color.Black.copy(alpha = 0.7f * (1f - lift.value)))
            .pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxWidth(0.88f)
                .fillMaxHeight(0.7f)
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 0f)
                    rotationX = -78f * lift.value
                    translationY = -size.height * 0.15f * lift.value
                    cameraDistance = 18f * density
                    alpha = 1f - 0.7f * lift.value
                }
                .clip(RoundedCornerShape(26.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xCC3A3532), Color(0xB3141210), Color(0xCC2A2522)),
                    ),
                )
                .border(1.5.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(26.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Ondelune", color = skin.text, fontFamily = FontFamily.Serif, fontSize = 38.sp)
                Spacer(Modifier.height(8.dp))
                Text("Music by moonlight", color = skin.accent, fontSize = 14.sp)
            }
        }
    }
}
