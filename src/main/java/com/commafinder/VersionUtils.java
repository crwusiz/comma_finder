package com.commafinder;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class VersionUtils {

    private static final Pattern RELEASE_TAG = Pattern.compile("[vV]?([0-9]+(?:\\.[0-9]+)*)");

    private VersionUtils() {}

    static String releaseVersion(String tag) {
        if (tag == null) return null;
        Matcher match = RELEASE_TAG.matcher(tag);
        return match.matches() ? match.group(1) : null;
    }

    static boolean isUpdateAvailable(String current, String remote) {
        String remoteRelease = releaseVersion(remote);
        if (current == null || remoteRelease == null) return false;
        int suffix = current.indexOf('-');
        String currentRelease = releaseVersion(suffix < 0 ? current : current.substring(0, suffix));
        if (currentRelease == null) return false;
        try {
            String[] currentParts = currentRelease.split("\\.");
            String[] remoteParts = remoteRelease.split("\\.");
            int length = Math.max(currentParts.length, remoteParts.length);
            for (int i = 0; i < length; i++) {
                int currentPart = i < currentParts.length ? Integer.parseInt(currentParts[i]) : 0;
                int remotePart = i < remoteParts.length ? Integer.parseInt(remoteParts[i]) : 0;
                if (remotePart != currentPart) return remotePart > currentPart;
            }
            return suffix >= 0 && suffix + 1 < current.length();
        } catch (NumberFormatException ignored) {
            return false;
        }
    }
}
