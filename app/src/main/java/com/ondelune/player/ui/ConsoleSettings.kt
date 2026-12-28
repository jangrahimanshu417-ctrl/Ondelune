package com.ondelune.player.ui

import android.graphics.Typeface
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.produceState
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.lerp
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.skin.ConsoleSpec
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.ondelune.player.skin.SkinStore
import kotlin.math.roundToInt

/*
 * v2.9.0 C11: the Signature console, the third Settings style, only in rooms whose skin.json has a "console"
 * block (Taj, Riviera, Queen's Necklace). The same instrument everywhere, dressed in the room's materials.
 *
 * Cover screen: a glass window with the tuning scale (the sections) and a live preview of the chosen section with
 * OPEN; the dial below. Select (press-and-hold the dial, OPEN, or tap the preview's title) turns the window
 * inside: the scale slides into a thin rail and the section's settings fill the window.
 * Unfolded: an open book. Left page: the scale and a larger dial. Right page: the chosen section, live.
 *
 * State lives in UiState: settingsCard = the chosen section, settingsPage != null = inside (so Back steps out
 * first, then closes Settings). Pushing the dial's cap to the left does the same as Back.
 */

@Composable
internal fun ConsoleSettings(state: AppState, prefsVersion: Int, csDay: ConsoleSpec) {
    // v2.12.0 G1: when the room's lamp has lit the night, the console turns to its night look (the room's night
    // scene behind frosted night glass, light ink), easing over 0.7 s; rooms without night glass keep the day look.
    val motion = state.motion
    // v2.12.1: the room's night either way: the lamp's evening or the clock's (Daylight: evening and late night).
    // 2.15.0: while Settings covers the room, the room is a still and the deck's physics (motion.night's ramp) pause,
    // so the lamp's night is read from its target then; a held time of day (Settings > Time of day) counts at once
    // instead of after the clock's 20 s fade.
    val heldTime = remember(prefsVersion) { Prefs.dayLightLock }
    val lampUi = state.ui
    val nightOn by remember(csDay, heldTime) {
        derivedStateOf {
            val lamp = if (motion.roomStill) (if (lampUi.lampStep >= 1 || lampUi.eggOpen) 1f else 0f) else Evening.nightAlpha(motion.night)
            val clock = when (heldTime) {
                4 -> 1f
                1, 2 -> 0f
                else -> DayLight.nightMix
            }
            csDay.nightGlass != null && maxOf(lamp, clock) > 0.5f
        }
    }
    val nkAnim = animateFloatAsState(if (nightOn) 1f else 0f, tween(700), label = "consoleNight")
    // 2.16.0: the rows' ink (and the skin built from it) follows the fade in 12 steps, so the section recomposes a
    // dozen times instead of every frame; the face, night scene and glass read the fade in draw, frame by frame.
    val nkStep by remember(nkAnim) { derivedStateOf { (nkAnim.value * NIGHT_STEPS).roundToInt() / NIGHT_STEPS } }
    val cs = remember(csDay, nkStep) { csDay.atNight(nkStep) }
    val nightK = remember(nkAnim) { { nkAnim.value } }
    val live = remember(csDay, nkAnim) { { csDay.atNight(nkAnim.value) } }
    val ui = state.ui
    val skin = LocalSkin.current
    val sections = SettingsSection.entries
    val sel = ui.settingsCard.coerceIn(0, sections.size - 1)
    val section = sections[sel]
    val inside = ui.settingsPage != null
    // The rows read the skin's colours: on the console's glass they take the console's ink and metal.
    // v2.11.0 F1: the room's typefaces at the console's weight (one step heavier than the hairline 400, never bold).
    val context = LocalContext.current
    val weighted by produceState<Triple<Typeface?, Typeface?, Typeface?>?>(null, skin.spec.id, cs.fontWeight) {
        value = if (cs.fontWeight == 400) null else withContext(Dispatchers.IO) {
            runCatching {
                val f = skin.spec.fonts
                Triple(
                    SkinStore.font(context, f.display, cs.fontWeight),
                    SkinStore.font(context, f.displayItalic, cs.fontWeight),
                    SkinStore.font(context, f.body, cs.fontWeight),
                )
            }.getOrNull()
        }
    }
    val consoleSkin = remember(skin, cs, weighted) {
        val p = skin.spec.palette
        val w = weighted
        SkinUi(
            // v2.10.0 D1: headings in a gold that reads on the light glass; v2.12.0 G1: a bright gold on the night glass.
            skin.spec.copy(palette = p.copy(text = cs.ink, textDim = cs.inkDim, accent = lerp(cs.metalDeep, cs.metalBright, cs.nightK), accentBright = lerp(cs.metal, cs.metalBright, cs.nightK))),
            w?.first ?: skin.displayTf,
            w?.second ?: skin.displayItalicTf,
            w?.third ?: skin.bodyTf,
            skin.handTf,
        )
    }
    val face = rememberSkinImage(skin.spec.id, cs.faceArt, 1440, 2560)
    val nightArt = rememberSkinImage(skin.spec.id, csDay.nightArt, 1440, 2560)
    val inlay = rememberSkinImage(skin.spec.id, cs.inlayArt, 256, 256)
    // v2.10.0 D3: the dial as the concepts draw it, from the room's art: a still face (its light stays put) and a turning knurled ring.
    val knobFace = rememberSkinImage(skin.spec.id, cs.knobFaceArt, 640, 640)
    val knobRing = rememberSkinImage(skin.spec.id, cs.knobRingArt, 640, 640)
    val knobMarks = rememberSkinImage(skin.spec.id, cs.knobMarksArt, 640, 640)

    fun choose(i: Int) {
        val k = i.coerceIn(0, sections.size - 1)
        ui.settingsCard = k
        if (ui.settingsPage != null) ui.settingsPage = sections[k]
    }
    fun open() {
        ui.settingsPage = sections[ui.settingsCard.coerceIn(0, sections.size - 1)]
    }
    // v2.9.0 C12: each section's page keeps a register of its rows, so the dial can walk them when inside.
    val registries = remember(csDay) { HashMap<SettingsSection, ConsoleRows>() }
    fun rowsOf(s: SettingsSection): ConsoleRows = registries.getOrPut(s) { ConsoleRows(cs.needle) }
    val rows = rowsOf(section)
    SideEffect { registries.values.forEach { it.active = inside && it === rows } } // 2.15.0: taps move the dial only inside
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    LaunchedEffect(inside, section) {
        // 2.15.0: a choice grabbed in another section (wide: the scale changed sections mid-grab) is let go.
        registries.values.forEach { if (it !== rows || !inside) it.grab = null }
        if (!inside) {
            rows.grab = null
            rows.focused = null
            rows.focusIndex = 0
        }
    }
    fun reveal(h: RowHandle) {
        val y = rows.yOf(h) ?: return
        val sc = rows.scroll ?: return
        val margin = with(density) { 56.dp.toPx() }
        scope.launch { sc.animateScrollTo((y - margin).roundToInt().coerceIn(0, sc.maxValue)) }
    }
    fun focusRow(i: Int) {
        val list = rows.ordered()
        if (list.isEmpty()) return
        val k = i.coerceIn(0, list.size - 1)
        rows.focusIndex = k
        rows.focused = list[k]
        reveal(list[k])
    }
    // 2.15.0: the row the dial rests on when a section opens (its remembered place) is also scrolled into view,
    // once the rows have been placed.
    LaunchedEffect(inside, section, rows.all.size) {
        if (inside && rows.all.isNotEmpty()) {
            withFrameNanos { }
            val f = rows.focused
            if (f == null) {
                if (rows.all.isNotEmpty()) focusRow(rows.focusIndex)
            } else {
                // 2.15.0: rows appearing/vanishing above the focused one (a switch showing its options) shift its place;
                // keep the dial's index on it so the next turn steps from there instead of jumping.
                val i = rows.ordered().indexOf(f)
                if (i >= 0) rows.focusIndex = i
            }
        }
    }
    /** A press of the dial on a row: flip its toggle, grab its choice, or press its button. */
    fun activate() {
        val h = rows.focused ?: return
        val t = h.toggle
        if (t != null) {
            t()
            return
        }
        // 2.14.0 I2: a row of several buttons is grabbed like a choice, so each button can be reached.
        // 2.15.0: its chips too, starting on the chosen chip.
        // 2.16.0: a row's own choice is grabbed with its labelled buttons after it, so those stay reachable too.
        val bc = h.fullChoice()
        if (bc != null) {
            rows.grabFrom = bc.selected
            rows.grabIndex = bc.selected
            rows.grab = h
            return
        }
        (h.press ?: h.loneChip())?.invoke()
    }
    // 2.16.0: system Back while a choice is grabbed lets go of it only (as pushing the dial left does); composed
    // after Root's handler, so it is asked first.
    BackHandler(enabled = inside && rows.grab != null) { rows.grab = null }
    fun pushBack() {
        val g = rows.grab
        if (g != null) {
            rows.grab = null // pushing left while a choice is grabbed leaves it as it was (nothing was applied yet)
            return
        }
        if (ui.settingsPage != null) ui.settingsPage = null else ui.rearOpen = false
    }
    // What the dial does now: choose a section, walk the rows (inside), or turn a grabbed choice.
    val grabbed = rows.grab
    val grabChoice = grabbed?.fullChoice()
    val caption = if (inside && grabbed != null && grabChoice != null) {
        grabbed.label + "  ·  " + grabChoice.labels.getOrElse(rows.grabIndex) { "" }
    } else {
        null
    }
    val dialKey: String
    val dialCount: Int
    val dialIndex: Int
    val dialLabel: String
    val dialOnIndex: (Int) -> Unit
    val dialOnPress: () -> Unit
    var dialCanPress: () -> Boolean = { true }
    if (inside && grabbed != null && grabChoice != null) {
        dialKey = "grab:" + section.name + ":" + grabbed.label
        dialCount = grabChoice.count
        dialIndex = rows.grabIndex
        dialLabel = "${grabbed.label}. Turn to change, hold to set, push left to cancel"
        // Turning only previews the option (shown above the dial); the hold sets it. Some choices close the console
        // or Settings (Settings style, Suite), so nothing is applied until the hold.
        dialOnIndex = { i -> rows.grabIndex = i }
        dialOnPress = {
            rows.grab = null
            grabChoice.onSelect(rows.grabIndex.coerceIn(0, grabChoice.count - 1))
        }
    } else if (inside) {
        dialKey = "rows:" + section.name
        dialCount = rows.all.size.coerceAtLeast(1)
        dialIndex = rows.focusIndex
        dialLabel = "Settings dial, ${rows.focused?.label ?: section.title}. Turn to move, hold to change"
        dialOnIndex = { focusRow(it) }
        dialOnPress = { activate() }
        dialCanPress = { rows.focused?.actionable() == true }
    } else {
        dialKey = "sections"
        dialCount = sections.size
        dialIndex = sel
        dialLabel = "Settings dial, ${section.title}. Turn to choose, hold to open"
        dialOnIndex = { choose(it) }
        dialOnPress = { open() }
    }

    CompositionLocalProvider(LocalSkin provides consoleSkin, LocalContentColor provides cs.ink, LocalConsoleSpec provides cs) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { } }
                .consoleFace(cs, face, nightArt, nightK),
        ) {
            val wide = maxWidth >= 600.dp
            val fullW = maxWidth // read here: maxWidth is not reachable from inside the Column (DSL marker)
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = if (wide) 22.dp else 12.dp, vertical = 10.dp),
            ) {
                ConsoleHeader(cs)
                Spacer(Modifier.height(10.dp))
                if (wide) {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        Column(Modifier.weight(0.36f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            ConsoleWindow(cs, inlay, face, Modifier.weight(1f).fillMaxWidth(), live = live) {
                                TuningScale(cs, sel, rail = false, onPick = { choose(it) })
                            }
                            DialArea(cs, dialKey, dialCount, dialIndex, dialLabel, caption, 150.dp, onIndex = dialOnIndex, onPress = dialOnPress, canPress = dialCanPress, onPushLeft = { pushBack() }, knobFace = knobFace, knobRing = knobRing, knobMarks = knobMarks)
                        }
                        Spacer(Modifier.width(18.dp))
                        ConsoleWindow(cs, inlay, face, Modifier.weight(0.64f).fillMaxHeight(), lit = inside, live = live) {
                            Crossfade(targetState = section, animationSpec = tween(260), label = "consolePage") { s ->
                                SectionPage(cs, s, rowsOf(s), state, prefsVersion, backPlaque = false, onBack = { pushBack() })
                            }
                        }
                    }
                } else {
                    ConsoleWindow(cs, inlay, face, Modifier.weight(1f).fillMaxWidth(), live = live) {
                        val scaleW by animateDpAsState(if (inside) 22.dp else fullW * 0.31f, spring(dampingRatio = 0.85f, stiffness = 300f), label = "scaleW")
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.width(scaleW).fillMaxHeight()) {
                                TuningScale(cs, sel, rail = inside, onPick = { choose(it) })
                            }
                            Box(Modifier.width(1.dp).fillMaxHeight().background(cs.metal.copy(alpha = 0.45f)))
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                Crossfade(targetState = section to inside, animationSpec = tween(260), label = "consolePane") { (s, inn) ->
                                    if (inn) {
                                        SectionPage(cs, s, rowsOf(s), state, prefsVersion, backPlaque = true, onBack = { pushBack() })
                                    } else {
                                        SectionPreview(cs, s, state, prefsVersion, onOpen = { open() })
                                    }
                                }
                            }
                        }
                    }
                    DialArea(cs, dialKey, dialCount, dialIndex, dialLabel, caption, 118.dp, onIndex = dialOnIndex, onPress = dialOnPress, canPress = dialCanPress, onPushLeft = { pushBack() }, knobFace = knobFace, knobRing = knobRing, knobMarks = knobMarks)
                }
            }
        }
    }
}

