package org.braviavolume;

import java.util.concurrent.Executor;
import java.util.function.LongSupplier;

import static org.braviavolume.VolumePolicy.Request;
import static org.braviavolume.VolumePolicy.Request.Kind;

/**
 * One in-flight vendor call and one replaceable target. All scheduling and
 * completion callbacks run on the owner thread. Only I/O runs on the worker.
 *
 * A stream of volume changes is one operation. New samples must keep making
 * progress even if the volume changes faster than the route check or setter.
 * A route change, mute, calibration, or stop ends the operation instead.
 */
final class PcmWriter {
    static final int FAILED = -1;
    static final int BLOCKED = -2;
    static final int MOVED = -3;
    static final int CANCELLED = -4;

    enum Next { FINISHED, SEND_PENDING, RESAMPLE, RETRY, EXPIRED }

    // Reaching the live index completes the whole burst. Never replay an older
    // queued index after a faster change of direction or a delayed broadcast.
    static Next afterFollow(Request request, Request latest, int result, int current) {
        if (result >= 0 && result == current) return Next.FINISHED;
        if (latest != request) return Next.SEND_PENDING;
        if (result == CANCELLED) return Next.EXPIRED;
        if (result == FAILED && current == request.initial) return Next.RETRY;
        return Next.RESAMPLE;
    }

    interface Output {
        boolean available(Request request);
        int current();
        boolean stillRouted(Request request);
        boolean write(int value) throws Exception;
    }

    interface Listener {
        void complete(Request request, int result, boolean sameOperation);
    }

    private final Executor worker, owner;
    private final LongSupplier clock;
    private final Output output;
    private final Listener listener;
    private volatile long operation;
    private volatile Request latest;
    private boolean busy;

    PcmWriter(Executor worker, Executor owner, LongSupplier clock, Output output, Listener listener) {
        this.worker = worker;
        this.owner = owner;
        this.clock = clock;
        this.output = output;
        this.listener = listener;
    }

    Request latest() { return latest; }

    void offer(Request request) {
        if (latest == null || request.kind != Kind.FOLLOW || latest.kind != Kind.FOLLOW)
            operation++;
        latest = request;
    }

    void cancel() {
        operation++;
        latest = null;
    }

    void send() {
        Request request = latest;
        if (request == null || busy) return;
        busy = true;
        request.attempts++;
        long token = operation;
        worker.execute(() -> {
            int result = perform(request, token);
            owner.execute(() -> {
                busy = false;
                listener.complete(request, result, token == operation);
            });
        });
    }

    private int perform(Request request, long token) {
        try {
            if (token != operation) return CANCELLED;
            if (!output.available(request)) return BLOCKED;
            // Sample as late as possible. A newer FOLLOW is a reason to write
            // the live TV level now, never a reason to wait for key release.
            int current = output.current();
            Request newest = latest;
            if (token != operation || newest == null) return CANCELLED;
            if (clock.getAsLong() >= request.deadline) return CANCELLED;
            int level;
            if (request.kind == Kind.FOLLOW) {
                // Only a verified key step to zero can authorize a zero write.
                if (!VolumePolicy.valid(current) || (current == 0 && newest.target != 0))
                    return MOVED;
                level = current;
            } else {
                if (request != newest || current != request.initial) return MOVED;
                level = request.target;
            }
            // The output may have changed while querying the vendor provider.
            if (!output.stillRouted(request)) return BLOCKED;
            if (token != operation) return CANCELLED;
            return output.write(level) ? level : FAILED;
        } catch (Exception | LinkageError failed) {
            return FAILED;
        }
    }
}
