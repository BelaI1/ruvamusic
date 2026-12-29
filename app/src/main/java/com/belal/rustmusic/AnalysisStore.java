package com.belal.rustmusic;

import android.content.Context;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * On-device cache for Automix track analysis and per-pair transition
 * edits. Everything lives under filesDir/analysis: one small properties
 * file per analyzed track (named by the SHA-256 of its stable key) plus
 * one transitions file for editor adjustments. Loading happens on a
 * background thread at engine start; lookups are plain map reads, so the
 * UI thread never touches the disk. No analysis data leaves the phone.
 */
final class AnalysisStore {

    /** Analysis of one track, as produced by RustCore.nativeAnalyze. */
    static final class Analysis {
        float bpm;
        float beatPhaseSec;
        int tonic = -1;          // 0=C .. 11=B, -1 = unknown
        int mode;                // 1 = major, 0 = minor
        int camelotNumber;       // 1..12, 0 = unknown
        int camelotLetter;       // 0 = A (minor), 1 = B (major)
        float confidence;        // 0..1
        float energy;            // 0..1
        float introEndSec;
        float outroStartSec;
        float phraseBeats;
        float durationSec;       // seconds actually analyzed (<= 6 min)
        float[] peaks = new float[200]; // 0..1 waveform peaks
        /** Per-bucket band peaks: [0..200) low, [200..400) mid,
         *  [400..600) high, each 0..1. All zero on pre-v0.5 cache. */
        float[] bands = new float[600];
        /** False for the fast representative-window pass. BPM/key are
         *  usable immediately; waveform/intro/outro are refined later.
         *  Old cache files default to true (they were full decodes). */
        boolean complete = true;

        Analysis copy() {
            Analysis a = new Analysis();
            a.bpm = bpm;
            a.beatPhaseSec = beatPhaseSec;
            a.tonic = tonic;
            a.mode = mode;
            a.camelotNumber = camelotNumber;
            a.camelotLetter = camelotLetter;
            a.confidence = confidence;
            a.energy = energy;
            a.introEndSec = introEndSec;
            a.outroStartSec = outroStartSec;
            a.phraseBeats = phraseBeats;
            a.durationSec = durationSec;
            a.peaks = peaks.clone();
            a.bands = bands.clone();
            a.complete = complete;
            return a;
        }

        boolean hasBands() {
            for (float v : bands) {
                if (v > 0.01f) {
                    return true;
                }
            }
            return false;
        }

        boolean usable() {
            return bpm >= 30f && bpm <= 300f && durationSec > 5f
                    && !Float.isNaN(bpm);
        }

        String camelotLabel() {
            if (camelotNumber < 1 || camelotNumber > 12) {
                return "—";
            }
            return camelotNumber + (camelotLetter == 1 ? "B" : "A");
        }

        /** "128 BPM", or "127.5 BPM" when the fraction matters. */
        String bpmLabel() {
            if (!usable()) {
                return "—";
            }
            float rounded = Math.round(bpm);
            if (Math.abs(bpm - rounded) < 0.06f) {
                return ((int) rounded) + " BPM";
            }
            return String.format(Locale.US, "%.1f BPM", bpm);
        }

