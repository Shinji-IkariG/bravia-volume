package org.braviavolume;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Exercise scheduling without a live Binder, a Bluetooth device, or an Android looper. */
public final class BluetoothControllerTest {
    private final BluetoothController.Schedule schedule = new BluetoothController.Schedule();

    private void verifyBurst(boolean submitted, boolean connected) {
        long elapsed = 0;
        for (long expected : new long[] {35, 100, 300, 750, 2500, 6000, 12000}) {
            elapsed += schedule.next(submitted, connected);
            assertEquals(expected, elapsed);
        }
    }

    @Test public void bootBurstDoesNotLeaveAnIdleTimer() {
        verifyBurst(true, false);
        assertEquals(0, schedule.next(true, false));
    }

    @Test public void connectedMaintenanceStopsAfterDisconnection() {
        verifyBurst(true, true);
        assertEquals(60_000, schedule.next(true, true));
        assertEquals(60_000, schedule.next(true, true));
        assertEquals(0, schedule.next(true, false));
    }

    @Test public void transientFailureBacksOffAndSuccessResetsRetry() {
        verifyBurst(false, true);
        for (long expected : new long[] {500, 1000, 2000, 4000, 8000, 16000, 32000, 60000, 60000}) {
            assertEquals(expected, schedule.next(false, true));
        }
        assertEquals(60_000, schedule.next(true, true));
        assertEquals(500, schedule.next(false, true));
    }

    @Test public void connectionRestartsTheBurstEvenDuringBackoff() {
        verifyBurst(false, false);
        assertEquals(500, schedule.next(false, false));
        assertEquals(1000, schedule.next(false, false));
        schedule.reset();
        verifyBurst(true, true);
        assertEquals(500, schedule.next(false, true));
    }

    @Test public void wakeRestartsInterruptedBurst() {
        assertEquals(35, schedule.next(true, false));
        assertEquals(65, schedule.next(true, false));
        schedule.reset();
        verifyBurst(true, false);
        assertEquals(0, schedule.next(true, false));
    }
}
