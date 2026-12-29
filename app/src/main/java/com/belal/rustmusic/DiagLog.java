package com.belal.rustmusic;

import android.os.SystemClock;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Tiny in-memory playback diagnostics ring buffer (last 80 events).
 * Shown in Settings > Diagnostics so a screenshot can pinpoint why
 * playback stopped. No personal data: event names, timings and track
 * titles only, never file paths or URIs.
 */
final class DiagLog {
    private static final int MAX = 80;
    private static final Deque<String> EVENTS = new ArrayDeque<>();
    private static final long T0 = SystemClock.elapsedRealtime();

    private DiagLog() {
    }

    static synchronized void log(String event) {
        long t = SystemClock.elapsedRealtime() - T0;
        String stamp = String.format("%d:%02d.%03d",
                t / 60000, (t / 1000) % 60, t % 1000);
        EVENTS.addLast(stamp + "  " + event);
        while (EVENTS.size() > MAX) {
            EVENTS.removeFirst();
        }
    }

    static synchronized String snapshot() {
        if (EVENTS.isEmpty()) {
            return "No playback events yet.\nPlay a song, then come back here.";
        }
        StringBuilder sb = new StringBuilder();
        for (String e : EVENTS) {
            sb.append(e).append('\n');
        }
        return sb.toString().trim();
    }
}
