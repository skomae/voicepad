package com.voicepad.app.glasses

import com.voicepad.app.glasses.basis.Arm
import com.voicepad.app.glasses.basis.G1Touch
import com.voicepad.app.glasses.basis.TouchKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrightnessControlTest {

    private fun touch(arm: Arm, kind: TouchKind) = G1Touch(arm, kind)

    @Test
    fun singleTapsMoveOneStepPerArm() {
        assertEquals(1, BrightnessControl.directionFor(touch(Arm.RIGHT, TouchKind.SINGLE)))
        assertEquals(-1, BrightnessControl.directionFor(touch(Arm.LEFT, TouchKind.SINGLE)))
    }

    @Test
    fun everythingElseIsNotABrightnessGesture() {
        TouchKind.entries.filter { it != TouchKind.SINGLE }.forEach { kind ->
            Arm.entries.forEach { arm ->
                assertNull("$arm $kind", BrightnessControl.directionFor(touch(arm, kind)))
            }
        }
    }

    @Test
    fun nextLevelStepsUpAndDown() {
        assertEquals(25, BrightnessControl.nextLevel(21, direction = 1))
        assertEquals(17, BrightnessControl.nextLevel(21, direction = -1))
        // One step from the floor is exactly STEP.
        assertEquals(BrightnessControl.STEP, BrightnessControl.nextLevel(0, direction = 1))
    }

    @Test
    fun nextLevelClampsAtBothEnds() {
        assertEquals(BrightnessControl.MAX_LEVEL, BrightnessControl.nextLevel(40, direction = 1))
        assertEquals(BrightnessControl.MAX_LEVEL, BrightnessControl.nextLevel(42, direction = 1))
        assertEquals(BrightnessControl.MIN_LEVEL, BrightnessControl.nextLevel(2, direction = -1))
        assertEquals(BrightnessControl.MIN_LEVEL, BrightnessControl.nextLevel(0, direction = -1))
    }

    @Test
    fun unknownLevelStartsFromTheDefault() {
        assertEquals(
            BrightnessControl.DEFAULT_LEVEL + BrightnessControl.STEP,
            BrightnessControl.nextLevel(null, direction = 1),
        )
        assertEquals(
            BrightnessControl.DEFAULT_LEVEL - BrightnessControl.STEP,
            BrightnessControl.nextLevel(null, direction = -1),
        )
    }

    @Test
    fun defaultLevelIsInsideTheFirmwareRange() {
        // The fallback has to survive the 0x01 command's require(0..42).
        assertTrue(BrightnessControl.DEFAULT_LEVEL in BrightnessControl.MIN_LEVEL..BrightnessControl.MAX_LEVEL)
        assertEquals(42, BrightnessControl.MAX_LEVEL)
        assertEquals(0, BrightnessControl.MIN_LEVEL)
    }
}
