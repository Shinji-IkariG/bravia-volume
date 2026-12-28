package org.braviavolume;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.braviavolume.VolumePolicy.Request;
import static org.braviavolume.VolumePolicy.Request.Kind;
import static org.braviavolume.PcmWriter.*;

/** Model a slow TV using virtual time. No sleeping, Android services or real audio. */
public final class PcmWriterTest {
    private final ArrayDeque<Runnable> workers = new ArrayDeque<>();
    private final ArrayDeque<Runnable> callbacks = new ArrayDeque<>();
    private final List<Integer> writes = new ArrayList<>();
    private final List<Long> writeTimes = new ArrayList<>();
    private long now;
    private int current = 50;
    private int result;
    private boolean accepted;
    private boolean available = true;
    private boolean routeValid = true;
    private boolean succeeds = true;
    private Runnable duringCheck = () -> {};
    private Runnable duringWrite = () -> {};
    private final PcmWriter writer = new PcmWriter(workers::add, callbacks::add, () -> now,
            new Output() {
                public boolean available(Request task) {
                    duringCheck.run();
                    return available;
                }
                public int current() { return current; }
                public boolean stillRouted(Request task) { return routeValid; }
                public boolean write(int value) {
                    writeTimes.add(now);
                    writes.add(value);
                    duringWrite.run();
                    return succeeds;
                }
            }, this::complete);

    private void complete(Request task, int value, boolean valid) {
        accepted = valid;
        result = value;
        if (!valid || task.kind != Kind.FOLLOW || value == BLOCKED) return;
        switch (afterFollow(task, writer.latest(), value, current)) {
            case FINISHED: writer.cancel(); break;
            case SEND_PENDING: writer.send(); break;
            case RESAMPLE:
                if (current > 0) follow(current);
                else writer.cancel();
                break;
            default: break;
        }
    }

    private void follow(int value) {
        current = value;
        writer.offer(new Request(Kind.FOLLOW, value, value, now + 12_000));
        writer.send();
        assertTrue("more than one queued write", workers.size() <= 1);
    }

    private void step() {
        assertEquals(1, workers.size());
        workers.removeFirst().run();
        assertEquals(1, callbacks.size());
        callbacks.removeFirst().run();
    }

    private void drain() {
        int count = 0;
        while (!workers.isEmpty()) {
            assertTrue("stuck replaying old samples", ++count < 100);
            step();
        }
    }

    private int from, to, cadence, steps;

    private void advance(int elapsed) {
        long end = now + elapsed;
        int direction = Integer.signum(to - from);
        while (steps < Math.abs(to - from) && (steps + 1L) * cadence <= end) {
            now = ++steps * (long) cadence;
            int live = from + direction * steps;
            // All but the final broadcast arrive one step late.
            int announced = live == to ? live : live - direction;
            int target = VolumePolicy.change(true, false, announced - direction,
                    announced, live, from);
            if (target >= 0) follow(target);
        }
        now = end;
    }

    private void hold(int first, int last, int interval) {
        from = first;
        to = last;
        cadence = interval;
        duringCheck = () -> advance(90);
        duringWrite = () -> advance(110);
        advance(interval);
        drain();
        long release = (long) Math.abs(last - first) * interval;
        assertEquals(Math.abs(last - first), steps);
        assertTrue("no actual output while the key was held", writeTimes.size() >= release / 250);
        long previous = 0;
        int prior = first;
        for (int i = 0; i < writes.size(); i++) {
            assertTrue("stalled until release", writeTimes.get(i) - previous <= 250);
            assertTrue((writes.get(i) - prior) * Integer.signum(last - first) > 0);
            previous = writeTimes.get(i);
            prior = writes.get(i);
        }
        assertEquals(last, prior);
        assertTrue("long queue after release", now - release <= 400);
        assertNull(writer.latest());
    }

    @Test public void downToZeroWhileVendorIsSlowerThanKeys() { hold(63, 0, 66); }
    @Test public void upToMaximumWithLateBroadcasts() { hold(10, 100, 48); }

