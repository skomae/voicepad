package com.voicepad.app.glasses.basis

/**
 * What the wearer did on a TouchBar — or with their head, since the firmware
 * mixes gesture and posture events into the same `0xF5` stream.
 *
 * What actually reaches VoicePad depends on the surface the text was rendered
 * with: for the `0x71` text surface conversation pages use the firmware
 * swallows single taps and only forwards double taps, triple taps and holds,
 * while `0x5x` surfaces forward single taps as well (see [G1.touches]).
 */
enum class TouchKind {
    /** One tap: VoicePad reads it as "brightness down" (left) or "up" (right). */
    SINGLE,

    /** Two taps (`F5 00`). */
    DOUBLE,

    /** Head raised (`F5 02`) — a posture event, not a tap. */
    TILT_UP,

    /** Head back to centre (`F5 03`). */
    TILT_DOWN,

    /** Three taps (0x04 / 0x05): the glasses' silent-mode toggle. */
    TRIPLE,

    /** A long press (`F5 17`): the Even AI entry point. */
    HOLD,

    /** The release after a long press (`F5 18`). */
    HOLD_RELEASE,
}

/** Which arm's bar was touched. */
enum class Arm { LEFT, RIGHT }

data class G1Touch(val arm: Arm, val kind: TouchKind)
