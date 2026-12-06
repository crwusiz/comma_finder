package com.commafinder;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class SshMacroFile {
    static final String TMUX_DETACH_COMMAND = "`d";
    static final String TMUX_CLOSE_LEGACY_COMMAND = "`x";
    static final String TMUX_CLOSE_COMMAND = "`xy\n";
    private static final String TMUX_ATTACH_COMMAND = "tmux set status off\ntmux a\n";
    static final int MAX_COUNT = 100;
    // Older versions let users create larger lists. Leave room for those backups
    // while bounding the number of button views an imported document can create.
    private static final int MAX_IMPORT_COUNT = 1_000;
    private static final int MAX_LABEL_LENGTH = 100;
    private static final int MAX_COMMAND_LENGTH = 10_000;
    // Enough for every character of a maximum-size export to use a six-byte JSON escape.
    private static final int MAX_JSON_BYTES = 8 * 1024 * 1024;

    private SshMacroFile() {}

    static final class MacroItem {
        String label;
        String command;
        boolean isByte;

        MacroItem(String label, String command, boolean isByte) {
            this.label = label;
            this.command = command;
            this.isByte = isByte;
        }

        boolean isValid() {
            if (label == null || command == null) return false;
            label = label.trim();
            if (label.isEmpty()) return false;
            if (isByte) {
                try {
                    Byte.parseByte(command);
                } catch (NumberFormatException invalid) {
                    return false;
                }
            }
            return true;
        }
    }

    static String editLimitError(int count, MacroItem previous, String label, String command) {
        if (previous == null && count >= MAX_COUNT) return "매크로는 최대 100개까지 추가할 수 있습니다.";
        if (label.length() > MAX_LABEL_LENGTH && (previous == null || label.length() > previous.label.length())) {
            return "매크로 이름은 최대 100자까지 입력할 수 있습니다.";
        }
        if (command.length() > MAX_COMMAND_LENGTH
                && (previous == null || command.length() > previous.command.length())) {
            return "매크로 명령은 최대 10,000자까지 입력할 수 있습니다.";
        }
        return null;
    }

    static List<MacroItem> readStored(String savedJson) throws IOException {
        if (savedJson == null) {
            List<MacroItem> defaults = new ArrayList<>();
            defaults.add(new MacroItem("tmux a", TMUX_ATTACH_COMMAND, false));
            defaults.add(new MacroItem("세션 분리", TMUX_DETACH_COMMAND, false));
            defaults.add(new MacroItem("세션 종료", TMUX_CLOSE_COMMAND, false));
            defaults.add(new MacroItem("Ctrl+C", "3", true));
            defaults.add(new MacroItem("reboot", "sudo reboot\n", false));
            defaults.add(new MacroItem("clear", "clear\n", false));
            return defaults;
        }
        try (JsonReader json = new JsonReader(new StringReader(savedJson))) {
            return readList(json, Integer.MAX_VALUE);
        }
    }

    static boolean migrateLegacyCommands(List<MacroItem> items) {
        boolean changed = false;
        for (MacroItem item : items) {
            if (TMUX_CLOSE_LEGACY_COMMAND.equals(item.command)) {
                item.command = TMUX_CLOSE_COMMAND;
                changed = true;
            } else if ("tmux a".equalsIgnoreCase(item.label) && "tmux a".equals(item.command.trim())) {
                item.command = TMUX_ATTACH_COMMAND;
                changed = true;
            }
        }
        return changed;
    }

    static List<MacroItem> read(InputStream input) throws IOException {
        try (JsonReader json = new JsonReader(new InputStreamReader(
                new LimitedInputStream(input), StandardCharsets.UTF_8.newDecoder()))) {
            return readList(json, MAX_IMPORT_COUNT);
        }
    }

    private static List<MacroItem> readList(JsonReader json, int limit) throws IOException {
        json.setStrictness(Strictness.STRICT);
        if (json.peek() != JsonToken.BEGIN_ARRAY) throw new IOException("매크로 목록이 필요합니다.");
        List<MacroItem> items = new ArrayList<>();
        json.beginArray();
        while (json.hasNext()) {
            if (items.size() >= limit) throw new IOException("매크로 파일에 항목이 너무 많습니다.");
            if (json.peek() != JsonToken.BEGIN_OBJECT) throw new IOException("매크로 형식을 확인하세요.");
            json.beginObject();
            MacroItem item = new MacroItem(null, null, false);
            while (json.hasNext()) {
                String name = json.nextName();
                switch (name) {
                    case "label", "command" -> {
                        if (json.peek() != JsonToken.STRING) throw new IOException("이름과 명령은 문자열이어야 합니다.");
                        if (name.equals("label")) item.label = json.nextString();
                        else item.command = json.nextString();
                    }
                    case "isByte" -> {
                        if (json.peek() != JsonToken.BOOLEAN) throw new IOException("바이트 명령 형식을 확인하세요.");
                        item.isByte = json.nextBoolean();
                    }
                    default -> json.skipValue();
                }
            }
            json.endObject();
            if (!item.isValid()) throw new IOException("매크로 이름 또는 명령이 잘못되었습니다.");
            items.add(item);
        }
        json.endArray();
        if (json.peek() != JsonToken.END_DOCUMENT) throw new IOException("매크로 목록 뒤에 데이터가 있습니다.");
        return items;
    }

    private static final class LimitedInputStream extends FilterInputStream {
        private int remaining = MAX_JSON_BYTES;

        LimitedInputStream(InputStream input) {
            super(input);
        }

        @Override public int read() throws IOException {
            int value = super.read();
            if (value >= 0) account(1);
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = super.read(buffer, offset, Math.min(length, remaining + 1));
            if (count > 0) account(count);
            return count;
        }

        private void account(int count) throws IOException {
            remaining -= count;
            if (remaining < 0) throw new IOException("매크로 파일이 너무 큽니다.");
        }
    }
}
