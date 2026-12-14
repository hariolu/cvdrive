package com.cvapp.drive.ui

import android.content.Context
import android.graphics.Color
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * The CV look: a colour family and a shade, everything else derived. A port of
 * cv-core's cv-look.js (tokens(), paletteColours()), so CVDrive draws the very
 * colours the CV Panel, Home Assistant's CV theme and CVapp draw for the same
 * choice. CVapp reads them off the house's page; CVDrive has no page, so it works
 * them out with the same formula. The fields are CVapp's Look's, so Bubble and
 * BackdropView are CVapp's code unchanged.
 */

class Family(val id: String, val name: String, val h: Double, val l: Double, val c: Double, val cs: Double,
             val h2: Double, val c2: Double)

class Shade(val id: String, val name: String, val dl: Double, val cf: Double)

class Look private constructor(
    val family: Family,
    val shade: Shade,
    /** One of BackdropView's styles: constellation, bubbles, lines, squares, stars, grid. */
    val style: String,
    /** False: the background stands still. */
    val animate: Boolean,
) {
    val fps = 30
    val dots: Array<IntArray>
    val bg: Int
    val text: Int
    val text2: Int
    val text3: Int
    val accent: Int
    val accentSoft: Int
    val accentLine: Int
    val accent2: Int
    val accent2Line: Int
    val bubbleAccent: Int
    val onBubbleAccent: Int
    val card: Int
    val cardSolid: Int
    val well: Int
    val line: Int
    val lineStrong: Int
    val popup: Int
    val scrim: Int
    val dark = true

    init {
        val t = rawTokens(family, shade)
        accent = rgb(t.getValue("accent"))
        accentSoft = rgba(t.getValue("accent"), 0.14)
        accentLine = rgba(t.getValue("accent"), 0.32)
        accent2 = rgb(t.getValue("accent-2"))
        accent2Line = rgba(t.getValue("accent-2"), 0.45)
        bubbleAccent = rgb(t.getValue("bubble-accent"))
        onBubbleAccent = rgb(t.getValue("on-bubble-accent"))
        bg = rgb(t.getValue("bg"))
        card = rgba(t.getValue("card"), 0.86)
        cardSolid = rgb(t.getValue("card"))
        popup = rgba(t.getValue("popup"), 0.94)
        well = rgba(t.getValue("glass"), 0.06)
        scrim = rgba(t.getValue("scrim"), 0.72)
        line = rgba(t.getValue("glass"), 0.085)
        lineStrong = rgba(t.getValue("glass"), 0.16)
        text = rgb(t.getValue("text"))
        text2 = rgb(t.getValue("text-2"))
        text3 = rgb(t.getValue("text-3"))
        dots = paletteColours(family, shade)
    }

    companion object {
        private const val RAD = Math.PI / 180
        private val WHITE = intArrayOf(255, 255, 255)

        val FAMILIES = listOf(
            Family("amber", "Amber", 56.0, 0.63, 0.103, 0.135, 302.0, 0.100),
            Family("ember", "Ember", 33.0, 0.62, 0.160, 0.170, 85.0, 0.110),
            Family("rose", "Rose", 10.0, 0.66, 0.140, 0.160, 310.0, 0.100),
            Family("orchid", "Orchid", 342.0, 0.64, 0.170, 0.190, 215.0, 0.100),
            Family("violet", "Violet", 302.0, 0.60, 0.120, 0.160, 56.0, 0.090),
            Family("periwinkle", "Periwinkle", 273.0, 0.72, 0.125, 0.150, 305.0, 0.100),
            Family("ocean", "Ocean", 240.0, 0.66, 0.110, 0.140, 195.0, 0.080),
            Family("arctic", "Arctic", 224.0, 0.78, 0.065, 0.090, 270.0, 0.050),
            Family("teal", "Teal", 200.0, 0.70, 0.105, 0.130, 85.0, 0.090),
            Family("mint", "Mint", 165.0, 0.76, 0.110, 0.140, 210.0, 0.070),
            Family("forest", "Forest", 147.0, 0.68, 0.140, 0.170, 100.0, 0.090),
            Family("gold", "Gold", 88.0, 0.72, 0.125, 0.150, 50.0, 0.090),
            Family("graphite", "Graphite", 260.0, 0.76, 0.012, 0.016, 230.0, 0.030),
        )
        val SHADES = listOf(
            Shade("pale", "Pale", 0.16, 0.55),
            Shade("soft", "Soft", 0.08, 0.80),
            Shade("classic", "Classic", 0.0, 1.00),
            Shade("deep", "Deep", -0.08, 0.95),
        )
        val STYLES = listOf("constellation" to "Constellation", "bubbles" to "Bubbles", "lines" to "Lines",
            "squares" to "Squares", "stars" to "Stars", "grid" to "Grid")

        fun of(family: String, shade: String, style: String = "constellation", animate: Boolean = true) = Look(
            FAMILIES.firstOrNull { it.id == family } ?: FAMILIES[0],
            SHADES.firstOrNull { it.id == shade } ?: SHADES[2],
            STYLES.firstOrNull { it.first == style }?.first ?: "constellation",
            animate,
        )

        /** cv-look.js's DEFAULT: Amber, Classic, Constellation. */
        val DEFAULT = of("amber", "classic")

        @Volatile var current: Look = DEFAULT
            private set

        fun load(context: Context): Look {
            val p = context.getSharedPreferences("cvdrive", Context.MODE_PRIVATE)
            current = of(p.getString("look_family", "amber")!!, p.getString("look_shade", "classic")!!,
                p.getString("look_style", "constellation")!!, p.getBoolean("look_animate", true))
            return current
        }

        fun save(context: Context, look: Look) {
            context.getSharedPreferences("cvdrive", Context.MODE_PRIVATE).edit()
                .putString("look_family", look.family.id).putString("look_shade", look.shade.id)
                .putString("look_style", look.style).putBoolean("look_animate", look.animate).apply()
            current = look
        }

        /** The look's colours as {r, g, b}, before any alpha: cv-look.js's tokens(), pure, so it can be tested. */
        fun rawTokens(f: Family, s: Shade): Map<String, IntArray> {
            val lAccent = min(0.9, f.l + s.dl)
            val l2 = min(0.86, 0.68 + s.dl * 0.5)
            val accent = oklch(lAccent, f.c * s.cf, f.h)
            val second = oklch(l2, f.c2 * s.cf, f.h2)
            val ink = oklch(0.22, 0.02, f.h)
            // Greys lean a little toward the hue and a little toward cool blue-grey.
            val ta = 0.005 * cos(f.h * RAD) + 0.004 * cos(285 * RAD)
            val tb = 0.005 * sin(f.h * RAD) + 0.004 * sin(285 * RAD)
            val tint = hypot(ta, tb)
            val th = atan2(tb, ta) / RAD
            fun grey(l: Double, k: Double = 1.0) = oklch(l, tint * k, th)
            // A colour too light for white icons but not light enough for Bubble's test is lifted past it.
            var bubble = accent
            var l = lAccent
            while (contrast(bubble, WHITE) < 3 && !bubbleLight(bubble) && l < 0.97) {
                l += 0.01
                bubble = oklch(l, f.c * s.cf, f.h)
            }
            return mapOf(
                "accent" to accent, "accent-2" to second, "ink" to ink, "bubble-accent" to bubble,
                "on-bubble-accent" to (if (bubbleLight(bubble)) ink else WHITE),
                "bg" to grey(0.165), "card" to grey(0.215), "popup" to grey(0.19), "glass" to grey(0.92),
                "scrim" to grey(0.08), "text" to grey(0.91, 1.2), "text-2" to grey(0.70, 1.6), "text-3" to grey(0.50, 1.4),
            )
        }

        /** The background's colours when they follow the look: cv-look.js's paletteColours('accent', ...). */
        fun paletteColours(f: Family, s: Shade): Array<IntArray> {
            val c = max(f.c * s.cf, 0.02)
            return arrayOf(
                oklch(0.72, c, f.h), oklch(0.64, f.c2, f.h2), oklch(0.78, c * 0.8, f.h + 14),
                oklch(0.60, c, f.h - 14), oklch(0.76, f.c2 * 0.7, f.h2), oklch(0.68, c * 0.9, f.h),
            )
        }

        // ── OKLCH → sRGB, gamut-mapped by giving up chroma, as cv-look.js ──

        private fun linearRgb(l0: Double, c: Double, h: Double): DoubleArray {
            val a = c * cos(h * RAD)
            val b = c * sin(h * RAD)
            val l = (l0 + 0.3963377774 * a + 0.2158037573 * b).pow(3)
            val m = (l0 - 0.1055613458 * a - 0.0638541728 * b).pow(3)
            val s = (l0 - 0.0894841775 * a - 1.2914855480 * b).pow(3)
            return doubleArrayOf(
                4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
                -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
                -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
            )
        }

        private fun inGamut(rgb: DoubleArray) = rgb.all { it >= -1e-5 && it <= 1 + 1e-5 }

        private fun encode(v0: Double): Double {
            val v = v0.coerceIn(0.0, 1.0)
            return if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1 / 2.4) - 0.055
        }

        fun oklch(l: Double, c: Double, h: Double): IntArray {
            var rgb = linearRgb(l, c, h)
            if (!inGamut(rgb)) {
                var lo = 0.0
                var hi = c
                repeat(22) {
                    val mid = (lo + hi) / 2
                    if (inGamut(linearRgb(l, mid, h))) lo = mid else hi = mid
                }
                rgb = linearRgb(l, lo, h)
            }
            // JavaScript's Math.round rounds halves up; Kotlin's roundToInt does too for positives.
            return IntArray(3) { (255 * encode(rgb[it])).roundToInt() }
        }

        private fun lum(c: IntArray): Double {
            val v = c.map { x -> val s = x / 255.0; if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
            return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2]
        }

        private fun contrast(a: IntArray, b: IntArray): Double {
            val x = lum(a)
            val y = lum(b)
            return (max(x, y) + 0.05) / (min(x, y) + 0.05)
        }

        /** Bubble Card's own test for "this fill is light, use dark icons". */
        private fun bubbleLight(c: IntArray) = (0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]) / 255 > 0.67

        private fun rgb(c: IntArray) = Color.rgb(c[0], c[1], c[2])
        private fun rgba(c: IntArray, a: Double) = Color.argb((a * 255 + 0.5).toInt(), c[0], c[1], c[2])

        /** [colour] with its alpha replaced: [alpha] 0..1. */
        fun withAlpha(colour: Int, alpha: Float): Int =
            (colour and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255 + 0.5f).toInt() shl 24)
    }
}
