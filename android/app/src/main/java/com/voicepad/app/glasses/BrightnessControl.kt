package com.voicepad.app.glasses

import com.voicepad.app.glasses.basis.Arm
import com.voicepad.app.glasses.basis.G1Touch
import com.voicepad.app.glasses.basis.TouchKind

/**
 * Temple-tap brightness control: a right-arm single tap raises the display
 * brightness, a left-arm single tap lowers it.
 *
 * Pure arithmetic on top of the protocol's level range (0..42, the 0x01
 * command's level byte) so it is unit-tested ([BrightnessControlTest]) with no
 * glasses anywhere near it.
 */
object BrightnessControl {

    /** Dimmest the firmware accepts. */
    const val MIN_LEVEL = 0

    /** Brightest the firmware accepts (the 0x01 command's level byte, 0..42). */
    const val MAX_LEVEL = 42

    /** Levels per tap: ~9 steps across the range, brisk but not jumpy. */
    const val STEP = 4

    /** Where a tap starts from when the tracked level is unknown (mid-range). */
    const val DEFAULT_LEVEL = 21

    /**
     * The direction a touch moves the brightness: +1 up, −1 down — or null
     * when the touch is not a brightness gesture (the wrong arm is impossible,
     * but double taps, tilts and holds all pass through here too).
     */
    fun directionFor(touch: G1Touch): Int? = when {
        touch.kind != TouchKind.SINGLE -> null
        touch.arm == Arm.RIGHT -> 1
        touch.arm == Arm.LEFT -> -1
        else -> null
    }

    /**
     * The level [direction] leads to from [current]: unknown levels start at
     * [DEFAULT_LEVEL], the result is clamped to [MIN_LEVEL]..[MAX_LEVEL].
     */
    fun nextLevel(current: Int?, direction: Int): Int =
        ((current ?: DEFAULT_LEVEL) + direction * STEP).coerceIn(MIN_LEVEL, MAX_LEVEL)
}
