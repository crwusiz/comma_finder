package com.commafinder;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SshMacroFileTest {
    @Test public void preservesKoreanAcrossSingleByteReadsAndAcceptsExistingExport() throws Exception {
        String json = "[{\"command\":\"연결 확인🙂\\n\",\"label\":\" 테스트 \",\"isByte\":false},"
                + "{\"label\":\"특수키\",\"command\":\"3\",\"isByte\":true}]";
        ByteArrayInputStream chunks = new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)) {
            @Override public int read(byte[] buffer, int offset, int length) {
                return super.read(buffer, offset, Math.min(length, 1));
            }
        };
        List<SshMacroFile.MacroItem> items = SshMacroFile.read(chunks);
        assertEquals(2, items.size());
        assertEquals("테스트", items.get(0).label);
        assertEquals("연결 확인🙂\n", items.get(0).command);
        assertTrue(items.get(1).isByte);
        assertEquals("3", items.get(1).command);
    }

    @Test public void emptyArrayIsValidButInvalidInputsReturnNoPartialList() throws Exception {
        assertTrue(read("[]").isEmpty());
        for (String invalid : List.of("", "null", "{}", "[null]", "[{}]", "[]true",
                "[{\"label\":\"정상\",\"command\":\"3\"},{}]",
                "[{\"label\":7,\"command\":\"3\"}]",
                "[{\"label\":\"x\",\"command\":\"300\",\"isByte\":true}]")) {
            assertThrows(IOException.class, () -> read(invalid));
        }
    }

    @Test public void boundsImportResourcesAndAcceptsPreviouslyExportedLargeLists() throws Exception {
        String item = "{\"label\":\"x\",\"command\":\"y\"}";
        String legacy = "[" + (item + ",").repeat(105) + item + "]";
        assertEquals(106, read(legacy).size());
        assertEquals(106, SshMacroFile.readStored(legacy).size());
        assertThrows(IOException.class, () -> read("[" + (item + ",").repeat(1_000) + item + "]"));
        String command = "a".repeat(10_001);
        String largeCommand = "[{\"label\":\"x\",\"command\":\"" + command + "\"}]";
        assertEquals(command, read(largeCommand).get(0).command);
        assertEquals(command, SshMacroFile.readStored(largeCommand).get(0).command);
        byte[] padding = new byte[8 * 1024 * 1024 + 1];
        Arrays.fill(padding, (byte) ' ');
        padding[0] = '[';
        padding[1] = ']';
        assertThrows(IOException.class, () -> SshMacroFile.read(new ByteArrayInputStream(padding)));
    }

    @Test public void startsWithDefaultsOnlyWhenNoPreferencesExistAndKeepsDeletedDefaultsDeleted() throws Exception {
        assertEquals(6, SshMacroFile.readStored(null).size());
        assertTrue(SshMacroFile.readStored("[]").isEmpty());
        String custom = "[{\"label\":\"내 명령\",\"command\":\"hello\"}]";
        assertEquals(1, SshMacroFile.readStored(custom).size());
        List<SshMacroFile.MacroItem> legacy = SshMacroFile.readStored(
                "[{\"label\":\"종료\",\"command\":\"`x\"},{\"label\":\"tmux a\",\"command\":\"tmux a\"}]");
        assertTrue(SshMacroFile.migrateLegacyCommands(legacy));
        assertEquals(2, legacy.size());
        assertEquals(SshMacroFile.TMUX_CLOSE_COMMAND, legacy.get(0).command);
        assertEquals("종료", legacy.get(0).label);
        assertEquals("tmux set status off\ntmux a\n", legacy.get(1).command);
        assertFalse(SshMacroFile.migrateLegacyCommands(legacy));
    }

    @Test public void validatesNewMacrosAndAllowsExistingOversizedFieldsToBeKeptOrShortened() {
        assertNull(SshMacroFile.editLimitError(99, null, "이름", "x".repeat(10_000)));
        assertNotNull(SshMacroFile.editLimitError(100, null, "이름", "x"));
        assertNotNull(SshMacroFile.editLimitError(0, null, "x".repeat(101), "x"));
        assertNotNull(SshMacroFile.editLimitError(0, null, "x", "x".repeat(10_001)));
        SshMacroFile.MacroItem old = new SshMacroFile.MacroItem("x".repeat(110), "y".repeat(10_010), false);
        assertNull(SshMacroFile.editLimitError(106, old, old.label, old.command));
        assertNull(SshMacroFile.editLimitError(106, old, "x".repeat(102), "y".repeat(10_001)));
        assertNotNull(SshMacroFile.editLimitError(106, old, old.label + "x", old.command));
    }

    @Test public void rejectsInvalidUtf8InsteadOfSavingReplacementText() {
        byte[] json = "[{\"label\":\"x\",\"command\":\"a\"}]".getBytes(StandardCharsets.UTF_8);
        json[json.length - 4] = (byte) 0xff;
        assertThrows(IOException.class, () -> SshMacroFile.read(new ByteArrayInputStream(json)));
    }

    private static List<SshMacroFile.MacroItem> read(String json) throws IOException {
        return SshMacroFile.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }
}
