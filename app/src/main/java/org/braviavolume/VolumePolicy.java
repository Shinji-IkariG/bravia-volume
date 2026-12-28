package org.braviavolume;

/** Pure decisions shared by the TV controller and host regression tests. */
final class VolumePolicy {
    static final int IGNORE = -1;
    static final int RESTORE = -2;
    static final int PAUSE = -3;
    static final int SPEAKER = 0x2;
    static final int SPDIF = 0x80000;
    static final int A2DP = 0x380;

    enum Route { SYSTEM, BLUETOOTH, INTERNAL, OTHER, UNKNOWN }

    static Route route(int devices, String speakers) {
        if (devices <= 0) return Route.UNKNOWN;
        if ((devices & A2DP) != 0) return Route.BLUETOOTH;
        if ((devices & ~(SPEAKER | SPDIF)) != 0) return Route.OTHER;
        if ("tv_speakers".equals(speakers)) return Route.INTERNAL;
        if ("audio_system".equals(speakers) || devices == SPDIF) return Route.SYSTEM;
        // Sony reports optical as SPEAKER. With no Sony setting this could be
        // the built-in speaker, so never apply the saved gain to that route.
        return Route.UNKNOWN;
    }

    static boolean valid(int value) {
        return value >= 0 && value <= 100;
    }

    static boolean canWrite(Route route, boolean interactive, boolean muted, int current) {
        return route == Route.SYSTEM && interactive && !muted && valid(current);
    }

    // setStreamVolume(0) can atomically set mute too. Accept only the mute
    // caused by an explicit zero write after checking an unmuted starting state.
    static boolean confirmed(Request request, Route route, boolean awake, boolean muted,
                             int current, boolean changedNative) {
        boolean deliberateMute = changedNative && request.kind != Request.Kind.FOLLOW
                && request.target == 0 && request.initial > 0;
        return current == request.target && canWrite(route, awake, muted && !deliberateMute, current);
    }

    // The media index may be reported as zero while an output is starting.
    // A genuine 1 -> 0 key step, including while a restore is pending, wins.
    static int change(boolean available, boolean restoring, int previous,
                      int announced, int current, int remembered) {
        if (!available) return PAUSE;
        if (!valid(current) || !valid(announced)) return IGNORE;
        // During an established hold the broadcast may trail the actual index.
        // Treat it as a signal to sample the TV. Never infer a zero or an
        // intentional wake-up step from a stale broadcast.
        if (announced != current) return restoring || current == 0 ? IGNORE : current;
        boolean step = valid(previous) && Math.abs(current - previous) == 1;
        if (restoring && !step) return RESTORE;
        if (current == 0 && remembered > 0 && !step) return RESTORE;
        if (current == previous && current == remembered) return IGNORE;
        return current;
    }

    static boolean resumeWithoutIncrease(int saved, int current) {
        return valid(saved) && valid(current) && saved <= current;
    }

    static boolean shouldStart(boolean bluetooth, boolean pcm, int saved) {
        return bluetooth || (pcm && valid(saved));
    }

    // Only the current request can be retried. A live FOLLOW can still move
    // forward between its initial notification and the first write.
    static final class Request {
        enum Kind { FOLLOW, RESTORE, CALIBRATE }

        final Kind kind;
        final int target;
        final int initial;
        final long deadline;
        int attempts;

        Request(Kind kind, int target, int initial, long deadline) {
            if (kind == null || !valid(target) || !valid(initial))
                throw new IllegalArgumentException("Invalid volume request");
            this.kind = kind;
            this.target = target;
            this.initial = initial;
            this.deadline = deadline;
        }

        boolean eligible(Request latest, int current, boolean available, long now) {
            return latest == this && available && now < deadline && current == initial;
        }

        boolean retry(Request latest, int current, boolean available, long now) {
            return attempts < 4 && eligible(latest, current, available, now);
        }
    }
}
