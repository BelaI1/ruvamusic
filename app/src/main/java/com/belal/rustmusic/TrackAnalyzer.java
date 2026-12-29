package com.belal.rustmusic;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Fast, non-blocking Automix analysis.
 *
 * <p>The old implementation decoded up to six minutes on one FIFO worker
 * and playback waited for it. This version deliberately separates
 * "ready to play/mix" from "perfect waveform":
 *
 * <ul>
 *   <li>two workers, with urgent pair/current/next jobs ahead of a
 *       whole-library batch and refinement behind quick analysis;</li>
 *   <li>a quick pass decodes one representative 45-second window via
 *       MediaExtractor.seekTo instead of the whole song, producing
 *       BPM/key/energy and a provisional waveform;</li>
 *   <li>a low-priority refinement pass later decodes the full track
 *       (capped at six minutes) and replaces the provisional result;</li>
 *   <li>old cached BPM/key values are never thrown away just because
 *       colored waveform bands are missing: a sparse-window pass fills
 *       only the bands;</li>
 *   <li>duplicate requests for the same track are coalesced and can
 *       promote a queued job;</li>
 *   <li>every decode has a deadline and returns the best partial PCM
 *       available instead of hanging on "Analyzing…".</li>
 * </ul>
 *
 * Nothing here blocks playback or the UI thread.
 */
final class TrackAnalyzer {

    interface Listener {
        void onProgress(int done, int total, String currentTitle,
                        int percent);

        void onTrackAnalyzed(PlayerEngine.Track track,
                             AnalysisStore.Analysis analysis,
                             boolean cancelled);

        void onBatchFinished(boolean cancelled, int done, int total);
    }

    static final int TARGET_RATE = 11025;
    private static final int MAX_SAMPLES = TARGET_RATE * 360;
    private static final int WORKERS = 2;
    private static final float QUICK_SECONDS = 45f;
    private static final long QUICK_TIMEOUT_MS = 20_000;
    private static final long FULL_TIMEOUT_MS = 60_000;
    private static final long BANDS_TIMEOUT_MS = 25_000;

    private static final int STAGE_QUICK = 0;
    private static final int STAGE_REFINE = 1;

    private static final int P_URGENT_QUICK = 0;
    private static final int P_NORMAL_QUICK = 1;
    private static final int P_URGENT_REFINE = 2;
    private static final int P_NORMAL_REFINE = 3;

    private static final class Job {
        final PlayerEngine.Track track;
        final String key;
        final int generation;
        final boolean urgent;
        int stage;
        int priority;
        long sequence;
        /** Work units reserved in the batch total (quick + refine). */
        int units;
        volatile float progress;

        Job(PlayerEngine.Track track, String key, int generation,
            boolean urgent, int stage, int priority, int units) {
            this.track = track;
            this.key = key;
            this.generation = generation;
            this.urgent = urgent;
            this.stage = stage;
            this.priority = priority;
            this.units = units;
        }
    }

    private final Context appContext;
    private final AnalysisStore store;
    private final Object lock = new Object();
    private final PriorityQueue<Job> queue = new PriorityQueue<>(
            Comparator.comparingInt((Job j) -> j.priority)
                    .thenComparingLong(j -> j.sequence));
    private final Map<String, Job> queuedByKey = new HashMap<>();
    private final Map<String, Job> runningByKey = new HashMap<>();
    private Listener listener;
    private int batchDone;
    private int batchTotal;
    private long nextSequence;
    private volatile int cancelGeneration;
    private boolean workersStarted;
    private long lastProgressNotifyMs;
    private int lastProgressPercent = -1;
    private static volatile boolean nativeBroken;

    TrackAnalyzer(Context context, AnalysisStore store) {
        appContext = context.getApplicationContext();
        this.store = store;
    }

    void enqueue(List<PlayerEngine.Track> tracks, Listener newListener) {
        enqueue(tracks, newListener, false, 0);
    }

