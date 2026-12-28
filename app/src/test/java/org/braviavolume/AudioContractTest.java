package org.braviavolume;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Compile synthetic interface variants to real DEX. No TV or vendor code is required. */
public final class AudioContractTest {
    private static final String METHOD = "void avrcpSupportsAbsoluteVolume(String address, boolean enabled);";

    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private File framework(int code, String methods) throws Exception {
        return framework(code, methods, " implements IAudioService");
    }

    private File framework(int code, String methods, String implementsClause) throws Exception {
        Path dir = temp.newFolder().toPath();
        Path source = dir.resolve("IAudioService.java");
        String text = "package android.media;\n"
                + "public interface IAudioService {\n"
                + "    " + methods + "\n"
                + "    abstract class Stub" + implementsClause + " {\n"
                + "        static final String DESCRIPTOR = \"android.media.IAudioService\";\n"
                + "        static final int TRANSACTION_avrcpSupportsAbsoluteVolume = " + code + ";\n"
                + "    }\n"
                + "}\n";
        Files.write(source, text.getBytes(StandardCharsets.UTF_8));
        File javac = new File(System.getProperty("java.home"), "bin/javac");
        int result = new ProcessBuilder(javac.getAbsolutePath(),
                "--release", "8", "-proc:none", "-d", dir.toString(), source.toString()).inheritIO().start().waitFor();
        assertEquals("Could not compile test interface", 0, result);

        Path classes = dir.resolve("android/media");
        Path jar = dir.resolve("framework.jar");
        D8.run(D8Command.builder()
                .addProgramFiles(classes.resolve("IAudioService.class"),
                        classes.resolve("IAudioService$Stub.class"))
                .setMinApiLevel(26)
                .setOutput(jar, OutputMode.DexIndexed)
                .build());
        return jar.toFile();
    }

    @Test public void followsTheInstalledTransactionNumber() throws Exception {
        assertEquals(83, AudioContract.resolve(framework(83, METHOD)));
    }

    @Test public void acceptsMultiByteTransactionNumbers() throws Exception {
        assertEquals(200, AudioContract.resolve(framework(200, METHOD)));
    }

    @Test public void rejectsNegativeTransactionNumbers() throws Exception {
        File jar = framework(-1, METHOD);
        assertThrows(IOException.class, () -> AudioContract.resolve(jar));
    }

    @Test public void rejectsReservedTransactionNumbers() throws Exception {
        for (int code : new int[] {0, 0x1000000}) {
            File jar = framework(code, METHOD);
            assertThrows(IOException.class, () -> AudioContract.resolve(jar));
        }
    }

    @Test public void requiresTheStubToImplementTheService() throws Exception {
        File jar = framework(49, METHOD, "");
        assertThrows(IOException.class, () -> AudioContract.resolve(jar));
    }

    @Test public void rejectsStaticMethods() throws Exception {
        File jar = framework(49, "static void avrcpSupportsAbsoluteVolume(String address, boolean enabled) {}");
        assertThrows(IOException.class, () -> AudioContract.resolve(jar));
    }

    @Test public void rejectsNonAbstractImplementations() throws Exception {
        File jar = framework(49, "default void avrcpSupportsAbsoluteVolume(String address, boolean enabled) {}");
        assertThrows(IOException.class, () -> AudioContract.resolve(jar));
    }

    @Test public void handlesSeparateDirectAndVirtualMethodTables() throws Exception {
        File jar = framework(49, "String NAME = \"speaker\"; static void helper() {} " + METHOD);
        assertEquals(49, AudioContract.resolve(jar));
    }

    @Test public void rejectsChangedParameterTypes() throws Exception {
        File jar = framework(49, "void avrcpSupportsAbsoluteVolume(String address, int mode);");
        assertThrows(IOException.class, () -> AudioContract.resolve(jar));
    }

    @Test public void rejectsChangedReturnTypes() throws Exception {
        File jar = framework(49, "boolean avrcpSupportsAbsoluteVolume(String address, boolean enabled);");
        assertThrows(IOException.class, () -> AudioContract.resolve(jar));
    }

    @Test public void rejectsAmbiguousOverloads() throws Exception {
        // The shorter matching prototype sorts first. Reject even when the first hit looks valid.
        File jar = framework(49, METHOD
                + " void avrcpSupportsAbsoluteVolume(String address, boolean enabled, int mode);");
        assertThrows(IOException.class, () -> AudioContract.resolve(jar));
    }
}
