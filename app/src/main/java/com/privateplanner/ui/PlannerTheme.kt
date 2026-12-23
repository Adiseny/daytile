package com.privateplanner.ui

import com.privateplanner.domain.TimeSnapper
import kotlin.math.max

// Colours are ARGB ints throughout.
internal class PlannerPalette(
    // The minute of the day it is for.
    val Minute: Int,
    val Paper: Int,
    val Sheet: Int,
    val PrimaryText: Int,
    val MutedText: Int,
    val TimeText: Int,
    val HourLine: Int,
    val HalfHourLine: Int,
    val QuarterTick: Int,
    val AddButtonDisabled: Int,
    val Delete: Int,
    val Scrim: Int,
    val LightBackground: Boolean
)

private fun channel(value: Float): Int = (value.coerceAtLeast(0f).coerceAtMost(1f) * 255f + 0.5f).toInt()

internal fun withAlpha(colour: Int, alpha: Float): Int = (colour and 0x00FFFFFF) or (channel(alpha) shl 24)

// Source over the always-opaque paper, on the stored (gamma-encoded) values.
internal fun compositeOnPaper(foreground: Int, paper: Int): Int {
    val alpha = foreground ushr 24
    val inverse = 255 - alpha
    fun channel(shift: Int): Int =
        (((foreground ushr shift and 0xFF) * alpha + (paper ushr shift and 0xFF) * inverse + 127) / 255)
    return 0xFF000000.toInt() or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

// The way from one opaque colour to another.
internal fun mix(from: Int, to: Int, fraction: Float): Int = compositeOnPaper(withAlpha(to, fraction), from)

// The planner follows the clock, not the system theme: light through the day,
// dark at night, with slow ramps between hand-designed anchors and two
// deliberate steps at sunrise and dusk where the ink polarity flips (a ramp
// across a polarity flip would pass text and paper through unreadable greys).
// Ink sets are fixed per polarity so contrast cannot drift mid-ramp;
// PlannerPaletteContrastTest asserts the ratios for every minute of the day.

private const val HourLineBlend = 0.42f
private const val HalfHourLineBlend = 0.34f
private const val QuarterTickBlend = 0.26f

// One hand-designed anchor, its colours as RGB. minute = when it is fully reached. ramp = fade
// from the previous stop across the segment; otherwise the previous colours hold and the theme
// steps here in one minute. Polarity may only change on a step, never on a ramp.
private class DaylightStop(
    val minute: Int, val ramp: Boolean, val light: Boolean, val paper: Int, val sheet: Int, val lineInk: Int, val timeText: Int
)

private val DaylightStops = arrayOf(
    DaylightStop(0, false, false, 0x15120D, 0x221C15, 0x68543C, 0xC6BBA8),
    DaylightStop(5 * 60, false, false, 0x15120D, 0x221C15, 0x68543C, 0xC6BBA8),
    // First light: the night sky warms before sunrise.
    DaylightStop(6 * 60 + 45, true, false, 0x1C1710, 0x291F15, 0x735E3D, 0xCDBFA4),
    // Sunrise: polarity flips to warm morning light.
    DaylightStop(7 * 60, false, true, 0xF3E6D0, 0xFCF1DE, 0x685028, 0x4A3B24),
    DaylightStop(9 * 60 + 30, true, true, 0xF5EDDE, 0xFEF6E8, 0x59482A, 0x443A28),
    DaylightStop(13 * 60, true, true, 0xF6F2EC, 0xFFF9F1, 0x4E3E2D, 0x3F3932),
    DaylightStop(16 * 60 + 30, true, true, 0xF6EEDD, 0xFEF5E5, 0x5D4925, 0x463B26),
    // Golden hour: the warmest light of the day.
    DaylightStop(19 * 60 + 30, true, true, 0xF1E2C8, 0xFAEDD6, 0x694C20, 0x4B3B1F),
    // Dusk: polarity flips back to a warm dark evening.
    DaylightStop(20 * 60, false, false, 0x1F1810, 0x2D2214, 0x80633B, 0xD2C2A2),
    DaylightStop(22 * 60 + 30, true, false, 0x15120D, 0x221C15, 0x68543C, 0xC6BBA8)
)

// A to-do's tile: the text box's colour a little way towards the hour labels', so that by day
// it is a shade deeper than the box and by night a shade lighter, at every hour's own warmth.
internal fun todoTile(palette: PlannerPalette): Int =
    mix(palette.Sheet, palette.TimeText, if (palette.LightBackground) 0.063f else 0.1f)

// The palette changes at most once per step.
internal const val PaletteStepMinutes = 5

internal fun paletteStep(minuteOfDay: Int): Int = minuteOfDay - minuteOfDay % PaletteStepMinutes

internal fun paletteForMinute(minuteOfDay: Int): PlannerPalette {
    val minute = minuteOfDay.coerceAtLeast(0).coerceAtMost(TimeSnapper.MinutesPerDay - 1)
    val index = DaylightStops.indexOfLast { it.minute <= minute }
    val from = DaylightStops[index]
    val to = DaylightStops.getOrNull(index + 1)?.takeIf { it.ramp } ?: from
    val fraction = (minute - from.minute).toFloat() / max(to.minute - from.minute, 1)
    val light = from.light
    val paper = mix(from.paper, to.paper, fraction)
    val lineInk = mix(from.lineInk, to.lineInk, fraction)
    return PlannerPalette(
        Minute = minute,
        Paper = paper,
        Sheet = mix(from.sheet, to.sheet, fraction),
        PrimaryText = if (light) 0xFF1A1814.toInt() else 0xFFEFE7DA.toInt(),
        MutedText = if (light) 0xFF675E51.toInt() else 0xFF9C9384.toInt(),
        TimeText = mix(from.timeText, to.timeText, fraction),
        HourLine = mix(paper, lineInk, HourLineBlend),
        HalfHourLine = mix(paper, lineInk, HalfHourLineBlend),
        QuarterTick = mix(paper, lineInk, QuarterTickBlend),
        AddButtonDisabled = if (light) 0xFFE0D8CD.toInt() else 0xFF39322A.toInt(),
        Delete = if (light) 0xFF9B4F45.toInt() else 0xFFC9756A.toInt(),
        Scrim = if (light) 0x661A1814 else 0xAA0B0906.toInt(),
        LightBackground = light
    )
}
