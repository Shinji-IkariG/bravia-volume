package org.braviavolume;

import android.content.Context;
import android.database.Cursor;
import android.media.AudioManager;
import android.net.Uri;
import android.os.PowerManager;
import java.lang.reflect.Method;

import static org.braviavolume.VolumePolicy.Route;

/** A TV routing preference does not prove a cable or a particular format is in use. */
final class AudioRoute {
    private static final Uri GLOBAL = Uri.parse("content://com.sony.dtv.settingsprovider/global");
    static final Uri SPEAKERS = Uri.withAppendedPath(GLOBAL, "audio.speakers");
    static final String OUTPUT_CHANGED = "com.sony.dtv.audiooutput.intent.action.SETTINGS_CHANGED";
    static final String VOLUME = "android.media.VOLUME_CHANGED_ACTION";
    static final String MUTE = "android.media.STREAM_MUTE_CHANGED_ACTION";
    static final String DEVICES = "android.media.STREAM_DEVICES_CHANGED_ACTION";
    static final String STREAM = "android.media.EXTRA_VOLUME_STREAM_TYPE";
    static final String PREVIOUS = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE";
    static final String VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE";
    static final int MUSIC = AudioManager.STREAM_MUSIC;

    private final Context context;
    private final AudioManager audio;
    private final PowerManager power;
    private static final Method DEVICES_FOR_STREAM = lookup();

    AudioRoute(Context context) {
        this.context = context.getApplicationContext();
        audio = context.getSystemService(AudioManager.class);
        power = context.getSystemService(PowerManager.class);
    }

    private static Method lookup() {
        try {
            return AudioManager.class.getMethod("getDevicesForStream", int.class);
        } catch (Exception | LinkageError unavailable) {
            return null;
        }
    }

    int devices() {
        try {
            if (DEVICES_FOR_STREAM != null)
                return (int) DEVICES_FOR_STREAM.invoke(audio, MUSIC);
        } catch (Exception | LinkageError unavailable) {
            // An unknown active device cannot safely receive a saved volume.
        }
        return 0;
    }

    String speakers() {
        try (Cursor c = context.getContentResolver().query(GLOBAL, new String[]{"value"},
                "key = ?", new String[]{"audio.speakers"}, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (RuntimeException unavailable) {
            // Some firmware lacks this provider or restricts access.
        }
        return null;
    }

    boolean range() {
        return audio.getStreamMinVolume(MUSIC) == 0 && audio.getStreamMaxVolume(MUSIC) == 100;
    }

    boolean awake() { return power.isInteractive(); }
    boolean muted() { return audio.isStreamMute(MUSIC); }
    int current() { return audio.getStreamVolume(MUSIC); }

    Route route() {
        int mask = devices();
        return VolumePolicy.route(mask, (mask & (VolumePolicy.SPEAKER | VolumePolicy.SPDIF)) != 0
                ? speakers() : null);
    }

    // Quick exclusion for the main looper. A positive result is only a candidate.
    // The writer checks the Sony speaker preference before touching PCM.
    boolean candidate() {
        if (!awake() || muted()) return false;
        int mask = devices();
        return mask != 0 && (mask & ~(VolumePolicy.SPEAKER | VolumePolicy.SPDIF)) == 0;
    }

    boolean available() {
        return awake() && !muted() && range() && route() == Route.SYSTEM;
    }

    boolean setNative(int target) {
        if (!VolumePolicy.valid(target) || !available()) return false;
        try {
            audio.setStreamVolume(MUSIC, target, 0);
            return current() == target;
        } catch (RuntimeException denied) {
            return false;
        }
    }
}