    /**
     * @param urgent      promote every track in this request
     * @param urgentCount promote only the first N tracks (current/next)
     */
    void enqueue(List<PlayerEngine.Track> tracks, Listener newListener,
                 boolean urgent, int urgentCount) {
        if (tracks == null || tracks.isEmpty()) {
            return;
        }
        synchronized (lock) {
            if (newListener != null) {
                listener = newListener;
            }
            ensureWorkersLocked();
            for (int i = 0; i < tracks.size(); i++) {
                PlayerEngine.Track track = tracks.get(i);
                if (track == null) {
                    continue;
                }
                boolean isUrgent = urgent || i < urgentCount;
                String key = AnalysisStore.keyFor(track);
                Job queued = queuedByKey.get(key);
                if (queued != null) {
                    int wanted = priorityFor(queued.stage, isUrgent);
                    if (wanted < queued.priority) {
                        queue.remove(queued);
                        queued.priority = wanted;
                        queue.add(queued);
                    }
                    continue;
                }
                if (runningByKey.containsKey(key)) {
                    continue;
                }
                AnalysisStore.Analysis existing = store.get(key);
                if (existing != null && existing.complete
                        && existing.hasBands()) {
                    continue;
                }
                int stage;
                int units;
                if (existing != null && existing.usable()) {
                    // Quick result already usable, or old cache missing
                    // only bands: one background refinement unit.
                    stage = STAGE_REFINE;
                    units = 1;
                } else {
                    stage = STAGE_QUICK;
                    units = 2; // quick + full refinement
                }
                Job job = new Job(track, key, cancelGeneration, isUrgent,
                        stage, priorityFor(stage, isUrgent), units);
                job.sequence = nextSequence++;
                queue.add(job);
                queuedByKey.put(key, job);
                batchTotal += units;
            }
            lock.notifyAll();
        }
        notifyProgress(true);
    }

    private int priorityFor(int stage, boolean urgent) {
        if (stage == STAGE_QUICK) {
            return urgent ? P_URGENT_QUICK : P_NORMAL_QUICK;
        }
        return urgent ? P_URGENT_REFINE : P_NORMAL_REFINE;
    }

    private void ensureWorkersLocked() {
        if (workersStarted) {
            return;
        }
        workersStarted = true;
        for (int i = 0; i < WORKERS; i++) {
            Thread worker = new Thread(this::workerLoop,
                    "rustmusic-analyzer-" + i);
            worker.setDaemon(true);
            // Analysis must never starve playback/UI on small phones.
            worker.setPriority(Thread.NORM_PRIORITY - 1);
            worker.start();
        }
    }

    /** Drops queued work and aborts running decodes. Playback continues. */
    void cancelAll() {
        Listener toNotify = null;
        int done;
        int total;
        synchronized (lock) {
            cancelGeneration++;
            queue.clear();
            queuedByKey.clear();
            if (runningByKey.isEmpty() && batchTotal > 0) {
                toNotify = listener;
                done = batchDone;
                total = batchTotal;
                batchDone = 0;
                batchTotal = 0;
                lastProgressPercent = -1;
            } else {
                // Running workers observe the generation change, abort,
                // and the last one reports the finished batch.
                done = batchDone;
                total = batchTotal;
            }
            lock.notifyAll();
        }
        if (toNotify != null) {
            try {
                toNotify.onBatchFinished(true, done, total);
            } catch (Throwable ignored) {
            }
        }
    }

    boolean isBusy() {
        synchronized (lock) {
            return !runningByKey.isEmpty() || !queue.isEmpty();
        }
    }

    boolean isQueuedOrRunning(String key) {
        synchronized (lock) {
            return queuedByKey.containsKey(key)
                    || runningByKey.containsKey(key);
        }
    }

    int batchDone() {
        synchronized (lock) {
            return batchDone;
        }
    }

    int batchTotal() {
        synchronized (lock) {
            return batchTotal;
        }
    }

    int batchPercent() {
        synchronized (lock) {
            return percentLocked();
        }
    }

