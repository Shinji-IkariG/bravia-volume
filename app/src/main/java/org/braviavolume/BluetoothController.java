package org.braviavolume;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.RemoteException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Main-thread lifecycle. A successful one-way Binder submission is not a loudness readback. */
final class BluetoothController implements AutoCloseable {
    enum State { OFF, CHECKING, SUBMITTED, RETRYING, UNAVAILABLE }

    // Additional Sony/Android TV notification when switching between connected speakers.
    private static final String ACTIVE_DEVICE =
            "android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED";
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Consumer<State> listener;
    private final Schedule schedule = new Schedule();
    private State state = State.OFF;
    private int transaction;
    private boolean started, registered, watchingDevices;
    private volatile boolean closed;
    private volatile long generation;
    private final Runnable submit = this::submit;

    BluetoothController(Context context, Consumer<State> listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    void start() {
        if (started || closed) return;
        started = true;
        publish(State.CHECKING);
        if (closed) return;
        worker.execute(() -> {
            try {
                int resolved = AudioControl.resolveTransaction(context);
                main.post(() -> monitor(resolved));
            } catch (Exception | LinkageError error) {
                main.post(this::unavailable);
            }
        });
    }

    private void monitor(int resolved) {
        if (closed) return;
        transaction = resolved;
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(ACTIVE_DEVICE);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        try {
            int receiverFlags = android.os.Build.VERSION.SDK_INT >= 33 ? Context.RECEIVER_EXPORTED : 0;
            context.registerReceiver(events, filter, receiverFlags);
            registered = true;
        } catch (RuntimeException denied) {
            unavailable();
            return;
        }
        // A2DP may be announced before AVRCP negotiates its volume capability.
        // The audio device callback gives us a second signal near actual routing.
        try {
            context.getSystemService(AudioManager.class).registerAudioDeviceCallback(devices, main);
            watchingDevices = true;
        } catch (RuntimeException unsupported) {
            // The connection broadcast and bounded retry schedule still work.
        }
        // A connection may predate registration, or arrive much later than boot.
        restart();
    }

    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            if (!watchingDevices || closed) return;
            for (AudioDeviceInfo device : added) {
                if (device.isSink() && device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                    restart();
                    return;
                }
            }
        }
    };

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override public void onReceive(Context ignored, Intent intent) {
            if (!registered || closed) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action)) {
                restart();
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                cancel();
            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                int next = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                if (next == BluetoothAdapter.STATE_ON) restart();
                if (next == BluetoothAdapter.STATE_OFF) cancel();
            } else if (ACTIVE_DEVICE.equals(action)) {
                if (intent.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE) != null
                        && hasAudioDevice()) restart();
            } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                int next = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (next == BluetoothProfile.STATE_CONNECTED) restart();
                if (next == BluetoothProfile.STATE_DISCONNECTED && !hasAudioDevice()) cancel();
            }
        }
    };

    @SuppressWarnings("deprecation")
    private boolean hasAudioDevice() {
        try {
            AudioManager audio = context.getSystemService(AudioManager.class);
            return audio != null && audio.isBluetoothA2dpOn();
        } catch (RuntimeException unavailable) {
            // A device or permission query may fail during audio service restart.
            return false;
        }
    }

    private boolean awake() {
        PowerManager power = context.getSystemService(PowerManager.class);
        return power != null && power.isInteractive();
    }

    private void cancel() {
        generation++;
        main.removeCallbacks(submit);
    }

    private void restart() {
        cancel();
        schedule.reset();
        submit();
    }

    private void submit() {
        if (closed || !registered || !awake()) return;
        long ticket = generation;
        worker.execute(() -> {
            if (closed || ticket != generation) return;
            try {
                AudioControl.useSourceVolume(transaction, () -> !closed && ticket == generation);
                main.post(() -> complete(ticket, State.SUBMITTED));
            } catch (RemoteException transientFailure) {
                main.post(() -> complete(ticket, State.RETRYING));
            } catch (Exception | LinkageError unsupported) {
                main.post(() -> complete(ticket, State.UNAVAILABLE));
            }
        });
    }

    private void complete(long ticket, State result) {
        if (closed || ticket != generation) return;
        if (result == State.UNAVAILABLE) {
            unavailable();
            return;
        }
        publish(result);
        if (closed || ticket != generation || !awake()) return;
        long delay = schedule.next(result == State.SUBMITTED);
        if (delay > 0) main.postDelayed(submit, delay);
    }

    private void publish(State next) {
        if (state != next) {
            state = next;
            listener.accept(next);
        }
    }

    private void unregister() {
        if (watchingDevices) {
            watchingDevices = false;
            context.getSystemService(AudioManager.class).unregisterAudioDeviceCallback(devices);
        }
        if (registered) {
            registered = false;
            context.unregisterReceiver(events);
        }
    }

    private void unavailable() {
        if (closed) return;
        cancel();
        unregister();
        worker.shutdown();
        publish(State.UNAVAILABLE);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        cancel();
        unregister();
        worker.shutdownNow();
        publish(State.OFF);
    }

    /** Chain one task at a time, so a slow or restarting service never creates a backlog. */
    static final class Schedule {
        // Denser checks in the first 100 ms cover the short A2DP/AVRCP race.
        private static final long[] GAPS = {35, 65, 200, 450, 1750, 3500, 6000};
        private static final long MAX_RETRY = 60_000;
        private int step;
        private long retry = 500;

        void reset() {
            step = 0;
            retry = 500;
        }

        long next(boolean submitted) {
            if (step < GAPS.length) return GAPS[step++];
            if (!submitted) {
                long delay = retry;
                retry = Math.min(MAX_RETRY, retry * 2);
                return delay;
            }
            retry = 500;
            return 0; // The system retains this mode until it renegotiates the audio device.
        }
    }
}
