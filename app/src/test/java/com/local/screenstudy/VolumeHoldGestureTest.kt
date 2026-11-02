package com.local.screenstudy

import com.local.screenstudy.shortcuts.VolumeHoldGesture
import com.local.screenstudy.shortcuts.VolumeHoldGesture.Down.*
import com.local.screenstudy.shortcuts.VolumeHoldGesture.Release.*
import org.junit.Assert.*
import org.junit.Test

class VolumeHoldGestureTest {
    private val first = VolumeHoldGesture.Press(1,10_000)
    @Test fun shortPressPreservesNativeDownAndHasNoShortcutAction() {
        val gesture = VolumeHoldGesture()
        assertFalse(gesture.down(first,false,true).consume)
        assertFalse(gesture.hold(first,10_999,true))
        assertEquals(SHORT_PRESS,gesture.up(first,10_999,true,false))
        assertFalse(gesture.hold(first,11_500,true))
    }
    @Test fun heldKeyAndRepeatsTriggerOnlyOnceUntilReleased() {
        val gesture = VolumeHoldGesture()
        assertEquals(WATCH,gesture.down(first,false,true))
        assertTrue(gesture.hold(first,11_000,true))
        repeat(8) {
            assertEquals(FILTER_REPEAT,gesture.down(first,true,true))
            assertFalse(gesture.hold(first,12_000+it.toLong(),true))
        }
        assertEquals(NO_ACTION,gesture.up(first,14_000,true,false))
        val next = first.copy(downTime=15_000)
        assertEquals(WATCH,gesture.down(next,false,true))
        assertTrue(gesture.hold(next,16_000,true))
    }
    @Test fun delayedTimerStillRecognizesLongPressOnReleaseWithoutDuplicate() {
        val gesture = VolumeHoldGesture()
        gesture.down(first,false,true)
        assertEquals(LONG_PRESS,gesture.up(first,11_000,true,false))
        assertFalse(gesture.hold(first,11_001,true))
    }
    @Test fun cancelledPressNeverRestartsAfterReenable() {
        val gesture = VolumeHoldGesture()
        gesture.down(first,false,true)
        gesture.cancel()
        assertEquals(FILTER_REPEAT,gesture.down(first,true,true))
        assertFalse(gesture.hold(first,12_000,true))
        assertEquals(NO_ACTION,gesture.up(first,12_100,true,false))
    }
    @Test fun lostEligibilityCannotBecomeAnActionWhenItReturns() {
        val gesture = VolumeHoldGesture()
        gesture.down(first,false,true)
        assertFalse(gesture.hold(first,11_000,false))
        assertFalse(gesture.hold(first,11_100,true))
        assertEquals(NO_ACTION,gesture.up(first,11_200,true,false))
    }
    @Test fun disabledAndOrphanedEventsPassThrough() {
        val gesture = VolumeHoldGesture()
        assertFalse(gesture.down(first,false,false).consume)
        assertFalse(gesture.down(first,true,true).consume)
        assertEquals(VolumeHoldGesture.Release.PASS,gesture.up(first,10_200,true,false))
        gesture.down(first,false,true)
        assertEquals(NO_ACTION,gesture.up(first,10_200,false,false))
    }
    @Test fun cancelledKeyUpNeverChangesVolumeOrStartsTask() {
        val gesture = VolumeHoldGesture()
        gesture.down(first,false,true)
        assertEquals(NO_ACTION,gesture.up(first,11_200,true,true))
    }
    @Test fun staleTimerAndOtherDeviceReleaseCannotFinishTheNewPress() {
        val gesture = VolumeHoldGesture()
        gesture.down(first,false,true)
        assertEquals(SHORT_PRESS,gesture.up(first,10_100,true,false))
        val next = first.copy(downTime=10_200)
        gesture.down(next,false,true)
        assertFalse(gesture.hold(first,12_000,true))
        assertEquals(VolumeHoldGesture.Release.PASS,gesture.up(next.copy(deviceId=2),12_000,true,false))
        assertEquals(VolumeHoldGesture.Release.PASS,gesture.up(first,12_000,true,false))
        assertTrue(gesture.hold(next,12_000,true))
        gesture.reset()
        assertFalse(gesture.hold(next,12_100,true))
    }
    @Test fun changedTimestampAndZeroRepeatCountCannotRearmHeldKey() {
        val gesture = VolumeHoldGesture()
        assertEquals(WATCH,gesture.down(first,false,true))
        assertTrue(gesture.hold(first,11_000,true))
        repeat(8) { index ->
            val repeated = first.copy(downTime=11_100+index*100L)
            assertEquals(FILTER_REPEAT,gesture.down(repeated,false,true))
            assertFalse(gesture.hold(repeated,13_000,true))
        }
        assertEquals(NO_ACTION,gesture.up(first.copy(downTime=12_000),13_000,true,false))
        val next=first.copy(downTime=14_000)
        assertEquals(WATCH,gesture.down(next,false,true))
        assertTrue(gesture.hold(next,15_000,true))
    }
    @Test fun cancelledHoldCannotRearmBeforeReleaseEvenWithFreshTimestamp() {
        val gesture = VolumeHoldGesture()
        gesture.down(first,false,true)
        gesture.cancel()
        val repeated=first.copy(downTime=10_500)
        assertEquals(FILTER_REPEAT,gesture.down(repeated,false,true))
        assertFalse(gesture.hold(repeated,12_000,true))
        assertEquals(NO_ACTION,gesture.up(repeated,12_000,true,false))
    }
    @Test fun anotherDeviceCannotReplaceAnUnreleasedPress() {
        val gesture = VolumeHoldGesture()
        gesture.down(first,false,true)
        val other=VolumeHoldGesture.Press(2,10_100)
        assertEquals(VolumeHoldGesture.Down.PASS,gesture.down(other,false,true))
        assertFalse(gesture.hold(other,11_500,true))
        assertEquals(VolumeHoldGesture.Release.PASS,gesture.up(other,11_500,true,false))
        assertTrue(gesture.hold(first,11_500,true))
    }
    @Test fun releaseWithUpdatedTimestampStillFinishesThePhysicalHoldOnce() {
        val gesture = VolumeHoldGesture()
        gesture.down(first,false,true)
        val released=first.copy(downTime=10_500)
        assertEquals(LONG_PRESS,gesture.up(released,11_200,true,false))
        assertFalse(gesture.hold(first,11_500,true))
        assertEquals(VolumeHoldGesture.Release.PASS,gesture.up(released,11_500,true,false))
    }
}