/** "SETTINGS" engraved between two hairlines, in the console's metal. */
@Composable
private fun ConsoleHeader(cs: ConsoleSpec) {
    val skin = LocalSkin.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(1.dp).background(cs.metal.copy(alpha = 0.7f)))
        Text(
            "SETTINGS",
            color = cs.metal,
            fontFamily = skin.display,
            fontSize = 15.sp,
            letterSpacing = 5.sp,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
        Box(Modifier.weight(1f).height(1.dp).background(cs.metal.copy(alpha = 0.7f)))
    }
}

/** The dial between two hairlines; the console's only moving part besides the needle. */
@Composable
private fun DialArea(
    cs: ConsoleSpec,
    mode: String,
    count: Int,
    index: Int,
    label: String,
    caption: String?,
    size: Dp,
    onIndex: (Int) -> Unit,
    onPress: () -> Unit,
    canPress: () -> Boolean,
    onPushLeft: () -> Unit,
    knobFace: ImageBitmap? = null,
    knobRing: ImageBitmap? = null,
    knobMarks: ImageBitmap? = null,
) {
    // A grabbed choice shows the option the dial is on; holding the dial sets it.
    if (caption != null) {
        val skin = LocalSkin.current
        Text(
            caption.uppercase() + "   ·   HOLD TO SET",
            color = cs.needle,
            fontFamily = skin.body,
            fontSize = 11.sp,
            letterSpacing = 1.4.sp,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            textAlign = TextAlign.Center,
        )
    }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(1.dp).background(cs.metal.copy(alpha = 0.55f)))
        // A fresh dial per mode (sections, a page's rows, a grabbed choice), so each starts on its own position.
        key(mode) {
            ConsoleDial(
                spec = cs,
                count = count,
                index = index,
                onIndex = onIndex,
                modifier = Modifier.padding(horizontal = 14.dp).size(size),
                label = label,
                onPress = onPress,
                canPress = canPress,
                onPushLeft = onPushLeft,
                faceArt = knobFace,
                ringArt = knobRing,
                marksArt = knobMarks,
            )
        }
        Box(Modifier.weight(1f).height(1.dp).background(cs.metal.copy(alpha = 0.55f)))
    }
}

