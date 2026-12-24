package com.ondelune.player.skin

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.json.JSONObject

data class Pt(val x: Float, val y: Float)

data class EllipseSpec(val cx: Float, val cy: Float, val rx: Float, val ry: Float)

data class LampSpec(val x: Float, val y: Float, val r: Float)

/** A rectangle in plate fractions; (x, y) is the top-left corner. */
data class RectSpec(val x: Float, val y: Float, val w: Float, val h: Float)

/**
 * v1.0.12: the gold-filled "ONDELUNE" engraving on the turntable's plinth. [x] is where the word starts and [y] its
 * centre line (fractions of the plate's width and height), [h] the capital height (fraction of the height), [rot]
 * an in-plane turn in degrees and [skew] the slope of a receding face (a vertical shear: dy/dx, the letters stay
 * upright); the pilot light sits right after the word. With
 * [cartouche] the word and the light sit on a small plain-marble panel set into a busy (inlaid) face.
 */
data class EtchSpec(
    val x: Float, val y: Float, val h: Float, val rot: Float = 0f, val skew: Float = 0f, val cartouche: Boolean = false,
    /** 0 = bright gold for a dark face .. 1 = antique gold for a light one; < 0: measured from the picture. */
    val ink: Float = -1f,
    /** v1.0.14: a honed panel behind the word, for busy faces (veined marble, glass, patterned lacquer). */
    val panel: Boolean = false,
    /**
     * v1.0.15: the engraving is painted into this view's pictures (day, dusk and night): the app draws no letters,
     * only lights the painted crescent at ([px], [py]) of radius [pr] (a fraction of the plate's width). [x]..[x2]
     * and [h] then give the word's painted extent (the touch area).
     */
    val baked: Boolean = false,
    val x2: Float = -1f,
    val px: Float = -1f,
    val py: Float = -1f,
    val pr: Float = 0f,
    /**
     * 2.0.6: the skin measured this engraving against its panel ([x] its left inset, [y] the panel's middle, [h] a set
     * share of the panel's height), so it is drawn at exactly [h], without the usual size limits.
     */
    val exact: Boolean = false,
)

/**
 * The skin's volume control. Only the fields of its [type] are meaningful:
 * - "dial":  cx, cy, r, startDeg, sweepDeg (degrees clockwise from 12 o'clock)
 * - "fader": x1, y1 (maximum end), x2, y2 (minimum end), sprite, spriteW
 * - "crank": cx, cy (pivot on the plate), len, minDeg, maxDeg, sprite, spriteW, pivotX, pivotY
 */
data class VolumeSpec(
    val type: String = "dial",
    val cx: Float = 0f,
    val cy: Float = 0f,
    val r: Float = 0.03f,
    val startDeg: Float = -135f,
    val sweepDeg: Float = 270f,
    val x1: Float = 0f,
    val y1: Float = 0f,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val sprite: String? = null,
    val spriteW: Float = 0.04f,
    val len: Float = 0.06f,
    val minDeg: Float = -60f,
    val maxDeg: Float = 60f,
    val pivotX: Float = 0.5f,
    val pivotY: Float = 0.9f,
)

/**
 * v2.0: one gentle movement in a room's picture, in the plate's fractions. [type]:
 * "twinkle" (points of light along [path], a polyline x0,y0,x1,y1,..., [count] of them, each breathing on its own),
 * "shimmer" (light dancing on water inside [x],[y],[w],[h]), "drift" (soft fog banks crossing the same box),
 * "flicker" (a flame's glow at [x],[y] of radius [r]) or "stars" (a pierced lantern's star specks round [x],[y]
 * within [r]). [color] is ARGB; [amount] scales the effect 0..1.
 */
data class AmbientFx(
    val type: String,
    val x: Float = 0f,
    val y: Float = 0f,
    val w: Float = 0f,
    val h: Float = 0f,
    val r: Float = 0.02f,
    val path: FloatArray = FloatArray(0),
    val count: Int = 24,
    val color: Long = 0xFFFFE2A0,
    val amount: Float = 1f,
    /** v2.0.1 "water": how far the reflection wavers, in pixels of a 1080-wide picture. */
    val amp: Float = 2f,
)

data class UnfoldedSpec(
    val plate: String = "plate_unfolded.webp",
    val imageW: Int = 1024,
    val imageH: Int = 1024,
    val platter: EllipseSpec = EllipseSpec(0.47f, 0.36f, 0.31f, 0.095f),
    val spindle: Pt = Pt(0.47f, 0.36f),
    val armBase: Pt = Pt(0.80f, 0.40f),
    val armTop: Pt = Pt(0.80f, 0.24f),
    val lamp: LampSpec? = LampSpec(0.04f, 0.17f, 0.10f),
    val plinthFrontY: Float = 0.50f,
    val tabletopTopY: Float = 0.55f,
    /** Tap target for the crate; null means the app draws a small box itself. */
    val recordBox: RectSpec? = null,
    /** Null when the skin has no volume control in its art. */
    val volume: VolumeSpec? = null,
    /** Where the jewel pilot light sits on the plinth's front face; null means a computed spot. */
    val jewel: LampSpec? = null,
    /** v1.0.12: the plinth engraving; null means a spot computed from the jewel. */
    val etch: EtchSpec? = null,
    /** v2.0: the picture's gentle movements (water, fog, city lights, flames). */
    val ambient: List<AmbientFx> = emptyList(),
    /** 2.0.3: the arm plays across the half of the record facing the camera (low views), not the far half. */
    val armFront: Boolean = false,
    /** 2.0.3: how much shorter than the pivot-to-spindle distance the arm is (record radii); 0 = the usual 3%. */
    val armTrim: Float = 0f,
)

/** The album sleeve of the "table" view: centre ([cx] of the width, [cy] of the height), side ([size] of the width), turn. */
data class SleeveSpec(val cx: Float, val cy: Float, val size: Float, val rotDeg: Float)

/**
 * One portrait hero (an EMPTY 1080x1560 scene: no record, arm tube or text) and its parts, as fractions of
 * the plate's width (x, r, rx) and height (y, ry). [plate] is null for the procedural scene drawn from the
 * palette. [topDown] is the "table" view (the platter is a circle seen from above).
 */
data class HeroSpec(
    val plate: String?,
    val imageW: Int = 1080,
    val imageH: Int = 1560,
    val platter: EllipseSpec,
    val spindle: Pt,
    val armBase: Pt,
    val armTop: Pt,
    val lamp: LampSpec?,
    val recordBox: RectSpec?,
    val volume: VolumeSpec?,
    val jewel: LampSpec?,
    val sleeve: SleeveSpec? = null,
    val etch: EtchSpec? = null, // v1.0.12
    val ambient: List<AmbientFx> = emptyList(), // v2.0
    val topDown: Boolean = false,
    val armFront: Boolean = false, // 2.0.3
    val armTrim: Float = 0f, // 2.0.3
    val plinthFrontY: Float = 0.6f,
    val tabletopTopY: Float = 0.4f,
) {
    /** The same parts as an unfolded spec, so the deck's geometry, arm, record and volume code apply unchanged. */
    fun asUnfolded(): UnfoldedSpec = UnfoldedSpec(
        plate = plate ?: "", imageW = imageW, imageH = imageH, platter = platter, spindle = spindle,
        armBase = armBase, armTop = armTop, lamp = lamp, plinthFrontY = plinthFrontY, tabletopTopY = tabletopTopY,
        recordBox = recordBox, volume = volume, jewel = jewel, etch = etch, ambient = ambient,
        armFront = armFront, armTrim = armTrim,
    )
}

