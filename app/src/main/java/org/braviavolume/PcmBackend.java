package org.braviavolume;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import dalvik.system.PathClassLoader;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/** Use the installed, platform-signed Sony service's own AIDL proxy. */
final class PcmBackend implements ServiceConnection {
    private static final String PACKAGE = "com.sony.dtv.b2b.prosettings";
    private static final ComponentName SERVICE = new ComponentName(PACKAGE, PACKAGE + ".ProSettingsService");
    private static final String DESCRIPTOR = PACKAGE + ".IProSettingsService";
    private static final String PERMISSION = "android.permission.WRITE_SECURE_SETTINGS";
    private final Context context;
    private final Runnable ready, lost;
    private final Object lifecycle = new Object();
    private volatile Endpoint endpoint;
    private volatile String state = "idle";
    private boolean bound, closed;

    private static final class Endpoint {
        final IBinder binder;
        final Object proxy;
        final Method setter;

        Endpoint(String path, IBinder binder) throws Exception {
            if (!DESCRIPTOR.equals(binder.getInterfaceDescriptor()))
                throw new IllegalStateException("Wrong service descriptor");
            // Only use code from the verified system package. Its proxy selects the
            // correct transaction and parcel layout instead of assuming a fixed ID.
            ClassLoader loader = new PathClassLoader(path, PcmBackend.class.getClassLoader());
            Class<?> api = loader.loadClass(DESCRIPTOR);
            Class<?> stub = loader.loadClass(DESCRIPTOR + "$Stub");
            if (!api.isInterface() || !IInterface.class.isAssignableFrom(api)
                    || !api.isAssignableFrom(stub)) throw new IllegalStateException("Wrong AIDL type");
            setter = api.getMethod("setSoundPictureSetting", List.class);
            if (setter.getReturnType() != boolean.class) throw new IllegalStateException("Wrong return type");
            proxy = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
            if (!api.isInstance(proxy) || ((IInterface)proxy).asBinder() != binder)
                throw new IllegalStateException("Bad proxy");
            this.binder = binder;
        }
    }

    PcmBackend(Context c, Runnable r, Runnable lost) {
        this.lost = lost;
        context = c.getApplicationContext();
        ready = r;
    }

    private static ServiceInfo verifiedService(Context context) throws PackageManager.NameNotFoundException {
        PackageManager pm = context.getPackageManager();
        ServiceInfo info = pm.getServiceInfo(SERVICE,
            PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE);
        if (!info.exported || !info.enabled || !info.applicationInfo.enabled
                || !PERMISSION.equals(info.permission)
                || (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                || pm.checkSignatures("android", PACKAGE) != PackageManager.SIGNATURE_MATCH)
            throw new SecurityException("Unexpected Sony service identity or permission");
        return info;
    }

    static boolean granted(Context context) {
        return context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean supported(Context context) {
        try {
            verifiedService(context);
            return true;
        } catch (PackageManager.NameNotFoundException | SecurityException e) {
            return false;
        }
    }

    void bind() {
        synchronized (lifecycle) {
            if (closed || bound || !granted(context) || !supported(context)) return;
            if (!context.getSystemService(UserManager.class).isUserUnlocked()
                    && !isDirectBootAware()) { state = "waiting-unlock"; return; }
            try {
                bound = context.bindService(new Intent().setComponent(SERVICE), this, Context.BIND_AUTO_CREATE);
                state = bound ? "binding" : "not-bound";
            } catch (SecurityException error) {
                state = "permission-denied";
            }
        }
    }

    private boolean isDirectBootAware() {
        try { return verifiedService(context).directBootAware; }
        catch (Exception e) { return false; }
    }

    public void onServiceConnected(ComponentName name, IBinder binder) {
        synchronized (lifecycle) {
            if (closed || !SERVICE.equals(name)) return;
            try {
                endpoint = new Endpoint(verifiedService(context).applicationInfo.sourceDir, binder);
                state = "connected";
            } catch (Exception | LinkageError failure) {
                endpoint = null;
                state = "unsupported-" + failure.getClass().getSimpleName();
                if (BuildConfig.DEBUG) android.util.Log.w("SonyPcmSync", state);
                lost.run();
                return;
            }
            ready.run();
        }
    }

    public void onServiceDisconnected(ComponentName name) {
        synchronized (lifecycle) {
            if (closed) return;
            endpoint = null;
            state = "disconnected";
            lost.run();
        }
    }

    public void onBindingDied(ComponentName name) {
        synchronized (lifecycle) {
            if (closed) return;
            unbind();
            state = "binding-died";
            lost.run();
        }
    }

    public void onNullBinding(ComponentName name) {
        synchronized (lifecycle) {
            if (closed) return;
            state = "unsupported-null-binding";
            lost.run();
        }
    }

    boolean connected() {
        Endpoint current = endpoint;
        return current != null && current.binder.isBinderAlive();
    }

    String state() { return state; }

    private void unbind() {
        endpoint = null;
        if (bound) {
            bound = false;
            try { context.unbindService(this); } catch (IllegalArgumentException alreadyUnbound) { }
        }
    }

    void close() {
        synchronized (lifecycle) {
            closed = true;
            unbind();
        }
    }

    synchronized boolean write(int volume) throws Exception {
        if (volume < 0 || volume > 100) throw new IllegalArgumentException("PCM volume out of range");
        Endpoint current = endpoint;
        if (current == null) throw new IllegalStateException("PCM service disconnected");
        JSONObject data = new JSONObject();
        data.put("input", "current");
        data.put("key", "g_audio__digital_audio_out_volume");
        data.put("value", String.valueOf(volume));
        return Boolean.TRUE.equals(current.setter.invoke(current.proxy, Collections.singletonList(data.toString())));
    }
}