/** A bezel of the console's metal around frosted glass; an inlay band (the room's art, tiled) when it has one. */
@Composable
private fun ConsoleWindow(cs: ConsoleSpec, inlay: ImageBitmap?, face: ImageBitmap?, modifier: Modifier, lit: Boolean = false, live: () -> ConsoleSpec = { cs }, content: @Composable () -> Unit) {
    val glow by animateFloatAsState(if (lit) 1f else 0f, tween(320), label = "windowLit")
    val band = if (inlay != null && inlay.isAlive()) inlay else null
    val art = if (face != null && face.isAlive()) face else null
    val inset = if (band != null) 17.dp else 10.dp
    Box(
        modifier.drawWithCache {
            val rad = CornerRadius(18.dp.toPx())
            val bezel = 5.dp.toPx()
            val bandW = 7.dp.toPx()
            val metal = Brush.linearGradient(
                listOf(cs.metalBright, cs.metal, cs.metalDeep, cs.metal, cs.metalBright, cs.metal),
                Offset.Zero,
                Offset(size.width, size.height),
            )
            val bandBrush = band?.let { ShaderBrush(ImageShader(it, TileMode.Repeated, TileMode.Repeated)) }
            onDrawBehind {
                // 2.16.0: the night fade read here (draw only), frame by frame; the glass follows it.
                val lv = live()
                val nk = lv.nightK
                val glass = lv.glass
                // v2.12.0 G1: the bezel and band are drawn as a ring (the window's opening left clear), so at night the
                // room's scene behind the console shows through the frosted glass, registered with the rest of it.
                val opening = bezel + (if (bandBrush != null) bandW else 0f)
                val hole = Path().apply {
                    addRoundRect(RoundRect(opening, opening, size.width - opening, size.height - opening, CornerRadius((rad.x - opening).coerceAtLeast(2f), (rad.y - opening).coerceAtLeast(2f))))
                }
                var inner = bezel
                clipPath(hole, ClipOp.Difference) {
                drawRoundRect(Color.Black.copy(alpha = 0.18f), Offset(0f, 3.dp.toPx()), size, rad)
                drawRoundRect(metal, cornerRadius = rad)
                // v2.12.0 G3: a polished highlight along the top of the bezel and a soft shade along its foot.
                drawRoundRect(
                    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent), 0f, bezel * 1.6f),
                    Offset(rad.x * 0.6f, 0.6f),
                    Size(size.width - rad.x * 1.2f, bezel * 0.7f),
                    CornerRadius(bezel),
                )
                drawRoundRect(
                    Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.22f)), size.height - bezel, size.height),
                    Offset(rad.x * 0.6f, size.height - bezel),
                    Size(size.width - rad.x * 1.2f, bezel),
                    CornerRadius(bezel),
                )
                if (bandBrush != null) {
                    drawRoundRect(
                        bandBrush,
                        Offset(inner, inner),
                        Size(size.width - inner * 2, size.height - inner * 2),
                        CornerRadius(rad.x - inner, rad.y - inner),
                    )
                    inner += bandW
                    drawRoundRect(
                        cs.metal,
                        Offset(inner - 1f, inner - 1f),
                        Size(size.width - inner * 2 + 2f, size.height - inner * 2 + 2f),
                        CornerRadius(rad.x - inner, rad.y - inner),
                    )
                }
                }
                val r2 = CornerRadius((rad.x - inner).coerceAtLeast(2f), (rad.y - inner).coerceAtLeast(2f))
                // v2.10.0 D2: the room's face shows through the frosted glass, as in the concepts.
                if (art != null) {
                    val iw = size.width - inner * 2
                    val ih = size.height - inner * 2
                    val clip = Path().apply { addRoundRect(RoundRect(inner, inner, inner + iw, inner + ih, r2)) }
                    clipPath(clip) {
                        val sc = maxOf(iw / art.width, ih / art.height)
                        val sw = (iw / sc).roundToInt().coerceIn(1, art.width)
                        val sh = (ih / sc).roundToInt().coerceIn(1, art.height)
                        drawImage(
                            art,
                            srcOffset = IntOffset((art.width - sw) / 2, (art.height - sh) / 2),
                            srcSize = IntSize(sw, sh),
                            dstOffset = IntOffset(inner.roundToInt(), inner.roundToInt()),
                            dstSize = IntSize(iw.roundToInt(), ih.roundToInt()),
                            alpha = 1f - nk, // v2.12.0 G1: at night the room's scene glows through instead
                        )
                    }
                } else {
                    drawRoundRect(cs.face, Offset(inner, inner), Size(size.width - inner * 2, size.height - inner * 2), r2, alpha = 1f - nk)
                }
                drawRoundRect(glass, Offset(inner, inner), Size(size.width - inner * 2, size.height - inner * 2), r2)
                drawRoundRect(
                    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.14f - 0.08f * nk), Color.Transparent), inner, inner + size.height * 0.25f),
                    Offset(inner, inner),
                    Size(size.width - inner * 2, size.height * 0.25f),
                    r2,
                )
                if (glow > 0f) {
                    drawRoundRect(cs.needle.copy(alpha = 0.55f * glow), Offset(inner, inner), Size(size.width - inner * 2, size.height - inner * 2), r2, style = Stroke(1.5.dp.toPx()))
                }
            }
        },
    ) {
        Box(Modifier.fillMaxSize().padding(inset).clip(RoundedCornerShape(12.dp))) { content() }
    }
}