/** The portrait (phone and cover screen) art: three heroes and the minimal backdrop; each part is optional. */
data class PortraitSpec(
    val full: HeroSpec? = null,
    val close: HeroSpec? = null,
    val table: HeroSpec? = null,
    val minimalBackdrop: String? = null,
    val lounge: HeroSpec? = null, // v0.9 A: the full-height "Lounge" view (portrait_lounge.webp)
) {
    /** The skin's hero for [view], or null when it has no art for it (the procedural scene is used). */
    fun hero(view: String): HeroSpec? = when (view) {
        "full" -> full
        "table" -> table
        "close" -> close
        "lounge" -> lounge // v0.9 A
        else -> null
    }

    companion object {
        private fun dial(cx: Float, cy: Float, r: Float) = VolumeSpec(type = "dial", cx = cx, cy = cy, r = r, startDeg = -135f, sweepDeg = 270f)

        /** Procedural scenes, composed like the approved Midnight concepts. */
        val PROCEDURAL_FULL = HeroSpec(
            plate = null,
            platter = EllipseSpec(0.46f, 0.455f, 0.2476f, 0.0777f), spindle = Pt(0.4625f, 0.4468f),
            armBase = Pt(0.7917f, 0.441f), armTop = Pt(0.7917f, 0.3718f), lamp = LampSpec(0.1463f, 0.2596f, 0.1481f),
            recordBox = RectSpec(0.6528f, 0.2026f, 0.3472f, 0.2404f), volume = dial(0.7843f, 0.559f, 0.0315f),
            jewel = LampSpec(0.1389f, 0.5801f, 0.008f), plinthFrontY = 0.585f, tabletopTopY = 0.40f,
        )
        val PROCEDURAL_CLOSE = HeroSpec(
            plate = null,
            platter = EllipseSpec(0.1751f, 0.5503f, 0.5304f, 0.1504f), spindle = Pt(0.1778f, 0.525f),
            armBase = Pt(0.6963f, 0.4423f), armTop = Pt(0.7093f, 0.3462f), lamp = LampSpec(0.0648f, 0.3494f, 0.1852f),
            recordBox = RectSpec(0.7759f, 0.3231f, 0.2241f, 0.35f), volume = dial(0.8833f, 0.6314f, 0.0454f),
            jewel = LampSpec(0.0741f, 0.7692f, 0.008f), plinthFrontY = 0.745f, tabletopTopY = 0.36f,
        )
        val PROCEDURAL_TABLE = HeroSpec(
            plate = null,
            platter = EllipseSpec(0.609f, 0.5562f, 0.2188f, 0.2188f * 1080f / 1560f), spindle = Pt(0.609f, 0.5562f),
            armBase = Pt(0.9f, 0.4756f), armTop = Pt(0.9f, 0.4468f), lamp = LampSpec(0.4981f, 0.1122f, 0.2037f),
            recordBox = RectSpec(0.6917f, 0.1385f, 0.3083f, 0.2526f), volume = dial(0.9046f, 0.8391f, 0.0407f),
            jewel = LampSpec(0.5556f, 0.7679f, 0.008f), sleeve = SleeveSpec(0.278f, 0.5526f, 0.51f, 8f), topDown = true,
            plinthFrontY = 0.8f, tabletopTopY = 0.0f,
        )

        /**
         * v0.9 A: the "Lounge" composition (concept 1: the whole phone screen is the room, the deck low and wide,
         * the lamp at the left, the record box behind), for an EMPTY 1080x2340 plate. Only the defaults for parts
         * a pack's "portrait.lounge" leaves out; a pack without that object never shows the Lounge (it uses "full").
         */
        val PROCEDURAL_LOUNGE = HeroSpec(
            plate = null, imageW = 1080, imageH = 2340,
            platter = EllipseSpec(0.50f, 0.612f, 0.445f, 0.036f), spindle = Pt(0.50f, 0.605f),
            armBase = Pt(0.92f, 0.565f), armTop = Pt(0.92f, 0.535f), lamp = LampSpec(0.16f, 0.30f, 0.16f),
            recordBox = RectSpec(0.128f, 0.442f, 0.36f, 0.115f), volume = dial(0.84f, 0.735f, 0.04f),
            jewel = LampSpec(0.12f, 0.70f, 0.008f), plinthFrontY = 0.69f, tabletopTopY = 0.56f,
        )

        fun procedural(view: String): HeroSpec = when (view) {
            "full" -> PROCEDURAL_FULL
            "table" -> PROCEDURAL_TABLE
            "lounge" -> PROCEDURAL_LOUNGE // v0.9 A: a pack without "portrait.lounge" falls back to the "full" view
            else -> PROCEDURAL_CLOSE
        }
    }
}

/** Where a night plate's lamp throws its warm pool: centre ([x] of the width, [y] of the height) and radius ([r] of the width). */
data class NightPool(val x: Float, val y: Float, val r: Float)

/**
 * The lamp's night ("Suite at Midnight", v0.6.1): the pool of each night plate (night_unfolded.webp,
 * night_full.webp, night_close.webp, night_table.webp). Every part is optional; a view without its night plate
 * gets a night synthesised in code.
 */
data class NightSpec(
    val unfolded: NightPool? = null,
    val full: NightPool? = null,
    val close: NightPool? = null,
    val table: NightPool? = null,
    val lounge: NightPool? = null, // v0.9 A
) {
    /** The pool for a portrait hero view ("full", "close", "table", "lounge"); null for the minimal views. */
    fun hero(view: String): NightPool? = when (view) {
        "full" -> full
        "close" -> close
        "table" -> table
        "lounge" -> lounge // v0.9 A
        else -> null
    }

    companion object {
        const val UNFOLDED_PLATE = "night_unfolded.webp"

        /** The night plate of a portrait hero view, or null for the minimal views. */
        fun heroPlate(view: String): String? = when (view) {
            "full", "close", "table", "lounge" -> "night_$view.webp" // v0.9 A: + night_lounge.webp
            else -> null
        }
    }
}

/**
 * One lower-panel art (1536x416, no sleeves, wires or lamps; the app draws those). Every value is a
 * fraction of the strip height; only the ones of its style are meaningful:
 * - shelf, glass: [baseY], the line the sleeves stand on;
 * - gallery: [railY], the picture rail the sleeves hang from;
 * - drawer: [floorTop] and [floorBottom], the velvet floor, and [frontY], where the drawer front begins;
 * - carousel: [baseY], the arc's height at the centre, and [arcRise], how much higher it is at the art's
 *   left and right edges: y(x) = baseY - arcRise * (2x/w - 1)^2 (v1.0.9: negative when the ends fall away).
 */
data class LowerArt(
    val image: String,
    val baseY: Float = 0.62f,
    val railY: Float = 0.20f,
    val floorTop: Float = 0.16f,
    val floorBottom: Float = 0.718f,
    val frontY: Float = 0.72f,
    val arcRise: Float = 0.06f,
    /**
     * v1.0.10: a sprite (with transparency) the app repeats behind every sleeve at the row's pitch and scrolls with
     * it, e.g. an arch niche per sleeve on the Gallery Rail; null for none.
     */
    val tile: String? = null,
    /** v1.0.10: the tile's width / height; the Gallery Rail then spaces the sleeves so tiles join seamlessly. */
    val tileAspect: Float = 0f,
    /** v1.0.10: how much of the drawer's floor depth a sleeve fills (drawer only; 0.98 is the classic full drawer). */
    val fill: Float = 0.98f,
    /**
     * v2.2.0: lay this style's slot out as another style ("gallery", "drawer", "carousel", "shelf" or "glass"),
     * e.g. a room's glass slot drawn as a second curved shelf; null: the slot's own layout.
     */
    val layout: String? = null,
    /** v2.2.0: shelf/glass with a [tile] (one bay per sleeve, e.g. the Taj's jali): the sleeve's width / the bay's width. */
    val tileFill: Float = 0.62f,
    /** v2.2.0: shelf/glass bays: where the sleeves stand, as a fraction of the bay tile's height from its top. */
    val tileStand: Float = 0.96f,
    /**
     * v2.4.0: the same style drawn for the cover screen with its own picture and measurements (skin.json
     * lower.<style>.cover, every field defaulting to this one's), so the panel can continue the cover room exactly;
     * null: the cover screen uses this art. Its dusk and night pictures are evening.lowerDusk/lowerNight "<style>_cover".
     */
    val cover: LowerArt? = null,
    /** v2.4.0: shelf/glass: each sleeve casts a soft shadow on the wall behind it, away from the room's light; null: none. */
    val castShadow: CastShadow? = null,
)

