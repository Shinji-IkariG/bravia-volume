package org.braviavolume;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

/** Opt-ins are local to this app. Both are off on a fresh installation. */
final class Options {
    private final SharedPreferences prefs;
    private final Context context;

    Options(Context context) {
        this.context = context;
        prefs = context.createDeviceProtectedStorageContext()
                .getSharedPreferences("volume", Context.MODE_PRIVATE);
    }

    private static final String[] LANGUAGES = {"", "en", "zh-Hans", "zh-Hant"};

    static Context localized(Context base) {
        Options settings = new Options(base);
        int index = settings.language();
        if (index == 0) return base;
        android.content.res.Configuration configuration =
                new android.content.res.Configuration(base.getResources().getConfiguration());
        configuration.setLocale(java.util.Locale.forLanguageTag(LANGUAGES[index]));
        return base.createConfigurationContext(configuration);
    }

    int language() {
        int index = prefs.getInt("language", 0);
        return index >= 0 && index < LANGUAGES.length ? index : 0;
    }

    void language(int next) { prefs.edit().putInt("language", next).apply(); }

    boolean bluetooth() { return prefs.getBoolean("bluetooth", false); }
    boolean optical() { return prefs.getBoolean("optical", false) && VolumePolicy.valid(saved()); }
    boolean boot() { return prefs.getBoolean("boot", true); }
    int saved() { return prefs.getInt("last_pcm", -1); }
    boolean enabled() { return VolumePolicy.shouldStart(bluetooth(), optical(), saved()); }

    void bluetooth(boolean on) { prefs.edit().putBoolean("bluetooth", on).apply(); }
    long generation() { return prefs.getLong("generation", 0); }
    void disableOptical() {
        prefs.edit().putBoolean("optical", false).putLong("generation", generation() + 1).apply();
    }
    void boot(boolean on) { prefs.edit().putBoolean("boot", on).apply(); }

    void remember(int target, boolean calibration) {
        if (!VolumePolicy.valid(target)) throw new IllegalArgumentException("PCM out of range");
        SharedPreferences.Editor edit = prefs.edit().putInt("last_pcm", target);
        if (calibration) edit.putBoolean("optical", true);
        edit.apply();
    }

    boolean conflict(boolean bluetooth) {
        return installed(bluetooth ? "local.sony.s2000volumefix" : "local.sony.pcmvolume")
                || installed(BuildConfig.DEBUG ? "org.braviavolume" : "org.braviavolume.debug");
    }

    private boolean installed(String name) {
        try {
            return context.getPackageManager().getApplicationInfo(name, 0).enabled;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }
}