/** The sections on a vertical scale with fine ticks; a glowing needle marks the chosen one. Tap a name to choose it. */
@Composable
private fun TuningScale(cs: ConsoleSpec, sel: Int, rail: Boolean, onPick: (Int) -> Unit) {
    val skin = LocalSkin.current
    val sections = SettingsSection.entries
    val at by animateFloatAsState(sel.toFloat(), spring(dampingRatio = 0.78f, stiffness = 220f), label = "needle")
    Box(Modifier.fillMaxSize().padding(vertical = 14.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val n = sections.size
            val step = size.height / n
            val x0 = 6.dp.toPx()
            val tickC = cs.inkDim.copy(alpha = 0.55f)
            val fine = 5
            for (k in 0..n * fine) {
                val y = k * step / fine
                val major = k % fine == 0
                drawLine(tickC, Offset(x0, y), Offset(x0 + (if (major) 9.dp else 5.dp).toPx(), y), 1.dp.toPx())
            }
            val y = (at + 0.5f) * step
            // v2.11.0 F2: the chosen section sits in a satin champagne band across the window, gliding with the needle.
            if (!rail) {
                val bh = 32.dp.toPx().coerceAtMost(step * 0.8f)
                val bl = 30.dp.toPx()
                val br = size.width - 6.dp.toPx()
                val top = y - bh / 2f
                val rad = CornerRadius(bh / 2f)
                drawRoundRect(Color.Black.copy(alpha = 0.10f), Offset(bl, top + 1.5.dp.toPx()), Size(br - bl, bh), rad)
                drawRoundRect(cs.pillBrush(top, top + bh), Offset(bl, top), Size(br - bl, bh), rad)
                drawRoundRect(Color.White.copy(alpha = 0.70f), Offset(bl + bh * 0.4f, top + 1.dp.toPx()), Size(br - bl - bh * 0.8f, 0.8.dp.toPx()), CornerRadius(1f))
                drawRoundRect(cs.metalDeep.copy(alpha = 0.55f), Offset(bl, top), Size(br - bl, bh), rad, style = Stroke(0.8.dp.toPx()))
                // A small engraved crescent at the band's right end.
                val mr = bh * 0.22f
                val mc = Offset(br - bh * 0.55f, y)
                val disc = Path().apply { addOval(Rect(mc, mr)) }
                val bite = Path().apply { addOval(Rect(mc + Offset(mr * 0.42f, -mr * 0.22f), mr * 0.86f)) }
                val moon = Path.combine(PathOperation.Difference, disc, bite)
                translate(0.6f, 0.9f) { drawPath(moon, Color.White.copy(alpha = 0.45f)) }
                drawPath(moon, cs.metalDeep.copy(alpha = 0.8f))
            }
            val len = if (rail) size.width - x0 else 18.dp.toPx()
            drawLine(cs.needle.copy(alpha = 0.35f), Offset(0f, y), Offset(x0 + len, y), 6.dp.toPx())
            drawLine(cs.needle, Offset(0f, y), Offset(x0 + len, y), 2.dp.toPx())
            drawCircle(cs.needle, 3.dp.toPx(), Offset(x0 + len, y))
        }
        if (!rail) {
            Column(Modifier.fillMaxSize().padding(start = 38.dp)) {
                sections.forEachIndexed { i, s ->
                    Box(Modifier.weight(1f).fillMaxWidth().tap { onPick(i) }, contentAlignment = Alignment.CenterStart) {
                        Text(
                            s.title.uppercase(),
                            color = if (i == sel) cs.pillText else cs.inkDim, // v2.11.0 F2: dark ink on the gold band
                            fontFamily = skin.display,
                            fontSize = if (i == sel) (if (s.title.length > 9) 12.sp else 14.sp) else (if (s.title.length > 9) 10.sp else 12.sp),
                            letterSpacing = 1.6.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        } else {
            // The rail: still tappable, a section per band.
            Column(Modifier.fillMaxSize()) {
                sections.forEachIndexed { i, _ -> Box(Modifier.weight(1f).fillMaxWidth().tap { onPick(i) }) }
            }
        }
    }
}

/**
 * 2.16.0: true inside the cover screen's preview, which shows only a section's first rows: long lists (Library's
 * folders) build just their first few there, and live pollers stay idle.
 */
internal val LocalSettingsPreview = staticCompositionLocalOf { false }

/** The cover screen's preview: the section's title, a line about it, its first settings (live) fading out, and OPEN. */
@Composable
private fun SectionPreview(cs: ConsoleSpec, s: SettingsSection, state: AppState, prefsVersion: Int, onOpen: () -> Unit) {
    val skin = LocalSkin.current
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 12.dp)) {
        val fit = if (s.title.length > 9) 9f / s.title.length else 1f
        Text(
            s.title.uppercase(),
            color = cs.ink,
            fontFamily = skin.display,
            fontSize = 30.sp * fit,
            letterSpacing = 2.sp,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.align(Alignment.CenterHorizontally).tap { onOpen() },
        )
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(cs.metal.copy(alpha = 0.6f)))
        Text(
            consoleHint(s),
            color = cs.inkDim,
            fontFamily = skin.body,
            fontSize = 12.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        Brush.verticalGradient(0f to Color.Transparent, 0.62f to Color.Transparent, 1f to Color.Black),
                        blendMode = BlendMode.DstOut,
                    )
                },
        ) {
            Column(Modifier.fillMaxWidth().wrapContentHeight(align = Alignment.Top, unbounded = true)) {
                CompositionLocalProvider(LocalSettingsPreview provides true) { SettingsSectionContent(s, state, prefsVersion) }
            }
        }
        GoldButton("Open", Modifier.fillMaxWidth().padding(top = 8.dp), filled = true) { onOpen() }
    }
}

