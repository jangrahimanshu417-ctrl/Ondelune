package com.ondelune.player.skin

import androidx.compose.ui.graphics.Color
import org.json.JSONObject

data class Pt(val x: Float, val y: Float)

data class EllipseSpec(val cx: Float, val cy: Float, val rx: Float, val ry: Float)

data class LampSpec(val x: Float, val y: Float, val r: Float)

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
)

data class Palette(
    val accent: Color = Color(0xFFC9A35B),
    val accentBright: Color = Color(0xFFE8C987),
    val text: Color = Color(0xFFEDE3CF),
    val textDim: Color = Color(0xFF9A917F),
    val background: Color = Color(0xFF08122C),
    val glow: Color = Color(0xFFFFB35C),
    val shadow: Color = Color(0xFF000000),
)

data class FontSpec(
    val display: String = "CormorantGaramond.ttf",
    val displayItalic: String = "CormorantGaramond-Italic.ttf",
    val body: String = "Jost.ttf",
)

data class ArmSpec(val style: String = "gold", val shape: String = "straight", val thickness: Float = 1f)

data class SoundSpec(val set: String = "glass", val volume: Float = 0.25f)

/** A data-driven skin pack, parsed from skin.json with sensible defaults for every field. */
data class SkinSpec(
    val id: String = "midnight",
    val name: String = "Ondelune Midnight",
    val version: Int = 1,
    val unfolded: UnfoldedSpec = UnfoldedSpec(),
    val coverPlate: String = "plate_cover.webp",
    val palette: Palette = Palette(),
    val fonts: FontSpec = FontSpec(),
    val arm: ArmSpec = ArmSpec(),
    val buttons: String = "gold-coin",
    val meters: String = "none",
    val sounds: SoundSpec = SoundSpec(),
    val recordTint: Color = Color.Black,
    val strobe: Boolean = false,
) {
    companion object {
        val MIDNIGHT = SkinSpec()

        fun parse(text: String, fallback: SkinSpec = MIDNIGHT): SkinSpec = runCatching { parse(JSONObject(text), fallback) }.getOrDefault(fallback)

        fun parse(o: JSONObject, fb: SkinSpec = MIDNIGHT): SkinSpec {
            val u = o.optJSONObject("unfolded")
            val fu = fb.unfolded
            val unfolded = if (u == null) fu else {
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
                )
            }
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
            return SkinSpec(
                id = o.optString("id", fb.id).ifBlank { fb.id },
                name = o.optString("name", fb.name).ifBlank { fb.name },
                version = o.optInt("version", fb.version),
                unfolded = unfolded,
                coverPlate = o.optJSONObject("cover")?.optString("plate", fb.coverPlate)?.ifBlank { fb.coverPlate } ?: fb.coverPlate,
                palette = palette,
                fonts = fonts,
                arm = arm,
                buttons = o.optString("buttons", fb.buttons).lowercase().ifBlank { fb.buttons },
                meters = o.optString("meters", fb.meters).lowercase().ifBlank { fb.meters },
                sounds = sounds,
                recordTint = if (o.has("recordTint")) parseColor(o.optString("recordTint"), fb.recordTint) else fb.recordTint,
                strobe = o.optBoolean("strobe", fb.strobe),
            )
        }

        private fun f(o: JSONObject, key: String, def: Float): Float {
            val v = o.optDouble(key, Double.NaN)
            return if (v.isNaN()) def else v.toFloat()
        }

        private fun pt(o: JSONObject, key: String, def: Pt): Pt {
            val p = o.optJSONObject(key) ?: return def
            return Pt(f(p, "x", def.x), f(p, "y", def.y))
        }

        private fun color(o: JSONObject, key: String, def: Color): Color = parseColor(o.optString(key, ""), def)

        fun parseColor(s: String?, def: Color): Color {
            if (s.isNullOrBlank()) return def
            return runCatching { Color(android.graphics.Color.parseColor(s.trim())) }.getOrDefault(def)
        }
    }
}
