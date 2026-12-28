package org.braviavolume;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Exercise scheduling without a live Binder, a Bluetooth device, or an Android looper. */
public final class BluetoothControllerTest {
    private final BluetoothController.Schedule schedule = new BluetoothController.Schedule();

    private void verifyBurst(boolean submitted) {
        long elapsed = 0;
        for (long expected : new long[] {35, 100, 300, 750, 2500, 6000, 12000}) {
            elapsed += schedule.next(submitted);
            assertEquals(expected, elapsed);
        }
    }

    @Test public void bootBurstDoesNotLeaveAnIdleTimer() {
        verifyBurst(true);
        assertEquals(0, schedule.next(true));
    }

    @Test public void successEndsWorkEvenWhileConnected() {
        verifyBurst(true);
        schedule.reset();
        verifyBurst(true);
        assertEquals(0, schedule.next(true));
    }

    @Test public void transientFailureBacksOffAndSuccessResetsRetry() {
        verifyBurst(false);
        for (long expected : new long[] {500, 1000, 2000, 4000, 8000, 16000, 32000, 60000, 60000}) {
            assertEquals(expected, schedule.next(false));
        }
        assertEquals(0, schedule.next(true));
        assertEquals(500, schedule.next(false));
    }

    @Test public void connectionRestartsTheBurstEvenDuringBackoff() {
        verifyBurst(false);
        assertEquals(500, schedule.next(false));
        assertEquals(1000, schedule.next(false));
        schedule.reset();
        verifyBurst(true);
        assertEquals(500, schedule.next(false));
    }

    @Test public void wakeRestartsInterruptedBurst() {
        assertEquals(35, schedule.next(true));
        assertEquals(65, schedule.next(true));
        schedule.reset();
        verifyBurst(true);
        assertEquals(0, schedule.next(true));
    }
}
