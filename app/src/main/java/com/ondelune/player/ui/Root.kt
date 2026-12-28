package com.ondelune.player.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.delay
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf // v2.3.0 R6
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.LibraryRepository
import com.ondelune.player.library.LibrarySync // v2.3.0 R6
import com.ondelune.player.library.SearchIndex
import com.ondelune.player.library.rememberAlbumArt
import com.ondelune.player.lyrics.Lyrics
import com.ondelune.player.lyrics.LyricsRepo
import com.ondelune.player.playlistio.PlaylistAutoImport
import com.ondelune.player.skin.NightSpec
import com.ondelune.player.skin.SkinSpec
import com.ondelune.player.skin.SkinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

@Composable
fun OndeluneApp(tabletop: Boolean, hingeFraction: Float) {
    val context = LocalContext.current
    val prefsVersion by Prefs.version.collectAsState()
    val installed by SkinStore.installed.collectAsState()
    val packVersion by SkinStore.packVersion.collectAsState()
    val skinId = remember(prefsVersion, installed) {
        Prefs.skinId.takeIf { it in installed || SkinStore.isInstalled(context, it) } ?: SkinStore.BUILT_IN
    }
    val spec = remember(skinId, installed, packVersion) { SkinStore.loadSpec(context, skinId) }
    LaunchedEffect(spec) {
        SoundFx.set = spec.sounds.set
        SoundFx.skinVolume = spec.sounds.volume
        SkinStore.releaseExcept(spec.id)
    }
    // v1.0.9 Signature rooms: past the evening's halfway point the room wears its night palette.
    val nightLook = Evening.nightPalette
    val shownSpec = remember(spec, nightLook) {
        spec.evening?.nightPalette?.takeIf { nightLook }?.let { spec.copy(palette = it) } ?: spec
    }
    val skin = rememberSkinUi(shownSpec)
    OndeluneTheme(skin) {
        AppContent(tabletop, hingeFraction, prefsVersion)
    }
}