    private int percentLocked() {
        if (batchTotal <= 0) {
            return 100;
        }
        float work = batchDone;
        for (Job job : runningByKey.values()) {
            work += Math.max(0f, Math.min(1f, job.progress));
        }
        return Math.max(0, Math.min(100,
                Math.round(work * 100f / batchTotal)));
    }

    private void notifyProgress(boolean force) {
        Listener current;
        int done;
        int total;
        int percent;
        String title = null;
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            percent = percentLocked();
            if (!force && percent == lastProgressPercent
                    && now - lastProgressNotifyMs < 500) {
                return;
            }
            if (!force && now - lastProgressNotifyMs < 150) {
                return;
            }
            lastProgressNotifyMs = now;
            lastProgressPercent = percent;
            current = listener;
            done = batchDone;
            total = batchTotal;
            for (Job job : runningByKey.values()) {
                title = job.track.title;
                break;
            }
            if (title == null && !queue.isEmpty()) {
                title = queue.peek().track.title;
            }
        }
        if (current != null && total > 0) {
            try {
                current.onProgress(done, total, title, percent);
            } catch (Throwable ignored) {
            }
        }
    }

    // -------------------------------------------------------------- worker

    private void workerLoop() {
        while (true) {
            Job job;
            Listener finishedListener = null;
            int finishedDone = 0;
            int finishedTotal = 0;
            boolean finishedCancelled = false;
            synchronized (lock) {
                while (queue.isEmpty()) {
                    if (runningByKey.isEmpty() && batchTotal > 0) {
                        finishedListener = listener;
                        finishedDone = batchDone;
                        finishedTotal = batchTotal;
                        finishedCancelled = false;
                        batchDone = 0;
                        batchTotal = 0;
                        lastProgressPercent = -1;
                        break;
                    }
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (finishedListener != null) {
                    job = null;
                } else {
                    job = queue.poll();
                    if (job != null) {
                        queuedByKey.remove(job.key, job);
                        runningByKey.put(job.key, job);
                    }
                }
            }
            if (finishedListener != null) {
                try {
                    finishedListener.onBatchFinished(finishedCancelled,
                            finishedDone, finishedTotal);
                } catch (Throwable ignored) {
                }
                continue;
            }
            if (job == null) {
                continue;
            }
            notifyProgress(true);
            int completedUnits = process(job);
            Listener batchListener = null;
            int done = 0;
            int total = 0;
            boolean cancelled = false;
            synchronized (lock) {
                runningByKey.remove(job.key, job);
                if (job.generation == cancelGeneration) {
                    batchDone += Math.max(0,
                            Math.min(job.units, completedUnits));
                }
                if (queue.isEmpty() && runningByKey.isEmpty()
                        && batchTotal > 0) {
                    batchListener = listener;
                    done = batchDone;
                    total = batchTotal;
                    cancelled = job.generation != cancelGeneration;
                    batchDone = 0;
                    batchTotal = 0;
                    lastProgressPercent = -1;
                }
                lock.notifyAll();
            }
            notifyProgress(true);
            if (batchListener != null) {
                try {
                    batchListener.onBatchFinished(cancelled, done, total);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** Schedules refinement using the unit already reserved by quick. */
    private void scheduleRefinement(Job source) {
        synchronized (lock) {
            if (source.generation != cancelGeneration
                    || queuedByKey.containsKey(source.key)) {
                return;
            }
            Job refine = new Job(source.track, source.key,
                    source.generation, source.urgent, STAGE_REFINE,
                    priorityFor(STAGE_REFINE, source.urgent), 1);
            refine.sequence = nextSequence++;
            queue.add(refine);
            queuedByKey.put(refine.key, refine);
            lock.notifyAll();
        }
    }

    /** Returns how many reserved work units this job completed. */
    private int process(Job job) {
        long started = SystemClock.elapsedRealtime();
        AnalysisStore.Analysis analysis = null;
        int completed = job.units;
        try {
            store.awaitLoaded(3_000);
            AnalysisStore.Analysis existing = store.get(job.key);
            if (existing != null && existing.complete
                    && existing.hasBands()) {
                analysis = existing;
            } else if (job.stage == STAGE_REFINE) {
                analysis = refine(job, existing);
            } else if (existing != null && existing.usable()) {
                // Became available while queued. Keep it usable now and
                // refine/bands in the background.
                analysis = existing;
                scheduleRefinement(job);
                completed = 1;
            } else {
                QuickResult quick = quickAnalyze(job);
                if (quick != null) {
                    analysis = quick.analysis;
                    if (quick.complete) {
                        completed = job.units;
                    } else {
                        scheduleRefinement(job);
                        completed = 1;
                    }
                }
            }
        } catch (Throwable e) {
            DiagLog.log("analysis error \"" + job.track.title + "\": " + e);
            analysis = store.get(job.key);
        }
        job.progress = 1f;
        Listener current;
        synchronized (lock) {
            current = listener;
        }
        if (current != null) {
            try {
                current.onTrackAnalyzed(job.track, analysis,
                        job.generation != cancelGeneration);
            } catch (Throwable ignored) {
            }
        }
        DiagLog.log("analysis " + (job.stage == STAGE_QUICK
                ? "quick" : "refine") + " \"" + job.track.title
                + "\" " + (SystemClock.elapsedRealtime() - started)
                + "ms" + (analysis == null ? " failed"
                : " " + analysis.bpmLabel() + " "
                + analysis.camelotLabel()
                + (analysis.complete ? " complete" : " provisional")));
        return completed;
    }

    private static final class QuickResult {
        final AnalysisStore.Analysis analysis;
        final boolean complete;

        QuickResult(AnalysisStore.Analysis analysis, boolean complete) {
            this.analysis = analysis;
            this.complete = complete;
        }
    }

    private QuickResult quickAnalyze(Job job) {
        if (nativeBroken) {
            return null;
        }
        float duration = trackDurationSec(job.track);
        boolean wholeTrack = duration <= 0f || duration <= 75f;
        float start = 0f;
        float end = duration;
        if (!wholeTrack) {
            start = Math.max(0f, Math.min(duration * 0.22f,
                    duration - QUICK_SECONDS - 5f));
            end = Math.min(duration, start + QUICK_SECONDS);
        }
        float[] pcm = decodeSegment(job, start, end, QUICK_TIMEOUT_MS,
                0f, 0.9f);
        AnalysisStore.Analysis analysis = nativeAnalysis(job, pcm, duration);
        if (analysis == null && !wholeTrack
                && job.generation == cancelGeneration) {
            // Some containers do not seek reliably. A full decode is
            // still background-only and playback has already started.
            pcm = decodeSegment(job, 0f, duration, FULL_TIMEOUT_MS,
                    0f, 0.95f);
            analysis = nativeAnalysis(job, pcm, duration);
            wholeTrack = analysis != null;
            start = 0f;
        }
        if (analysis == null) {
            return null;
        }
        if (!wholeTrack) {
            // Translate segment-relative values into track time. The
            // waveform is provisional until refinement; BPM/key are
            // already useful for the transition.
            float beat = analysis.bpm > 0f ? 60f / analysis.bpm : 0f;
            if (beat > 0f) {
                analysis.beatPhaseSec =
                        (start + analysis.beatPhaseSec) % beat;
            }
            analysis.introEndSec = Math.min(
                    Math.max(0f, duration / 4f), 20f);
            analysis.outroStartSec = Math.max(analysis.introEndSec,
                    duration - 20f);
            analysis.durationSec = duration;
            analysis.complete = false;
        } else {
            analysis.complete = true;
        }
        store.put(job.key, analysis);
        job.progress = 0.98f;
        notifyProgress(false);
        return new QuickResult(analysis, wholeTrack);
    }

    private AnalysisStore.Analysis refine(Job job,
                                          AnalysisStore.Analysis existing) {
        if (existing != null && existing.usable()
                && !existing.hasBands()) {
            // Preserve old BPM/key exactly; only fill colored bands.
            AnalysisStore.Analysis merged = fillBands(job, existing);
            if (merged != null) {
                merged.complete = true;
                store.put(job.key, merged);
                return merged;
            }
            // Bands are cosmetic. Never lose a usable old analysis or
            // loop forever trying to recreate it.
            existing.complete = true;
            store.put(job.key, existing);
            return existing;
        }
        if (nativeBroken) {
            return existing;
        }
        float duration = trackDurationSec(job.track);
        float[] pcm = decodeSegment(job, 0f,
                Math.min(duration > 0f ? duration : 360f, 360f),
                FULL_TIMEOUT_MS, 0f, 0.95f);
        AnalysisStore.Analysis full = nativeAnalysis(job, pcm, duration);
        if (full == null) {
            return existing;
        }
        full.complete = true;
        store.put(job.key, full);
        return full;
    }

    private AnalysisStore.Analysis nativeAnalysis(Job job, float[] pcm,
                                                  float duration) {
        if (pcm == null || pcm.length <= TARGET_RATE * 5) {
            return null;
        }
        try {
            float[] result = RustCore.nativeAnalyze(pcm, TARGET_RATE);
            return AnalysisStore.Analysis.fromNative(result, duration);
        } catch (Throwable e) {
            nativeBroken = true;
            DiagLog.log("nativeAnalyze unavailable: " + e);
            return null;
        }
    }

    private float trackDurationSec(PlayerEngine.Track track) {
        return track != null && track.durationMs > 0
                ? track.durationMs / 1000f : 0f;
    }

    // --------------------------------------------------------- sparse bands

    /**
     * Fills low/mid/high waveform bands from twelve short windows spread
     * across the song. This is roughly 18 seconds of audio instead of a
     * full re-decode, and it does not touch cached BPM/key/peaks.
     */
    private AnalysisStore.Analysis fillBands(
            Job job, AnalysisStore.Analysis existing) {
        float duration = trackDurationSec(job.track);
        if (duration <= 0f) {
            duration = existing.durationSec;
        }
        if (duration <= 0f) {
            return null;
        }
        int windows = duration < 60f ? 6 : 12;
        float windowSec = Math.min(1.5f, duration / windows);
        float[][] sampled = new float[3][windows];
        boolean[] have = new boolean[windows];
        long deadline = SystemClock.elapsedRealtime() + BANDS_TIMEOUT_MS;
        for (int i = 0; i < windows; i++) {
            if (job.generation != cancelGeneration
                    || SystemClock.elapsedRealtime() > deadline) {
                break;
            }
            float center = duration * (i + 0.5f) / windows;
            float start = Math.max(0f, center - windowSec / 2f);
            float end = Math.min(duration, start + windowSec);
            long remaining = Math.max(1_000L,
                    deadline - SystemClock.elapsedRealtime());
            float[] pcm = decodeSegment(job, start, end, remaining,
                    i / (float) windows, 1f / windows);
            if (pcm == null || pcm.length < TARGET_RATE / 4) {
                continue;
            }
            float[] rms = bandRms(pcm);
            for (int b = 0; b < 3; b++) {
                sampled[b][i] = rms[b];
            }
            have[i] = true;
        }
        int haveCount = 0;
        for (boolean h : have) {
            if (h) {
                haveCount++;
            }
        }
        if (haveCount < Math.max(2, windows / 3)) {
            return null;
        }
        AnalysisStore.Analysis merged = existing.copy();
        for (int b = 0; b < 3; b++) {
            float max = 0f;
            for (int i = 0; i < windows; i++) {
                if (have[i]) {
                    max = Math.max(max, sampled[b][i]);
                }
            }
            for (int bucket = 0; bucket < 200; bucket++) {
                float pos = (bucket + 0.5f) * windows / 200f - 0.5f;
                float value = interpolate(sampled[b], have, pos);
                merged.bands[b * 200 + bucket] = max > 0f
                        ? Math.max(0f, Math.min(1f, value / max)) : 0f;
            }
        }
        return merged;
    }

    private float interpolate(float[] values, boolean[] have, float pos) {
        int lo = (int) Math.floor(pos);
        int hi = lo + 1;
        lo = Math.max(0, Math.min(values.length - 1, lo));
        hi = Math.max(0, Math.min(values.length - 1, hi));
        if (!have[lo] && !have[hi]) {
            // Nearest available window.
            int best = -1;
            float bestDistance = Float.MAX_VALUE;
            for (int i = 0; i < values.length; i++) {
                if (have[i] && Math.abs(i - pos) < bestDistance) {
                    best = i;
                    bestDistance = Math.abs(i - pos);
                }
            }
            return best < 0 ? 0f : values[best];
        }
        if (!have[lo]) {
            return values[hi];
        }
        if (!have[hi] || lo == hi) {
            return values[lo];
        }
        float frac = Math.max(0f, Math.min(1f, pos - lo));
        return values[lo] + (values[hi] - values[lo]) * frac;
    }

    private float[] bandRms(float[] pcm) {
        float alphaLow = alpha(250f);
        float alphaMid = alpha(2500f);
        float lpLow = 0f;
        float lpMid = 0f;
        double[] sums = new double[3];
        for (float x : pcm) {
            float v = Float.isNaN(x) ? 0f : x;
            lpLow += alphaLow * (v - lpLow);
            lpMid += alphaMid * (v - lpMid);
            float[] parts = {lpLow, lpMid - lpLow, v - lpMid};
            for (int b = 0; b < 3; b++) {
                sums[b] += (double) parts[b] * parts[b];
            }
        }
        float[] out = new float[3];
        for (int b = 0; b < 3; b++) {
            out[b] = pcm.length == 0 ? 0f
                    : (float) Math.sqrt(sums[b] / pcm.length);
        }
        return out;
    }

    private float alpha(float cutoff) {
        float x = 2f * (float) Math.PI * cutoff / TARGET_RATE;
        return x / (x + 1f);
    }

    // -------------------------------------------------------------- decode

    /**
     * Decodes [startSec,endSec) to mono 11025 Hz. Seeking is the key
     * speed win for quick analysis. On deadline, returns partial PCM if
     * at least five seconds were captured.
     */
    private float[] decodeSegment(Job job, float startSec, float endSec,
                                  long timeoutMs, float progressBase,
                                  float progressRange) {
        PlayerEngine.Track track = job.track;
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        AssetFileDescriptor afd = null;
        Resampler resampler = new Resampler();
        try {
            if (track.isBundled()) {
                afd = appContext.getResources()
                        .openRawResourceFd(track.rawResId);
                if (afd == null) {
                    return null;
                }
                extractor.setDataSource(afd.getFileDescriptor(),
                        afd.getStartOffset(), afd.getLength());
            } else if (track.uri != null) {
                extractor.setDataSource(appContext, track.uri, null);
            } else {
                return null;
            }
            int audioTrack = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat candidate = extractor.getTrackFormat(i);
                String mime = candidate.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i;
                    format = candidate;
                    break;
                }
            }
            if (audioTrack < 0 || format == null) {
                return null;
            }
            extractor.selectTrack(audioTrack);
            if (startSec > 0.25f) {
                extractor.seekTo((long) (startSec * 1_000_000f),
                        MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            }
            String mime = format.getString(MediaFormat.KEY_MIME);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            int sampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            int pcmEncoding = 2;
            resampler.setInputRate(sampleRate);

            float wantedSec = endSec > startSec
                    ? endSec - startSec : 360f;
            int wantedSamples = Math.min(MAX_SAMPLES,
                    Math.max(TARGET_RATE * 6,
                            Math.round(wantedSec * TARGET_RATE)));
            resampler.setLimit(wantedSamples);

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            long started = SystemClock.elapsedRealtime();
            long lastProgressMs = 0;
            while (!outputDone) {
                if (job.generation != cancelGeneration) {
                    return null;
                }
                long now = SystemClock.elapsedRealtime();
                if (now - started > timeoutMs) {
                    DiagLog.log("analysis decode deadline \""
                            + track.title + "\" captured="
                            + resampler.count() / TARGET_RATE + "s");
                    break;
                }
                if (now - lastProgressMs > 150) {
                    lastProgressMs = now;
                    float fraction = wantedSamples <= 0 ? 0f
                            : resampler.count() / (float) wantedSamples;
                    job.progress = Math.max(0f, Math.min(1f,
                            progressBase + progressRange
                                    * Math.min(1f, fraction)));
                    notifyProgress(false);
                }

                // Feed every input buffer the codec can take, then drain
                // every output buffer. The old one-in/one-out loop with
                // 10ms waits could crawl on some decoders.
                boolean progressed = false;
                while (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(0);
                    if (inIndex < 0) {
                        break;
                    }
                    progressed = true;
                    ByteBuffer in = codec.getInputBuffer(inIndex);
                    if (in == null) {
                        return partial(resampler);
                    }
                    long sampleTimeUs = extractor.getSampleTime();
                    if (endSec > 0f && sampleTimeUs >= 0
                            && sampleTimeUs > endSec * 1_000_000f) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                        break;
                    }
                    int size = extractor.readSampleData(in, 0);
                    if (size < 0) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    } else {
                        codec.queueInputBuffer(inIndex, 0, size,
                                Math.max(0L, sampleTimeUs), 0);
                        extractor.advance();
                    }
                }

                while (true) {
                    int outIndex = codec.dequeueOutputBuffer(info, 0);
                    if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        progressed = true;
                        MediaFormat outFormat = codec.getOutputFormat();
                        if (outFormat.containsKey(
                                MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFormat.getInteger(
                                    MediaFormat.KEY_SAMPLE_RATE);
                            resampler.setInputRate(sampleRate);
                        }
                        if (outFormat.containsKey(
                                MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFormat.getInteger(
                                    MediaFormat.KEY_CHANNEL_COUNT);
                        }
                        if (outFormat.containsKey(
                                MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFormat.getInteger(
                                    MediaFormat.KEY_PCM_ENCODING);
                        }
                        continue;
                    }
                    if (outIndex < 0) {
                        break;
                    }
                    progressed = true;
                    if (info.size > 0) {
                        ByteBuffer out = codec.getOutputBuffer(outIndex);
                        if (out != null) {
                            out.position(info.offset);
                            out.limit(info.offset + info.size);
                            feedPcm(out, channels, pcmEncoding, resampler);
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags
                            & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            || resampler.full()) {
                        outputDone = true;
                        break;
                    }
                }
                if (!progressed && !outputDone) {
                    // Brief wait only when the codec truly has nothing.
                    int outIndex = codec.dequeueOutputBuffer(info, 2_000);
                    if (outIndex >= 0) {
                        if (info.size > 0) {
                            ByteBuffer out = codec.getOutputBuffer(outIndex);
                            if (out != null) {
                                out.position(info.offset);
                                out.limit(info.offset + info.size);
                                feedPcm(out, channels, pcmEncoding,
                                        resampler);
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false);
                        if ((info.flags
                                & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                                || resampler.full()) {
                            outputDone = true;
                        }
                    } else if (outIndex
                            == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat outFormat = codec.getOutputFormat();
                        if (outFormat.containsKey(
                                MediaFormat.KEY_SAMPLE_RATE)) {
                            resampler.setInputRate(outFormat.getInteger(
                                    MediaFormat.KEY_SAMPLE_RATE));
                        }
                        if (outFormat.containsKey(
                                MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFormat.getInteger(
                                    MediaFormat.KEY_CHANNEL_COUNT);
                        }
                        if (outFormat.containsKey(
                                MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFormat.getInteger(
                                    MediaFormat.KEY_PCM_ENCODING);
                        }
                    }
                }
            }
            return partial(resampler);
        } catch (Throwable e) {
            DiagLog.log("analysis decode failed \"" + track.title
                    + "\": " + e);
            return partial(resampler);
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
            try {
                extractor.release();
            } catch (Throwable ignored) {
            }
            if (afd != null) {
                try {
                    afd.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private float[] partial(Resampler resampler) {
        return resampler.count() > TARGET_RATE * 5
                ? resampler.toArray() : null;
    }

    private void feedPcm(ByteBuffer buffer, int channels, int pcmEncoding,
                         Resampler resampler) {
        int ch = Math.max(1, channels);
        buffer.order(ByteOrder.nativeOrder());
        if (pcmEncoding == 4) {
            FloatBuffer floats = buffer.asFloatBuffer();
            int frames = floats.remaining() / ch;
            for (int frame = 0; frame < frames && !resampler.full();
                    frame++) {
                float sum = 0f;
                for (int c = 0; c < ch; c++) {
                    sum += floats.get(frame * ch + c);
                }
                resampler.add(sum / ch);
            }
        } else if (pcmEncoding == 3) {
            int frames = buffer.remaining() / ch;
            int base = buffer.position();
            for (int frame = 0; frame < frames && !resampler.full();
                    frame++) {
                float sum = 0f;
                for (int c = 0; c < ch; c++) {
                    int v = buffer.get(base + frame * ch + c) & 0xff;
                    sum += (v - 128) / 128f;
                }
                resampler.add(sum / ch);
            }
        } else {
            ShortBuffer shorts = buffer.asShortBuffer();
            int frames = shorts.remaining() / ch;
            for (int frame = 0; frame < frames && !resampler.full();
                    frame++) {
                float sum = 0f;
                for (int c = 0; c < ch; c++) {
                    sum += shorts.get(frame * ch + c) / 32768f;
                }
                resampler.add(sum / ch);
            }
        }
    }

    /** Streaming mono resampler to 11025 Hz by linear interpolation. */
    private static final class Resampler {
        private float[] out = new float[TARGET_RATE * 30];
        private int outCount;
        private int limit = MAX_SAMPLES;
        private double step = 4.0;
        private double nextOutPos;
        private long inCount;
        private float prev;

        void setInputRate(int rate) {
            if (rate > 0) {
                step = (double) rate / TARGET_RATE;
            }
        }

        void setLimit(int samples) {
            limit = Math.max(TARGET_RATE, Math.min(MAX_SAMPLES, samples));
        }

        int count() {
            return outCount;
        }

        boolean full() {
            return outCount >= limit;
        }

        void add(float sample) {
            long index = inCount++;
            if (index == 0) {
                emit(sample);
                nextOutPos = step;
                prev = sample;
                return;
            }
            while (nextOutPos <= index && !full()) {
                double frac = nextOutPos - (index - 1);
                emit(prev + (sample - prev) * (float) frac);
                nextOutPos += step;
            }
            prev = sample;
        }

        private void emit(float sample) {
            if (outCount >= limit) {
                return;
            }
            if (outCount == out.length) {
                float[] bigger = new float[Math.min(limit,
                        out.length * 2)];
                System.arraycopy(out, 0, bigger, 0, outCount);
                out = bigger;
            }
            out[outCount++] = sample;
        }

        float[] toArray() {
            float[] result = new float[outCount];
            System.arraycopy(out, 0, result, 0, outCount);
            return result;
        }
    }

    List<PlayerEngine.Track> queuedTracks() {
        synchronized (lock) {
            List<Job> jobs = new ArrayList<>(queue);
            jobs.sort(Comparator.comparingInt((Job j) -> j.priority)
                    .thenComparingLong(j -> j.sequence));
            List<PlayerEngine.Track> result = new ArrayList<>();
            for (Job job : jobs) {
                result.add(job.track);
            }
            return result;
        }
    }
}
