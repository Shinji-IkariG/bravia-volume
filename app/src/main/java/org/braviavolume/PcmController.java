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
    private final Runnable send = this::send;
    private final PcmWriter writer;
    private volatile boolean closed;
    private boolean observerRegistered;
    private boolean waiting = true;
    private volatile long calibrationGeneration;
    private Request timedOut;
    private int connectionAttempts, settleAttempts, restoreFailures;
    private Consumer<Boolean> reply;
    private int ownIndex = -1;
    private long ownUntil;

    PcmController(Context context, Options options, Consumer<State> report) {
        this.context = context.getApplicationContext();
        this.options = options;
        this.report = report;
        route = new AudioRoute(context);
        backend = new PcmBackend(context, this::connected, this::lost);
        writer = new PcmWriter(WRITER, main::post, SystemClock::elapsedRealtime,
                new PcmWriter.Output() {
                    @Override public boolean available(Request request) {
                        return !closed && backend.connected() && route.available()
                                && PcmBackend.granted(context) && enabled(request);
                    }

                    @Override public int current() { return route.current(); }

                    @Override public boolean stillRouted(Request request) {
                        return !closed && enabled(request) && backend.connected() && route.candidate();
                    }

                    @Override public boolean write(int value) throws Exception {
                        if (BuildConfig.DEBUG) android.util.Log.d("VolumeTest", "PCM submit " + value);
                        return backend.write(value);
                    }
                }, this::complete);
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
        if (writer.latest() != null) send();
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
        Request latest = writer.latest();
        if (current == ownIndex && SystemClock.elapsedRealtime() < ownUntil) {
            ownIndex = -1;
            return;
        }
        ownIndex = -1;
        if (latest != null && latest.kind == Kind.FOLLOW && current == latest.target) return;
        int target = VolumePolicy.change(route.candidate(), waiting, previous, announced,
                current, options.saved());
        if (target == VolumePolicy.IGNORE) return;
        if (latest != null && latest.kind != Kind.FOLLOW && current == latest.initial && target >= 0) return;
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
        settleAttempts = restoreFailures = 0;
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
        main.removeCallbacks(send);
        main.removeCallbacks(timeout);
        writer.offer(new Request(kind, target, current, SystemClock.elapsedRealtime() + TIMEOUT_MS));
        main.postDelayed(timeout, TIMEOUT_MS);
        report.accept(State.WRITING);
        send();
    }

    private boolean enabled(Request request) {
        return request.kind == Kind.CALIBRATE
                ? calibrationGeneration == options.generation() : options.optical();
    }

    private void send() {
        main.removeCallbacks(send);
        if (!closed && backend.connected()) writer.send();
    }

    private void complete(Request request, int result, boolean sameOperation) {
        if (closed) return;
        Request latest = writer.latest();
        if (!sameOperation || latest == null) {
            if (result >= 0 && timedOut == request && latest == null) repair(request);
            else send();
            return;
        }
        if (!enabled(latest) || !backend.connected() || result == PcmWriter.BLOCKED
                || !route.candidate()) {
            settle();
            return;
        }

        if (request.kind == Kind.FOLLOW) {
            // The setter may have sampled a newer index than the notification.
            // Only successful writes advance memory. Never change the TV's
            // native volume here, including when it changes during a write.
            if (result >= 0) options.remember(result, false);
            int current = route.current();
            switch (PcmWriter.afterFollow(request, latest, result, current)) {
                case FINISHED: done(); break;
                case SEND_PENDING: send(); break;
                case RESAMPLE: followCurrent(current); break;
                case RETRY: retry(request); break;
                case EXPIRED: timeout(); break;
            }
            return;
        }

        if (result == PcmWriter.CANCELLED) {
            timeout();
            return;
        }
        if (result == PcmWriter.FAILED) {
            retry(request);
            return;
        }
        if (result == PcmWriter.MOVED || !request.eligible(latest, route.current(),
                route.available(), SystemClock.elapsedRealtime())) {
            if (waiting || !route.candidate()) settle();
            else {
                cancel();
                if (options.optical()) followCurrent(route.current());
            }
            return;
        }

        // A calibration or restore changes the native bar only after Sony
        // accepts the PCM value. Never roll back an intervening remote key.
        boolean changedNative = request.target != request.initial;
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
        done();
    }

    private void retry(Request request) {
        if (request.retry(writer.latest(), route.current(), route.candidate(), SystemClock.elapsedRealtime())) {
            main.postDelayed(send, 250L << (request.attempts - 1));
        } else timeout();
    }

    private void done() {
        writer.cancel();
        main.removeCallbacks(timeout);
        report.accept(State.READY);
        finish(true);
    }

    private void followCurrent(int current) {
        if (current == 0) {
            // Give the explicit 1 -> 0 broadcast a chance to arrive. A mute
            // or a route transition must never turn a transient zero into memory.
            settle();
        } else if (VolumePolicy.valid(current)) {
            request(Kind.FOLLOW, current, current);
        } else {
            settle();
        }
    }

    private void repair(Request stale) {
        timedOut = null;
        if (closed || writer.latest() != null || !options.optical() || !route.available()
                || route.current() != stale.initial || stale.kind == Kind.FOLLOW) return;
        if (stale.kind == Kind.RESTORE || stale.initial == 0) {
            // A failed wake-up must not turn a temporary zero into the saved gain.
            waiting = true;
            if (++restoreFailures <= 2) main.postDelayed(restore, SETTLE_MS);
        } else {
            followCurrent(stale.initial);
        }
    }

    private void timeout() {
        Request expired = writer.latest();
        if (expired == null || closed) return;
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
        writer.cancel();
        main.removeCallbacks(send);
        main.removeCallbacks(timeout);
        main.removeCallbacks(restore);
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