/** A section's settings, scrolling, under its title (cover: with a "‹ SECTION" plaque that steps back out). */
@Composable
private fun SectionPage(cs: ConsoleSpec, s: SettingsSection, rows: ConsoleRows, state: AppState, prefsVersion: Int, backPlaque: Boolean, onBack: () -> Unit) {
    val skin = LocalSkin.current
    val scroll = rememberScrollState()
    SideEffect { rows.scroll = scroll }
    Column(Modifier.fillMaxSize()) {
        if (backPlaque) {
            Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                GoldButton("‹  " + s.title.uppercase()) { onBack() }
            }
        } else {
            val fit = if (s.title.length > 9) 9f / s.title.length else 1f
            Text(
                s.title.uppercase(),
                color = cs.ink,
                fontFamily = skin.display,
                fontSize = 34.sp * fit,
                letterSpacing = 2.sp,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp),
            )
            Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp).height(1.dp).background(cs.metal.copy(alpha = 0.6f)))
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp),
        ) {
            // v2.9.0 C12: the rows register with this page, so the dial can walk them and scroll to them.
            CompositionLocalProvider(LocalConsoleRows provides rows) {
                Column(Modifier.fillMaxWidth().onGloballyPositioned { rows.content = it }) {
                    SettingsSectionContent(s, state, prefsVersion)
                }
            }
            Spacer(Modifier.height(30.dp))
        }
    }
}

