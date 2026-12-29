package com.belal.rustmusic;

/**
 * Thin JNI facade for the Rust core (librustmusic_core.so).
 * Playlist state, shuffle/repeat, waveform heights, progress math,
 * time formatting, accent color and spring easing all live in Rust.
 */
final class RustCore {
    static {
        System.loadLibrary("rustmusic_core");
    }

    private RustCore() {
    }

    static native void setPlaylistSize(int count);

    static native int setCurrent(int index);

    static native int current();

    /** auto=true when a track ended by itself; returns -1 to stop. */
    static native int nextTrack(boolean auto);

    static native int prevTrack();

    static native boolean toggleShuffle();

    static native boolean shuffleOn();

    /**
     * Smart Shuffle: plan the shuffle next track ahead of time so
     * Automix can prepare a beat-matched transition. Invalid index
     * (or the current track) clears the plan; returns the stored plan.
     */
    static native int setPlannedNext(int index);

    /** The planned shuffle next position, or -1 when none is planned. */
    static native int plannedNext();

    /** Cycles off -> all -> one -> off, returns the new mode. */
    static native int cycleRepeat();

    static native int repeatMode();

    /** Waveform bar height, 0..1. */
    static native float barHeight(int bar, long timeMs, boolean playing, int seed);

    static native int progressPermille(long positionMs, long durationMs);

    static native String formatTime(long ms);

    static native String formatRemaining(long positionMs, long durationMs);

    /** Accent ARGB derived from the artwork's average color. */
    static native int accentColor(int r, int g, int b);

    /** Damped spring easing, 0..1 in, slight overshoot out. */
    static native float easeSpring(float t);

    /**
     * What nextTrack(auto) would return, without changing any state.
     * -1 when playback would stop, or when shuffle has no planned
     * next track yet (Smart Shuffle plans one ahead of time).
     */
    static native int peekNext(boolean auto);

    /**
     * Equal-power crossfade gain for fade progress t (0..1):
     * incoming rises 0 -> 1, outgoing falls 1 -> 0.
     */
    static native float crossfadeGain(float t, boolean incoming);

    /**
     * Crossfade gain in a mix style: 0 = smooth equal-power (same as
     * crossfadeGain), 1 = linear, 2 = sharp (fast takeover at the
     * start of the fade). Unknown styles fall back to smooth.
     */
    static native float crossfadeGainStyle(float t, boolean incoming, int style);

    /** Wake-up alarm fade-in gain, smoothstep 0..1 (v0.16.0). */
    static native float nativeAlarmFadeGain(float t);

    /**
     * Manual reorder (v0.17.0): target index for moving the item at
     * {@code from} one step in {@code delta}'s direction in a list of
     * {@code len}, or -1 when the move is impossible.
     */
    static native int nativeReorderTarget(int len, int from, int delta);

    /**
     * Pinned-item key kind (v0.20.0, folders v0.21.0):
     * "song:&lt;id&gt;", "playlist:&lt;name&gt;", "album:&lt;name&gt;",
     * "artist:&lt;name&gt;" or "folder:&lt;name&gt;" -> 1/2/3/4/5,
     * anything else 0.
     */
    static native int nativePinnedKeyKind(String key);

    /**
     * Home-screen widget layout tier (v0.18.0) for a size in dp:
     * 0 compact, 1 standard capsule, 2 large with Made for You.
     */
    static native int nativeWidgetLayoutTier(int minWidthDp,
            int minHeightDp);

    /** EQ preset band level in millibels; preset 0..8, band 0..4. */
    static native int eqPresetBand(int presetIndex, int band);

    /**
     * Automix analysis of mono PCM (expected sampleRate 11025).
     * Returns float[812]: [0]=bpm (0 if unknown), [1]=beatPhaseSec,
     * [2]=tonic (0=C..11=B, -1 if unknown), [3]=mode (1=major, 0=minor),
     * [4]=camelotNumber (1..12), [5]=camelotLetter (0=A, 1=B),
     * [6]=confidence 0..1, [7]=energy 0..1, [8]=introEndSec,
     * [9]=outroStartSec, [10]=phraseBeats (16 or 32), [11]=durationSec,
     * [12..212]=200 waveform peaks, then 200 low, 200 mid and
     * 200 high band peaks for the colored editor waveform.
     */
    public static native float[] nativeAnalyze(float[] pcm, int sampleRate);

    /** User-drawn curve: y points evenly spaced across t 0..1. */
    public static native float nativeCustomCurve(float[] points, float t);

    /**
     * Plan a transition from track A (outgoing) to track B (incoming).
     * preset: 0=Auto, 1=Fade, 2=Rise, 3=BassSwap, 4=EchoOut.
     * barsOverride: 0=auto, or 2/4/8/16/32 bars (1 bar = 4 beats).
     * Returns [score 0..100 (-1 if a bpm is missing), exitSec, entrySec,
     * durationBeats, durationSec, tempoRatio, presetUsed].
     */
    public static native float[] nativePlanTransition(float bpmA, float phaseA, int camNumA, int camLetterA, float energyA, float outroA, float durA, float bpmB, float phaseB, int camNumB, int camLetterB, float energyB, float introB, int preset, int barsOverride);

