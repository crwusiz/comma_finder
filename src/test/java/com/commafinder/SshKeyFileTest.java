package com.commafinder;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.KeyPair;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class SshKeyFileTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void replacesExistingKeyOnlyAfterValidation() throws Exception {
        Path directory = folder.getRoot().toPath();
        Path destination = directory.resolve("selected");
        byte[] oldKey = generateKey(null);
        byte[] newKey = generateKey(null);
        Files.write(destination, oldKey);
        byte[] withoutLastNewline = Arrays.copyOf(newKey, newKey.length - 1);

        Path staged = SshKeyFile.stage(new ByteArrayInputStream(withoutLastNewline), directory);
        assertArrayEquals(oldKey, Files.readAllBytes(destination));
        SshKeyFile.install(staged, destination);
        assertArrayEquals(newKey, Files.readAllBytes(destination));
        SshKeyFile.validate(destination);
        assertOnlySelectedKeyExists(directory);
    }

    @Test public void rejectsInvalidEncryptedOrOversizedImportsAndPreservesOldKey() throws Exception {
        Path directory = folder.getRoot().toPath();
        Path destination = directory.resolve("selected");
        byte[] oldKey = generateKey(null);
        Files.write(destination, oldKey);

        byte[] malformed = "invalid".getBytes(StandardCharsets.UTF_8);
        assertThrows(JSchException.class,
                () -> SshKeyFile.stage(new ByteArrayInputStream(malformed), directory));
        byte[] encrypted = generateKey("test-passphrase".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class,
                () -> SshKeyFile.stage(new ByteArrayInputStream(encrypted), directory));
        assertThrows(IOException.class,
                () -> SshKeyFile.stage(new ByteArrayInputStream(new byte[300_000]), directory));
        assertArrayEquals(oldKey, Files.readAllBytes(destination));
        assertOnlySelectedKeyExists(directory);
    }

    @Test public void discardsIncompleteImportWhenDocumentProviderFails() throws Exception {
        Path directory = folder.getRoot().toPath();
        Path destination = directory.resolve("selected");
        byte[] oldKey = generateKey(null);
        Files.write(destination, oldKey);
        InputStream brokenProvider = new InputStream() {
            private int remaining = 10;

            @Override public int read() throws IOException {
                if (remaining-- > 0) return 'A';
                throw new IOException("document unavailable");
            }
        };
        assertThrows(IOException.class, () -> SshKeyFile.stage(brokenProvider, directory));
        assertArrayEquals(oldKey, Files.readAllBytes(destination));
        assertOnlySelectedKeyExists(directory);
    }

    private static byte[] generateKey(byte[] passphrase) throws Exception {
        KeyPair key = KeyPair.genKeyPair(new JSch(), KeyPair.ECDSA, 256);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            key.writePrivateKey(bytes, passphrase);
            return bytes.toByteArray();
        } finally {
            key.dispose();
        }
    }

    private static void assertOnlySelectedKeyExists(Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(1, files.count());
        }
    }
}