/** 2.16.0: how many steps the rows' ink takes through the night fade. */
private const val NIGHT_STEPS = 12f

/** One line about each section, under its title in the preview. */
private fun consoleHint(s: SettingsSection): String = when (s) {
    SettingsSection.SOUND -> "The path, tone and the details"
    SettingsSection.ROOM -> "Rooms, view, lamp and motion"
    SettingsSection.TOUCH -> "Haptics and the mechanical sounds"
    SettingsSection.LIBRARY -> "Where the music lives"
    SettingsSection.LISTENING -> "Your Year, the Hall, the Case"
    SettingsSection.LYRICS -> "Where the words come from"
    SettingsSection.CARE -> "Backup, care and about"
}

/** The console's face: the room's art (cropped to fill) or its colour, with a soft sheen from above. */
private fun Modifier.consoleFace(cs: ConsoleSpec, face: ImageBitmap?, night: ImageBitmap? = null, nightK: () -> Float = { cs.nightK }): Modifier = this.drawBehind {
    fun cover(img: ImageBitmap, alpha: Float) {
        val scale = maxOf(size.width / img.width, size.height / img.height)
        val sw = (size.width / scale).roundToInt().coerceIn(1, img.width)
        val sh = (size.height / scale).roundToInt().coerceIn(1, img.height)
        drawImage(
            img,
            srcOffset = IntOffset((img.width - sw) / 2, (img.height - sh) / 2),
            srcSize = IntSize(sw, sh),
            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            alpha = alpha,
        )
    }
    val img = face?.takeIf { it.isAlive() }
    val k = nightK() // 2.16.0: read in draw, so the fade redraws the face without recomposing
    if (img != null) cover(img, 1f) else drawRect(cs.face)
    // v2.12.0 G1: the room's night scene, soft-focus, fading in over the day face.
    val nimg = night?.takeIf { it.isAlive() }
    if (nimg != null && k > 0f) cover(nimg, k)
    drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f * (1f - k)), Color.Transparent, Color.Black.copy(alpha = 0.10f + 0.12f * k))))
}
