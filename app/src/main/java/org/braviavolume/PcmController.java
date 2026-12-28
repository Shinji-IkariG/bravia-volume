package org.braviavolume;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static org.braviavolume.VolumePolicy.Request;
import static org.braviavolume.VolumePolicy.Request.Kind;

/**
 * Owns the entire PCM path. Events and commits run on the main looper. Binder
 * writes are serial even across service replacement. Only the newest request
 * may update the native index or saved value after a slow system call.
 */
final class PcmController implements AutoCloseable {
    enum State { OFF, WAITING, PAUSED, READY, WRITING, DENIED, UNSUPPORTED, FAILED }

    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor();
    private static final int SETTLE_MS = 600;
    private static final int TIMEOUT_MS = 12_000;

    private final Context context;
    private final Options options;
    private final AudioRoute route;
    private final PcmBackend backend;
    private final Consumer<State> report;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable prepare = this::prepare;
    private final Runnable restore = this::restore;
    private final Runnable timeout = this::timeout;
    private final Runnable reconcile = this::reconcileCurrent;
    private final Runnable send = this::send;
    private volatile Request latest;
    private volatile boolean closed;
    private boolean observerRegistered, busy;
    private boolean waiting = true;
    private long calibrationGeneration;
    private Request timedOut;
    private int connectionAttempts, settleAttempts;
    private Consumer<Boolean> reply;
    private int ownIndex = -1;
    private long ownUntil;

    PcmController(Context context, Options options, Consumer<State> report) {
        this.context = context.getApplicationContext();
        this.options = options;
        this.report = report;
        route = new AudioRoute(context);
        backend = new PcmBackend(context, this::connected, this::lost);
    }

    void start() {
        IntentFilter filter = new IntentFilter(AudioRoute.VOLUME);
        filter.addAction(AudioRoute.DEVICES);
        filter.addAction(AudioRoute.MUTE);
        filter.addAction(AudioRoute.OUTPUT_CHANGED);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        // Sony sends the settings notification from another process.
        // Only invalidate state here. Read the actual values from the TV.
        int receiverFlags = android.os.Build.VERSION.SDK_INT >= 33 ? Context.RECEIVER_EXPORTED : 0;
        context.registerReceiver(changes, filter, receiverFlags);
        try {
            context.getContentResolver().registerContentObserver(AudioRoute.SPEAKERS, true, observer);
            observerRegistered = true;
        } catch (RuntimeException unavailable) {
            // Recheck the setting on every write even without observer support.
        }
        prepare();
    }

    private void prepare() {
        main.removeCallbacks(prepare);
        if (closed) return;
        if (!PcmBackend.granted(context)) {
            unsupported(State.DENIED);
            return;
        }
        if (backend.state().startsWith("unsupported-") || "permission-denied".equals(backend.state())) {
            unsupported(State.UNSUPPORTED);
            return;
        }
        if (route.range() && PcmBackend.supported(context)) {
            if (backend.connected()) {
                connected();
                return;
            }
            backend.bind();
        }
        // Both the audio service and the vendor package can lag direct boot.
        if (++connectionAttempts > 20) {
            unsupported(State.UNSUPPORTED);
            return;
        }
        report.accept(State.WAITING);
        main.postDelayed(prepare, connectionAttempts < 10 ? 1_000 : 5_000);
    }

    private void unsupported(State state) {
        cancel();
        report.accept(state);
    }

    private void connected() {
        if (closed) return;
        connectionAttempts = 0;
        main.removeCallbacks(prepare);
        if (latest != null) send();
        else if (options.optical()) settle();
    }

