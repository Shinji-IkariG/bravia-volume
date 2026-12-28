package org.braviavolume;

import org.junit.Test;
import static org.junit.Assert.*;
import static org.braviavolume.VolumePolicy.*;
import static org.braviavolume.VolumePolicy.Request.Kind;

public final class VolumePolicyTest {
    private static final String AUDIO = "audio_system";
    private static final String TV = "tv_speakers";

    @Test public void opticalMayUseSpeakerIndex() {
        assertEquals(Route.SYSTEM, route(SPEAKER, AUDIO));
        assertEquals(Route.SYSTEM, route(SPDIF, null));
        assertEquals(Route.SYSTEM, route(SPDIF | SPEAKER, AUDIO));
    }

    @Test public void requireSonyPreferenceForAmbiguousSpeaker() {
        assertEquals(Route.INTERNAL, route(SPEAKER, TV));
        assertEquals(Route.UNKNOWN, route(SPEAKER, null));
        assertEquals(Route.UNKNOWN, route(SPEAKER, "unrecognized"));
        assertEquals(Route.UNKNOWN, route(0, AUDIO));
        assertEquals(Route.UNKNOWN, route(-1, AUDIO));
    }

    @Test public void otherDevicesCannotInheritSpeakerGain() {
        for (int other : new int[]{4, 8, 0x400, 0x4000, 0x40000, 0x4000000, 0x40000000}) {
            assertEquals(Route.OTHER, route(other, AUDIO));
            assertEquals(Route.OTHER, route(other | SPEAKER, AUDIO));
        }
    }

    @Test public void a2dpAndMixedRoutesBlockPcm() {
        for (int bt : new int[]{0x80, 0x100, 0x200}) {
            assertEquals(Route.BLUETOOTH, route(bt, TV));
            assertEquals(Route.BLUETOOTH, route(bt | SPEAKER, AUDIO));
            assertEquals(Route.BLUETOOTH, route(bt | SPDIF, AUDIO));
        }
    }

    @Test public void coldBootWithBluetoothThenSwitchBack() {
        assertFalse(canWrite(route(0x80, AUDIO), true, false, 66));
        assertEquals(PAUSE, change(false, true, 66, 65, 65, 64));
        assertEquals(RESTORE, change(true, true, 66, 0, 0, 64));
        assertTrue(canWrite(route(SPEAKER, AUDIO), true, false, 64));
    }

    @Test public void standbyOrMuteNeverOverridesMemory() {
        for (Route device : Route.values()) {
            for (int gain : new int[]{0, 1, 64, 100}) {
                assertFalse(canWrite(device, false, false, gain));
                assertFalse(canWrite(device, true, true, gain));
                assertEquals(device == Route.SYSTEM, canWrite(device, true, false, gain));
            }
        }
        assertEquals(PAUSE, change(false, false, 1, 0, 0, 1));
    }

    @Test public void deliberateZeroAndRepeatedZero() {
        assertEquals(0, change(true, false, 1, 0, 0, 1));
        assertEquals(0, change(true, true, 1, 0, 0, 1));
        assertEquals(IGNORE, change(true, false, 0, 0, 0, 0));
        assertEquals(1, change(true, false, 0, 1, 1, 0));
    }

    @Test public void unrelatedZeroOrStartupJumpTriggersRestore() {
        assertEquals(RESTORE, change(true, false, 75, 0, 0, 75));
        assertEquals(RESTORE, change(true, true, 0, 0, 0, 75));
        assertEquals(RESTORE, change(true, true, 0, 79, 79, 75));
        assertEquals(RESTORE, change(true, true, 80, 67, 67, 75));
    }

    @Test public void userStepDuringWakeHasPriority() {
        assertEquals(8, change(true, true, 7, 8, 8, 63));
        assertEquals(90, change(true, true, 91, 90, 90, 42));
    }

    @Test public void staleBroadcastFollowsLiveLevelOnlyOnStableNonzeroRoute() {
        for (int i = 100; i > 65; i--)
            assertEquals(64, change(true, false, i, i - 1, 64, 100));
        assertEquals(IGNORE, change(true, false, 3, 2, 0, 100));
        assertEquals(IGNORE, change(true, true, 3, 2, 1, 100));
        assertEquals(IGNORE, change(true, false, 3, -1, 1, 100));
        assertEquals(64, change(true, false, 65, 64, 64, 100));
        assertEquals(100, change(true, false, 99, 100, 100, 64));
    }

    @Test public void resumeDoesNotIncreaseWithoutConfirmation() {
        assertTrue(resumeWithoutIncrease(64, 64));
        assertTrue(resumeWithoutIncrease(45, 64));
        assertTrue(resumeWithoutIncrease(0, 64));
        assertFalse(resumeWithoutIncrease(65, 64));
        assertFalse(resumeWithoutIncrease(-1, 64));
        assertFalse(resumeWithoutIncrease(64, -1));
    }

    @Test public void separateSwitchesAndInvalidCalibration() {
        for (int level : new int[]{-1, 101, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertFalse(shouldStart(false, true, level));
            assertTrue(shouldStart(true, false, level));
            assertEquals(IGNORE, change(true, false, 75, level, level, 75));
        }
        assertFalse(shouldStart(false, false, 64));
        assertTrue(shouldStart(true, true, 64));
        assertTrue(shouldStart(false, true, 0));
        assertTrue(shouldStart(true, false, 100));
    }

    @Test public void cancellationBlocksOldAndRepeatedValues() {
        Request first = new Request(Kind.FOLLOW, 50, 50, 90);
        Request second = new Request(Kind.CALIBRATE, 42, 50, 90);
        Request third = new Request(Kind.FOLLOW, 50, 50, 90);
        assertFalse(first.eligible(second, 50, true, 10));
        assertFalse(first.eligible(third, 50, true, 10));
        assertFalse(second.eligible(null, 50, true, 10));
        assertTrue(third.eligible(third, 50, true, 10));
    }

    @Test public void retryCannotFollowAnotherRouteOrNewVolume() {
        for (Kind kind : Kind.values()) {
            Request task = new Request(kind, 50, 52, 100);
            assertTrue(task.retry(task, 52, true, 10));
            assertFalse(task.retry(task, 52, false, 10));
            assertFalse(task.retry(task, 53, true, 10));
            assertFalse(task.retry(null, 52, true, 10));
            assertFalse(task.retry(task, 52, true, 100));
            task.attempts = 4;
            assertFalse(task.retry(task, 52, true, 10));
        }
    }

    @Test public void onlyIntentionalSetZeroCanCommitWhileMuted() {
        Request zero = new Request(Kind.CALIBRATE, 0, 59, 100);
        assertTrue(confirmed(zero, Route.SYSTEM, true, true, 0, true));
        assertFalse(confirmed(zero, Route.SYSTEM, true, true, 0, false));
        assertFalse(confirmed(zero, Route.SYSTEM, false, true, 0, true));
        assertFalse(confirmed(zero, Route.BLUETOOTH, true, true, 0, true));
        assertFalse(confirmed(new Request(Kind.FOLLOW, 0, 0, 100),
                Route.SYSTEM, true, true, 0, false));
        assertFalse(confirmed(new Request(Kind.CALIBRATE, 50, 40, 100),
                Route.SYSTEM, true, true, 0, true));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectInvalidTarget() { new Request(Kind.CALIBRATE, 101, 42, 100); }

    @Test(expected = IllegalArgumentException.class)
    public void rejectMissingInitialIndex() { new Request(Kind.FOLLOW, 0, -1, 100); }
}