        /**
         * Builds an Analysis from the nativeAnalyze result layout:
         * [bpm, beatPhaseSec, tonic, mode, camelotNumber, camelotLetter,
         *  confidence, energy, introEndSec, outroStartSec, phraseBeats,
         *  durationSec, then 200 peaks]. Returns null when the result is
         * missing or unusable. trackDurationSec is the real track length:
         * when decoding was capped at 6 minutes the reported outro would
         * sit inside the analyzed window, so it is moved near the real
         * end instead of cutting a long song in the middle.
         */
        static Analysis fromNative(float[] r, float trackDurationSec) {
            if (r == null || r.length < 212) {
                return null;
            }
            Analysis a = new Analysis();
            a.bpm = r[0];
            a.beatPhaseSec = r[1];
            a.tonic = Math.round(r[2]);
            a.mode = Math.round(r[3]);
            a.camelotNumber = Math.round(r[4]);
            a.camelotLetter = Math.round(r[5]);
            a.confidence = clamp01(r[6]);
            a.energy = clamp01(r[7]);
            a.introEndSec = Math.max(0f, r[8]);
            a.outroStartSec = Math.max(0f, r[9]);
            a.phraseBeats = r[10];
            a.durationSec = r[11];
            for (int i = 0; i < 200; i++) {
                a.peaks[i] = clamp01(Math.abs(r[12 + i]));
            }
            if (r.length >= 812) {
                for (int i = 0; i < 600; i++) {
                    a.bands[i] = clamp01(Math.abs(r[212 + i]));
                }
            }
            if (!a.usable()) {
                return null;
            }
            if (trackDurationSec > a.durationSec + 5f) {
                // Truncated decode: the true outro is unknown, assume it
                // lives in the last ~20 seconds like most songs.
                a.outroStartSec = Math.max(a.outroStartSec,
                        trackDurationSec - 20f);
            }
            return a;
        }

        private static float clamp01(float v) {
            if (Float.isNaN(v)) {
                return 0f;
            }
            return Math.max(0f, Math.min(1f, v));
        }
    }

    /** A user-edited transition for one ordered pair of tracks. */
    static final class TransitionEdit {
        int preset;              // 0=Auto 1=Fade 2=Rise 3=BassSwap 4=EchoOut
                                 // 5=Custom 6=Blend 7=FilterSweep 8=DropCut
        int bars;                // 0=auto, else 2/4/8/16/32
        float exitSec = -1f;     // -1 = take the plan's suggestion
        float entrySec = -1f;
        float volIntensity = 1f; // 0..1 curve intensities from the editor
        float eqIntensity = 1f;
        float fxIntensity = 1f;
        // User-picked segments (v0.5): the part taken from each song.
        float fromStartSec = -1f; // -1 = track start
        float fromEndSec = -1f;   // -1 = track end; exit = end - mix
        float toEndSec = -1f;     // -1 = track end (entrySec = start)
        // User-drawn curves, 5 points each across the transition.
        float[] volOutPts = {1f, 0.85f, 0.5f, 0.15f, 0f};
        float[] volInPts = {0f, 0.15f, 0.5f, 0.85f, 1f};
        float[] eqPts = {1f, 0.6f, 0f, 0.6f, 1f};
        float[] fxPts = {0f, 0.4f, 0.8f, 0.4f, 0f};

        TransitionEdit copy() {
            TransitionEdit e = new TransitionEdit();
            e.preset = preset;
            e.bars = bars;
            e.exitSec = exitSec;
            e.entrySec = entrySec;
            e.volIntensity = volIntensity;
            e.eqIntensity = eqIntensity;
            e.fxIntensity = fxIntensity;
            e.fromStartSec = fromStartSec;
            e.fromEndSec = fromEndSec;
            e.toEndSec = toEndSec;
            e.volOutPts = volOutPts.clone();
            e.volInPts = volInPts.clone();
            e.eqPts = eqPts.clone();
            e.fxPts = fxPts.clone();
            return e;
        }

        String signature() {
            StringBuilder sb = new StringBuilder();
            sb.append(preset).append('/').append(bars).append('/')
                    .append(exitSec).append('/').append(entrySec)
                    .append('/').append(volIntensity).append('/')
                    .append(eqIntensity).append('/').append(fxIntensity)
                    .append('/').append(fromStartSec).append('/')
                    .append(fromEndSec).append('/').append(toEndSec);
            for (float[] pts : new float[][]{volOutPts, volInPts,
                    eqPts, fxPts}) {
                for (float v : pts) {
                    sb.append('/').append(v);
                }
            }
            return sb.toString();
        }
    }

    /** A user-saved custom mix: two songs, the parts taken from
     *  each, curves and preset. Titles are kept for display when a
     *  song has left the library. */
    static final class SavedMix {
        String id;
        String fromKey;
        String toKey;
        String fromTitle;
        String fromArtist;
        String toTitle;
        String toArtist;
        long createdMs;
        TransitionEdit edit = new TransitionEdit();

