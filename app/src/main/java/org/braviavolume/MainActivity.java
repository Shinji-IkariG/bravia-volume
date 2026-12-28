package org.braviavolume;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.widget.TextView;
import android.widget.Toast;

import static org.braviavolume.Art.*;

/** One D-pad hierarchy. Only a confirmed calibration can opt in to PCM writes. */
public final class MainActivity extends Activity {
    private Dashboard ui;
    private Options options;
    private AudioRoute route;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Dashboard.Row bluetooth, optical, boot, calibrate, info;
    private TextView permission, service, btState, pcmState;
    private boolean busy, btConflict, pcmConflict, supported, granted;
    private VolumePolicy.Route activeOutput;
    private int returnTo;
    private enum Page { HOME, CALIBRATE, SETUP, STATUS, LANGUAGE }
    private Page page;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            main.postDelayed(this, 600);
        }
    };

    @Override protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Options.localized(base));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        options = new Options(this);
        route = new AudioRoute(this);
        ui = new Dashboard(this);
        inspect();
        home(0);
    }

    @Override protected void onResume() {
        super.onResume();
        inspect();
        if (options.enabled()) VolumeService.reconcile(this);
        main.removeCallbacks(tick);
        main.post(tick);
    }

    @Override protected void onPause() {
        main.removeCallbacks(tick);
        super.onPause();
    }

    private void inspect() {
        btConflict = options.conflict(true);
        pcmConflict = options.conflict(false);
        supported = route.range() && PcmBackend.supported(this);
        granted = PcmBackend.granted(this);
    }

    private void message(int id) {
        Toast.makeText(this, id, Toast.LENGTH_SHORT).show();
    }

    private void home(int focus) {
        page = Page.HOME;
        ui.begin(R.string.hint);
        bluetooth = ui.row(0, BT, R.string.bluetooth, SWITCH, this::toggleBluetooth);
        optical = ui.row(77, OPTICAL, R.string.optical, SWITCH, this::toggleOptical);
        boot = ui.row(154, BOOT, R.string.boot, SWITCH, () -> {
            options.boot(!options.boot());
            refresh();
        });
        calibrate = ui.row(231, TUNE, R.string.calibrate, NEXT, () -> setup(3));
        calibrate.details(R.string.cal_note);
        info = ui.row(308, INFO, R.string.diagnostics, NEXT, this::diagnostics);
        info.details(R.string.diag_note);
        Dashboard.Row[] list = {bluetooth, optical, boot, calibrate, info};
        list[focus].focus();
        refresh();
    }

    private void toggleBluetooth() {
        inspect();
        if (btConflict && !options.bluetooth()) {
            message(R.string.conflict);
            return;
        }
        options.bluetooth(!options.bluetooth());
        VolumeService.reconcile(this);
        if (!options.bluetooth()) message(R.string.bt_pause);
        refresh();
    }

    private void toggleOptical() {
        if (!options.optical()) {
            setup(1);
            return;
        }
        options.disableOptical();
        VolumeService.reconcile(this);
        refresh();
    }

    private int bluetoothStatus(boolean details) {
        if (btConflict) return details ? R.string.blocked : R.string.conflict;
        if (!options.bluetooth()) return details ? R.string.off : R.string.bt_off;
        switch (VolumeService.bluetooth) {
            case SUBMITTED:
                if (details) return R.string.bt_sent;
                return activeOutput == VolumePolicy.Route.BLUETOOTH ? R.string.bt_submitted : R.string.bt_idle;
            case RETRYING: return R.string.bt_retry;
            case UNAVAILABLE: return R.string.incompatible;
            default: return R.string.checking;
        }
    }

    private int opticalStatus(boolean details) {
        if (pcmConflict) return details ? R.string.blocked : R.string.conflict;
        if (!supported) return R.string.incompatible;
        if (!granted) return details ? R.string.not_granted : R.string.open_setup;
        if (!options.optical()) return details ? R.string.off : R.string.pcm_off;
        switch (VolumeService.optical) {
            case DENIED: return R.string.denied;
            case READY: return details ? R.string.synced : R.string.pcm_active;
            case WRITING: return R.string.writing;
            case PAUSED:
                if (route.muted()) return R.string.muted_pause;
                if (activeOutput == VolumePolicy.Route.BLUETOOTH) return R.string.bt_wait;
                if (activeOutput == VolumePolicy.Route.UNKNOWN) return R.string.no_route;
                if (activeOutput == VolumePolicy.Route.SYSTEM) return R.string.pcm_settling;
                return R.string.wait_system;
            case UNSUPPORTED: return R.string.incompatible;
            case FAILED: return R.string.failed;
            default: return R.string.waiting;
        }
    }

    private int output() {
        switch (activeOutput) {
            case SYSTEM: return R.string.route_system;
            case BLUETOOTH: return R.string.route_bt;
            case INTERNAL: return R.string.route_internal;
            case OTHER: return R.string.route_other;
            default: return R.string.route_unknown;
        }
    }

    private void refresh() {
        if (isFinishing() || isDestroyed()) return;
        int saved = options.saved();
        activeOutput = route.route();
        ui.meter(route.muted() ? -1 : route.current(), getString(output()),
                route.muted() ? R.string.muted : R.string.native_level,
                VolumePolicy.valid(saved) ? getString(R.string.saved, saved) : getString(R.string.no_saved),
                VolumeService.running ? R.string.enabled : R.string.disabled);
        if (page == Page.HOME) {
            bluetooth.toggle(options.bluetooth(), bluetoothStatus(false));
            if (!options.optical() && !pcmConflict && granted && supported && VolumePolicy.valid(saved)
                    && activeOutput == VolumePolicy.Route.SYSTEM && !route.muted()) {
                optical.toggle(false, VolumePolicy.resumeWithoutIncrease(saved, route.current())
                        ? getString(R.string.resume, saved) : getString(R.string.confirm_up));
            } else optical.toggle(options.optical(), opticalStatus(false));
            boot.toggle(options.boot(), options.boot() ? R.string.boot_on : R.string.boot_off);
        } else if (page == Page.STATUS) {
            permission.setText(granted ? R.string.granted : R.string.not_granted);
            service.setText(supported ? R.string.available : R.string.not_available);
            btState.setText(bluetoothStatus(true));
            pcmState.setText(opticalStatus(true));
        }
    }

    private void diagnostics() {
        inspect();
        page = Page.STATUS;
        returnTo = 4;
        ui.begin(R.string.hint_back);
        ui.heading(R.string.diagnostics);
        permission = ui.info(52, R.string.permission);
        service = ui.info(90, R.string.service);
        btState = ui.info(128, R.string.bluetooth);
        pcmState = ui.info(166, R.string.optical);
        ui.paragraph(205, 89, getString(R.string.diag_explain), 15, MUTED);
        Dashboard.Row language = ui.row(308, INFO, R.string.language, NEXT, this::languages);
        language.details(languageNames()[options.language()]);
        language.focus();
        refresh();
    }

    private int[] languageNames() {
        return new int[]{R.string.language_auto, R.string.lang_en, R.string.lang_cn, R.string.lang_tw};
    }

    private void languages() {
        page = Page.LANGUAGE;
        ui.begin(R.string.hint_language);
        int[] labels = languageNames();
        for (int i = 0; i < labels.length; i++) {
            int next = i;
            boolean selected = options.language() == next;
            Dashboard.Row row = ui.row(i * 77, selected ? CHECK : INFO, labels[i], NEXT, () -> {
                if (options.language() != next) {
                    options.language(next);
                    recreate();
                } else diagnostics();
            });
            row.details(selected ? R.string.language_active : R.string.language_hint);
            if (selected) row.focus();
        }
        ui.row(308, BACK, R.string.language_back, NEXT, this::diagnostics)
                .details(R.string.back_note);
    }

    private void backRow() {
        Dashboard.Row back = ui.row(308, BACK, R.string.back, NEXT, () -> home(returnTo));
        back.details(R.string.back_note);
        back.focus();
    }

    private void setup(int origin) {
        returnTo = origin;
        inspect();
        if (pcmConflict || !supported) {
            message(pcmConflict ? R.string.conflict : R.string.incompatible);
        } else if (!granted) {
            page = Page.SETUP;
            ui.begin(R.string.hint_back);
            ui.heading(R.string.help_title);
            ui.paragraph(42, 75, getString(R.string.grant_note), 16, TEXT);
            TextView command = ui.paragraph(117, 56, "adb shell pm grant " + getPackageName()
                    + "\nandroid.permission.WRITE_SECURE_SETTINGS", 15, MINT);
            command.setTypeface(Typeface.MONOSPACE);
            ui.paragraph(172, 57, getString(R.string.grant_extra), 14, MUTED);
            Dashboard.Row again = ui.row(231, CHECK, R.string.recheck, NEXT, () -> {
                inspect();
                if (granted) setup(returnTo);
                else message(R.string.denied);
            });
            again.details(R.string.recheck_note);
            backRow();
            again.focus();
        } else if (!route.available()) {
            message(R.string.choose_system);
        } else {
            int saved = options.saved();
            if (origin == 1 && !options.optical() && VolumePolicy.valid(saved)) {
                if (VolumePolicy.resumeWithoutIncrease(saved, route.current())) {
                    applyLevel(saved);
                } else calibration(true);
            } else calibration(false);
        }
    }

    private void calibration(boolean resume) {
        page = Page.CALIBRATE;
        ui.begin(R.string.hint_adjust);
        ui.heading(R.string.calibrate);
        ui.paragraph(40, 80, getString(resume ? R.string.resume_explain : R.string.cal_warning), 16, TEXT);
        ui.paragraph(116, 35, getString(resume ? R.string.resume_note : R.string.cal_start), 14, MUTED);
        Dashboard.Row slider = ui.row(154, TUNE, R.string.calibrate, SLIDER,
                () -> ui.focusNext());
        int start = route.current();
        if (VolumePolicy.valid(options.saved())) start = Math.min(start, options.saved());
        slider.level(resume ? options.saved() : start);
        Dashboard.Row apply = ui.row(231, CHECK, R.string.apply, NEXT, () -> applyLevel(slider.level()));
        apply.details(R.string.apply_note);
        Dashboard.Row cancel = ui.row(308, BACK, R.string.cancel, NEXT, () -> {
            if (!busy) home(returnTo);
        });
        cancel.details(R.string.back_note);
        slider.focus();
    }

    private void applyLevel(int target) {
        if (busy) return;
        if (!route.available()) {
            message(R.string.choose_system);
            return;
        }
        busy = true;
        page = Page.CALIBRATE;
        ui.begin(R.string.cal_busy);
        ui.heading(R.string.cal_busy);
        ui.paragraph(64, 58, getString(R.string.level, target), 26, MINT);
        VolumeService.calibrate(this, target, new ResultReceiver(main) {
            @Override protected void onReceiveResult(int result, Bundle data) {
                busy = false;
                if (isDestroyed() || isFinishing()) return;
                String notice = result == 0 ? getString(R.string.cal_done, target)
                        : getString(R.string.cal_failed);
                Toast.makeText(MainActivity.this, notice, Toast.LENGTH_SHORT).show();
                home(returnTo);
            }
        });
    }

    @Override public void onBackPressed() {
        if (busy) {
            message(R.string.cal_busy);
        } else if (page == Page.LANGUAGE) {
            diagnostics();
        } else if (page == Page.HOME) {
            finish();
        } else {
            home(returnTo);
        }
    }
}