    private void lost() {
        if (closed) return;
        cancel();
        waiting = true;
        report.accept(State.WAITING);
        main.removeCallbacks(prepare);
        main.postDelayed(prepare, 1_000);
    }

    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean self) { if (!closed) settle(); }
    };

    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context ignored, Intent event) {
            if (closed) return;
            String action = event.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action) || Intent.ACTION_SCREEN_ON.equals(action)
                    || AudioRoute.OUTPUT_CHANGED.equals(action)) {
                if (AudioRoute.OUTPUT_CHANGED.equals(action)
                        && !"speakers".equals(event.getStringExtra(
                        "com.sony.dtv.audiooutput.intent.extra.KEY"))) return;
                settle();
                if (!backend.connected() && route.awake()) {
                    connectionAttempts = 0;
                    prepare();
                }
                return;
            }
            if (event.getIntExtra(AudioRoute.STREAM, -1) != AudioRoute.MUSIC) return;
            if (AudioRoute.VOLUME.equals(action)) changed(event);
            else settle();
        }
    };

    private void changed(Intent event) {
        int announced = event.getIntExtra(AudioRoute.VALUE, -1);
        int previous = event.getIntExtra(AudioRoute.PREVIOUS, -1);
        int current = route.current();
        if (announced != current) return; // A newer remote event has already won.
        if (current == ownIndex && SystemClock.elapsedRealtime() < ownUntil) {
            ownIndex = -1;
            return;
        }
        ownIndex = -1;
        if (latest != null && latest.kind == Kind.FOLLOW && current == latest.target) return;
        if (current == previous && latest != null && current == latest.initial) return;
        int target = VolumePolicy.change(route.available(), waiting, previous, announced,
                current, options.saved());
        if (target == VolumePolicy.IGNORE) return;
        if (target < 0) {
            settle();
            return;
        }
        if (reply != null) cancel();
        if (options.optical()) request(Kind.FOLLOW, target, current);
    }

    private void settle() {
        cancel();
        waiting = true;
        settleAttempts = 0;
        ownIndex = -1;
        if (!options.optical() || closed) return;
        report.accept(State.PAUSED);
        if (route.awake()) main.postDelayed(restore, SETTLE_MS);
    }

    private void restore() {
        if (closed || !waiting || !options.optical()) return;
        if (!backend.connected()) return;
        if (!route.available()) {
            if (route.awake()) {
                boolean unknown = !route.range() || route.route() == VolumePolicy.Route.UNKNOWN;
                if (++settleAttempts < (unknown ? 25 : 8))
                    main.postDelayed(restore, settleAttempts < 8 ? 1_000 : 5_000);
            }
            return;
        }
        request(Kind.RESTORE, options.saved(), route.current());
    }

    boolean calibrating() { return reply != null && options.generation() == calibrationGeneration; }

    void calibrate(int target, Consumer<Boolean> callback) {
        if (closed || reply != null || !VolumePolicy.valid(target) || !route.available()
                || !PcmBackend.granted(context) || !PcmBackend.supported(context)) {
            callback.accept(false);
            return;
        }
        calibrationGeneration = options.generation();
        reply = callback;
        request(Kind.CALIBRATE, target, route.current());
        if (!backend.connected()) {
            connectionAttempts = 0;
            prepare();
        }
    }

    private void request(Kind kind, int target, int current) {
        if (closed || !VolumePolicy.valid(current) || !VolumePolicy.valid(target)) {
            cancel();
            return;
        }
        waiting = kind == Kind.RESTORE;
        timedOut = null;
        main.removeCallbacks(restore);
        main.removeCallbacks(reconcile);
        main.removeCallbacks(send);
        main.removeCallbacks(timeout);
        latest = new Request(kind, target, current, SystemClock.elapsedRealtime() + TIMEOUT_MS);
        main.postDelayed(timeout, TIMEOUT_MS);
        report.accept(State.WRITING);
        send();
    }

    private boolean eligible(Request request) {
        if (closed || request != latest || !backend.connected()
                || (request.kind == Kind.CALIBRATE
                    ? calibrationGeneration != options.generation() : !options.optical())) return false;
        boolean available = route.available() && PcmBackend.granted(context);
        return request.eligible(latest, route.current(), available, SystemClock.elapsedRealtime());
    }

    private void send() {
        main.removeCallbacks(send);
        Request request = latest;
        if (closed || request == null || busy || !backend.connected()) return;
        busy = true;
        request.attempts++;
        WRITER.execute(() -> {
            boolean ok = false;
            try {
                if (eligible(request)) ok = backend.write(request.target);
            } catch (Exception | LinkageError failed) {
                // A failed transaction is never a successful calibration.
            }
            final boolean result = ok;
            main.post(() -> complete(request, result));
        });
    }

    private void complete(Request request, boolean written) {
        busy = false;
        if (closed) return;
        if (request != latest) {
            // The previous transaction may have physically completed. Always
            // submit the newest value even if it equals our previous memory.
            if (written && timedOut == request && latest == null) repair(request);
            else send();
            return;
        }
        if (!eligible(request)) {
            if (!route.available()) settle();
            else if (options.optical() && route.current() != request.initial) {
                // Let an already queued volume broadcast choose the new target.
                if (waiting) {
                    settle();
                } else {
                    cancel();
                    main.removeCallbacks(reconcile);
                    main.postDelayed(reconcile, 140);
                }
            } else timeout();
            return;
        }
        if (!written) {
            if (request.retry(latest, route.current(), route.available(), SystemClock.elapsedRealtime())) {
                main.postDelayed(send, 250L << (request.attempts - 1));
            } else timeout();
            return;
        }

        // A calibration or restore changes the native bar only after Sony
        // accepts the PCM value. Never roll back an intervening remote key.
        boolean changedNative = request.kind != Kind.FOLLOW && request.target != request.initial;
        if (changedNative) {
            ownIndex = request.target;
            ownUntil = SystemClock.elapsedRealtime() + 2_000;
            if (route.current() != request.initial || !route.setNative(request.target)) {
                ownIndex = -1;
                timeout();
                repair(request);
                return;
            }
        }
        if (!VolumePolicy.confirmed(request, route.route(), route.awake(), route.muted(),
                route.current(), changedNative)) {
            settle();
            return;
        }
        waiting = false;
        options.remember(request.target, request.kind == Kind.CALIBRATE);
        if (BuildConfig.DEBUG) android.util.Log.d("VolumeTest", request.kind + "=" + request.target);
        latest = null;
        main.removeCallbacks(timeout);
        report.accept(State.READY);
        finish(true);
    }

    private void reconcileCurrent() {
        if (closed || waiting || latest != null || !options.optical()) return;
        if (!route.available() || route.current() == 0) {
            settle();
            return;
        }
        int value = route.current();
        request(Kind.FOLLOW, value, value);
    }

    private void repair(Request stale) {
        timedOut = null;
        if (!closed && latest == null && options.optical() && route.available()
                && route.current() == stale.initial && stale.kind != Kind.FOLLOW) {
            request(Kind.FOLLOW, stale.initial, stale.initial);
        }
    }

    private void timeout() {
        if (latest == null || closed) return;
        Request expired = latest;
        cancel();
        timedOut = expired;
        report.accept(State.FAILED);
    }

    private void finish(boolean ok) {
        Consumer<Boolean> callback = reply;
        reply = null;
        if (callback != null) callback.accept(ok);
    }

    private void cancel() {
        timedOut = null;
        latest = null;
        main.removeCallbacks(send);
        main.removeCallbacks(timeout);
        main.removeCallbacks(restore);
        main.removeCallbacks(reconcile);
        finish(false);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        cancel();
        main.removeCallbacksAndMessages(null);
        context.unregisterReceiver(changes);
        if (observerRegistered) context.getContentResolver().unregisterContentObserver(observer);
        backend.close();
        report.accept(State.OFF);
    }
}
