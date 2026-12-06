package com.commafinder;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.KeyPair;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class SshKeyFile {
    private static final int MAX_KEY_BYTES = 256 * 1024;

    private SshKeyFile() {}

    static Path stage(InputStream input, Path directory) throws IOException, JSchException {
        Path staged = Files.createTempFile(directory, "ssh-key-", ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(staged)) {
                byte[] buffer = new byte[4096];
                int total = 0;
                int lastByte = -1;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (count == 0) continue;
                    total += count;
                    if (total > MAX_KEY_BYTES) throw new IOException("SSH 키 파일이 너무 큽니다.");
                    output.write(buffer, 0, count);
                    lastByte = buffer[count - 1];
                }
                if (lastByte != -1 && lastByte != '\n') output.write('\n');
            }
            validate(staged);
            return staged;
        } catch (IOException | JSchException | RuntimeException failure) {
            Files.deleteIfExists(staged);
            throw failure;
        }
    }

    static void validate(Path file) throws IOException, JSchException {
        long size = Files.size(file);
        if (size == 0 || size > MAX_KEY_BYTES + 1L) throw new IOException("SSH 키 파일 크기를 확인하세요.");
        byte[] header = new byte[(int) Math.min(64, size)];
        try (DataInputStream input = new DataInputStream(Files.newInputStream(file))) {
            input.readFully(header);
        }
        String firstLine = new String(header, StandardCharsets.US_ASCII).trim();
        if (firstLine.startsWith("PuTTY-User-Key-File")) {
            throw new IOException("PuTTYgen에서 OpenSSH 개인 키로 내보낸 뒤 앱에 등록하세요.");
        }
        if (firstLine.startsWith("<")) {
            throw new IOException("HTML 파일입니다. SSH 개인 키 파일을 선택하세요.");
        }
        KeyPair key = KeyPair.load(new JSch(), file.toString(), null);
        try {
            if (key.isEncrypted()) throw new IOException("암호가 걸린 개인 키는 사용할 수 없습니다.");
        } finally {
            key.dispose();
        }
    }

    static void install(Path staged, Path destination) throws IOException {
        Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