@Composable
private fun AppContent(tabletop: Boolean, hingeFraction: Float, prefsVersion: Int) {
    val context = LocalContext.current
    val view = LocalView.current
    val skin = LocalSkin.current
    val spec = skin.spec
    val state = remember { AppState(context.applicationContext) }
    val ui = state.ui
    val now = state.now
    val motion = state.motion
    ControllerConnection(state)

    // ---------- Permission ----------
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val askedByUser = remember { booleanArrayOf(false) }
    // 2.16.0: the rationale flag and the clock just before a request, and whether one is in flight. Rationale is also
    // false after a dismissed first dialog and after a second "Don't allow"; only a request Android answered at once
    // (no dialog at all: a permanent denial) sends the listener to App info.
    val rationaleBefore = remember { booleanArrayOf(false) }
    val askedAt = remember { longArrayOf(0L) }
    val asking = remember { booleanArrayOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        asking[0] = false
        if (result[Manifest.permission.READ_MEDIA_AUDIO] == true) {
            granted = true
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val activity = context.hostActivity()
            val rationaleNow = activity?.shouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_AUDIO) == true
            val autoDenied = !rationaleBefore[0] && !rationaleNow && SystemClock.uptimeMillis() - askedAt[0] < AUTO_DENY_MS
            if (askedByUser[0] && activity != null && autoDenied) {
                // Android stops showing its dialog after repeated denials; "Allow access" then leads to App info instead.
                Toast.makeText(context, "Allow Music and audio in App info", Toast.LENGTH_LONG).show()
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            } else if (!askedByUser[0] && Prefs.onboardingDone) {
                // 2.16.0: a launch-time (or resume / crate) ask refused, or auto-denied silently: say what is missing.
                state.toast("Ondelune needs Music and audio access: allow it in App info")
            }
        }
        askedByUser[0] = false
    }
    // v2.3.0 R6: the media index stamp of the last completed library load, and how many loads are running.
    val libStamp = remember { arrayOfNulls<String>(1) }
    val libLoading = remember { intArrayOf(0) }
    // 2.16.0: one library load at a time. A restarted load waits for the running one (LibraryRepository.load is
    // blocking and runs to its end even when cancelled), so setup's grant / restore / source taps never scan in parallel.
    val libMutex = remember { Mutex() }
    val wentAway = remember { booleanArrayOf(false) }
    val resumeSeen = remember { booleanArrayOf(false) }
    var resumeTick by remember { mutableIntStateOf(0) } // v2.3.0 R6
    // v2.2.0 final3: a grant made in Android's App info (after "Not now" / auto-denial) does not restart the app;
    // pick it up on return. Only flips denied -> granted, which re-keys the library effect below (no new prompt).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (!granted && ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            granted = true
        }
        // v2.3.0 R6: the first resume is the launch itself (its own load covers it); later ones check the index.
        if (resumeSeen[0]) resumeTick++
        resumeSeen[0] = true
    }
    // v2.3.0 R6: back in the foreground, reload the library (the Rescan path) only if MediaStore actually changed.
    LaunchedEffect(resumeTick) {
        if (resumeTick == 0 || !granted || libLoading[0] > 0) return@LaunchedEffect
        val last = libStamp[0] ?: return@LaunchedEffect
        val nowStamp = withContext(Dispatchers.IO) { LibrarySync.mediaStamp(context) } ?: return@LaunchedEffect
        if (nowStamp != last && libLoading[0] == 0) state.libraryVersion++
    }
    fun askPermission(byUser: Boolean = false) {
        // 2.16.0: never two requests at once (the launch, resume and crate asks below may meet).
        if (asking[0] && SystemClock.uptimeMillis() - askedAt[0] < 60_000L) return
        askedByUser[0] = byUser
        rationaleBefore[0] = context.hostActivity()?.shouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_AUDIO) == true
        askedAt[0] = SystemClock.uptimeMillis()
        asking[0] = true
        val wanted = mutableListOf(Manifest.permission.READ_MEDIA_AUDIO)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            wanted += Manifest.permission.POST_NOTIFICATIONS
        }
        runCatching { permissionLauncher.launch(wanted.toTypedArray()) }.onFailure { asking[0] = false }
    }
    // 2.16.0: setup finished (or Android App info visited) without access: ask again when the listener comes back to
    // the app (only after it really left: the permission dialog itself pauses but never stops the activity).
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { wentAway[0] = true }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (!wentAway[0]) return@LifecycleEventEffect
        wentAway[0] = false
        if (Prefs.onboardingDone &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            askPermission()
        }
    }
    // 2.16.0: opening the (empty) crate without access asks for it, or says where to allow it.
    LaunchedEffect(ui.crateOpen) {
        if (ui.crateOpen && !granted && Prefs.onboardingDone) askPermission()
    }
    var showIntro by remember(prefsVersion) { mutableStateOf(!Prefs.introSeen) }
    val openingSeen = remember(prefsVersion) { runCatching { Prefs.opening20Seen }.getOrDefault(true) } // 2.6.0 B4c
    var onboarding by remember(prefsVersion) { mutableStateOf(!Prefs.onboardingDone) } // v0.7 (A): Care → "Run setup again"
    LaunchedEffect(Unit) {
        if (Prefs.onboardingDone && !granted) askPermission()
    }

    // ---------- Library ----------
    LaunchedEffect(granted, state.libraryVersion) {
        if (!granted) {
            // v2.2.0 final3: re-check at the moment of a load / Rescan; flipping granted re-keys this effect, which then loads.
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED) granted = true
            return@LaunchedEffect
        }
        // v2.3.0 R6: stamp taken before the load, so a change made while it runs is still seen on the next resume.
        val (stamp, lib) = libMutex.withLock {
            libLoading[0]++
            try {
                withContext(Dispatchers.IO) { LibrarySync.mediaStamp(context) to runCatching { LibraryRepository.load(context) }.getOrNull() }
            } finally {
                libLoading[0]--
            }
        }
        if (lib != null) {
            if (stamp != null) libStamp[0] = stamp // v2.3.0 R6
            state.index = withContext(Dispatchers.Default) { SearchIndex(lib) }
            state.library = lib
            // Playlist files in the music folders become playlists (new or changed files only).
            if (Prefs.findPlaylists) {
                val n = PlaylistAutoImport.run(context, lib)
                if (n > 0) state.toast(if (n == 1) "Found a playlist in your folders" else "Found $n playlists in your folders")
            }
        }
    }

    // ---------- Deck ----------
    DeckDriver(motion, now.isPlaying, now.hasMedia, now.ended, now.durationMs) { state.positionMs() }
    TiltSensor(motion, remember(prefsVersion) { Prefs.tilt })
    ListeningExtras(state) // v0.9 B: needle-drop seek, record wear
    val reduceMotion = rememberReduceMotion()
    SideEffect {
        motion.reduceMotion = reduceMotion
        motion.onEvent = { e ->
            when (e) {
                DeckEvent.LIFT -> SoundFx.play(SoundFx.Kind.LIFT)
                DeckEvent.DROP -> SoundFx.play(SoundFx.Kind.DROP)
                DeckEvent.LAMP -> SoundFx.play(SoundFx.Kind.LAMP)
            }
        }
        motion.warmth = LAMP_WARMTHS[Math.floorMod(Prefs.lampWarmth, LAMP_WARMTHS.size)]
        // The lamp's steps; the easter egg dims the room to candlelight and gives back the previous step after.
        motion.nightTarget = if (ui.lampStep >= 1 || ui.eggOpen) 1f else 0f
        motion.eveningSeconds = spec.evening?.let { it.durationMs / 1000f } ?: 0f // v1.0.9 Signature evening
        motion.candleTarget = if (ui.eggOpen) 1f else 0f // v1.0.7: Candlelit retired; the egg keeps its candle
        motion.eggActive = ui.eggOpen
    }
    LaunchedEffect(ui.eggOpen) {
        if (ui.eggOpen) motion.egg = 0f
    }
    // Play reverses the easter egg (as a tap or Back does).
    LaunchedEffect(now.isPlaying) {
        if (now.isPlaying && ui.eggOpen) ui.eggOpen = false
    }
    val keepOn = remember(prefsVersion) { Prefs.keepScreenOn }
    LaunchedEffect(now.isPlaying, keepOn) {
        view.keepScreenOn = keepOn && now.isPlaying
        if (now.isPlaying) {
            motion.lampTarget = 1f
            motion.restForced = false
        }
    }
    val sleepFired by AudioBus.sleepFired.collectAsState()
    val firstFired = remember { intArrayOf(AudioBus.sleepFired.value) }
    LaunchedEffect(sleepFired) {
        if (sleepFired != firstFired[0]) {
            firstFired[0] = sleepFired
            motion.restForced = true
            motion.lampTarget = 0f
            SoundFx.play(SoundFx.Kind.LAMP)
            state.toast("Good night")
        }
    }

    val track = state.current
    val art = rememberAlbumArt(track?.albumId, track)
    val lastMedia = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(now.mediaId) {
        val prev = lastMedia[0]
        val id = now.mediaId
        if (prev != null && id != null && prev != id) {
            // The music has already started; the quiet dissolve only plays over it, on every track change.
            motion.startChange(art)
        }
        lastMedia[0] = id
    }
    // The arm's band: where this track sits within its album.
    LaunchedEffect(track?.id, state.library) {
        val t = track
        val album = t?.let { state.library?.albumOf(it) }
        if (t == null || album == null || album.tracks.size < 2) {
            motion.albumStartMs = 0L
            motion.albumTotalMs = 0L
        } else {
            var start = 0L
            var total = 0L
            var found = false
            for (x in album.tracks) {
                if (x.id == t.id) found = true
                if (!found) start += x.durationMs.coerceAtLeast(0L)
                total += x.durationMs.coerceAtLeast(0L)
            }
            motion.albumStartMs = if (found) start else 0L
            motion.albumTotalMs = if (found && total > 0L) total else 0L
        }
    }

    // ---------- Skin art ----------
    val config = LocalConfiguration.current
    val dens = LocalDensity.current
    val screenW = with(dens) { config.screenWidthDp.dp.roundToPx() }
    val screenH = with(dens) { config.screenHeightDp.dp.roundToPx() }
    // Portrait (phones, the cover screen, split screen) or the unfolded room; tabletop keeps its own layout.
    val portrait = usesPortrait(config.screenWidthDp, config.screenHeightDp, tabletop)
    // A pack updated in the background reloads its plate too (as rememberSkinImage does for the night plate).
    val packVersion by SkinStore.packVersion.collectAsState()
    // v1.0.10: half-folded (tabletop), a room with a "flex" plate shows that wider room instead of cropping the square one.
    // v2.0: a phone or tablet held sideways takes the room's wide (or flex) plate instead of a thin strip of the
    // square one; the Fold unfolded keeps the square room. The deck box is the screen less the lower panel.
    val deckAspect = config.screenWidthDp.toFloat() / (config.screenHeightDp * DECK_FRACTION).coerceAtLeast(1f)
    // v2.0: held sideways, the chosen view (Full deck, Tabletop, Minimal).
    val landscapeView = remember(prefsVersion) { Prefs.landscapeView }
    val sideways = !tabletop && deckAspect > LANDSCAPE_BAR_ASPECT
    val landscapeMinimal = sideways && landscapeView == "minimal"
    val roomKey = remember(spec, tabletop, deckAspect, landscapeView) { spec.roomKeyFor(tabletop, deckAspect, landscapeView) }
    val roomSpec = remember(spec, roomKey) { spec.forRoomKey(roomKey) }
    // 2.16.0: a Fold (it has a hinge) keeps both screens' art ready, so neither a fold nor an unfold starts on the
    // drawn room; other devices keep the other posture's night only through the 600 ms fade ([folding]).
    val foldable = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE) }
    var settledPortrait by remember { mutableStateOf(portrait) }
    LaunchedEffect(portrait) {
        delay(700L)
        settledPortrait = portrait
    }
    val folding = portrait != settledPortrait
    // 2.16.0: the plate is tagged with what it is, and never nulled on a fold: the outgoing room fades out on its own
    // plate, and on a Fold's cover screen it is decoded ahead (the cover's long side is at least the inner screen's).
    val plateKey = spec.id + "/" + roomSpec.unfolded.plate
    val plateUnfolded by produceState<Pair<String, ImageBitmap?>?>(null, spec.id, roomSpec.unfolded.plate, portrait, packVersion) {
        if (!portrait || foldable) {
            val side = maxOf(screenW, screenH)
            value = plateKey to withContext(Dispatchers.IO) { SkinStore.plate(context, spec.id, roomSpec.unfolded.plate, side, side) }
        }
    }
    // The room switches posture only once its own plate is ready, so the record never sits on the other plate.
    var roomShown by remember(spec.id) { mutableStateOf<Pair<SkinSpec, ImageBitmap?>>(roomSpec to null) }
    var roomShownKey by remember(spec.id) { mutableStateOf(roomKey) }
    LaunchedEffect(roomSpec, plateUnfolded) {
        val got = plateUnfolded
        if (got == null || got.first != plateKey) {
            // 2.16.0: this plate is not decoded yet: the drawn room only while no plate has been shown at all.
            if (roomShown.second == null) {
                roomShown = roomSpec to null
                roomShownKey = roomKey
            }
            return@LaunchedEffect
        }
        val p = got.second
        val u = roomSpec.unfolded
        val fits = p == null || kotlin.math.abs(p.width.toFloat() / p.height - u.imageW.toFloat() / u.imageH) <= 0.02f * u.imageW / u.imageH
        if (fits) {
            roomShown = roomSpec to p
            roomShownKey = roomKey
        }
    }
    // v1.0.9: a Signature room offers only its own lower styles.
    val lowerStyle = remember(prefsVersion, spec.evening) { spec.lowerStyleFor(Prefs.lowerStyle) }
    // v0.9 A: the Lounge plays as the full deck in a room without its art.
    val portraitView = remember(prefsVersion, spec) { effectivePortraitView(spec, Prefs.portraitHero) }
    // v2.4.0: the cover screen uses the room's cover version of the panel (its own picture, dusk and night) when it has one.
    val lowerCover = portrait && spec.lower.forStyle(lowerStyle).cover != null
    val lowerKey = if (lowerCover) lowerStyle + "_cover" else lowerStyle
    val lowerArt = rememberSkinImage(spec.id, spec.lower.forStyle(lowerStyle).image, maxOf(screenW, screenH), maxOf(screenW, screenH) / 3)
    // Each screen gets only its own picture (never the other screen's while folding or decoding): the cover screen's
    // version is loaded whenever the room has one, and the cover screen shows nothing until it is ready.
    val coverArtName = spec.lower.forStyle(lowerStyle).cover?.image
    val lowerArtCover = rememberSkinImage(spec.id, coverArtName, maxOf(screenW, screenH), maxOf(screenW, screenH) / 3)
    val portraitLowerArt = if (coverArtName != null) lowerArtCover else lowerArt
    // 2.16.0: the names stay put across folds (each picture is cached per room anyway), so the outgoing screen keeps
    // its plate and sprites through the fade and the incoming one finds them ready instead of popping in.
    val volSprite = rememberSkinImage(spec.id, spec.unfolded.volume?.sprite, 512, 512)
    val hero = remember(spec, portraitView) { portraitHero(spec, portraitView) }
    val portraitPlateName = if (isMinimalView(portraitView)) spec.portrait.minimalBackdrop else hero.plate
    val portraitPlate = rememberSkinImage(spec.id, portraitPlateName, screenW, screenH)
    val heroSprite = rememberSkinImage(spec.id, if (!isMinimalView(portraitView)) heroSpriteName(hero) else null, 512, 512)
    // The lamp's night plates: decoded when the room loads if memory allows, else when the lamp is first
    // touched; they share the day plates' cache keys, so a skin change releases them too.
    var nightWanted by remember(spec.id) { mutableStateOf(nightPreload()) }
    // v1.0.5: the Room Window widget follows the room and the lamp.
    LaunchedEffect(ui.lampStep > 0, spec.id) {
        runCatching { com.ondelune.player.playback.WidgetState.ambience(context.applicationContext, ui.lampStep > 0, spec.id) }
    }
    LaunchedEffect(ui.lampStep, ui.eggOpen, spec.id) {
        if (ui.lampStep > 0 || ui.eggOpen) nightWanted = true
    }
    // v2.0: the clock's (or a held) dusk and night need the room's dusk and night pictures too.
    val clockWantsNight by remember { derivedStateOf { DayLight.nightMix > 0.01f || DayLight.duskMix > 0.01f } }
    LaunchedEffect(clockWantsNight, spec.id) {
        if (clockWantsNight) nightWanted = true
    }
    // 2.16.0: each screen has its own night and dusk: the outgoing one keeps its own through the fold's fade (it used
    // to get the other screen's, which nightFor rejects, so it popped to day), and a Fold decodes the incoming ones ahead.
    // The room's own: of the room on screen while it is the outgoing (or preloaded) one, else of the room asked for.
    val unfoldedKey = if (portrait) roomShownKey else roomKey
    val nightName = when {
        !nightWanted || !(!portrait || foldable || folding) -> null
        else -> when (unfoldedKey) {
            "flex" -> FLEX_NIGHT
            "wide" -> WIDE_NIGHT
            "wide_table" -> WIDE_TABLE_NIGHT
            else -> NightSpec.UNFOLDED_PLATE
        }
    }
    val nightNamePortrait = when {
        !nightWanted || !(portrait || foldable || folding) -> null
        isMinimalView(portraitView) || hero.plate == null -> null
        else -> NightSpec.heroPlate(portraitView)
    }
    val nightPlate = rememberSkinImage(spec.id, nightName, maxOf(screenW, screenH), maxOf(screenW, screenH))
    val nightPlatePortrait = rememberSkinImage(spec.id, nightNamePortrait, screenW, screenH)
    // v1.0.9 Signature rooms: the dusk plate of the same view, and the lower panel's lit-night art.
    val evening = spec.evening
    val duskPlate = rememberSkinImage(
        spec.id, if (evening == null || nightName == null) null else evening.duskPlate(unfoldedKey),
        maxOf(screenW, screenH), maxOf(screenW, screenH),
    )
    val duskPlatePortrait = rememberSkinImage(
        spec.id, if (evening == null || nightNamePortrait == null) null else evening.duskPlate(portraitView),
        screenW, screenH,
    )
    // v2.4.0: keyed by the version, so a fold never shows the other screen's picture while the new one decodes.
    val lowerNightArt = key(lowerKey) {
        rememberSkinImage(
            spec.id, if (evening != null && nightWanted) evening.lowerNight[lowerKey] else null,
            maxOf(screenW, screenH), maxOf(screenW, screenH) / 3,
        )
    }
    // v1.0.10: the per-sleeve tile of the lower style (the Taj's niches), day and lit night.
    // v2.4.0: the cover version's own tile when it has one (its measurements and picture always pair up).
    val tileName = spec.lower.forStyle(lowerStyle, lowerCover).tile
    // Its night/dusk tiles are "<style>_cover_tile" only when the cover version has a tile of its own.
    val tileKey = if (lowerCover && tileName != spec.lower.forStyle(lowerStyle).tile) lowerKey else lowerStyle
    val tileDay = key(tileKey) { rememberSkinImage(spec.id, tileName, 768, 768) }
    val tileNight = key(tileKey) {
        rememberSkinImage(
            spec.id, if (tileName != null && evening != null && nightWanted) evening.lowerNight["${tileKey}_tile"] else null, 768, 768,
        )
    }
    // v2.2.0: the panel's own dusk (art and tile), so the lower panel turns with the room's dusk plate.
    val lowerDuskArt = key(lowerKey) {
        rememberSkinImage(
            spec.id, if (evening != null && nightWanted) evening.lowerDusk[lowerKey] else null,
            maxOf(screenW, screenH), maxOf(screenW, screenH) / 3,
        )
    }
    val tileDusk = key(tileKey) {
        rememberSkinImage(
            spec.id, if (tileName != null && evening != null && nightWanted) evening.lowerDusk["${tileKey}_tile"] else null, 768, 768,
        )
    }
    // 2.0.3: the night palette (light text) follows the room, so the clock's night counts as well as the lamp's.
    val clockNightOn by remember { derivedStateOf { DayLight.nightMix >= 0.5f } }
    LaunchedEffect(ui.lampStep, ui.eggOpen, spec.id, clockNightOn) {
        if (spec.evening?.nightPalette == null) {
            Evening.nightPalette = false
            return@LaunchedEffect
        }
        var waited = 0
        while (waited < 20_000) {
            val want = max(motion.night, DayLight.nightMix) >= 0.5f
            if (Evening.nightPalette != want) Evening.nightPalette = want
            if (motion.night == motion.nightTarget) break
            delay(60)
            waited += 60
        }
        Evening.nightPalette = motion.nightTarget >= 0.5f || DayLight.nightMix >= 0.5f
    }
    // v2.3.0 R6: decode this room's tonearm pictures ahead of the first swing (the draw path still decodes if not ready).
    LaunchedEffect(spec) {
        withContext(Dispatchers.Default) { runCatching { ArmSprites.prewarm(spec) } }
    }
    val vinyl by produceState<ImageBitmap?>(null) {
        value = withContext(Dispatchers.IO) { SkinStore.vinyl(context, 1024) }
    }

    // ---------- Lyrics ----------
    var lyricsLoading by remember { mutableStateOf(false) }
    // "Search online" asks once for this track, past the recent-miss marker and on any network.
    var searchFor by remember { mutableStateOf<Long?>(null) }
    // v2.3.0 R6: key the load on the settings lyrics actually read, not on every save (which blanked them to "loading").
    val lyricsPrefs = remember(prefsVersion) { Triple(Prefs.lyricsOnline, Prefs.preferLrc, Prefs.treeUris) }
    val lyrics by produceState<Lyrics?>(null, track?.id, lyricsPrefs, searchFor) {
        val t = track
        if (t == null) {
            value = null
            lyricsLoading = false // v2.2.0 final: a load cancelled by the queue emptying left "loading" showing
            return@produceState
        }
        val force = searchFor == t.id
        lyricsLoading = true
        // v2.2.0 final: let a track change cancel the old load instead of it writing null/not-loading over the new one
        val found = try { LyricsRepo.load(context, t, force) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { null }
        value = found
        lyricsLoading = false
        if (force) {
            if (found == null) state.toast("No lyrics found online")
            searchFor = null
        }
    }
    val lyricsFeed = LyricsFeed(lyrics, lyricsLoading) { track?.id?.let { searchFor = it } }
    val lyricLine by remember(lyrics) {
        derivedStateOf {
            val l = lyrics
            val i = l?.indexAt(motion.positionMs) ?: -1
            if (l != null && i >= 0) l.lines[i].text else null
        }
    }

    // ---------- Actions ----------
    val scrubTick = remember { floatArrayOf(0f) }
    val deckActions = remember(state) {
        DeckActions(
            onTapRecord = {
                view.haptic(HapticFeedbackConstants.CONFIRM)
                SoundFx.play(SoundFx.Kind.CUE)
                state.togglePlay()
            },
            onLongPressRecord = {
                view.haptic(HapticFeedbackConstants.LONG_PRESS)
                ui.queueOpen = true
            },
            onScrubStart = {
                motion.scrubbing = true
                motion.scrubOffsetMs = 0L
                motion.velocity = 0f
                scrubTick[0] = 0f
            },
            onScrub = { d ->
                motion.rotation = (motion.rotation + d) % 360f
                motion.scrubOffsetMs += (d / 360f * 8000f).toLong()
                scrubTick[0] += abs(d)
                if (scrubTick[0] > 15f) {
                    scrubTick[0] = 0f
                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                }
            },
            onScrubEnd = { commit ->
                val c = state.controller
                if (commit && c != null && c.mediaItemCount > 0 && motion.scrubOffsetMs != 0L) {
                    val target = (motion.positionMs + motion.scrubOffsetMs).coerceIn(0L, now.durationMs.coerceAtLeast(0L))
                    c.seekTo(target)
                }
                motion.scrubbing = false
                motion.scrubOffsetMs = 0L
            },
            onSwipe = { dir ->
                view.haptic(HapticFeedbackConstants.CONFIRM)
                if (dir > 0) state.next() else state.previous()
            },
            onPullDown = { ui.searchOpen = true },
            onPullUp = { ui.openCrate() },
            onBackspin = {
                if (!state.now.isPlaying) {
                    view.haptic(HapticFeedbackConstants.LONG_PRESS)
                    ui.eggOpen = true
                }
            },
            isPlaying = { state.now.isPlaying },
        )
    }
    val lampActions = remember(state) {
        LampActions(
            onTap = {
                view.haptic(HapticFeedbackConstants.CONFIRM) // 2.0.3: a clear tick in every room
                if (AudioBus.carConnected.value) {
                    // The phone stays plainly lit while Android Auto is connected.
                    ui.lightsDown = false
                    state.toast("Lights stay up while Android Auto is connected")
                } else {
                    // 2.0.1: back to the 1.0.x lamp. Lights on <-> Suite. In a Classic room that is the Suite lighting;
                    // in a Signature room (Taj, Riviera) the Suite is the staged evening, one continuous
                    // Day > Dusk > Night (see Evening), and a second tap brings the day back.
                    SoundFx.play(SoundFx.Kind.LAMP)
                    ui.lampStep = if (ui.lampStep > 0) 0 else 1
                }
            },
            onDoubleTap = {
                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                SoundFx.play(SoundFx.Kind.LAMP)
                Prefs.lampWarmth = (Prefs.lampWarmth + 1) % LAMP_WARMTHS.size
            },
            onLongPress = {
                view.haptic(HapticFeedbackConstants.LONG_PRESS)
                ui.sleepDial = true
            },
        )
    }

    val status by AudioBus.status.collectAsState()
    val carConnected by AudioBus.carConnected.collectAsState()
    LaunchedEffect(carConnected) { if (carConnected) ui.lightsDown = false }
    // A queue started from the car (or anywhere else) updates "Playing from" on the phone too.
    LaunchedEffect(prefsVersion) { state.syncContextFromPrefs() }
    BackHandler(enabled = ui.anyOpen) { ui.back() }
    LaunchedEffect(ui.toast) {
        if (ui.toast != null) {
            kotlinx.coroutines.delay(2600)
            ui.toast = null
        }
    }

    // ---------- Layout ----------
    // v0.7 (A): the rear-panel flip is gone; settings open as full-screen cards over the dimmed, blurred room.

    // ---------- Look mode ----------
    val look = remember { Animatable(0f) }
    val lookSwipe = remember { Animatable(0f) }
    LaunchedEffect(ui.lookOpen) {
        if (ui.lookOpen) view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
        look.animateTo(if (ui.lookOpen) 1f else 0f, spring(dampingRatio = 0.84f, stiffness = 240f))
        if (!ui.lookOpen) lookSwipe.snapTo(0f)
    }
    val lookShown by remember { derivedStateOf { look.value > 0.001f || ui.lookOpen } }
    val cardShape = remember { RoundedCornerShape(38.dp) }

    BoxWithConstraints(Modifier.fillMaxSize().background(skin.background)) {
        val compact = portrait
        if (lookShown) LookBackdrop(spec.id) { look.value }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val t = look.value
                    if (t > 0.0005f || lookSwipe.value != 0f) {
                        val sc = 1f - (1f - LOOK_SCALE) * t
                        scaleX = sc
                        scaleY = sc
                        translationY = lookShiftY() * size.height * t
                        translationX = lookSwipe.value
                        shape = cardShape
                        clip = true
                        shadowElevation = 30.dp.toPx() * t
                    }
                }
                .pinchToLook(
                    enabled = { !ui.lookOpen && !ui.rearOpen && !ui.eggOpen && !onboarding }, // v1.0.4: works in Suite and Candlelit too
                    onPinch = { ui.openLook() },
                ),
        ) {
            // v0.9 A: roomFreeze: once the browse screen or the settings have settled open, the blurred room is a still.
            Box(Modifier.fillMaxSize().settingsBackdrop(state).roomFreeze(state)) {
                CompositionLocalProvider(
                    LocalDuskPlate provides (if (portrait) duskPlatePortrait else duskPlate),
                    LocalLowerNightArt provides lowerNightArt,
                    LocalLowerTiles provides (tileDay to tileNight),
                    LocalLowerDusk provides (lowerDuskArt to tileDusk),
                ) {
                    Crossfade(targetState = compact, animationSpec = tween(600), label = "fold") { isCompact ->
                        // v2.4.0: while folding, the outgoing screen of a room with cover art gets no panel night/dusk
                        // or tiles (they now belong to the other screen); it fades out on its day art.
                        val coverArt = spec.lower.forStyle(lowerStyle).cover
                        val foreign = isCompact != portrait && coverArt != null
                        // Tiles only when the cover version has a tile of its own (a shared tile stays, so bays never blink).
                        val foreignTile = foreign && coverArt?.tile != spec.lower.forStyle(lowerStyle).tile
                        CompositionLocalProvider(
                            LocalDuskPlate provides (if (isCompact) duskPlatePortrait else duskPlate), // 2.16.0: its own screen's
                            LocalLowerNightArt provides (if (foreign) null else lowerNightArt),
                            LocalLowerTiles provides (if (foreignTile) (null to null) else (tileDay to tileNight)),
                            LocalLowerDusk provides (if (foreign) (null to null) else (lowerDuskArt to tileDusk)),
                        ) {
                        if (isCompact) {
                            PortraitScreen(
                                state, spec, portraitView, portraitPlate, heroSprite, vinyl, art, status, lyricLine, lyricsFeed,
                                deckActions, lampActions, lowerStyle, portraitLowerArt, nightPlatePortrait,
                            )
                        } else if (landscapeMinimal) {
                            // v2.0: Minimal, held sideways: the room's material, the record centred, the bar below.
                            LandscapeMinimal(state, spec, vinyl, art, status, lyricLine, deckActions, lyricsFeed, lampActions) // 2.15.0: lyrics + glow dot
                        } else {
                            RoomScreen(
                                state, roomShown.first, roomShown.second, vinyl, art, status, lyricLine, lyricsFeed, tabletop, hingeFraction,
                                deckActions, lampActions, lowerStyle, lowerArt, volSprite, nightPlate,
                            )
                        }
                        }
                    }
                }
            }
        }
        // Everything below sits on dark glass: it uses the skin's panel colours.
        PanelTheme {
            if (!ui.rearOpen && !lookShown) CoachMarks(compact, enabled = !onboarding && !showIntro && state.library != null)

            BrowseScreen(state) // v0.8: the record is the only door to the music (was CrateSheet)
            QueueDrawer(state)
            SearchOverlay(state)
            EggOverlay(state)
            SettingsScreen(state, prefsVersion) // v0.7 (A)
            PlaylistWall(state) // v0.7 (A)
            SleepDial(state, state.lampAnchor)
            OutputPanel(state)
            GalleryOverlay(state)
            GraphicEqScreen(state)
            ParametricEqScreen(state)
            MixtapeBuilder(state)
            SmartListEditor(state)
            AddToPlaylistSheet(state)
            TrackInfoSheet(state)
            TrackMenuSheet(state)
            BreakRecordOverlay(state) // v1.0.7: deleting a song file
            ChoiceSheet(state)
            ImportResultSheet(state)
            if (lookShown) LookOverlay(state, compact, look, lookSwipe, prefsVersion)
            DirectOverlays(state)
            CertificateOverlay(state) // v0.7 (B)
            SignalPathOverlay(state) // v0.9.5 T10: Signal Path card G
            RecapOverlay(state) // v0.9 B: The Ondelune Year
            HallOverlay(state) // v2.2.0: the Hall of Records
            MondayOverlay(state) // v2.2.0: The Monday Selection
            HallWatcher(state) // v2.2.0: a new gold, platinum or diamond disc is announced once
            AnalysisReportHost(state) // 2.16.0: the audit / mood report, full screen over the crate and settings
            Toast(ui.toast)
            FrameMeterLayer(state) // v0.9.5 T1: hidden frame meter (no cost when off)
            EggsLayer(state) // v0.9.5 T8: hidden easter eggs + Liner notes (hold the Settings coin)
            NightstandOverlay(state) // v2.2.0: the bedside record, over the lock screen while open

            if (onboarding && !showIntro) {
                Onboarding(state, granted, onAskPermission = { askPermission(byUser = true) }) {
                    Prefs.onboardingDone = true
                    onboarding = false
                    // 2.16.0: setup finished after "Not now": ask once more (or lead to App info) instead of an empty app.
                    if (!granted) askPermission(byUser = true)
                }
            }
            if (showIntro) {
                IntroOverlay {
                    Prefs.introSeen = true
                    showIntro = false
                }
            }
            OpeningOverlay(state, blocked = onboarding || showIntro, art = art) // 2.0: the Opening (once; replaces the First Pressing)
            // 2.6.0 B4c: once per install, after setup and the Opening: "Restore your latest backup?"
            if (!onboarding && !showIntro && openingSeen && !ui.openingShowing) FirstRunRestore(state)
        }
    }
}

/** 2.16.0: a permission request answered faster than this showed no dialog (Android denied it by itself). */
private const val AUTO_DENY_MS = 400L

/** 2.16.0: the activity behind a (wrapped) context, null when there is none. */
private fun Context.hostActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper && c !is Activity) c = c.baseContext
    return c as? Activity
}

/** Night plates are decoded up front when the heap is roomy (about 6 MB each); otherwise on the lamp's first touch. */
private fun nightPreload(): Boolean = Runtime.getRuntime().maxMemory() >= 256L * 1024L * 1024L

/** v1.0.10: the lamp's night plate of a room's "flex" (half-folded) plate. */
private const val FLEX_NIGHT = "night_flex.webp"

/** v2.0: the lamp's night plate of a room's "wide" (sideways phone or tablet) plate. */
private const val WIDE_NIGHT = "night_wide.webp"
private const val WIDE_TABLE_NIGHT = "night_wide_table.webp" // v2.0: the wide table's night