    @Test public void singleStepNeedsNoFurtherSignal() {
        follow(49);
        step();
        assertEquals(Arrays.asList(49), writes);
        assertNull(writer.latest());
        assertEquals(0, (long) writeTimes.get(0));
    }

    @Test public void holdChangesDirectionWithoutReplayingBacklog() {
        follow(48);
        duringCheck = () -> { follow(47); follow(46); };
        duringWrite = () -> { follow(45); follow(46); follow(47); follow(48); };
        step();
        duringCheck = duringWrite = () -> {};
        step();
        assertEquals(Arrays.asList(46, 48), writes);
        assertNull(writer.latest());
    }

    @Test public void changedDuringWriteWithDroppedFinalNotification() {
        follow(39);
        duringWrite = () -> current = 40;
        drain();
        assertEquals(Arrays.asList(39, 40), writes);
    }

    @Test public void sameLevelAfterReversalDoesNotReplayIntermediateSteps() {
        follow(47);
        duringWrite = () -> { follow(45); follow(46); follow(47); };
        drain();
        assertEquals(Arrays.asList(47), writes);
    }

    @Test public void outputSwitchDuringSlowCheckCannotCopyBluetoothLevel() {
        follow(56);
        duringCheck = () -> { current = 79; routeValid = false; };
        step();
        assertTrue(writes.isEmpty());
        assertEquals(BLOCKED, result);
    }

    @Test public void cancelDuringRouteCheckRejectsSubmission() {
        follow(30);
        duringCheck = writer::cancel;
        step();
        assertTrue(writes.isEmpty());
        assertFalse(accepted);
        assertEquals(CANCELLED, result);
    }

    @Test public void suspendDuringWriteRejectsLateCompletionAndDiscardsPending() {
        follow(18);
        duringWrite = () -> { follow(17); writer.cancel(); };
        step();
        assertEquals(Arrays.asList(18), writes);
        assertFalse(accepted);
        assertTrue(workers.isEmpty());
        assertNull(writer.latest());
    }

    @Test public void delayedMuteCannotPersistZero() {
        follow(43);
        duringCheck = () -> current = 0;
        step();
        assertTrue(writes.isEmpty());
        assertEquals(MOVED, result);
    }

    @Test public void calibrationSupersedesPendingFollowEvenWithSameIndex() {
        follow(48);
        duringCheck = () -> writer.offer(new Request(Kind.CALIBRATE, 39, 48, 100));
        step();
        assertFalse(accepted);
        assertTrue(writes.isEmpty());
        duringCheck = () -> {};
        writer.send();
        step();
        assertEquals(Arrays.asList(39), writes);
        assertTrue(accepted);
    }

    @Test public void restoreAndCalibrationCannotOverrideInterveningKey() {
        for (Kind kind : new Kind[]{Kind.CALIBRATE, Kind.RESTORE}) {
            current = 40;
            writer.offer(new Request(kind, 60, 40, 100));
            writer.send();
            duringCheck = () -> current = 41;
            step();
            assertTrue(writes.isEmpty());
            assertEquals(MOVED, result);
        }
    }

    @Test public void pendingKeyWinsAfterFailedSetter() {
        succeeds = false;
        follow(37);
        duringWrite = () -> follow(36);
        step();
        assertEquals(FAILED, result);
        succeeds = true;
        duringWrite = () -> {};
        step();
        assertEquals(Arrays.asList(37, 36), writes);
        assertNull(writer.latest());
    }

    @Test public void unavailableOutputPreventsWrite() {
        available = false;
        follow(42);
        step();
        assertEquals(BLOCKED, result);
        assertTrue(writes.isEmpty());
    }

    @Test public void expiredCheckIsNeverWritten() {
        follow(20);
        duringCheck = () -> now += 12_001;
        step();
        assertTrue(writes.isEmpty());
        assertEquals(CANCELLED, result);
    }
}