/**
 * v2.4.0: the shadow a standing sleeve casts on the wall behind it (skin.json lower.<style>.castShadow). The light is at
 * [lightX] (a fraction of the panel's width); a sleeve's shadow leans away from it by [skew] of the sleeve's size plus
 * [lean] times its distance from the light (in panel widths), so the shadows swing as the row slides. [strength] is the
 * darkness at the foot (fading to [topFade] of it at the top), [height] the shadow's height in sleeve sizes, [blur]
 * its softness in sleeve sizes, [color] its tint.
 */
data class CastShadow(
    val strength: Float = 0.8f,
    val lightX: Float = 0.18f,
    val skew: Float = 0.16f,
    val lean: Float = 0.30f,
    val height: Float = 0.95f,
    val topFade: Float = 0.45f,
    val blur: Float = 0.05f,
    val color: Long = 0xFF301A08L,
)

data class LowerSpec(
    val gallery: LowerArt = LowerArt("lower_gallery.webp", railY = 0.20f),
    val drawer: LowerArt = LowerArt("lower_drawer.webp", floorTop = 0.16f, floorBottom = 0.718f, frontY = 0.72f),
    val carousel: LowerArt = LowerArt("lower_carousel.webp", baseY = 0.62f, arcRise = 0.06f),
    val shelf: LowerArt = LowerArt("lower_shelf.webp", baseY = 0.62f),
    val glass: LowerArt = LowerArt("lower_glass.webp", baseY = 0.62f),
    /**
     * v2.4.0: the soft join (dp). 0 = the classic hard seam with its shadow. Above 0 the room is drawn this far past
     * the seam and the panel's backdrop fades in over it, so room and panel read as one picture.
     */
    val blend: Float = 0f,
) {
    /** The art of a lower style; an unknown style gets the Gallery Rail. */
    /** v2.4.0: the cover screen's art of a style when the room has one, else the style's art. */
    fun forStyle(style: String, cover: Boolean): LowerArt = forStyle(style).let { a -> if (cover) a.cover ?: a else a }

    fun forStyle(style: String): LowerArt = when (style) {
        "drawer" -> drawer
        "carousel" -> carousel
        "shelf" -> shelf
        "glass" -> glass
        else -> gallery
    }
}

/**
 * v0.8: where the sleeves stand in a crate plate (crate_phone.webp, crate_unfolded.webp: an EMPTY crate), as
 * fractions of the plate's width ([innerL], [innerR]: the inner side walls) and height ([backY]: the top of the
 * back panel, [frontY]: the straight top edge of the front panel, which hides the sleeves' lower part).
 */
data class CrateGeo(
    val innerL: Float,
    val innerR: Float,
    val backY: Float,
    val frontY: Float,
    /** v0.9 A: the centre line of the name printed below the crate (a fraction of the plate's height); optional. */
    val labelY: Float = Float.NaN,
)

/** v0.8: the hanging band of a wall plate (wall_phone.webp, wall_unfolded.webp) and its ledge, as fractions of its height. */
data class WallGeo(val top: Float, val bottom: Float, val ledgeY: Float)

/**
 * v0.8 browsing (the record is the door to the music). Every part is optional:
 * - [style]: the room's own browse style, "cards", "crate" or "wall" (null: the app's map per room);
 * - the crate and wall plates' measurements for the phone (portrait) and unfolded screens;
 * - [ink]: lettering drawn over the plates (the crate's rail and captions); null: the room's gold.
 */
data class BrowseSpec(
    val style: String? = null,
    val cratePhone: CrateGeo? = null,
    val crateUnfolded: CrateGeo? = null,
    val wallPhone: WallGeo? = null,
    val wallUnfolded: WallGeo? = null,
    val ink: Color? = null,
) {
    companion object {
        const val CRATE_PHONE = "crate_phone.webp"
        const val CRATE_UNFOLDED = "crate_unfolded.webp"
        const val WALL_PHONE = "wall_phone.webp"
        const val WALL_UNFOLDED = "wall_unfolded.webp"
        val STYLES: Set<String> = setOf("cards", "crate", "wall")
    }
}

data class Palette(
    val accent: Color = Color(0xFFC9A35B),
    val accentBright: Color = Color(0xFFE8C987),
    val text: Color = Color(0xFFEDE3CF),
    val textDim: Color = Color(0xFF9A917F),
    val background: Color = Color(0xFF08122C),
    val glow: Color = Color(0xFFFFB35C),
    val shadow: Color = Color(0xFF000000),
    /** Optional colours for text and icons on the app's dark glass sheets (crate, menus, dialogs). */
    val panelText: Color? = null,
    val panelTextDim: Color? = null,
    val panelAccent: Color? = null,
) {
    /** Text on dark glass: [panelText], else [text]. */
    val sheetText: Color get() = panelText ?: text

    /** Secondary text on dark glass: [panelTextDim], else [textDim]. */
    val sheetTextDim: Color get() = panelTextDim ?: textDim

    /** Accent on dark glass: [panelAccent], else the lighter of [accentBright] and [accent]. */
    val sheetAccent: Color get() = panelAccent ?: if (accentBright.luminance() >= accent.luminance()) accentBright else accent
}

data class FontSpec(
    val display: String = "CormorantGaramond.ttf",
    val displayItalic: String = "CormorantGaramond-Italic.ttf",
    val body: String = "Jost.ttf",
)

data class ArmSpec(val style: String = "gold", val shape: String = "straight", val thickness: Float = 1f)

data class SoundSpec(val set: String = "glass", val volume: Float = 0.25f)

/**
 * v2.9.0 C8: the Signature console, the Settings style "Console", dressed in the room's own materials. Only a
 * room whose skin.json has a "console" block offers it. Every art file is optional: without [faceArt] the face is
 * drawn in [face]; without [inlayArt] the window frames have no inlay. The dial-feel numbers let a room update
 * tune the clicks without a new app.
 */
