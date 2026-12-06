package com.commafinder;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AppUpdaterTest {
    @Test
    public void acceptsSameSignerAndForwardRotation() {
        String[] original = {"original"};
        String[] rotated = {"rotated"};
        assertTrue(AppUpdater.hasCompatibleSigners(original, original, null));
        assertTrue(AppUpdater.hasCompatibleSigners(original, rotated, new String[]{"original", "rotated"}));
        assertFalse(AppUpdater.hasCompatibleSigners(rotated, original, original));
        assertFalse(AppUpdater.hasCompatibleSigners(original, rotated, rotated));
    }

    @Test
    public void requiresAllSignersForMultiSignedPackages() {
        String[] pair = {"first", "second"};
        assertTrue(AppUpdater.hasCompatibleSigners(pair, new String[]{"second", "first"}, null));
        assertFalse(AppUpdater.hasCompatibleSigners(pair, new String[]{"first", "different"}, null));
        assertFalse(AppUpdater.hasCompatibleSigners(pair, new String[]{"first"}, pair));
        assertFalse(AppUpdater.hasCompatibleSigners(new String[]{"first"}, pair, null));
    }

    @Test
    public void rejectsMissingSigners() {
        String[] signer = {"signer"};
        assertFalse(AppUpdater.hasCompatibleSigners(signer, null, signer));
        assertFalse(AppUpdater.hasCompatibleSigners(new String[0], signer, signer));
        assertFalse(AppUpdater.hasCompatibleSigners(signer, new String[0], signer));
    }
}
