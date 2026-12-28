package org.braviavolume;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ResultReceiver;
import java.io.FileDescriptor;
import java.io.PrintWriter;

/** One foreground lifetime, two independent opt-ins. No UI is opened on boot. */
public final class VolumeService extends Service {
    private static final String CHANNEL = "volume";
    private static final String CALIBRATE = "org.braviavolume.CALIBRATE";
    private static final String LEVEL = "level";
    private static final String REPLY = "reply";
    static volatile BluetoothController.State bluetooth = BluetoothController.State.OFF;
    static volatile PcmController.State optical = PcmController.State.OFF;
    static volatile boolean running;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Options options;
    private BluetoothController bt;
    private PcmController pcm;
    private boolean closing;

    static void reconcile(Context context) {
        context.startForegroundService(new Intent(context, VolumeService.class));
    }

    static void calibrate(Context context, int level, ResultReceiver receiver) {
        context.startForegroundService(new Intent(context, VolumeService.class)
                .setAction(CALIBRATE).putExtra(LEVEL, level).putExtra(REPLY, receiver)
                .putExtra("generation", new Options(context).generation()));
    }

    @Override public void onCreate() {
        super.onCreate();
        options = new Options(this);
        running = true;
        foreground();
    }

    private void foreground() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        startForeground(42, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.notification))
                .setOngoing(true).setShowWhen(false).setContentIntent(open).build());
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (!closing) foreground();
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && CALIBRATE.equals(intent.getAction())) {
            ResultReceiver reply = intent.getParcelableExtra(REPLY);
            int target = intent.getIntExtra(LEVEL, -1);
            if (reply != null && options.generation() == intent.getLongExtra("generation", -1)
                    && VolumePolicy.valid(target) && !options.conflict(false)
                    && PcmBackend.granted(this) && PcmBackend.supported(this)) {
                ensurePcm();
                pcm.calibrate(target, ok -> {
                    reply.send(ok ? 0 : 1, null);
                    if (!closing) main.post(this::apply);
                });
            } else if (reply != null) reply.send(1, null);
        }
        apply();
        return bt != null || pcm != null ? START_STICKY : START_NOT_STICKY;
    }

    private void ensurePcm() {
        if (pcm != null) return;
        pcm = new PcmController(this, options, state -> optical = state);
        pcm.start();
    }

    private void apply() {
        if (closing) return;
        if (options.bluetooth() && !options.conflict(true)) {
            if (bt == null) {
                bt = new BluetoothController(this, state -> bluetooth = state);
                bt.start();
            }
        } else if (bt != null) {
            bt.close();
            bt = null;
        }

        if (options.optical() && !options.conflict(false) && PcmBackend.granted(this)) {
            ensurePcm();
        } else if (pcm != null && !pcm.calibrating()) {
            pcm.close();
            pcm = null;
        }
        if (bt == null && pcm == null) stopSelf();
    }

    @Override protected void dump(FileDescriptor descriptor, PrintWriter out, String[] args) {
        if (!BuildConfig.DEBUG) return;
        AudioRoute route = new AudioRoute(this);
        out.println("bluetooth=" + bluetooth + " optical=" + optical + " boot=" + options.boot());
        out.println("lastSuccessfulWrite=" + options.saved() + " native=" + route.current()
                + " muted=" + route.muted() + " awake=" + route.awake() + " route=" + route.route());
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        closing = true;
        main.removeCallbacksAndMessages(null);
        if (bt != null) bt.close();
        if (pcm != null) pcm.close();
        running = false;
        super.onDestroy();
    }
}