    /** Compatibility of two tracks, 0..100; -1 if a bpm is missing. */
    public static native float nativeCompat(float bpmA, int camNumA, int camLetterA, float energyA, float bpmB, int camNumB, int camLetterB, float energyB);

    /**
     * Mix curve value for preset 1..4 at progress t (0..1).
     * channel: 0=volOut, 1=volIn, 2=bassOut, 3=bassIn, 4=effectAmount.
     * intensity 0..1 blends the curve with the linear/neutral value.
     */
    public static native float nativeMixCurve(int preset, float t, int channel, float intensity);

    /**
     * Smart play order: features holds 4 values per track
     * [bpm, camelotNumber, camelotLetter, energy]. Returns track indices
     * starting at startIndex, greedy by compatibility, with unanalyzed
     * tracks (bpm=0) last in their original order.
     */
    public static native int[] nativeSmartOrder(float[] features, int startIndex);

    /**
     * Mixed Playlist Smart Reorder (v0.15.0): features holds 4 values
     * per track [bpm, camelotNumber, camelotLetter, energy]. Returns
     * every track index exactly once, starting at startIndex, ordered
     * to maximise the average compatibility of consecutive transitions
     * (one-step lookahead). Unanalyzed tracks stay in the order with a
     * neutral pair score instead of being pushed to the end.
     */
    static native int[] nativeMixedPlaylistOrder(float[] features,
            int startIndex);

    /**
     * Average transition match 0..100 of an ordering (order indices
     * passed as floats), or -1 with fewer than two tracks. Pairs with
     * a missing analysis count as a neutral 45.
     */
    static native float nativeMixedPlaylistAverage(float[] features,
            float[] order);

    /**
     * Smart Shuffle pick for the queue: features holds 4 values per
     * track [bpm, camelotNumber, camelotLetter, energy] (bpm=0 when
     * unanalyzed), flags holds 2 per track [playedThisCycle,
     * sameArtistAsCurrent] as 0/1. Weighted-random among fresh
     * candidates by Automix compatibility; -1 when nothing to pick.
     */
    public static native int nativeSmartShufflePick(float[] features,
            int current, float[] flags, long seed);

    /**
     * Parse LRC lyric text in Rust (multiple [mm:ss.xx] stamps per
     * line, [offset:] shift, metadata tags ignored, time-sorted).
     * Returns one "timeMs<TAB>text" line per lyric line, or an empty
     * string when the text carries no synced lines.
     */
    static native String nativeParseLrc(String text);

    /**
     * Index of the lyric line active at positionMs (last stamp at or
     * before it), or -1 before the first line. timesMs sorted.
     */
    static native int nativeActiveLyric(int[] timesMs, long positionMs);

    /**
     * Replay chart bars: minutes listened per day (oldest first) ->
     * bar heights in permille, square-root scaled so a short day is
     * still visible next to a marathon day. Silent days stay 0.
     */
    static native int[] nativeReplayBars(int[] dayMinutes);

    /**
     * Current listening streak in days from per-day minutes (oldest
     * first, today last). A silent today does not break a streak that
     * ran through yesterday.
     */
    static native int nativeListeningStreak(int[] dayMinutes);

    /**
     * Smart mix ("Made for You" / "Play more like this") from the
     * user's own library. features: 4 per track [bpm, camelotNumber,
     * camelotLetter, energy]; signals: 4 per track [playCount,
     * favorite, recentScore 0..1, sameArtistAsSeed]. mode: 0 Daily
     * Mix, 1 More Like This (seedIndex first), 2 Rediscover,
     * 3 High Energy, 4 Chill. Returns up to limit track indices,
     * ordered so consecutive tracks blend well under Automix.
     */
    static native int[] nativeSmartMix(float[] features, float[] signals,
            int mode, int seedIndex, int limit, long seed);

    /**
     * Advanced-search BPM/key filter (v0.13.0). bpmMin/bpmMax <= 0 mean
     * unbounded on that side; keyNumber 0 = any number, keyLetter
     * -1 = any, 0 = minor (A), 1 = major (B). A track without
     * analysis never matches an active BPM or key filter.
     */
    static native boolean nativeFilterMatch(float bpm, int camelotNumber,
            int camelotLetter, float bpmMin, float bpmMax,
            int keyNumber, int keyLetter);

    /**
     * Advanced-search ranking score. matchMask/prefixMask bits:
     * 1 = title, 2 = artist, 4 = album (prefix = field starts with
     * the query). Taste (plays, favorite, pinned) breaks ties.
     */
    static native int nativeSearchScore(int matchMask, int prefixMask,
            int playCount, boolean favorite, boolean pinned);
}
