package org.braviavolume;

import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.zip.*;

/**
 * Inspect the installed framework's AIDL metadata before sending any audio command.
 * No framework classes are loaded here. Only ordinary, little-endian DEX files
 * with the expected interface, method prototype and generated constant qualify.
 */
final class AudioContract {
    private static final String SERVICE = "Landroid/media/IAudioService;";
    private static final String STUB = "Landroid/media/IAudioService$Stub;";
    private static final String METHOD = "avrcpSupportsAbsoluteVolume";
    private final ByteBuffer dex;
    private final int strings, types, protos, fields, methods;

    static int resolve(File framework) throws IOException {
        try (ZipFile zip = new ZipFile(framework)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.getName().matches("classes[0-9]*[.]dex")) continue;
                long size = entry.getSize();
                if (size < 112 || size > 32 * 1024 * 1024) throw new IOException("Unsupported DEX size");
                byte[] bytes = new byte[(int)size];
                try (DataInputStream input = new DataInputStream(zip.getInputStream(entry))) {
                    input.readFully(bytes);
                }
                int code = new AudioContract(bytes).resolve();
                if (code > 0) return code;
            }
            throw new IOException("No matching AIDL contract");
        } catch (IndexOutOfBoundsException | IllegalArgumentException | BufferUnderflowException e) {
            throw new IOException("Invalid framework metadata", e);
        }
    }

    private AudioContract(byte[] bytes) throws IOException {
        dex = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (dex.getInt(0) != 0x0a786564 || dex.getInt(36) != 112
                || dex.getInt(40) != 0x12345678 || dex.getInt(32) != bytes.length)
            throw new IOException("Unsupported DEX header");
        strings = dex.getInt(60);
        types = dex.getInt(68);
        protos = dex.getInt(76);
        fields = dex.getInt(84);
        methods = dex.getInt(92);
    }

    private int uleb() throws IOException {
        int value = 0;
        for (int shift = 0; shift <= 28; shift += 7) {
            int b = dex.get() & 255;
            value |= (b & 127) << shift;
            if (b < 128) return value;
        }
        throw new IOException("Invalid ULEB128");
    }

    private boolean stringIs(int id, String expected) throws IOException {
        dex.position(dex.getInt(strings + 4 * id));
        if (uleb() != expected.length()) return false;
        for (int i = 0; i < expected.length(); ++i)
            if (dex.get() != expected.charAt(i)) return false;
        return dex.get() == 0;
    }

    private boolean typeIs(int id, String name) throws IOException {
        return stringIs(dex.getInt(types + 4 * id), name);
    }

    private int resolve() throws IOException {
        int stub = -1, service = -1;
        int start = dex.getInt(100), count = dex.getInt(96);
        for (int i = 0; i < count; ++i) {
            int offset = start + 32 * i;
            int type = dex.getInt(offset);
            if (typeIs(type, STUB)) stub = offset;
            if (typeIs(type, SERVICE)) service = offset;
        }
        if (stub < 0 || service < 0) return -1;
        if ((dex.getInt(service + 4) & 0x200) == 0 || !implementsService(stub, dex.getInt(service))
                || !hasMethod(service)) throw new IOException("Unexpected audio interface");
        int data = dex.getInt(stub + 24), values = dex.getInt(stub + 28);
        if (data == 0 || values == 0) throw new IOException("Missing AIDL field values");
        dex.position(data);
        int n = uleb();
        uleb(); uleb(); uleb();
        int field = 0;
        for (int i = 0; i < n; ++i) {
            field += uleb();
            int flags = uleb(), next = dex.position();
            int f = fields + 8 * field;
            if (stringIs(dex.getInt(f + 4), "TRANSACTION_" + METHOD)
                    && (flags & 24) == 24 && dex.getChar(f) == dex.getInt(stub)
                    && typeIs(dex.getChar(f + 2), "I")) {
                return constant(values, i);
            }
            dex.position(next);
        }
        throw new IOException("Missing audio transaction");
    }

    private boolean implementsService(int stub, int serviceType) {
        int interfaces = dex.getInt(stub + 12);
        if (interfaces == 0) return false;
        for (int i = 0; i < dex.getInt(interfaces); i++) {
            if (dex.getChar(interfaces + 4 + 2 * i) == serviceType) return true;
        }
        return false;
    }

    // A method_id can be just a reference from another class. Only count declarations
    // in the service's own class_data_item and require the ordinary abstract AIDL form.
    private boolean hasMethod(int service) throws IOException {
        int data = dex.getInt(service + 24);
        if (data == 0) return false;
        dex.position(data);
        int fieldCount = uleb() + uleb();
        int direct = uleb(), virtual = uleb();
        for (int i = 0; i < fieldCount; ++i) {
            uleb(); uleb();
        }
        boolean matched = false;
        int method = 0;
        for (int i = 0; i < direct + virtual; ++i) {
            if (i == direct) method = 0; // Direct and virtual IDs use separate delta sequences.
            method += uleb();
            int flags = uleb(), code = uleb(), next = dex.position();
            int m = methods + method * 8;
            if (dex.getChar(m) != dex.getInt(service)) return false;
            boolean target = stringIs(dex.getInt(m + 4), METHOD);
            dex.position(next);
            if (!target) continue;
            if (matched || i < direct || (flags & 0x409) != 0x401 || code != 0) return false;
            int p = protos + 12 * dex.getChar(m + 2);
            int args = dex.getInt(p + 8);
            matched = typeIs(dex.getInt(p + 4), "V") && args != 0 && dex.getInt(args) == 2
                    && typeIs(dex.getChar(args + 4), "Ljava/lang/String;")
                    && typeIs(dex.getChar(args + 6), "Z");
            if (!matched) return false;
            dex.position(next);
        }
        return matched;
    }

    private int constant(int offset, int index) throws IOException {
        dex.position(offset);
        if (uleb() <= index) throw new IOException("Missing audio constant");
        for (int i = 0; i <= index; i++) {
            int header = dex.get() & 255, kind = header & 31, width = (header >>> 5) + 1;
            // The generated stub contains a string descriptor and integer IDs.
            if (width > 4 || (kind != 4 && kind != 23)) break;
            int value = 0;
            for (int b = 0; b < width; b++) value |= (dex.get() & 255) << (b * 8);
            if (i == index && kind == 4) {
                // VALUE_INT uses the sign of the last encoded byte.
                int shift = (4 - width) * 8;
                int code = (value << shift) >> shift;
                if (code > 0 && code <= 0xffffff) return code;
            }
        }
        throw new IOException("Unexpected AIDL constant");
    }
}
