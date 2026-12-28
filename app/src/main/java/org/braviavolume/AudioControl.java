package org.braviavolume;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.function.BooleanSupplier;

/** Only sends the TV-side, global absolute-volume-off request to the system audio service. */
final class AudioControl {
    private static final String DESCRIPTOR = "android.media.IAudioService";
    private static int cachedTransaction;

    private AudioControl() {}

    // Framework code is fixed for this process's lifetime. Never cache its ID across boots.
    static synchronized int resolveTransaction(Context context) throws IOException {
        PackageManager packages = context.getPackageManager();
        if (!"Sony".equalsIgnoreCase(Build.MANUFACTURER)
                || !packages.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
                || !packages.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            throw new IOException("Expected a Sony TV with Bluetooth");
        }
        if (cachedTransaction == 0) {
            cachedTransaction = AudioContract.resolve(new File("/system/framework/framework.jar"));
        }
        return cachedTransaction;
    }

    static void useSourceVolume(int transaction, BooleanSupplier current)
            throws ReflectiveOperationException, RemoteException {
        if (transaction < IBinder.FIRST_CALL_TRANSACTION || transaction > IBinder.LAST_CALL_TRANSACTION) {
            throw new IllegalArgumentException("Invalid audio transaction");
        }
        // The framework's non-SDK getter may be inaccessible on another build. Do not
        // relax visibility checks or substitute a different service if access is denied.
        IBinder audio;
        try {
            audio = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "audio");
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RemoteException) {
                throw (RemoteException) failure.getCause();
            }
            throw failure;
        }
        if (audio == null || !audio.isBinderAlive()) throw new RemoteException("Audio service starting");
        if (!DESCRIPTOR.equals(audio.getInterfaceDescriptor())) {
            throw new IllegalStateException("Unexpected audio interface");
        }

        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            // Sony's implementation uses the boolean globally. No speaker identifiers are needed.
            data.writeString("");
            data.writeInt(0);
            // Binder discovery can block while the user disables the controller.
            if (!current.getAsBoolean()) return;
            if (!audio.transact(transaction, data, null, IBinder.FLAG_ONEWAY)) {
                throw new IllegalStateException("Unsupported audio transaction");
            }
        } finally {
            data.recycle();
        }
    }
}