data class ConsoleSpec(
    /** The console's surface colour (marble, lacquer, travertine), and an optional texture for it (room folder file). */
    val face: Color,
    val faceArt: String? = null,
    /** An optional decorative strip drawn along the window frames (pietra dura, a strand of pearls). */
    val inlayArt: String? = null,
    /** The bezels, the knob and the toggles. */
    val metal: Color,
    val metalBright: Color,
    val metalDeep: Color,
    /** The frosted glass of the windows (alpha included), and the text on it. */
    val glass: Color,
    val ink: Color,
    val inkDim: Color,
    /** The glowing needle and the row glow. */
    val needle: Color,
    /** Dial feel: degrees per section, the firm click's strength (0-2), the light knurl ticks (0-1) and their spacing. */
    val detentDeg: Float = 36f,
    val detentStrength: Float = 1f,
    val tickStrength: Float = 0.5f,
    val microTickDeg: Float = 6f,
    /** Dial feel: a soft thud and a springy bounce at either end; the dial's click volume relative to the room's sounds. */
    val endBounce: Boolean = true,
    val soundVolume: Float = 1f,
    /** v2.10.0 D3: the dial from the room's art: a still face (its light stays where the lamp is) and a knurled ring that turns. */
    val knobFaceArt: String? = null,
    val knobRingArt: String? = null,
    /** The engraved pointer and crescent (transparent around them), turning with the dial; null: engraved in code. */
    val knobMarksArt: String? = null,
    /** v2.11.0 F1: the console's chosen-option gold (a satin champagne pill: top and lower colours) and its lettering. */
    val pill: Color? = null,
    val pillDeep: Color? = null,
    val pillInk: Color? = null,
    /** v2.11.0 F1: the console's typeface weight (variable fonts; 400 regular, about 500-560 medium, never bold). */
    val fontWeight: Int = 400,
    /**
     * v2.12.0 G1: the console at night (when the room's lamp has lit the night): the room's night scene behind the
     * console (soft-focus art, room folder file), the frosted night glass (alpha included) and the light ink on it.
     * No night glass: the console keeps its day look at night.
     */
    val nightArt: String? = null,
    val nightGlass: Color? = null,
    val nightInk: Color? = null,
    val nightInkDim: Color? = null,
    /** Not from skin.json: how far the console has turned to its night look (0 day, 1 night), set by the screen. */
    val nightK: Float = 0f,
)

/**
 * A data-driven skin pack, parsed from skin.json (schema v2, tolerant of v1) with a sensible
 * default for every field. Unknown keys, including the retired "meters", are ignored.
 */
/**
 * v1.0.9 Signature rooms: the lamp turns the afternoon into a staged evening (day -> dusk -> lit night over
 * [durationMs]). [dusk] maps a view ("unfolded", "full", "close", "table") to its dusk plate (registered to the
 * day plate); [lowerNight] maps a lower style to its lit-night art; [styles] are the only lower styles the room
 * offers, with their own [styleNames]; [nightPalette] replaces the palette once the evening is past halfway.
 */
data class EveningSpec(
    val styles: List<String> = emptyList(),
    val styleNames: Map<String, String> = emptyMap(),
    val durationMs: Int = 4200,
    val dusk: Map<String, String> = emptyMap(),
    val lowerNight: Map<String, String> = emptyMap(),
    val nightPalette: Palette? = null,
    /** v2.2.0: the lower panel's dusk art per style (and "<style>_tile"), so the panel turns with the room; empty: none. */
    val lowerDusk: Map<String, String> = emptyMap(),
) {
    /** The dusk plate of a view: "unfolded" or a portrait hero view; null when the room has none. */
    fun duskPlate(view: String): String? = dusk[view]

    /** The name the room gives a lower style, else the app's own label. */
    fun styleName(style: String, fallback: String): String = styleNames[style] ?: fallback
}