        SavedMix copy() {
            SavedMix m = new SavedMix();
            m.id = id;
            m.fromKey = fromKey;
            m.toKey = toKey;
            m.fromTitle = fromTitle;
            m.fromArtist = fromArtist;
            m.toTitle = toTitle;
            m.toArtist = toArtist;
            m.createdMs = createdMs;
            m.edit = edit == null ? new TransitionEdit() : edit.copy();
            return m;
        }
    }

    interface LoadListener {
        void onLoaded();
    }

    private final File dir;
    private final Map<String, Analysis> byKey = new HashMap<>();
    private final Map<String, TransitionEdit> edits = new HashMap<>();
    private final List<SavedMix> mixes = new ArrayList<>();
    private final ExecutorService writeExecutor =
            Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "rustmusic-analysis-store");
                    t.setDaemon(true);
                    return t;
                }
            });
    private volatile boolean loaded;

    AnalysisStore(Context context) {
        dir = new File(context.getFilesDir(), "analysis");
    }

    /**
     * Stable identity of a track for caching: source URI (or bundled raw
     * id) + duration + file size when known. The same file keeps the
     * same key across launches; a replaced file (different size or
     * duration) gets a fresh analysis instead of a stale one.
     */
    static String keyFor(PlayerEngine.Track track) {
        if (track == null) {
            return "null";
        }
        String base;
        if (track.isBundled()) {
            base = "raw:" + track.rawResId;
        } else if (track.uri != null) {
            base = track.uri.toString();
        } else {
            base = "id:" + track.id;
        }
        return base + "|" + track.durationMs + "|" + track.fileSize;
    }

    private static String pairKey(String fromKey, String toKey) {
        return fromKey + "\n" + toKey;
    }

    // ------------------------------------------------------------ loading

    void loadAsync(final LoadListener listener) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    loadAll();
                } catch (Throwable e) {
                    DiagLog.log("analysis cache load failed: " + e);
                }
                synchronized (AnalysisStore.this) {
                    loaded = true;
                    AnalysisStore.this.notifyAll();
                }
                if (listener != null) {
                    try {
                        listener.onLoaded();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "rustmusic-analysis-load");
        thread.setDaemon(true);
        thread.start();
    }

    boolean isLoaded() {
        return loaded;
    }

    /** Waits (background threads only) until the cache has loaded. */
    void awaitLoaded(long timeoutMs) {
        if (loaded) {
            return;
        }
        synchronized (this) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (!loaded) {
                long wait = deadline - System.currentTimeMillis();
                if (wait <= 0) {
                    return;
                }
                try {
                    wait(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void loadAll() {
        if (!dir.isDirectory()) {
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            String name = file.getName();
            try {
                if (name.endsWith(".analysis")) {
                    loadAnalysisFile(file);
                } else if (name.equals("transitions.properties")) {
                    loadTransitionsFile(file);
                } else if (name.equals("mixes.properties")) {
                    loadMixesFile(file);
                }
            } catch (Throwable ignored) {
                // One corrupt cache file must not lose the rest.
            }
        }
        DiagLog.log("analysis cache loaded: " + byKey.size()
                + " tracks, " + edits.size() + " transition edits");
    }

    private void loadAnalysisFile(File file) throws Exception {
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(file)) {
            p.load(in);
        }
        String key = p.getProperty("key");
        if (key == null) {
            return;
        }
        Analysis a = new Analysis();
        a.bpm = parseFloat(p.getProperty("bpm"), 0f);
        a.beatPhaseSec = parseFloat(p.getProperty("phase"), 0f);
        a.tonic = (int) parseFloat(p.getProperty("tonic"), -1f);
        a.mode = (int) parseFloat(p.getProperty("mode"), 0f);
        a.camelotNumber = (int) parseFloat(p.getProperty("camNum"), 0f);
        a.camelotLetter = (int) parseFloat(p.getProperty("camLetter"), 0f);
        a.confidence = parseFloat(p.getProperty("confidence"), 0f);
        a.energy = parseFloat(p.getProperty("energy"), 0f);
        a.introEndSec = parseFloat(p.getProperty("introEnd"), 0f);
        a.outroStartSec = parseFloat(p.getProperty("outroStart"), 0f);
        a.phraseBeats = parseFloat(p.getProperty("phraseBeats"), 0f);
        a.durationSec = parseFloat(p.getProperty("duration"), 0f);
        a.complete = !"0".equals(p.getProperty("complete", "1"));
        String peaks = p.getProperty("peaks", "");
        String[] parts = peaks.split(",");
        for (int i = 0; i < 200 && i < parts.length; i++) {
            a.peaks[i] = Analysis.clamp01(parseFloat(parts[i], 0f));
        }
        String[] bandParts = p.getProperty("bands", "").split(",");
        for (int i = 0; i < 600 && i < bandParts.length; i++) {
            a.bands[i] = Analysis.clamp01(parseFloat(bandParts[i], 0f));
        }
        if (a.usable()) {
            synchronized (byKey) {
                byKey.put(key, a);
            }
        }
    }

    private void loadTransitionsFile(File file) throws Exception {
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(file)) {
            p.load(in);
        }
        for (String name : p.stringPropertyNames()) {
            try {
                String pair = new String(Base64.decode(name,
                        Base64.URL_SAFE), StandardCharsets.UTF_8);
                String[] v = p.getProperty(name, "").split(",");
                if (v.length < 7) {
                    continue;
                }
                TransitionEdit e = new TransitionEdit();
                e.preset = (int) parseFloat(v[0], 0f);
                e.bars = (int) parseFloat(v[1], 0f);
                e.exitSec = parseFloat(v[2], -1f);
                e.entrySec = parseFloat(v[3], -1f);
                e.volIntensity = parseFloat(v[4], 1f);
                e.eqIntensity = parseFloat(v[5], 1f);
                e.fxIntensity = parseFloat(v[6], 1f);
                readEditTail(e, v, 7);
                synchronized (edits) {
                    edits.put(pair, e);
                }
            } catch (Throwable ignored) {
                // Skip malformed entries.
            }
        }
    }

    // ------------------------------------------------------------- access

    Analysis get(String key) {
        if (key == null) {
            return null;
        }
        synchronized (byKey) {
            return byKey.get(key);
        }
    }

    int size() {
        synchronized (byKey) {
            return byKey.size();
        }
    }

    /**
     * Stores an analysis in memory and on disk. Called from the
     * analyzer's background thread, so the file write is synchronous
     * there and never blocks the UI.
     */
    void put(String key, Analysis analysis) {
        if (key == null || analysis == null) {
            return;
        }
        synchronized (byKey) {
            byKey.put(key, analysis);
        }
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return;
            }
            Properties p = new Properties();
            p.setProperty("v", "1");
            p.setProperty("key", key);
            p.setProperty("bpm", Float.toString(analysis.bpm));
            p.setProperty("phase", Float.toString(analysis.beatPhaseSec));
            p.setProperty("tonic", Integer.toString(analysis.tonic));
            p.setProperty("mode", Integer.toString(analysis.mode));
            p.setProperty("camNum", Integer.toString(analysis.camelotNumber));
            p.setProperty("camLetter",
                    Integer.toString(analysis.camelotLetter));
            p.setProperty("confidence", Float.toString(analysis.confidence));
            p.setProperty("energy", Float.toString(analysis.energy));
            p.setProperty("introEnd", Float.toString(analysis.introEndSec));
            p.setProperty("outroStart",
                    Float.toString(analysis.outroStartSec));
            p.setProperty("phraseBeats",
                    Float.toString(analysis.phraseBeats));
            p.setProperty("duration", Float.toString(analysis.durationSec));
            p.setProperty("complete", analysis.complete ? "1" : "0");
            StringBuilder peaks = new StringBuilder(200 * 7);
            for (int i = 0; i < 200; i++) {
                if (i > 0) {
                    peaks.append(',');
                }
                peaks.append(String.format(Locale.US, "%.4f",
                        analysis.peaks[i]));
            }
            p.setProperty("peaks", peaks.toString());
            StringBuilder bands = new StringBuilder(600 * 7);
            for (int i = 0; i < 600; i++) {
                if (i > 0) {
                    bands.append(',');
                }
                bands.append(String.format(Locale.US, "%.4f",
                        analysis.bands[i]));
            }
            p.setProperty("bands", bands.toString());
            p.setProperty("v", "3");
            File file = new File(dir, sha256Hex(key) + ".analysis");
            File tmp = new File(dir, sha256Hex(key) + ".tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                p.store(out, "RuvaMusic Automix analysis");
            }
            if (!tmp.renameTo(file)) {
                // Rename can fail across filesystems; fall back to copy.
                try (InputStream in = new FileInputStream(tmp);
                     OutputStream out = new FileOutputStream(file)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable e) {
            DiagLog.log("analysis cache write failed: " + e);
        }
    }

    TransitionEdit editFor(String fromKey, String toKey) {
        synchronized (edits) {
            TransitionEdit e = edits.get(pairKey(fromKey, toKey));
            return e == null ? null : e.copy();
        }
    }

    /** Saves (or with edit == null, removes) a pair edit; disk write is
     *  queued on a background thread, memory updates immediately. */
    void putEdit(String fromKey, String toKey, TransitionEdit edit) {
        synchronized (edits) {
            if (edit == null) {
                edits.remove(pairKey(fromKey, toKey));
            } else {
                edits.put(pairKey(fromKey, toKey), edit.copy());
            }
        }
        try {
            writeExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    writeTransitionsFile();
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private void writeTransitionsFile() {
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return;
            }
            Properties p = new Properties();
            synchronized (edits) {
                for (Map.Entry<String, TransitionEdit> entry
                        : edits.entrySet()) {
                    String name = Base64.encodeToString(
                            entry.getKey().getBytes(StandardCharsets.UTF_8),
                            Base64.URL_SAFE | Base64.NO_WRAP);
                    TransitionEdit e = entry.getValue();
                    p.setProperty(name, editToString(e));
                }
            }
            File file = new File(dir, "transitions.properties");
            try (OutputStream out = new FileOutputStream(file)) {
                p.store(out, "RuvaMusic Automix transition edits");
            }
        } catch (Throwable e) {
            DiagLog.log("transition edits write failed: " + e);
        }
    }


    /** Serializes an edit: 7 legacy fields, then segment points and
     *  the four 5-point curves. Old files without the tail still load. */
    private static String editToString(TransitionEdit e) {
        StringBuilder sb = new StringBuilder();
        sb.append(e.preset).append(',').append(e.bars).append(',')
                .append(e.exitSec).append(',').append(e.entrySec)
                .append(',').append(e.volIntensity).append(',')
                .append(e.eqIntensity).append(',').append(e.fxIntensity)
                .append(',').append(e.fromStartSec).append(',')
                .append(e.fromEndSec).append(',').append(e.toEndSec);
        for (float[] pts : new float[][]{e.volOutPts, e.volInPts,
                e.eqPts, e.fxPts}) {
            for (int i = 0; i < 5; i++) {
                sb.append(',').append(pts != null && i < pts.length
                        ? pts[i] : 0f);
            }
        }
        return sb.toString();
    }

    private static void readEditTail(TransitionEdit e, String[] v,
                                     int offset) {
        if (v.length > offset + 2) {
            e.fromStartSec = parseFloat(v[offset], -1f);
            e.fromEndSec = parseFloat(v[offset + 1], -1f);
            e.toEndSec = parseFloat(v[offset + 2], -1f);
        }
        float[][] targets = {e.volOutPts, e.volInPts, e.eqPts, e.fxPts};
        int idx = offset + 3;
        for (float[] pts : targets) {
            for (int i = 0; i < 5 && idx < v.length; i++, idx++) {
                pts[i] = Analysis.clamp01(parseFloat(v[idx], pts[i]));
            }
        }
    }

    private static TransitionEdit editFromString(String value) {
        String[] v = value == null ? new String[0] : value.split(",");
        TransitionEdit e = new TransitionEdit();
        if (v.length < 7) {
            return e;
        }
        e.preset = (int) parseFloat(v[0], 0f);
        e.bars = (int) parseFloat(v[1], 0f);
        e.exitSec = parseFloat(v[2], -1f);
        e.entrySec = parseFloat(v[3], -1f);
        e.volIntensity = parseFloat(v[4], 1f);
        e.eqIntensity = parseFloat(v[5], 1f);
        e.fxIntensity = parseFloat(v[6], 1f);
        readEditTail(e, v, 7);
        return e;
    }

    private static String b64(String value) {
        return Base64.encodeToString(
                (value == null ? "" : value)
                        .getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP);
    }

    private static String unb64(String value) {
        try {
            return new String(Base64.decode(value, Base64.URL_SAFE),
                    StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "";
        }
    }

    private void loadMixesFile(File file) throws Exception {
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(file)) {
            p.load(in);
        }
        synchronized (mixes) {
            mixes.clear();
            for (String name : p.stringPropertyNames()) {
                try {
                    String[] v = p.getProperty(name, "").split(";", -1);
                    if (v.length < 9) {
                        continue;
                    }
                    SavedMix m = new SavedMix();
                    m.id = name;
                    m.fromKey = unb64(v[0]);
                    m.toKey = unb64(v[1]);
                    m.fromTitle = unb64(v[2]);
                    m.fromArtist = unb64(v[3]);
                    m.toTitle = unb64(v[4]);
                    m.toArtist = unb64(v[5]);
                    m.createdMs = (long) parseFloat(v[6], 0f);
                    m.edit = editFromString(v[7]);
                    mixes.add(m);
                } catch (Throwable ignored) {
                }
            }
            mixes.sort((a, b) -> Long.compare(b.createdMs, a.createdMs));
        }
    }

    List<SavedMix> savedMixes() {
        synchronized (mixes) {
            List<SavedMix> out = new ArrayList<>();
            for (SavedMix m : mixes) {
                out.add(m.copy());
            }
            return out;
        }
    }

    /** Saves or replaces a mix; disk write queued in background. */
    void putMix(SavedMix mix) {
        if (mix == null) {
            return;
        }
        synchronized (mixes) {
            mixes.removeIf(m -> m.id != null && m.id.equals(mix.id));
            mixes.add(0, mix.copy());
        }
        queueMixWrite();
    }

    void removeMix(String id) {
        synchronized (mixes) {
            mixes.removeIf(m -> m.id != null && m.id.equals(id));
        }
        queueMixWrite();
    }

    private void queueMixWrite() {
        try {
            writeExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    writeMixesFile();
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private void writeMixesFile() {
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return;
            }
            Properties p = new Properties();
            synchronized (mixes) {
                for (SavedMix m : mixes) {
                    p.setProperty(m.id, b64(m.fromKey) + ";"
                            + b64(m.toKey) + ";" + b64(m.fromTitle) + ";"
                            + b64(m.fromArtist) + ";" + b64(m.toTitle)
                            + ";" + b64(m.toArtist) + ";" + m.createdMs
                            + ";" + editToString(m.edit) + ";v1");
                }
            }
            File file = new File(dir, "mixes.properties");
            try (OutputStream out = new FileOutputStream(file)) {
                p.store(out, "RuvaMusic saved mixes");
            }
        } catch (Throwable e) {
            DiagLog.log("saved mixes write failed: " + e);
        }
    }

    // ------------------------------------------------------------- helpers

    private static float parseFloat(String value, float fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            float v = Float.parseFloat(value.trim());
            return Float.isNaN(v) ? fallback : v;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format(Locale.US, "%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Throwable e) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