data class SkinSpec(
    val id: String = "midnight",
    val name: String = "Midnight",
    val version: Int = 2,
    val unfolded: UnfoldedSpec = UnfoldedSpec(),
    val lower: LowerSpec = LowerSpec(),
    /** Portrait art (v0.6); empty for packs made before it, which get the procedural scenes. */
    val portrait: PortraitSpec = PortraitSpec(),
    val palette: Palette = Palette(),
    val fonts: FontSpec = FontSpec(),
    val arm: ArmSpec = ArmSpec(),
    val buttons: String = "gold-coin",
    val sounds: SoundSpec = SoundSpec(),
    val recordTint: Color = Color.Black,
    /** A ring of fine strobe dots on the platter rim (no coloured light). */
    val strobeDots: Boolean = false,
    /** The lamp's night plates' pools (v0.6.1); empty when the pack has none. */
    val night: NightSpec = NightSpec(),
    /** Optional pilot-light style override (a style or a skin id, e.g. "moon" or "midnight"); null: keyed on [id]. */
    val pilot: String? = null,
    /** v0.8: the browse style and the crate and wall plates' measurements; empty for older packs. */
    val browse: BrowseSpec = BrowseSpec(),
    /** v1.0.9: the Signature evening; null for ordinary rooms. */
    val evening: EveningSpec? = null,
    /** v1.0.10: a wider room for the half-folded (tabletop) posture, with its own plate and geometry; null: the unfolded room. */
    val flex: UnfoldedSpec? = null,
    /** v2.0: a wide room (about 20:9) for a phone or tablet held sideways, with its own plate and geometry; null: none. */
    val wide: UnfoldedSpec? = null,
    /** v2.0: the table seen from above, wide, for a phone or tablet held sideways in the Tabletop view; null: none. */
    val wideTable: UnfoldedSpec? = null,
    /** v2.2.0: portrait views this room leaves out (Prefs.PORTRAIT_VIEWS ids, e.g. "close"); a saved one plays as "full". */
    val hideViews: Set<String> = emptySet(),
    /**
     * v2.11.0 F3: the room's own playback buttons as art plates ("prev", "play", "pause", "next" -> file in the room
     * folder). The art keeps its colours; the room's light (day, dusk, night) is drawn over it, never a dimming.
     * Empty: the [buttons] style drawn in code.
     */
    val transportArt: Map<String, String> = emptyMap(),
    /** v2.9.0 C8: the Signature console for Settings; null: the room offers Cards and List only. */
    val console: ConsoleSpec? = null,
) {
    /** v1.0.10: the room as drawn in the given posture (the flex room replaces the unfolded one in tabletop). */
    fun forPosture(tabletop: Boolean): SkinSpec =
        if (tabletop && flex != null) copy(unfolded = flex, night = night.copy(unfolded = null)) else this // the pool follows the flex lamp

    /**
     * v2.0: which of the room's landscape plates suits a deck box [deckAspect] wide per unit of height: "unfolded"
     * (square), "flex" or "wide". Half-folded keeps its flex room. A box no wider than 2:1 (the Fold unfolded, held
     * either way) keeps the square room exactly as before; a wider box (a phone or tablet held sideways) takes the
     * plate whose shape is nearest, so the room is never cut to a thin strip.
     */
    fun roomKeyFor(tabletop: Boolean, deckAspect: Float, landscapeView: String = "full"): String {
        // v2.0: held sideways, the Tabletop view takes the room's wide table when it has one.
        if (!tabletop && deckAspect > 2.0f && landscapeView == "table" && wideTable != null) return "wide_table"
        if (tabletop) return if (flex != null) "flex" else if (wide != null) "wide" else "unfolded"
        if (deckAspect <= 2.0f || (flex == null && wide == null)) return "unfolded"
        fun miss(u: UnfoldedSpec?): Float =
            if (u == null) Float.MAX_VALUE else kotlin.math.abs(kotlin.math.ln((u.imageW.toFloat() / u.imageH) / deckAspect))
        val best = listOf("unfolded" to unfolded, "flex" to flex, "wide" to wide).minByOrNull { miss(it.second) }
        return best?.first ?: "unfolded"
    }

    /** v2.0: the room drawn from the plate named by [roomKeyFor]; its own lamp pool, as the flex room does. */
    fun forRoomKey(key: String): SkinSpec = when (key) {
        "flex" -> if (flex != null) copy(unfolded = flex, night = night.copy(unfolded = null)) else this
        "wide" -> if (wide != null) copy(unfolded = wide, night = night.copy(unfolded = null)) else this
        "wide_table" -> if (wideTable != null) copy(unfolded = wideTable, night = night.copy(unfolded = null)) else this
        else -> this
    }

    /** v1.0.9: the lower style actually shown: a Signature room offers only its own styles. */
    fun lowerStyleFor(pref: String): String {
        val s = evening?.styles?.takeIf { it.isNotEmpty() } ?: return pref
        return if (pref in s) pref else s.first()
    }

    companion object {
        val MIDNIGHT = SkinSpec()

        fun parse(text: String, fallback: SkinSpec = MIDNIGHT): SkinSpec = runCatching { parse(JSONObject(text), fallback) }.getOrDefault(fallback)

        fun parse(o: JSONObject, fb: SkinSpec = MIDNIGHT): SkinSpec {
            // v1.0.10: the same parser serves "unfolded" and the optional "flex" (half-folded, tabletop) room.
            fun unfoldedOf(u: JSONObject?, fu: UnfoldedSpec): UnfoldedSpec = if (u == null) fu else {
                val p = u.optJSONObject("platter")
                val lampObj = u.optJSONObject("lamp")
                UnfoldedSpec(
                    plate = u.optString("plate", fu.plate).ifBlank { fu.plate },
                    imageW = u.optInt("imageW", fu.imageW).coerceAtLeast(16),
                    imageH = u.optInt("imageH", fu.imageH).coerceAtLeast(16),
                    platter = if (p == null) fu.platter else EllipseSpec(
                        f(p, "cx", fu.platter.cx), f(p, "cy", fu.platter.cy),
                        f(p, "rx", fu.platter.rx).coerceAtLeast(0.02f), f(p, "ry", fu.platter.ry).coerceAtLeast(0.01f),
                    ),
                    spindle = pt(u, "spindle", fu.spindle),
                    armBase = pt(u, "armBase", fu.armBase),
                    armTop = pt(u, "armTop", fu.armTop),
                    lamp = when {
                        u.has("lamp") && u.isNull("lamp") -> null
                        lampObj != null -> LampSpec(f(lampObj, "x", 0.04f), f(lampObj, "y", 0.17f), f(lampObj, "r", 0.10f))
                        else -> fu.lamp
                    },
                    plinthFrontY = f(u, "plinthFrontY", fu.plinthFrontY),
                    tabletopTopY = f(u, "tabletopTopY", fu.tabletopTopY),
                    recordBox = rect(u.optJSONObject("recordBox")),
                    volume = volume(u.optJSONObject("volume")),
                    jewel = jewel(u.optJSONObject("jewel")),
                    etch = etch(u.optJSONObject("etch")),
                    ambient = ambient(u.optJSONArray("ambient")),
                    armFront = u.optBoolean("armFront", fu.armFront),
                    armTrim = f(u, "armTrim", fu.armTrim).coerceIn(0f, 0.35f),
                )
            }
            val unfolded = unfoldedOf(o.optJSONObject("unfolded"), fb.unfolded)
            val flex: UnfoldedSpec? = o.optJSONObject("flex")?.let { fo -> runCatching { unfoldedOf(fo, unfolded) }.getOrNull() }
            val wide: UnfoldedSpec? = o.optJSONObject("wide")?.let { wo -> runCatching { unfoldedOf(wo, unfolded) }.getOrNull() }
            val wideTable: UnfoldedSpec? = o.optJSONObject("wide_table")?.let { wo -> runCatching { unfoldedOf(wo, unfolded) }.getOrNull() }
            val lo = o.optJSONObject("lower")
            val fl = fb.lower
            // The retired "crate" and "tabletop" entries of older packs are ignored.
            val lower = if (lo == null) fl else LowerSpec(
                gallery = lowerArt(lo.optJSONObject("gallery"), fl.gallery),
                drawer = lowerArt(lo.optJSONObject("drawer"), fl.drawer),
                carousel = lowerArt(lo.optJSONObject("carousel"), fl.carousel),
                shelf = lowerArt(lo.optJSONObject("shelf"), fl.shelf),
                glass = lowerArt(lo.optJSONObject("glass"), fl.glass),
                blend = lo.optDouble("blend", 0.0).toFloat().takeIf { it.isFinite() }?.coerceIn(0f, 160f) ?: 0f,
            )
            // The retired "cover" object (v0.3 to v0.5 cover-screen art) is ignored.
            val po = o.optJSONObject("portrait")
            val portrait = if (po == null) fb.portrait else PortraitSpec(
                full = runCatching { hero(po.optJSONObject("full"), PortraitSpec.PROCEDURAL_FULL, false) }.getOrNull(),
                close = runCatching { hero(po.optJSONObject("close"), PortraitSpec.PROCEDURAL_CLOSE, false) }.getOrNull(),
                table = runCatching { hero(po.optJSONObject("table"), PortraitSpec.PROCEDURAL_TABLE, true) }.getOrNull(),
                minimalBackdrop = po.optJSONObject("minimal")?.let { fileName(it.optString("backdrop", "")) },
                // v0.9 A: parsed exactly like "full" (its own plate and geometry; usually imageW 1080, imageH 2340).
                lounge = runCatching { hero(po.optJSONObject("lounge"), PortraitSpec.PROCEDURAL_LOUNGE, false) }.getOrNull(),
            )
            val pal = o.optJSONObject("palette")
            val fp = fb.palette
            val palette = if (pal == null) fp else Palette(
                accent = color(pal, "accent", fp.accent),
                accentBright = color(pal, "accentBright", fp.accentBright),
                text = color(pal, "text", fp.text),
                textDim = color(pal, "textDim", fp.textDim),
                background = color(pal, "background", fp.background),
                glow = color(pal, "glow", fp.glow),
                shadow = color(pal, "shadow", fp.shadow),
                panelText = optColor(pal, "panelText", fp.panelText),
                panelTextDim = optColor(pal, "panelTextDim", fp.panelTextDim),
                panelAccent = optColor(pal, "panelAccent", fp.panelAccent),
            )
            val fo = o.optJSONObject("fonts")
            val fonts = if (fo == null) fb.fonts else FontSpec(
                display = fo.optString("display", fb.fonts.display).ifBlank { fb.fonts.display },
                displayItalic = fo.optString("displayItalic", fb.fonts.displayItalic).ifBlank { fb.fonts.displayItalic },
                body = fo.optString("body", fb.fonts.body).ifBlank { fb.fonts.body },
            )
            val a = o.optJSONObject("arm")
            val arm = if (a == null) fb.arm else ArmSpec(
                style = a.optString("style", fb.arm.style).lowercase(),
                shape = a.optString("shape", fb.arm.shape).lowercase(),
                thickness = f(a, "thickness", fb.arm.thickness).coerceIn(0.4f, 2.5f),
            )
            val s = o.optJSONObject("sounds")
            val sounds = if (s == null) fb.sounds else SoundSpec(
                set = s.optString("set", fb.sounds.set).lowercase(),
                volume = f(s, "volume", fb.sounds.volume).coerceIn(0f, 1f),
            )
            val no = o.optJSONObject("night")
            val night = if (no == null) fb.night else NightSpec(
                unfolded = nightPool(no.optJSONObject("unfolded")),
                full = nightPool(no.optJSONObject("full")),
                close = nightPool(no.optJSONObject("close")),
                table = nightPool(no.optJSONObject("table")),
                lounge = nightPool(no.optJSONObject("lounge")), // v0.9 A
            )
            val pilot = o.optString("pilot", "").trim().lowercase().takeIf { it.isNotEmpty() && it.length <= 24 } ?: fb.pilot
            val browse: BrowseSpec = runCatching { parseBrowse(o.optJSONObject("browse"), fb.browse) }.getOrDefault(fb.browse)
            val evening: EveningSpec? = runCatching { parseEvening(o.optJSONObject("evening"), palette) }.getOrNull()
            val rawId = o.optString("id", fb.id).ifBlank { fb.id }
            return SkinSpec(
                id = if (rawId == "dj") "studio" else rawId,
                name = o.optString("name", fb.name).ifBlank { fb.name },
                version = o.optInt("version", fb.version),
                unfolded = unfolded,
                lower = lower,
                portrait = portrait,
                palette = palette,
                fonts = fonts,
                arm = arm,
                buttons = o.optString("buttons", fb.buttons).lowercase().ifBlank { fb.buttons },
                sounds = sounds,
                recordTint = if (o.has("recordTint")) parseColor(o.optString("recordTint"), fb.recordTint) else fb.recordTint,
                strobeDots = o.optBoolean("strobeDots", o.optBoolean("strobe", fb.strobeDots)),
                night = night,
                pilot = pilot,
                browse = browse,
                evening = evening,
                flex = flex,
                wide = wide,
                wideTable = wideTable,
                hideViews = runCatching {
                    val hv = o.optJSONArray("hideViews")
                    if (hv == null) emptySet() else (0 until hv.length()).map { hv.optString(it).lowercase() }.filter { it.isNotBlank() && it != "full" }.toSet()
                }.getOrDefault(emptySet()),
                console = runCatching { parseConsole(o.optJSONObject("console"), palette) }.getOrNull(),
                transportArt = runCatching {
                    val t = o.optJSONObject("transportArt")
                    if (t == null) emptyMap() else listOf("prev", "play", "pause", "next").mapNotNull { k ->
                        t.optString(k, "").trim().takeIf { it.isNotEmpty() && !it.contains("..") && !it.contains('/') }?.let { k to it }
                    }.toMap()
                }.getOrDefault(emptyMap()),
            )
        }

        /** v2.9.0 C8: the console block; null when absent. Colours fall back to the room's palette. */
        private fun parseConsole(o: JSONObject?, pal: Palette): ConsoleSpec? {
            if (o == null) return null
            fun art(key: String): String? = o.optString(key, "").trim().takeIf { it.isNotEmpty() && !it.contains("..") && !it.contains('/') }
            val metal = color(o, "metal", pal.accent)
            return ConsoleSpec(
                face = color(o, "face", pal.background),
                faceArt = art("faceArt"),
                inlayArt = art("inlayArt"),
                metal = metal,
                metalBright = color(o, "metalBright", pal.glow),
                metalDeep = color(o, "metalDeep", pal.shadow),
                glass = color(o, "glass", pal.background.copy(alpha = 0.55f)),
                ink = color(o, "ink", pal.text),
                inkDim = color(o, "inkDim", pal.textDim),
                needle = color(o, "needle", pal.glow),
                detentDeg = f(o, "detentDeg", 36f).coerceIn(15f, 60f),
                detentStrength = f(o, "detentStrength", 1f).coerceIn(0f, 2f),
                tickStrength = f(o, "tickStrength", 0.5f).coerceIn(0f, 1f),
                microTickDeg = f(o, "microTickDeg", 6f).coerceIn(2f, 30f),
                endBounce = o.optBoolean("endBounce", true),
                soundVolume = f(o, "soundVolume", 1f).coerceIn(0f, 2f),
                knobFaceArt = art("knobFaceArt"),
                knobRingArt = art("knobRingArt"),
                knobMarksArt = art("knobMarksArt"),
                pill = optColor(o, "pill", null),
                pillDeep = optColor(o, "pillDeep", null),
                pillInk = optColor(o, "pillInk", null),
                fontWeight = o.optInt("fontWeight", 400).coerceIn(300, 650),
                nightArt = art("nightArt"),
                nightGlass = optColor(o, "nightGlass", null),
                nightInk = optColor(o, "nightInk", null),
                nightInkDim = optColor(o, "nightInkDim", null),
            )
        }

        /** v1.0.9: the Signature evening block; null when absent or when it names no dusk plate. */
        private fun parseEvening(o: JSONObject?, day: Palette): EveningSpec? {
            if (o == null) return null
            fun names(obj: JSONObject?): Map<String, String> {
                if (obj == null) return emptyMap()
                val m = LinkedHashMap<String, String>()
                for (k in obj.keys()) {
                    val v = obj.optString(k, "").trim()
                    if (v.isNotEmpty() && !v.contains('/') && !v.contains("..")) m[k.lowercase()] = v
                }
                return m
            }
            val known = setOf("gallery", "drawer", "carousel", "shelf", "glass")
            val arr = o.optJSONArray("styles")
            val styles = buildList {
                if (arr != null) for (i in 0 until arr.length()) {
                    val st = arr.optString(i, "").trim().lowercase()
                    if (st in known && st !in this) add(st)
                }
            }
            val sn = o.optJSONObject("styleNames")
            val styleNames = LinkedHashMap<String, String>()
            if (sn != null) for (k in sn.keys()) {
                val v = sn.optString(k, "").trim()
                if (v.isNotEmpty() && v.length <= 28) styleNames[k.lowercase()] = v
            }
            val np = o.optJSONObject("nightPalette")
            val nightPalette = if (np == null) null else Palette(
                accent = color(np, "accent", day.accent),
                accentBright = color(np, "accentBright", day.accentBright),
                text = color(np, "text", day.text),
                textDim = color(np, "textDim", day.textDim),
                background = color(np, "background", day.background),
                glow = color(np, "glow", day.glow),
                shadow = color(np, "shadow", day.shadow),
                panelText = optColor(np, "panelText", day.panelText),
                panelTextDim = optColor(np, "panelTextDim", day.panelTextDim),
                panelAccent = optColor(np, "panelAccent", day.panelAccent),
            )
            val dusk = names(o.optJSONObject("dusk"))
            if (dusk.isEmpty()) return null
            return EveningSpec(
                styles = styles,
                styleNames = styleNames,
                durationMs = o.optInt("durationMs", 4200).coerceIn(1200, 9000),
                dusk = dusk,
                lowerNight = names(o.optJSONObject("lowerNight")),
                nightPalette = nightPalette,
                lowerDusk = names(o.optJSONObject("lowerDusk")),
            )
        }

        /**
         * v0.8: {"style":"cards|crate|wall", "crate":{"phone":{innerL,innerR,backY,frontY},"unfolded":{…}},
         * "wall":{"phone":{top,bottom,ledgeY},"unfolded":{…}}, "ink":"#hex"}. A part that is missing or out of
         * range is null (the code's own crate, wall or colour is used instead).
         */
        private fun parseBrowse(o: JSONObject?, fb: BrowseSpec): BrowseSpec {
            if (o == null) return fb
            val style = o.optString("style", "").trim().lowercase().takeIf { it in BrowseSpec.STYLES }
            val crate = o.optJSONObject("crate")
            val wall = o.optJSONObject("wall")
            // "ink" belongs to "browse"; one written inside "crate" is accepted too.
            val inkRaw = o.optString("ink", "").trim().ifEmpty { crate?.optString("ink", "")?.trim() ?: "" }
            val ink: Color? = if (inkRaw.isEmpty()) null else runCatching { Color(android.graphics.Color.parseColor(inkRaw)) }.getOrNull()
            return BrowseSpec(
                style = style,
                cratePhone = crateGeo(crate?.optJSONObject("phone")),
                crateUnfolded = crateGeo(crate?.optJSONObject("unfolded")),
                wallPhone = wallGeo(wall?.optJSONObject("phone")),
                wallUnfolded = wallGeo(wall?.optJSONObject("unfolded")),
                ink = ink,
            )
        }

        private fun crateGeo(o: JSONObject?): CrateGeo? {
            if (o == null) return null
            val l = f(o, "innerL", Float.NaN)
            val r = f(o, "innerR", Float.NaN)
            val back = f(o, "backY", Float.NaN)
            val front = f(o, "frontY", Float.NaN)
            if (l.isNaN() || r.isNaN() || back.isNaN() || front.isNaN()) return null
            if (l !in 0f..1f || r !in 0f..1f || back !in 0f..1f || front !in 0f..1f) return null
            if (r - l < 0.1f || front - back < 0.03f) return null
            // v0.9 A: optional; a value outside the plate (or above its front edge) is ignored (the app's default is used).
            val label = f(o, "labelY", Float.NaN).let { if (it.isNaN() || it !in 0f..1f || it <= front) Float.NaN else it }
            return CrateGeo(l, r, back, front, label)
        }

        private fun wallGeo(o: JSONObject?): WallGeo? {
            if (o == null) return null
            val top = f(o, "top", Float.NaN)
            val bottom = f(o, "bottom", Float.NaN)
            val ledge = f(o, "ledgeY", Float.NaN)
            if (top.isNaN() || bottom.isNaN() || ledge.isNaN()) return null
            if (top !in 0f..1f || bottom !in 0f..1f || ledge !in 0f..1f || bottom - top < 0.1f) return null
            return WallGeo(top, bottom, ledge)
        }

        /** One night pool: {"poolX":0..1, "poolY":0..1, "poolR":0..1}; anything missing or out of range gives null. */
        private fun nightPool(o: JSONObject?): NightPool? {
            if (o == null) return null
            val x = f(o, "poolX", Float.NaN)
            val y = f(o, "poolY", Float.NaN)
            val r = f(o, "poolR", Float.NaN)
            if (x.isNaN() || y.isNaN() || r.isNaN()) return null
            if (x !in -0.25f..1.25f || y !in -0.25f..1.25f || r <= 0.005f) return null
            return NightPool(x, y, r.coerceAtMost(1.5f))
        }

        private fun f(o: JSONObject, key: String, def: Float): Float {
            val v = o.optDouble(key, Double.NaN)
            return if (v.isNaN() || v.isInfinite()) def else v.toFloat()
        }

        private fun pt(o: JSONObject, key: String, def: Pt): Pt {
            val p = o.optJSONObject(key) ?: return def
            return Pt(f(p, "x", def.x), f(p, "y", def.y))
        }

        private fun rect(o: JSONObject?): RectSpec? {
            if (o == null) return null
            val w = f(o, "w", 0f)
            val h = f(o, "h", 0f)
            if (w <= 0.001f || h <= 0.001f) return null
            return RectSpec(f(o, "x", 0f), f(o, "y", 0f), w, h)
        }

        private fun volume(o: JSONObject?): VolumeSpec? {
            if (o == null) return null
            val type = o.optString("type", "dial").lowercase().trim()
            if (type !in setOf("dial", "fader", "crank")) return null
            val d = VolumeSpec()
            val sprite = o.optString("sprite", "").trim().takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains("..") }
            val v = VolumeSpec(
                type = type,
                cx = f(o, "cx", d.cx),
                cy = f(o, "cy", d.cy),
                r = f(o, "r", d.r).coerceIn(0.004f, 0.3f),
                startDeg = f(o, "startDeg", d.startDeg),
                sweepDeg = f(o, "sweepDeg", d.sweepDeg),
                x1 = f(o, "x1", d.x1),
                y1 = f(o, "y1", d.y1),
                x2 = f(o, "x2", d.x2),
                y2 = f(o, "y2", d.y2),
                sprite = sprite,
                spriteW = f(o, "spriteW", d.spriteW).coerceIn(0.005f, 0.6f),
                len = f(o, "len", d.len).coerceIn(0.005f, 0.6f),
                minDeg = f(o, "minDeg", d.minDeg),
                maxDeg = f(o, "maxDeg", d.maxDeg),
                pivotX = f(o, "pivotX", d.pivotX),
                pivotY = f(o, "pivotY", d.pivotY),
            )
            return when (type) {
                "dial" -> v.takeIf { kotlin.math.abs(it.sweepDeg) > 1f && (it.cx > 0f || it.cy > 0f) }
                "fader" -> v.takeIf { kotlin.math.hypot(it.x1 - it.x2, it.y1 - it.y2) > 0.005f }
                else -> v.takeIf { kotlin.math.abs(it.maxDeg - it.minDeg) > 1f && (it.cx > 0f || it.cy > 0f) }
            }
        }

        /** A plain file name inside the pack, or null. */
        private fun fileName(raw: String?): String? =
            raw?.trim()?.takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains("..") && !it.contains('\\') }

        /** v2.0: a view's gentle movements; unknown types and broken entries are skipped. */
        private fun ambient(a: org.json.JSONArray?): List<AmbientFx> {
            if (a == null) return emptyList()
            val out = ArrayList<AmbientFx>()
            for (i in 0 until minOf(a.length(), 12)) {
                val o = a.optJSONObject(i) ?: continue
                val type = o.optString("type", "")
                if (type !in setOf("twinkle", "shimmer", "drift", "flicker", "stars", "water", "breeze")) continue
                val pa = o.optJSONArray("path")
                val path = if (pa == null) FloatArray(0) else FloatArray(minOf(pa.length(), 64) and 0x7FFFFFFE) { k -> pa.optDouble(k, 0.0).toFloat().coerceIn(0f, 1f) }
                if (type == "twinkle" && path.size < 4) continue
                if (type == "water" && path.size < 6) continue
                // 2.6.0 G2: a curtain stirring in a breeze needs its box.
                if (type == "breeze" && (f(o, "w", 0f) <= 0f || f(o, "h", 0f) <= 0f)) continue
                val col = o.optString("color", "").removePrefix("#").let { c ->
                    when (c.length) {
                        6 -> c.toLongOrNull(16)?.let { 0xFF000000L or it }
                        8 -> c.toLongOrNull(16)
                        else -> null
                    }
                } ?: 0xFFFFE2A0L
                runCatching {
                    out += AmbientFx(
                        type,
                        f(o, "x", 0f).coerceIn(0f, 1f), f(o, "y", 0f).coerceIn(0f, 1f),
                        f(o, "w", 0f).coerceIn(0f, 1f), f(o, "h", 0f).coerceIn(0f, 1f),
                        f(o, "r", 0.02f).coerceIn(0.001f, 0.3f), path,
                        o.optInt("count", 24).coerceIn(1, 160), col, f(o, "amount", 1f).coerceIn(0f, 1f),
                        f(o, "amp", 2f).coerceIn(0f, 8f),
                    )
                }
            }
            return out
        }

        /** v1.0.12: the plinth engraving, or null when absent or out of range. */
        private fun etch(o: JSONObject?): EtchSpec? {
            if (o == null) return null
            val x = f(o, "x", -1f)
            val y = f(o, "y", -1f)
            if (x !in 0f..1f || y !in 0f..1f) return null
            return EtchSpec(
                x, y, f(o, "h", 0.012f).coerceIn(0.002f, 0.08f),
                f(o, "rot", 0f).coerceIn(-45f, 45f), f(o, "skew", 0f).coerceIn(-1f, 1f), o.optBoolean("cartouche", false),
                f(o, "ink", -1f).coerceIn(-1f, 1f),
                o.optBoolean("panel", false),
                o.optBoolean("baked", false) && f(o, "px", -1f) in 0f..1f && f(o, "py", -1f) in 0f..1f,
                f(o, "x2", -1f).coerceIn(-1f, 1f),
                f(o, "px", -1f).coerceIn(-1f, 1f),
                f(o, "py", -1f).coerceIn(-1f, 1f),
                f(o, "pr", 0f).coerceIn(0f, 0.05f),
                o.optBoolean("exact", false),
            )
        }

        private fun jewel(o: JSONObject?): LampSpec? {
            if (o == null) return null
            val x = f(o, "x", -1f)
            val y = f(o, "y", -1f)
            if (x !in 0f..1f || y !in 0f..1f) return null
            return LampSpec(x, y, f(o, "r", 0.008f).coerceIn(0.002f, 0.05f))
        }

        /**
         * One portrait hero. It needs its own "plate"; every part it does not give falls back to [def]'s
         * composition, except the lamp, record box, volume and jewel, which are then absent (the app draws a
         * glow dot, a small box, no control and a computed jewel). A table platter is a circle: "r" is a
         * fraction of the width, so its height fraction is r * imageW / imageH.
         */
        private fun hero(o: JSONObject?, def: HeroSpec, topDown: Boolean): HeroSpec? {
            if (o == null) return null
            val plate = fileName(o.optString("plate", "")) ?: return null
            val imageW = o.optInt("imageW", def.imageW).coerceAtLeast(16)
            val imageH = o.optInt("imageH", def.imageH).coerceAtLeast(16)
            val aspect = imageW.toFloat() / imageH
            val p = o.optJSONObject("platter")
            val platter = when {
                p == null -> def.platter
                // v0.9.8: a table platter may be measured as an ellipse ("rx" + "ry"); "r" alone stays a circle.
                (topDown && !(p.has("rx") && p.has("ry"))) || (p.has("r") && !p.has("rx")) -> {
                    val r = f(p, "r", f(p, "rx", def.platter.rx)).coerceIn(0.02f, 1.5f)
                    EllipseSpec(f(p, "cx", def.platter.cx), f(p, "cy", def.platter.cy), r, r * aspect)
                }
                else -> EllipseSpec(
                    f(p, "cx", def.platter.cx), f(p, "cy", def.platter.cy),
                    f(p, "rx", def.platter.rx).coerceIn(0.02f, 1.5f), f(p, "ry", def.platter.ry).coerceIn(0.01f, 1.5f),
                )
            }
            val lampObj = o.optJSONObject("lamp")
            val lamp = if (lampObj != null) {
                LampSpec(f(lampObj, "x", 0.1f), f(lampObj, "y", 0.25f), f(lampObj, "r", 0.12f).coerceIn(0.01f, 0.6f))
            } else {
                null
            }
            val sl = o.optJSONObject("sleeve")
            val sleeve = if (!topDown) null else if (sl == null) {
                SleeveSpec(platter.cx - platter.rx * 1.2f, platter.cy, platter.rx * 2.3f, def.sleeve?.rotDeg ?: 8f)
            } else {
                var cy = f(sl, "cy", platter.cy)
                // cy is a fraction of the HEIGHT; one given as a fraction of the width (y px / imageW) is recognised
                // by where the platter is and converted: height fraction = width fraction * imageW / imageH.
                if (kotlin.math.abs(cy - platter.cy) > 0.2f && kotlin.math.abs(cy * aspect - platter.cy) < 0.12f) cy *= aspect
                SleeveSpec(
                    f(sl, "cx", platter.cx - platter.rx), cy,
                    f(sl, "size", platter.rx * 2.3f).coerceIn(0.05f, 1.2f), f(sl, "rotDeg", 8f).coerceIn(-45f, 45f),
                )
            }
            return HeroSpec(
                plate = plate,
                imageW = imageW,
                imageH = imageH,
                platter = platter,
                spindle = pt(o, "spindle", Pt(platter.cx, platter.cy)),
                armBase = pt(o, "armBase", def.armBase),
                armTop = pt(o, "armTop", def.armTop),
                lamp = lamp,
                recordBox = rect(o.optJSONObject("recordBox")),
                volume = volume(o.optJSONObject("volume")),
                jewel = jewel(o.optJSONObject("jewel")),
                sleeve = sleeve,
                etch = etch(o.optJSONObject("etch")),
                ambient = ambient(o.optJSONArray("ambient")),
                topDown = topDown,
                armFront = o.optBoolean("armFront", false),
                armTrim = f(o, "armTrim", 0f).coerceIn(0f, 0.35f),
                plinthFrontY = f(o, "plinthFrontY", (platter.cy + platter.ry * 1.5f).coerceIn(0.2f, 0.98f)),
                tabletopTopY = f(o, "tabletopTopY", if (topDown) 0f else (platter.cy - platter.ry * 1.8f).coerceIn(0.05f, 0.9f)),
            )
        }

        private fun lowerArt(o: JSONObject?, def: LowerArt): LowerArt {
            if (o == null) return def
            val image = o.optString("image", def.image).trim()
                .takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains("..") } ?: def.image
            val floorTop = f(o, "floorTop", def.floorTop).coerceIn(0.02f, 0.7f)
            val floorBottom = f(o, "floorBottom", def.floorBottom).coerceIn(floorTop + 0.15f, 0.95f)
            return LowerArt(
                image = image,
                baseY = f(o, "baseY", def.baseY).coerceIn(0.2f, 0.95f),
                railY = f(o, "railY", def.railY).coerceIn(0.03f, 0.6f),
                floorTop = floorTop,
                floorBottom = floorBottom,
                frontY = f(o, "frontY", def.frontY).coerceIn(floorBottom - 0.05f, 0.97f),
                arcRise = f(o, "arcRise", def.arcRise).coerceIn(-0.25f, 0.25f), // v1.0.9: negative = the arc bows up at the centre
                // v2.4.0: "none" clears an inherited tile (e.g. a cover version without bays).
                tile = o.optString("tile", "").trim().let { t ->
                    if (t.equals("none", ignoreCase = true)) null else t.takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains("..") } ?: def.tile
                },
                tileAspect = f(o, "tileAspect", def.tileAspect).coerceIn(0f, 3f),
                fill = f(o, "fill", def.fill).coerceIn(0.4f, 1f),
                layout = o.optString("layout", "").trim().lowercase()
                    .takeIf { it in setOf("gallery", "drawer", "carousel", "shelf", "glass") } ?: def.layout,
                tileFill = f(o, "tileFill", def.tileFill).coerceIn(0.3f, 0.95f),
                tileStand = f(o, "tileStand", def.tileStand).coerceIn(0.5f, 1f),
                castShadow = o.optJSONObject("castShadow")?.let { c ->
                    val d = CastShadow()
                    CastShadow(
                        strength = f(c, "strength", d.strength).coerceIn(0f, 1f),
                        lightX = f(c, "lightX", d.lightX).coerceIn(-2f, 3f),
                        skew = f(c, "skew", d.skew).coerceIn(-1f, 1f),
                        lean = f(c, "lean", d.lean).coerceIn(-2f, 2f),
                        height = f(c, "height", d.height).coerceIn(0.1f, 2f),
                        topFade = f(c, "topFade", d.topFade).coerceIn(0f, 1f),
                        blur = f(c, "blur", d.blur).coerceIn(0f, 0.3f),
                        color = runCatching { android.graphics.Color.parseColor(c.optString("color", "#301A08")).toLong() and 0xFFFFFFFFL }.getOrDefault(d.color),
                    )
                }?.takeIf { it.strength > 0f } ?: def.castShadow,
            ).let { a ->
                // v2.4.0: the cover screen's own version (one level only; its fields default to this art's).
                val co = o.optJSONObject("cover")
                if (co == null) a else a.copy(cover = runCatching { lowerArt(co, a.copy(cover = null)).copy(cover = null) }.getOrNull())
            }
        }

        private fun color(o: JSONObject, key: String, def: Color): Color = parseColor(o.optString(key, ""), def)

        /** An optional colour: [def] when the key is absent, empty or not a colour. */
        private fun optColor(o: JSONObject, key: String, def: Color?): Color? {
            val raw = o.optString(key, "").trim()
            if (raw.isEmpty()) return def
            return runCatching { Color(android.graphics.Color.parseColor(raw)) }.getOrNull() ?: def
        }

        fun parseColor(s: String?, def: Color): Color {
            if (s.isNullOrBlank()) return def
            return runCatching { Color(android.graphics.Color.parseColor(s.trim())) }.getOrDefault(def)
        }
    }
}
