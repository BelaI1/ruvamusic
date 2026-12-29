package com.belal.rustmusic;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.media.audiofx.PresetReverb;
import android.media.audiofx.Virtualizer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Size;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Owns the library, the play queue and two alternating MediaPlayers.
 * Which queue position is current and what plays next is decided by the
 * Rust core (playlist size = queue size, current = queue position); this
 * class only executes it: crossfade / gapless transitions, audio effects,
 * MediaStore scanning and local persistence (favorites, counts, playlists,
 * sound settings) in SharedPreferences.
 */
final class PlayerEngine {
    interface Listener {
        void onTrackChanged(int trackIndex);

        void onPlayStateChanged(boolean playing);

        void onPlaylistChanged();
    }

    /** Called on the UI thread once per failed track (never per retry). */
    interface ErrorListener {
        void onPlaybackError(String trackTitle);
    }

    /** Called on the UI thread with the decoded (or generated) artwork. */
    interface ArtworkCallback {
        void onArtwork(Track t, Bitmap bmp);
    }

    /** Automix analysis progress, always delivered on the UI thread. */
    interface AnalysisListener {
        void onAnalysisProgress(int done, int total, String currentTitle,
                                int percent);

        /** track == null means "refresh everything" (cache just loaded). */
        void onAnalysisTrack(Track track);

        void onAnalysisFinished(boolean cancelled, int done, int total);
    }

    /** One planned Automix transition between two analyzed tracks. */
    static final class TransitionPlan {
        float score;             // 0..100 compatibility
        float exitSec;           // where the outgoing track starts mixing
        float entrySec;          // where the incoming track starts
        float durationBeats;
        float durationSec;
        float tempoRatio;        // incoming speed factor during the mix
        int presetUsed;          // 1=Fade 2=Rise 3=BassSwap 4=EchoOut
                                 // 5=Custom 6=Blend 7=FilterSweep 8=DropCut
        int presetRequested;     // 0=Auto, 1..8 as above
        int bars;                // effective bars (2/4/8/16/32 or derived)
        float volIntensity = 1f;
        float eqIntensity = 1f;
        float fxIntensity = 1f;
        boolean fromEdit;
        // User-drawn curves (preset 5) and picked segments.
        float[] volOutPts;
        float[] volInPts;
        float[] eqPts;
        float[] fxPts;
        float fromStartSec = -1f;
        float fromEndSec = -1f;
        float toEndSec = -1f;
    }

    static String presetName(int preset) {
        switch (preset) {
            case 1: return "Fade";
            case 2: return "Rise";
            case 3: return "Bass Swap";
            case 4: return "Echo Out";
            case 5: return "Custom";
            case 6: return "Blend";
            case 7: return "Filter Sweep";
            case 8: return "Drop Cut";
            default: return "Auto";
        }
    }

    static final class Track {
        String id;
        String title;
        String artist;
        String album;
        long durationMs;
        long albumId;
        long dateAdded;        // seconds, MediaStore style; 0 = unknown/demo
        int rawResId;          // bundled demo track, or 0
        int source;            // 0 = demo, 1 = mediastore, 2 = saf
        int accent;            // ARGB from Rust, 0 until computed
        int seed;
        String coverAsset;     // bundled cover, or null
        Uri uri;               // mediastore / user file, or null
        Bitmap artwork;        // decoded lazily, cached (LRU-managed)
        long fileSize;         // bytes when known, 0 = unknown
        /** Automix analysis, attached in memory once known (cache or
         *  fresh decode); null = not analyzed yet. */
        AnalysisStore.Analysis analysis;

        boolean isBundled() {
            return rawResId != 0;
        }
    }

    static final String[] EQ_PRESETS = {
            "Flat", "Bass Boost", "Treble", "Vocal", "Rock",
            "Pop", "Jazz", "Classical", "Electronic"
    };

    private static final String PREFS = "rustmusic";
    private static final long MANUAL_FADE_MS = 350;
    private static final long MIN_TRACK_MS = 20_000;
    private static final int ARTWORK_CACHE_MAX = 64;
    private static final int ARTWORK_MAX_PX = 384;
    private static final int RECENT_MAX = 50;
    /** A prepare that takes longer than this counts as a failure. */
    private static final long PREPARE_TIMEOUT_MS = 15_000;
    /** Failed tracks in a row before auto-skip gives up and stops. */
    private static final int MAX_CONSECUTIVE_ERRORS = 3;

    private static final int SLEEP_OFF = 0;
    private static final int SLEEP_END_OF_TRACK = 1;
    private static final int SLEEP_MINUTES = 2;

    private static PlayerEngine instance;

    static synchronized PlayerEngine get(Context context) {
        if (instance == null) {
            instance = new PlayerEngine(context.getApplicationContext());
        }
        return instance;
    }

    /** One MediaPlayer plus everything attached to its current track. */
    private final class Slot {
        MediaPlayer mp;
        Track track;
        int queuePos = -1;
        boolean prepared;
        boolean preparing;
        boolean counted;
        long pendingSeekMs;
        Effects fx;
        /**
         * Bumped on every setup/teardown. Player callbacks capture the
         * generation they were registered for and ignore themselves when
         * it no longer matches, so a late prepared/error/completion from
         * a track the user already switched away from cannot disturb
         * the track that replaced it.
         */
        int generation;
        /** Pending prepare-timeout check, or null. */
        Runnable prepareTimeout;
        /** elapsedRealtime when start() last succeeded on this slot. */
        long startedElapsed;
        /** PlaybackParams were applied at least once on this player. */
        boolean paramsApplied;
        /** Spurious early completion already recovered once. */
        boolean completionGuardUsed;
        /** Automix tempo-match factor multiplied into the user speed
         *  during a transition; 1 = untouched. */
        float tempoFactor = 1f;
    }

    /** Audio effects bound to one player's audio session. */
    private static final class Effects {
        Equalizer eq;
        BassBoost bass;
        Virtualizer virtualizer;
        LoudnessEnhancer loudness;
        PresetReverb reverb;

        void release() {
            if (eq != null) {
                try { eq.release(); } catch (Throwable ignored) { }
                eq = null;
            }
            if (bass != null) {
                try { bass.release(); } catch (Throwable ignored) { }
                bass = null;
            }
            if (virtualizer != null) {
                try { virtualizer.release(); } catch (Throwable ignored) { }
                virtualizer = null;
            }
            if (loudness != null) {
                try { loudness.release(); } catch (Throwable ignored) { }
                loudness = null;
            }
            if (reverb != null) {
                try { reverb.release(); } catch (Throwable ignored) { }
                reverb = null;
            }
        }
    }

    private final Context appContext;
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Track> tracks = new ArrayList<>();
    private final Map<String, Track> byId = new HashMap<>();
    private final List<Track> queue = new ArrayList<>();
    /** Parallel to queue (v0.26.0): true where the user queued the
     *  song themselves (Play Next / Add to Queue). Same length as
     *  queue at all times; maintained at every queue mutation. */
    private final List<Boolean> queueManual = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    private ErrorListener errorListener;
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    /** A rescan was asked for while one was already running. */
    private boolean rescanPending;
    /** Signature of the last merged MediaStore slice; null = never. */
    private Long mediaStoreSignature;

    /**
     * Background work never touches the UI thread: artwork decoding on
     * two threads, user-track metadata reads on one. Both daemon so
     * they never keep the process alive on their own.
     */
    private final ExecutorService artworkExecutor =
            Executors.newFixedThreadPool(2, daemonThreads("rustmusic-artwork"));
    private final ExecutorService importExecutor =
            Executors.newSingleThreadExecutor(daemonThreads("rustmusic-import"));

    /** Artwork LRU by track id; eviction clears Track.artwork too. */
    private final LinkedHashMap<String, Bitmap> artworkCache =
            new LinkedHashMap<String, Bitmap>(96, 0.75f, true);
    /** Generated placeholder covers, kept apart from real artwork. */
    private final LinkedHashMap<String, Bitmap> generatedCache =
            new LinkedHashMap<String, Bitmap>(48, 0.75f, true);
    /** Track ids known to have no real artwork (no repeated IO). */
    private final LinkedHashMap<String, Boolean> artworkMissed =
            new LinkedHashMap<String, Boolean>(96, 0.75f, true);
    /** In-flight artwork requests by track id, for dedupe. */
    private final Map<String, List<ArtworkCallback>> pendingArtwork = new HashMap<>();
    /** Bumped by clearArtworkCache so in-flight loads don't refill it. */
    private int artworkEpoch;

    private final Slot[] slots = {new Slot(), new Slot()};
    private Slot curSlot;
    private Slot outSlot;            // fading-out player, or null
    private boolean playing;         // user intent / UI state
    private boolean queueFollowsLibrary = true;
    private boolean resumeAfterFocus;
    private AudioFocusRequest focusRequest;
    private boolean focusHeld;
    private float duckFactor = 1f;
    private long lastToggleElapsed;
    private int consecutiveErrors;

    // Crossfade state.
    private boolean fading;
    private boolean fadeClockStarted;
    private long fadeStartElapsed;
    private long fadeElapsedBeforePause;
    private long fadeDurationMs;

    // Gapless (mix off / crossfade = 0) pre-prepared next player.
    private int gaplessPos = -1;
    private boolean gaplessReady;
    /** Queue position whose gapless pre-prepare failed; not retried
     *  until the expected next position changes. */
    private int gaplessFailedPos = -1;

    // Automix (v0.4.0): on-device analysis + DJ transitions.
    private final AnalysisStore analysisStore;
    private final TrackAnalyzer trackAnalyzer;
    private AnalysisListener analysisListener;
    private final Set<String> failedAnalysisKeys = new HashSet<>();
    private boolean automixEnabled = true;
    /** Cached plan for the current pair; planKey identifies the pair +
     *  edit it was computed for, so any change recomputes it. */
    private TransitionPlan automixPlan;
    private String automixPlanKey;
    private int automixFromPos = -1;
    private int automixToPos = -1;
    /** Standby slot pre-prepared (and seeked to entry) for Automix. */
    private int automixStandbyPos = -1;
    private boolean automixStandbyReady;
    private float automixStandbyEntrySec = -1f;
    /** A DJ transition is currently executing (fading machinery). */
    private boolean automixActive;
    private String automixFailedPairKey;
    /** Set once if a native Automix call is missing/broken. */
    private boolean nativeAutomixBroken;
    /** Editor preview: forced edit + queue to restore afterwards. */
    private AnalysisStore.TransitionEdit previewEdit;
    private String previewPairKey;
    private List<Track> previewSavedQueue;
    private List<Boolean> previewSavedManual;
    private boolean previewSavedFollowsLibrary;
    private boolean previewRestorePending;
    /** Custom-mix segment playback: stop the incoming part at its
     *  picked end, and a one-track part preview stop. */
    private boolean customMixMode;
    private float customToEndSec = -1f;
    private float partStopSec = -1f;
    /** Tempo ramp back to 1.0 after a transition. */
    private Slot tempoRampSlot;
    private float tempoRampFrom = 1f;
    private long tempoRampStartElapsed;
    /** Smart Reorder undo snapshot. */
    private List<Track> smartUndoQueue;
    private List<Boolean> smartUndoManual;
    // One-level undo for a Mixed Playlist Smart Reorder (v0.15.0):
    // the playlist name and its exact id order before applying.
    private String playlistUndoName;
    private List<String> playlistUndoIds;

    // Smart Shuffle (v0.7.0): the next shuffle track is planned ahead
    // of time (BPM/key compatible, fresh, artist-aware) and stored in
    // the Rust core, so peekNext / Automix / crossfade / gapless all
    // prepare the real incoming track instead of a last-second pick.
    private final Set<String> shufflePlayedIds = new HashSet<>();
    // Home-screen widget (v0.12.0): a button press on a cold process
    // remembers which snapshot track it meant until the library scan
    // lands, then plays that track (or its neighbour / favorite).
    private String pendingWidgetTrackId;
    private int pendingWidgetOffset;
    private boolean pendingWidgetFavorite;
    // Large widget (v0.18.0): a Made for You card tapped on a cold
    // process waits for the library scan, then plays that mix.
    private int pendingWidgetMixMode = -1;

    private String plannedForId;
    private String plannedTrackId;
    /** False when the plan was picked before the current track was
     *  analyzed; it is refined once analysis lands (before standby). */
    private boolean plannedWithAnalysis;
    private long shuffleSeedCounter;

    // Sleep timer.
    private int sleepMode = SLEEP_OFF;
    private long sleepDeadlineElapsed;
    private float sleepFadeFactor = 1f;

    // Wake-up alarm (v0.16.0): gentle fade-in factor multiplied into
    // every volume, plus the media-volume raise we must undo.
    private boolean alarmActive;
    private float alarmFadeFactor = 1f;
    private long alarmFadeStartElapsed;
    private long alarmFadeDurationMs;
    private int alarmRaisedVolume = -1;
    private int alarmPreviousVolume = -1;

    // Persisted settings.
    private int crossfadeSec = 6;
    private boolean mixEnabled = true;
    private int mixStyle;               // 0 smooth, 1 linear, 2 sharp
    private float glassAlpha = 0.72f;
    private boolean showShort;
    private final int[] eqLevels = new int[5];
    private String eqPresetName = EQ_PRESETS[0];
    private int bassStrength;
    private int virtualizerStrength;
    private int loudnessGain;
    private int reverbPreset = -1;
    private float speed = 1f;
    private float pitch = 1f;

    // Persisted user data.
    private final Set<String> favorites = new HashSet<>();
    /** Pinned track ids, most recently pinned first (v0.13.0). */
    private final List<String> pinned = new ArrayList<>();
    /**
     * Pinned collections (v0.20.0, folders v0.21.0):
     * "playlist:<name>", "album:<name>", "artist:<name>" or
     * "folder:<name>", most recently pinned
     * first. Songs keep their own list above so search and
     * Android Auto are untouched.
     */
    private final List<String> pinnedCollections = new ArrayList<>();
    /**
     * Unified pinned order (v0.20.0): "song:<id>" interleaved with
     * the collection keys, in the exact order the Library shows
     * them. Reordering the Pinned section moves entries here and
     * the two lists above are re-synced from it.
     */
    private final List<String> pinnedOrder = new ArrayList<>();
    private final Map<String, Integer> playCounts = new HashMap<>();
    private final List<String> recentIds = new ArrayList<>();

    // Listening stats (v0.9.0 Replay): one event per counted play with
    // the real time spent listening, plus an all-time per-track total
    // that survives event pruning. Everything stays on the phone.
    static final class ListenEvent {
        String trackId;
        long startedAtMs;   // wall clock
        long listenedMs;
    }

    static final class TrackStat {
        Track track;
        int plays;
        long listenedMs;
    }

    static final class NameStat {
        String name;
        int plays;
        long listenedMs;
        int tracks;
    }

    private static final int LISTEN_EVENTS_MAX = 3000;
    private final List<ListenEvent> listenEvents = new ArrayList<>();
    private final Map<String, Long> listenedByTrack = new HashMap<>();
    private ListenEvent currentEvent;
    private long lastStatsTickElapsed;
    private long statsUnsavedMs;
    private final LinkedHashMap<String, List<String>> playlists = new LinkedHashMap<>();
    /**
     * Playlist folders (v0.21.0): folder name -> playlist names in
     * the order they were moved in. A playlist lives in at most one
     * folder; deleting a folder keeps its playlists, deleting a
     * playlist removes it from its folder.
     */
    private final LinkedHashMap<String, List<String>> folders =
            new LinkedHashMap<>();

    private final boolean[] effectsOk = new boolean[5];
    private boolean effectsProbed;

    private boolean tickerActive;
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!tickerActive) {
                return;
            }
            try {
                tick();
            } catch (Throwable ignored) {
                // A tick failure must never kill the ticker (or the app);
                // the next tick retries from whatever state remains.
            }
            if (playing || sleepMode == SLEEP_MINUTES
                    || (alarmActive && alarmFadeDurationMs > 0)) {
                handler.postDelayed(this, 50);
            } else {
                tickerActive = false;
            }
        }
    };

    private static ThreadFactory daemonThreads(final String name) {
        return new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, name);
                thread.setDaemon(true);
                return thread;
            }
        };
    }

    private PlayerEngine(Context context) {
        appContext = context;
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        curSlot = slots[0];
        analysisStore = new AnalysisStore(context);
        trackAnalyzer = new TrackAnalyzer(context, analysisStore);
        loadSettings();
        loadUserData();
        loadBundledTracks();
        queue.addAll(tracks);
        resetManual();
        RustCore.setPlaylistSize(queue.size());
        RustCore.setCurrent(0);
        // Analysis cache loads off the UI thread; when it lands, attach
        // results to the tracks already in memory and refresh the UI.
        analysisStore.loadAsync(new AnalysisStore.LoadListener() {
            @Override
            public void onLoaded() {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        attachCachedAnalyses();
                        automixPlanKey = null;
                        notifyAnalysisTrack(null);
                        notifyPlaylist();
                    }
                });
            }
        });
    }

    /** Attaches cached analyses to every in-memory track that has one. */
    private void attachCachedAnalyses() {
        for (Track t : tracks) {
            attachCachedAnalysis(t);
        }
        for (Track t : queue) {
            attachCachedAnalysis(t);
        }
    }

    private void attachCachedAnalysis(Track track) {
        if (track != null && track.analysis == null) {
            track.analysis = analysisStore.get(AnalysisStore.keyFor(track));
        }
    }

    // ------------------------------------------------------------------ setup

    private void loadBundledTracks() {
        String[][] meta = {
                {"Neon Skyline", "Vector Coast"},
                {"Midnight Espresso", "The Paper Moons"},
                {"Solar Bloom", "Aria Fields"},
                {"Deep Orbit", "Kosmo Relay"},
        };
        int[] raw = {R.raw.track1, R.raw.track2, R.raw.track3, R.raw.track4};
        for (int i = 0; i < meta.length; i++) {
            Track t = new Track();
            t.id = "demo:" + raw[i];
            t.title = meta[i][0];
            t.artist = meta[i][1];
            t.album = "RuvaMusic Demo";
            t.source = 0;
            t.rawResId = raw[i];
            t.coverAsset = "covers/cover" + (i + 1) + ".png";
            t.seed = 101 + i * 37;
            t.durationMs = rawDuration(raw[i]);
            try (AssetFileDescriptor afd =
                         appContext.getResources().openRawResourceFd(raw[i])) {
                t.fileSize = afd == null ? 0 : afd.getLength();
            } catch (Throwable ignored) {
                t.fileSize = 0;
            }
            tracks.add(t);
            byId.put(t.id, t);
        }
    }

    private long rawDuration(int rawResId) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try (AssetFileDescriptor afd = appContext.getResources().openRawResourceFd(rawResId)) {
            retriever.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            String d = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d == null ? 0 : Long.parseLong(d);
        } catch (Exception e) {
            return 0;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    // -------------------------------------------------------------- accessors

    List<Track> tracks() {
        return new ArrayList<>(tracks);
    }

    List<Track> queueTracks() {
        return new ArrayList<>(queue);
    }

    // ------------------------------------------------- manual queue (v0.26.0)
    // Play Next / Add to Queue: songs the user queued themselves play
    // before the rest of the queue, in shuffle and plain order alike.
    // Play Next inserts directly after the current track (the last
    // Play Next tap plays first); Add to Queue inserts after the last
    // manually queued song. The first pending manual song is pinned
    // as the Rust plannedNext, which next_track/peek_next honor over
    // shuffle and sequential order, so Automix/gapless/crossfade all
    // prepare it. Repeat-one on auto-advance still repeats the
    // current song first (deliberate).

    static final int QUEUE_FAILED = 0;
    static final int QUEUE_QUEUED = 1;
    static final int QUEUE_STARTED = 2;

    /** Queues the song to play right after the current one. */
    int playNext(Track track) {
        return queueTrack(track, true);
    }

    /** Queues the song after the last manually queued song. */
    int addToQueue(Track track) {
        return queueTrack(track, false);
    }

    private int queueTrack(Track track, boolean playNext) {
        if (track == null) {
            return QUEUE_FAILED;
        }
        if (automixActive) {
            // A transition is already fading into the next song:
            // finish it so the queued song lands after the incoming
            // track (and a preview queue restores before we insert).
            finishFade();
        }
        if (analysisFor(track) == null) {
            // Background only; queueing/playback never waits for it.
            analyzeTracks(java.util.Arrays.asList(track));
        }
        if (previewRestorePending && previewSavedQueue != null) {
            // Editor preview / custom mix owns the live queue right
            // now: queue into the saved queue, after the song the
            // preview came from, so it plays when the preview ends.
            if (previewSavedManual == null) {
                previewSavedManual = new ArrayList<>();
            }
            int anchor = -1;
            String anchorId = curSlot.track == null
                    ? null : curSlot.track.id;
            if (anchorId != null) {
                for (int i = 0; i < previewSavedQueue.size(); i++) {
                    if (anchorId.equals(previewSavedQueue.get(i).id)) {
                        anchor = i;
                        break;
                    }
                }
            }
            insertManual(previewSavedQueue, previewSavedManual,
                    anchor, track, playNext);
            notifyPlaylist();
            return QUEUE_QUEUED;
        }
        if (queue.isEmpty() || curSlot.track == null) {
            // Nothing loaded yet: start the song now instead of
            // queueing behind silence, keeping library context when
            // the song is in the library.
            int index = indexOfTrackId(track.id);
            if (index >= 0) {
                playIndex(index);
            } else {
                List<Track> single = new ArrayList<>();
                single.add(track);
                playQueue(single, 0);
            }
            return QUEUE_STARTED;
        }
        insertManual(queue, queueManual, queuePosition(), track,
                playNext);
        afterQueueEdit();
        DiagLog.log((playNext ? "play next " : "add to queue ")
                + track.title);
        return QUEUE_QUEUED;
    }

    /** Inserts a manual song into list/flags after currentPos. */
    private static int insertManual(List<Track> list,
                                    List<Boolean> flags,
                                    int currentPos, Track track,
                                    boolean playNext) {
        while (flags.size() < list.size()) {
            flags.add(Boolean.FALSE);
        }
        while (flags.size() > list.size()) {
            flags.remove(flags.size() - 1);
        }
        int insert = currentPos + 1;
        if (!playNext) {
            for (int i = currentPos + 1; i < list.size(); i++) {
                if (Boolean.TRUE.equals(flags.get(i))) {
                    insert = i + 1;
                }
            }
        }
        insert = clamp(insert, 0, list.size());
        list.add(insert, track);
        flags.add(insert, Boolean.TRUE);
        return insert;
    }

    /** True when the queue position was queued by the user. */
    boolean isManualQueued(int position) {
        return position >= 0 && position < queue.size()
                && position < queueManual.size()
                && Boolean.TRUE.equals(queueManual.get(position));
    }

    /** Pending manual songs after the current track. */
    int manualQueuedCount() {
        int count = 0;
        for (int i = queuePosition() + 1; i < queue.size(); i++) {
            if (isManualQueued(i)) {
                count++;
            }
        }
        return count;
    }

    private int firstManualAfter(int position) {
        for (int i = Math.max(0, position + 1); i < queue.size(); i++) {
            if (isManualQueued(i)) {
                return i;
            }
        }
        return -1;
    }

    /** Removes one upcoming manual song; current/context stay. */
    boolean removeManualQueued(int position) {
        if (automixActive) {
            finishFade();
        }
        if (position <= queuePosition() || !isManualQueued(position)) {
            return false;
        }
        queue.remove(position);
        queueManual.remove(position);
        afterQueueEdit();
        return true;
    }

    /** Clears only the upcoming manual songs. Returns how many. */
    int clearManualQueued() {
        if (automixActive) {
            finishFade();
        }
        int removed = 0;
        for (int i = queue.size() - 1; i > queuePosition(); i--) {
            if (isManualQueued(i)) {
                queue.remove(i);
                queueManual.remove(i);
                removed++;
            }
        }
        if (removed > 0) {
            afterQueueEdit();
        }
        return removed;
    }

    /**
     * Moves an upcoming manual song one step among the manual songs
     * (swap with an adjacent manual song only, so the manual block
     * stays contiguous and display order is play order).
     */
    boolean moveManualQueued(int position, int delta) {
        if (automixActive) {
            finishFade();
        }
        int target = position + (delta < 0 ? -1 : 1);
        if (position <= queuePosition() || target <= queuePosition()
                || !isManualQueued(position)
                || !isManualQueued(target)) {
            return false;
        }
        Collections.swap(queue, position, target);
        Collections.swap(queueManual, position, target);
        afterQueueEdit();
        return true;
    }

    /**
     * Jumps to a position inside the existing queue (queue screen /
     * Mix Up Next / Android Auto queue tap), preserving pending
     * manual songs after it. Manual songs jumped over are done.
     */
    void jumpToQueuePosition(int position) {
        if (position < 0 || position >= queue.size()) {
            return;
        }
        consecutiveErrors = 0;
        syncManualSize();
        for (int i = 0; i < position && i < queueManual.size(); i++) {
            queueManual.set(i, Boolean.FALSE);
        }
        startQueuePos(position, manualFadeMs(), true, false);
        notifyPlaylist();
    }

    /** Flags match queue length, padding with false / trimming. */
    private void syncManualSize() {
        while (queueManual.size() < queue.size()) {
            queueManual.add(Boolean.FALSE);
        }
        while (queueManual.size() > queue.size()) {
            queueManual.remove(queueManual.size() - 1);
        }
    }

    /** No manual songs: flags all false, sized to the queue. */
    private void resetManual() {
        queueManual.clear();
        for (int i = 0; i < queue.size(); i++) {
            queueManual.add(Boolean.FALSE);
        }
    }

    private void clearPlannedPlan() {
        try {
            RustCore.setPlannedNext(-1);
        } catch (Throwable ignored) {
        }
        plannedForId = null;
        plannedTrackId = null;
    }

    /** Pins the first pending manual song as the planned next. */
    private void pinManualPlan(int manualPos) {
        Track current = currentTrack();
        Track manual = queue.get(manualPos);
        try {
            RustCore.setPlannedNext(manualPos);
        } catch (Throwable ignored) {
        }
        plannedForId = current == null ? null : current.id;
        plannedTrackId = manual == null ? null : manual.id;
        plannedWithAnalysis = current != null
                && analysisFor(current) != null;
    }

    /**
     * After any queue mutation: sizes/planned state are re-synced,
     * Automix standby + gapless prepared for the old next are
     * cancelled, the Automix plan is invalidated and re-planned for
     * the new next (manual first, else Smart Shuffle), and the
     * service republishes the queue for Android Auto/Wear.
     */
    private void afterQueueEdit() {
        afterQueueEdit(true);
    }

    private void afterQueueEdit(boolean notify) {
        syncManualSize();
        RustCore.setPlaylistSize(queue.size());
        cancelAutomixStandby();
        automixPlanKey = null;
        clearGapless();
        clearPlannedPlan();
        ensureSmartShufflePlan();
        if (curSlot.track != null) {
            // Republish the queue for Android Auto/Wear, but never
            // raise the foreground notification from a bare library
            // rescan before anything was ever loaded.
            refreshService();
        }
        if (notify) {
            notifyPlaylist();
        }
    }

    int queuePosition() {
        if (queue.isEmpty()) {
            return -1;
        }
        return clamp(RustCore.current(), 0, queue.size() - 1);
    }

    Track currentTrack() {
        int pos = queuePosition();
        return pos >= 0 ? queue.get(pos) : null;
    }

    /** Index inside tracks() of the current track, or -1. */
    int currentIndex() {
        Track current = currentTrack();
        if (current == null) {
            return -1;
        }
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i) == current) {
                return i;
            }
        }
        for (int i = 0; i < tracks.size(); i++) {
            if (current.id != null && current.id.equals(tracks.get(i).id)) {
                return i;
            }
        }
        return -1;
    }

    boolean isPlaying() {
        return playing;
    }

    long positionMs() {
        if (curSlot.mp == null || !curSlot.prepared) {
            return 0;
        }
        try {
            return Math.max(0, curSlot.mp.getCurrentPosition());
        } catch (Throwable e) {
            return 0;
        }
    }

    long durationMs() {
        if (curSlot.mp != null && curSlot.prepared) {
            try {
                int d = curSlot.mp.getDuration();
                if (d > 0) {
                    return d;
                }
            } catch (Throwable ignored) {
            }
        }
        Track t = currentTrack();
        return t == null ? 0 : t.durationMs;
    }

    void addListener(Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    void setErrorListener(ErrorListener listener) {
        errorListener = listener;
    }

    /**
     * The track that will play after the current one: repeat-one
     * previews the current track again, the end of the queue with
     * repeat off previews nothing, and shuffle previews the Smart
     * Shuffle track planned ahead of time for Automix.
     */
    Track nextTrackPreview() {
        if (queue.isEmpty()) {
            return null;
        }
        ensureSmartShufflePlan();
        int peek = RustCore.peekNext(true);
        if (peek < 0 || peek >= queue.size()) {
            return null;
        }
        return queue.get(peek);
    }

    /** True when Smart Shuffle has a planned incoming track. */
    boolean smartShufflePlanned() {
        return RustCore.shuffleOn() && RustCore.plannedNext() >= 0;
    }

    /**
     * Called by the UI after toggling shuffle: a fresh cycle starts
     * from the current track and a new incoming track is planned
     * immediately, so the Mix / Now Playing UI can show it.
     */
    void onShuffleToggled() {
        shufflePlayedIds.clear();
        plannedForId = null;
        plannedTrackId = null;
        try {
            RustCore.setPlannedNext(-1);
        } catch (Throwable ignored) {
        }
        cancelAutomixStandby();
        automixPlanKey = null;
        clearGapless();
        ensureSmartShufflePlan();
    }

    /**
     * Plans the Smart Shuffle incoming track when shuffle is on and
     * no valid plan exists for the current track. The pick is made
     * in Rust from BPM/Camelot/energy compatibility, freshness (no
     * repeats until the cycle is exhausted) and same-artist
     * avoidance, with weighted randomness so it still feels like
     * shuffle. Unanalyzed tracks stay eligible with a neutral score:
     * planning (and playback) never waits for analysis, which keeps
     * running in the background and refines later plans.
     */
    void ensureSmartShufflePlan() {
        // Manually queued songs outrank Smart Shuffle (and plain
        // order): pin the first pending one and plan nothing else
        // until the manual block is done, then smart planning
        // resumes on its own.
        int manual = firstManualAfter(queuePosition());
        if (manual >= 0 && previewEdit == null && !customMixMode) {
            pinManualPlan(manual);
            return;
        }
        if (!RustCore.shuffleOn() || queue.size() < 2
                || previewEdit != null || customMixMode) {
            return;
        }
        int pos = queuePosition();
        if (pos < 0 || pos >= queue.size()) {
            return;
        }
        Track current = queue.get(pos);
        if (current == null || current.id == null) {
            return;
        }
        shufflePlayedIds.add(current.id);
        int planned = -1;
        try {
            planned = RustCore.plannedNext();
        } catch (Throwable ignored) {
        }
        if (planned >= 0 && planned < queue.size() && planned != pos
                && current.id.equals(plannedForId)
                && queue.get(planned) != null
                && queue.get(planned).id != null
                && queue.get(planned).id.equals(plannedTrackId)
                && (plannedWithAnalysis
                        || analysisFor(current) == null
                        || automixStandbyPos >= 0)) {
            return; // plan is still valid for this track and queue
        }
        // Freshness: if every other queued track already played this
        // cycle, start a new cycle from the current track.
        boolean anyFresh = false;
        for (int i = 0; i < queue.size(); i++) {
            Track t = queue.get(i);
            if (i != pos && t != null && t.id != null
                    && !shufflePlayedIds.contains(t.id)) {
                anyFresh = true;
                break;
            }
        }
        if (!anyFresh) {
            shufflePlayedIds.clear();
            shufflePlayedIds.add(current.id);
        }
        float[] features = new float[queue.size() * 4];
        float[] flags = new float[queue.size() * 2];
        String currentArtist = normalizeArtist(current.artist);
        for (int i = 0; i < queue.size(); i++) {
            Track t = queue.get(i);
            if (t == null) {
                continue;
            }
            AnalysisStore.Analysis a = analysisFor(t);
            if (a != null) {
                features[i * 4] = a.bpm;
                features[i * 4 + 1] = a.camelotNumber;
                features[i * 4 + 2] = a.camelotLetter;
                features[i * 4 + 3] = a.energy;
            }
            flags[i * 2] = t.id != null
                    && shufflePlayedIds.contains(t.id) ? 1f : 0f;
            flags[i * 2 + 1] = !currentArtist.isEmpty()
                    && currentArtist.equals(normalizeArtist(t.artist))
                    ? 1f : 0f;
        }
        int pick = -1;
        if (!nativeAutomixBroken) {
            try {
                long seed = System.nanoTime()
                        ^ (++shuffleSeedCounter * 0x9E3779B97F4A7C15L);
                pick = RustCore.nativeSmartShufflePick(
                        features, pos, flags, seed);
            } catch (Throwable e) {
                nativeAutomixBroken = true;
                DiagLog.log("nativeSmartShufflePick unavailable: " + e);
            }
        }
        if (pick < 0 || pick >= queue.size() || pick == pos) {
            // Clean random fallback, still freshness-aware.
            List<Integer> fresh = new ArrayList<>();
            for (int i = 0; i < queue.size(); i++) {
                Track t = queue.get(i);
                if (i != pos && t != null && (t.id == null
                        || !shufflePlayedIds.contains(t.id))) {
                    fresh.add(i);
                }
            }
            if (fresh.isEmpty()) {
                for (int i = 0; i < queue.size(); i++) {
                    if (i != pos) {
                        fresh.add(i);
                    }
                }
            }
            if (fresh.isEmpty()) {
                return;
            }
            pick = fresh.get((int) (Math.random() * fresh.size()));
        }
        try {
            RustCore.setPlannedNext(pick);
        } catch (Throwable ignored) {
        }
        plannedForId = current.id;
        plannedWithAnalysis = analysisFor(current) != null;
        Track plannedTrack = queue.get(pick);
        plannedTrackId = plannedTrack == null ? null : plannedTrack.id;
        automixPlanKey = null;
        DiagLog.log("smart shuffle planned " + current.title + " -> "
                + (plannedTrack == null ? "?" : plannedTrack.title));
    }

    private static String normalizeArtist(String artist) {
        return artist == null ? "" : artist.trim().toLowerCase(
                java.util.Locale.ROOT);
    }

    // ------------------------------------------------------------ library: SAF

    /**
     * Adds user-picked files without ever blocking the UI thread: all
     * metadata (and embedded artwork) is read on a background thread,
     * then the merge and the playlist notification happen on the UI
     * thread. onDone runs on the UI thread afterwards, whether or not
     * anything new was added; how much landed is visible through
     * onPlaylistChanged / tracks().
     */
    void addUserTracksAsync(final List<Uri> uris, final Runnable onDone) {
        final List<Uri> snapshot = uris == null
                ? new ArrayList<Uri>() : new ArrayList<>(uris);
        try {
            importExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    final List<Track> read = new ArrayList<>();
                    Set<String> seenInBatch = new HashSet<>();
                    for (Uri uri : snapshot) {
                        if (uri == null || !seenInBatch.add(uri.toString())) {
                            continue;
                        }
                        try {
                            Track t = readUserTrack(uri);
                            if (t != null) {
                                read.add(t);
                            }
                        } catch (Throwable ignored) {
                            // One unreadable file must not lose the rest.
                        }
                    }
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                mergeUserTracks(read);
                            } catch (Throwable ignored) {
                            }
                            if (onDone != null) {
                                try {
                                    onDone.run();
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    });
                }
            });
        } catch (Throwable e) {
            // Executor unavailable: still honor the callback contract.
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (onDone != null) {
                        try {
                            onDone.run();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });
        }
    }

    /** UI thread: merges freshly read user tracks, skipping duplicates. */
    private int mergeUserTracks(List<Track> read) {
        Set<String> knownUris = new HashSet<>();
        for (Track t : tracks) {
            if (t.uri != null) {
                knownUris.add(t.uri.toString());
            }
        }
        int added = 0;
        for (Track t : read) {
            if (t == null || t.id == null || byId.containsKey(t.id)) {
                continue;
            }
            if (t.uri != null && knownUris.contains(t.uri.toString())) {
                continue;
            }
            attachCachedAnalysis(t);
            tracks.add(t);
            byId.put(t.id, t);
            if (t.uri != null) {
                knownUris.add(t.uri.toString());
            }
            if (t.artwork != null) {
                putArtwork(t, t.artwork);
            }
            added++;
        }
        if (added > 0) {
            if (queueFollowsLibrary) {
                rebuildQueueFromLibrary();
            }
            notifyPlaylist();
        }
        return added;
    }

    /**
     * Legacy synchronous add, kept for internal/compat callers only.
     * The UI must use addUserTracksAsync: reading metadata here blocks
     * the calling thread, which is exactly what froze picking songs.
     */
    boolean addUserTrack(Uri uri) {
        if (uri == null) {
            return false;
        }
        List<Track> single = new ArrayList<>();
        single.add(readUserTrack(uri));
        return mergeUserTracks(single) > 0;
    }

    /**
     * Reads one user file's metadata into a detached Track. Touches no
     * shared engine state, so it is safe on a background thread; the
     * caller merges the result on the UI thread.
     */
    private Track readUserTrack(Uri uri) {
        Track t = new Track();
        t.id = "saf:" + uri;
        t.uri = uri;
        t.source = 2;
        t.seed = uri.toString().hashCode();
        t.dateAdded = System.currentTimeMillis() / 1000;
        t.title = "Unknown title";
        t.artist = "Unknown artist";
        t.album = "Unknown album";
        try (Cursor cursor = appContext.getContentResolver().query(
                uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int sizeCol = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (sizeCol >= 0 && !cursor.isNull(sizeCol)) {
                    t.fileSize = cursor.getLong(sizeCol);
                }
            }
        } catch (Throwable ignored) {
            // Size is only a cache-key ingredient; unknown is fine.
        }
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(appContext, uri);
            String title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            String artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            String album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            String duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (title != null && !title.trim().isEmpty()) {
                t.title = title.trim();
            } else {
                t.title = fileName(uri);
            }
            if (artist != null && !artist.trim().isEmpty()) {
                t.artist = artist.trim();
            }
            if (album != null && !album.trim().isEmpty()) {
                t.album = album.trim();
            }
            if (duration != null) {
                t.durationMs = Long.parseLong(duration);
            }
            byte[] art = retriever.getEmbeddedPicture();
            if (art != null) {
                t.artwork = capArtwork(decodeDownsampled(art));
            }
        } catch (Throwable e) {
            t.title = fileName(uri);
        } finally {
            try {
                retriever.release();
            } catch (Throwable ignored) {
            }
        }
        return t;
    }

    private String fileName(Uri uri) {
        String path = uri.getLastPathSegment();
        if (path == null) {
            return "Unknown title";
        }
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        String cleaned = name.replace('_', ' ').trim();
        return cleaned.isEmpty() ? "Unknown title" : cleaned;
    }

    // ------------------------------------------------------- library: scanning

    /**
     * Scans MediaStore.Audio on a background thread and merges the result
     * into the library (demo and SAF tracks are kept, duplicates dropped).
     * Safe to call repeatedly: concurrent calls collapse into one scan
     * plus one follow-up, and a scan that finds the exact same library
     * as last time merges nothing and notifies nobody, so returning to
     * the app never rebuilds screens mid-interaction. Does nothing when
     * the audio permission has not been granted yet.
     */
    void scanMediaStoreAsync() {
        if (!hasAudioPermission()) {
            return;
        }
        if (!scanning.compareAndSet(false, true)) {
            rescanPending = true;
            return;
        }
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                List<Track> found = null;
                long signature = 0;
                try {
                    found = queryMediaStore();
                    // Sorting and signature hashing are the heavy part;
                    // both happen here, off the UI thread.
                    Collections.sort(found, new Comparator<Track>() {
                        @Override
                        public int compare(Track a, Track b) {
                            return a.title.compareToIgnoreCase(b.title);
                        }
                    });
                    signature = mediaStoreSignatureOf(found);
                } catch (Throwable ignored) {
                    found = null;
                }
                final List<Track> result = found;
                final long resultSignature = signature;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        scanning.set(false);
                        try {
                            if (result != null
                                    && (mediaStoreSignature == null
                                            || mediaStoreSignature != resultSignature)) {
                                mediaStoreSignature = resultSignature;
                                mergeMediaStore(result);
                            }
                        } catch (Throwable ignored) {
                        }
                        handlePendingWidget();
                        // Refresh the widget snapshot (Made for You
                        // counts) now that the real library is in.
                        MusicWidgetProvider.publish(appContext,
                                PlayerEngine.this);
                        if (rescanPending) {
                            rescanPending = false;
                            scanMediaStoreAsync();
                        }
                    }
                });
            }
        }, "rustmusic-scan");
        thread.setDaemon(true);
        thread.start();
    }

    boolean isScanningLibrary() {
        return scanning.get();
    }

    /** Safe rescan entry point for settings / pull-to-refresh. */
    void rescanLibrary() {
        scanMediaStoreAsync();
    }

    /**
     * Rolling hash over the MediaStore slice's ids and visible
     * metadata. Equal signatures mean the library did not change, so
     * the merge (and its onPlaylistChanged) can be skipped entirely.
     */
    private static long mediaStoreSignatureOf(List<Track> found) {
        long hash = 1469598103934665603L;
        for (Track t : found) {
            hash = mixSignature(hash, t.id);
            hash = mixSignature(hash, t.title);
            hash = mixSignature(hash, t.artist);
            hash = mixSignature(hash, t.album);
            hash ^= t.durationMs + 0x9E3779B97F4A7C15L + (hash << 6) + (hash >>> 2);
            hash ^= t.albumId + 0x9E3779B97F4A7C15L + (hash << 6) + (hash >>> 2);
            hash ^= t.dateAdded + 0x9E3779B97F4A7C15L + (hash << 6) + (hash >>> 2);
        }
        return hash ^ found.size();
    }

    private static long mixSignature(long hash, String value) {
        if (value == null) {
            return hash * 1099511628211L;
        }
        for (int i = 0; i < value.length(); i++) {
            hash ^= value.charAt(i);
            hash *= 1099511628211L;
        }
        return hash;
    }

    private boolean hasAudioPermission() {
        String permission = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return appContext.checkSelfPermission(permission)
                == PackageManager.PERMISSION_GRANTED;
    }

    private List<Track> queryMediaStore() {
        boolean hasDuration = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        List<String> projection = new ArrayList<>();
        projection.add(MediaStore.Audio.Media._ID);
        projection.add(MediaStore.Audio.Media.TITLE);
        projection.add(MediaStore.Audio.Media.ARTIST);
        projection.add(MediaStore.Audio.Media.ALBUM);
        projection.add(MediaStore.Audio.Media.ALBUM_ID);
        projection.add(MediaStore.Audio.Media.DATE_ADDED);
        projection.add(MediaStore.Audio.Media.SIZE);
        if (hasDuration) {
            projection.add(MediaStore.Audio.Media.DURATION);
        }
        List<Track> found = new ArrayList<>();
        ContentResolver resolver = appContext.getContentResolver();
        try (Cursor cursor = resolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection.toArray(new String[0]),
                MediaStore.Audio.Media.IS_MUSIC + " != 0",
                null,
                MediaStore.Audio.Media.TITLE + " ASC")) {
            if (cursor == null) {
                return found;
            }
            int idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
            int titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE);
            int artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST);
            int albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM);
            int albumIdCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID);
            int dateCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED);
            int sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE);
            int durationCol = hasDuration
                    ? cursor.getColumnIndex(MediaStore.Audio.Media.DURATION) : -1;
            while (cursor.moveToNext()) {
                long duration = durationCol >= 0 ? cursor.getLong(durationCol) : 0;
                if (duration > 0 && duration < MIN_TRACK_MS && !showShort) {
                    continue;
                }
                long mediaId = cursor.getLong(idCol);
                Track t = new Track();
                t.id = "ms:" + mediaId;
                t.source = 1;
                t.uri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId);
                t.title = cleanMeta(titleCol >= 0 ? cursor.getString(titleCol) : null,
                        "Unknown title");
                t.artist = cleanMeta(artistCol >= 0 ? cursor.getString(artistCol) : null,
                        "Unknown artist");
                t.album = cleanMeta(albumCol >= 0 ? cursor.getString(albumCol) : null,
                        "Unknown album");
                t.albumId = albumIdCol >= 0 ? cursor.getLong(albumIdCol) : 0;
                t.dateAdded = dateCol >= 0 ? cursor.getLong(dateCol) : 0;
                t.durationMs = duration;
                t.fileSize = sizeCol >= 0 ? cursor.getLong(sizeCol) : 0;
                t.seed = t.id.hashCode() ^ t.title.hashCode();
                found.add(t);
            }
        }
        return found;
    }

    private String cleanMeta(String value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || "<unknown>".equalsIgnoreCase(trimmed)) {
            return fallback;
        }
        return trimmed;
    }

    private void mergeMediaStore(List<Track> found) {
        // Drop the previous mediastore slice; demo + SAF stay untouched.
        for (int i = tracks.size() - 1; i >= 0; i--) {
            if (tracks.get(i).source == 1) {
                byId.remove(tracks.get(i).id);
                tracks.remove(i);
            }
        }
        Set<String> seenUris = new HashSet<>();
        for (Track t : tracks) {
            if (t.uri != null) {
                seenUris.add(t.uri.toString());
            }
        }
        // `found` arrives pre-sorted from the scan thread; this merge is
        // a single linear pass so it stays cheap on the UI thread.
        for (Track t : found) {
            if (byId.containsKey(t.id)) {
                continue;
            }
            if (t.uri != null && seenUris.contains(t.uri.toString())) {
                continue;
            }
            attachCachedAnalysis(t);
            tracks.add(t);
            byId.put(t.id, t);
            if (t.uri != null) {
                seenUris.add(t.uri.toString());
            }
        }
        if (queueFollowsLibrary) {
            Track current = currentTrack();
            // If the playing track vanished from the library, keep the
            // queue as-is so playback is never disturbed by a rescan.
            if (current == null || byId.containsKey(current.id)) {
                rebuildQueueFromLibrary();
            }
        }
        notifyPlaylist();
    }

    /** Queue = whole library, keeping the current track current.
     *  Pending manually queued songs survive the rebuild: they are
     *  re-inserted right after the current track, in order. */
    private void rebuildQueueFromLibrary() {
        Track current = currentTrack();
        String currentId = current == null ? null : current.id;
        int oldPos = queuePosition();
        syncManualSize();
        List<Track> manual = new ArrayList<>();
        for (int i = oldPos + 1; i < queue.size(); i++) {
            if (isManualQueued(i)) {
                manual.add(queue.get(i));
            }
        }
        queue.clear();
        queue.addAll(tracks);
        resetManual();
        RustCore.setPlaylistSize(queue.size());
        int pos = -1;
        if (currentId != null) {
            for (int i = 0; i < queue.size(); i++) {
                if (currentId.equals(queue.get(i).id)) {
                    pos = i;
                    break;
                }
            }
        }
        if (pos < 0) {
            pos = queue.isEmpty() ? 0 : clamp(oldPos, 0, queue.size() - 1);
        }
        if (!queue.isEmpty()) {
            for (int i = manual.size() - 1; i >= 0; i--) {
                queue.add(pos + 1, manual.get(i));
                queueManual.add(pos + 1, Boolean.TRUE);
            }
        }
        RustCore.setCurrent(pos);
        curSlot.queuePos = pos;
        // The pre-prepared gapless/Automix players may point at a
        // stale position after the queue was rebuilt; re-plan the
        // next (manual first) and republish the queue. The caller
        // notifies the playlist itself.
        afterQueueEdit(false);
    }

    // --------------------------------------------------------------- playback

    /** Replaces the queue and plays from the given position. */
    void playQueue(List<Track> newQueue, int position) {
        if (newQueue == null || newQueue.isEmpty()) {
            return;
        }
        List<Track> cleaned = new ArrayList<>();
        for (Track t : newQueue) {
            if (t != null) {
                cleaned.add(t);
            }
        }
        if (cleaned.isEmpty()) {
            return;
        }
        consecutiveErrors = 0;
        clearPreview();
        cancelAutomixForManualStart();
        queue.clear();
        queue.addAll(cleaned);
        resetManual();
        queueFollowsLibrary = false;
        RustCore.setPlaylistSize(queue.size());
        int pos = clamp(position, 0, queue.size() - 1);
        RustCore.setCurrent(pos);
        startQueuePos(pos, manualFadeMs(), true, true);
    }

    /** Plays a library index; the queue becomes the whole library. */
    void playIndex(int trackIndex) {
        if (trackIndex < 0 || trackIndex >= tracks.size()) {
            return;
        }
        consecutiveErrors = 0;
        clearPreview();
        cancelAutomixForManualStart();
        queue.clear();
        queue.addAll(tracks);
        resetManual();
        queueFollowsLibrary = true;
        RustCore.setPlaylistSize(queue.size());
        RustCore.setCurrent(trackIndex);
        startQueuePos(trackIndex, manualFadeMs(), true, true);
    }

    private long manualFadeMs() {
        return playing && mixEnabled && crossfadeSec > 0 ? MANUAL_FADE_MS : 0;
    }

    /** True when transitions should be gapless instead of crossfaded.
     *  Automix (or an editor preview) owns the standby player for its
     *  pre-prepared incoming track, so gapless stands down then; an
     *  unanalyzed pair falls back to the plain crossfade instead. */
    private boolean gaplessMode() {
        return !automixEnabled && previewEdit == null
                && (!mixEnabled || crossfadeSec == 0);
    }

    /**
     * Home-screen widget buttons. On a warm process this is just
     * toggle/next/previous/favorite; on a cold one the queue only
     * holds the demo tracks until the scan lands, so the press is
     * remembered against the widget snapshot track and resolved by
     * handlePendingWidget() — play on the widget always resumes the
     * song the widget shows.
     */
    void widgetAction(String action, String lastTrackId) {
        Track current = currentTrack();
        boolean currentIsSnapshot = current != null
                && lastTrackId != null && lastTrackId.equals(current.id);
        if (MusicWidgetProvider.ACTION_FAVORITE.equals(action)) {
            Track target = currentIsSnapshot ? current
                    : findTrackById(lastTrackId);
            if (target != null) {
                toggleFavorite(target);
            } else if (lastTrackId != null) {
                pendingWidgetTrackId = lastTrackId;
                pendingWidgetFavorite = true;
                scanMediaStoreAsync();
            }
            return;
        }
        if (playing || currentIsSnapshot || lastTrackId == null) {
            if (MusicWidgetProvider.ACTION_TOGGLE.equals(action)) {
                toggle();
            } else if (MusicWidgetProvider.ACTION_NEXT.equals(action)) {
                next(false);
            } else if (MusicWidgetProvider.ACTION_PREV.equals(action)) {
                previous();
            }
            return;
        }
        int index = indexOfTrackId(lastTrackId);
        int offset = MusicWidgetProvider.ACTION_NEXT.equals(action) ? 1
                : MusicWidgetProvider.ACTION_PREV.equals(action) ? -1 : 0;
        if (index >= 0) {
            playIndex(clamp(index + offset, 0, tracks.size() - 1));
        } else {
            pendingWidgetTrackId = lastTrackId;
            pendingWidgetOffset = offset;
            pendingWidgetFavorite = false;
            scanMediaStoreAsync();
            if (!hasAudioPermission()) {
                // The snapshot song is unreachable without permission;
                // fall back to the current queue instead of silence.
                pendingWidgetTrackId = null;
                toggle();
            }
        }
    }

    private Track findTrackById(String id) {
        if (id == null) {
            return null;
        }
        for (Track t : tracks) {
            if (id.equals(t.id)) {
                return t;
            }
        }
        for (Track t : queue) {
            if (id.equals(t.id)) {
                return t;
            }
        }
        return null;
    }

    private int indexOfTrackId(String id) {
        if (id == null) {
            return -1;
        }
        for (int i = 0; i < tracks.size(); i++) {
            if (id.equals(tracks.get(i).id)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Large-widget Made for You card (v0.18.0): play that smart mix
     * now, or after the cold-start library scan lands so the mix is
     * built from the real library, never just the demo tracks.
     */
    void widgetMixAction(int mode) {
        if (hasAudioPermission() && mediaStoreSignature == null) {
            pendingWidgetMixMode = mode;
            scanMediaStoreAsync();
            return;
        }
        playWidgetMix(mode);
    }

    private void playWidgetMix(int mode) {
        List<Track> mix = smartMix(mode, null, 25);
        if (mix.size() < 3 && mode != MIX_DAILY) {
            mix = smartMix(MIX_DAILY, null, 25);
        }
        if (mix.isEmpty()) {
            return;
        }
        DiagLog.log("widget mix mode=" + mode + " songs=" + mix.size());
        if (!automixEnabled()) {
            setAutomixEnabled(true);
        }
        if (RustCore.shuffleOn()) {
            RustCore.toggleShuffle();
            onShuffleToggled();
        }
        analyzeTracks(new ArrayList<>(mix));
        playQueue(new ArrayList<>(mix), 0);
    }

    private void handlePendingWidget() {
        if (pendingWidgetMixMode >= 0) {
            int mode = pendingWidgetMixMode;
            pendingWidgetMixMode = -1;
            playWidgetMix(mode);
        }
        if (pendingWidgetTrackId == null) {
            return;
        }
        String id = pendingWidgetTrackId;
        int offset = pendingWidgetOffset;
        boolean favorite = pendingWidgetFavorite;
        pendingWidgetTrackId = null;
        pendingWidgetOffset = 0;
        pendingWidgetFavorite = false;
        int index = indexOfTrackId(id);
        if (index < 0) {
            return;
        }
        if (favorite) {
            toggleFavorite(tracks.get(index));
        } else {
            playIndex(clamp(index + offset, 0, tracks.size() - 1));
        }
    }

    void toggle() {
        // One physical tap must never execute twice (touch + click,
        // redraw, notification echo): a second toggle inside 300ms
        // would instantly pause what the first one just started.
        long now = SystemClock.elapsedRealtime();
        if (now - lastToggleElapsed < 300) {
            DiagLog.log("toggle ignored (double-fire guard)");
            return;
        }
        lastToggleElapsed = now;
        DiagLog.log("toggle -> " + (playing ? "pause" : "play"));
        if (playing) {
            pause("toggle");
        } else {
            resume();
        }
    }

    void resume() {
        if (queue.isEmpty()) {
            return;
        }
        if (playing && curSlot.prepared && curSlot.mp != null) {
            try {
                if (curSlot.mp.isPlaying()) {
                    // Already playing (e.g. MediaSession onPlay echo):
                    // re-starting here must never disturb playback.
                    DiagLog.log("resume ignored (already playing)");
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        consecutiveErrors = 0;
        DiagLog.log("resume");
        if (curSlot.track == null || (!curSlot.prepared && !curSlot.preparing)) {
            startQueuePos(queuePosition(), 0, true, true);
            return;
        }
        // No requestFocus() here: startSlot() requests it exactly once.
        // Requesting twice used to make the first request's listener
        // receive AUDIOFOCUS_LOSS and pause the song it just started.
        playing = true;
        if (curSlot.prepared && curSlot.mp != null) {
            long dur = durationMs();
            if (dur > 0 && positionMs() >= dur - 300) {
                try {
                    curSlot.mp.seekTo(0);
                } catch (Throwable ignored) {
                }
            }
            startSlot(curSlot);
        }
        if (fading && outSlot != null && outSlot.prepared && outSlot.mp != null) {
            applySpeedPitch(outSlot);
            try {
                outSlot.mp.start();
            } catch (Throwable ignored) {
            }
            if (fadeClockStarted) {
                fadeStartElapsed = SystemClock.elapsedRealtime() - fadeElapsedBeforePause;
            }
        }
        applyVolumes();
        ensureTicker();
        notifyPlayState();
        refreshService();
    }

    void pause() {
        pause("external");
    }

    private void pause(String reason) {
        if (playing) {
            DiagLog.log("pause (" + reason + ") pos=" + positionMs()
                    + "ms dur=" + durationMs() + "ms");
        }
        if (automixActive) {
            // Pausing mid-transition cancels it: the incoming track
            // stays, volumes/EQ/reverb/tempo return to normal, then
            // everything pauses. (Plain crossfades still resume.)
            finishFade();
        }
        if (fading && fadeClockStarted) {
            fadeElapsedBeforePause = SystemClock.elapsedRealtime() - fadeStartElapsed;
        }
        playing = false;
        lastStatsTickElapsed = 0;
        if (statsUnsavedMs > 0) {
            statsUnsavedMs = 0;
            saveStats();
        }
        pauseSlot(curSlot);
        if (outSlot != null) {
            pauseSlot(outSlot);
        }
        notifyPlayState();
        refreshService();
    }

    private void pauseSlot(Slot slot) {
        if (slot.mp != null && slot.prepared) {
            try {
                if (slot.mp.isPlaying()) {
                    slot.mp.pause();
                }
            } catch (Throwable ignored) {
            }
            // Deliberately no applySpeedPitch here: writing speed=0
            // into a paused player is exactly the kind of state that
            // can silence the next start. startSlot re-applies the
            // real speed right before start().
        }
    }

    void next(boolean auto) {
        DiagLog.log("next auto=" + auto);
        if (!auto && previewRestorePending) {
            if (automixActive) {
                finishFade();
            } else {
                restorePreviewQueue();
            }
        }
        int next = RustCore.nextTrack(auto);
        if (next < 0) {
            stopAtEnd();
            return;
        }
        if (auto) {
            startQueuePos(next, 0, true, true);
        } else {
            // Manual skip keeps the play/pause intent.
            consecutiveErrors = 0;
            startQueuePos(next, manualFadeMs(), playing, true);
        }
    }

    void previous() {
        if (previewRestorePending) {
            if (automixActive) {
                finishFade();
            } else {
                restorePreviewQueue();
            }
        }
        if (positionMs() > 3000) {
            seekTo(0);
            return;
        }
        int prev = RustCore.prevTrack();
        if (prev >= 0) {
            consecutiveErrors = 0;
            startQueuePos(prev, manualFadeMs(), playing, true);
        }
    }

    void seekTo(long ms) {
        long clamped = Math.max(0, ms);
        if (fading) {
            // Seeking ends the fade immediately on the incoming track.
            finishFade();
        }
        if (curSlot.mp != null && curSlot.prepared) {
            long dur = durationMs();
            if (dur > 0) {
                clamped = Math.min(clamped, dur);
            }
            try {
                curSlot.mp.seekTo((int) clamped);
            } catch (Throwable ignored) {
            }
            refreshService();
        } else {
            curSlot.pendingSeekMs = clamped;
        }
    }

    void stopAndReleaseService() {
        DiagLog.log("stopAndReleaseService");
        pause("stop-service");
        abandonFocus();
        try {
            Intent intent = new Intent(appContext, PlaybackService.class);
            intent.setAction(PlaybackService.ACTION_STOP);
            appContext.startService(intent);
        } catch (Throwable ignored) {
        }
    }

    private void stopAtEnd() {
        if (automixActive) {
            automixActive = false;
            curSlot.tempoFactor = 1f;
            tempoRampSlot = null;
            applyEffects(curSlot);
        }
        cancelAutomixStandby();
        playing = false;
        pauseSlot(curSlot);
        if (curSlot.mp != null && curSlot.prepared) {
            try {
                curSlot.mp.seekTo(0);
            } catch (Throwable ignored) {
            }
        }
        notifyPlayState();
        refreshService();
    }

    /**
     * Starts the queue position. With fadeMs > 0 and something playing,
     * the outgoing player keeps going while the incoming one ramps up on
     * the Rust mix curve for the chosen style; the transition is committed (current
     * track, notification, counters) as soon as the incoming starts.
     * alreadyCommitted means Rust current already equals pos (shuffle
     * auto-advance picks early so the fade target is known).
     */
    private void startQueuePos(int pos, long fadeMs, boolean autoplay,
                               boolean alreadyCommitted) {
        startQueuePos(pos, fadeMs, autoplay, alreadyCommitted, 0L);
    }

    private void startQueuePos(int pos, long fadeMs, boolean autoplay,
                               boolean alreadyCommitted, long seekMs) {
        if (pos < 0 || pos >= queue.size()) {
            return;
        }
        // Any direct start replaces whatever Automix was preparing or
        // executing; restore volumes/EQ/tempo before moving on.
        cancelAutomixForManualStart();
        Track target = queue.get(pos);
        DiagLog.log("startQueuePos pos=" + pos + " autoplay=" + autoplay
                + " fadeMs=" + fadeMs + " track="
                + (target == null ? "?" : target.title));
        boolean canFade = fadeMs > 0 && mixEnabled && autoplay && playing
                && curSlot.mp != null && curSlot.prepared && curSlot.track != null;
        gaplessFailedPos = -1;
        clearGapless();
        if (!alreadyCommitted) {
            RustCore.setCurrent(pos);
        }
        playing = autoplay;
        if (canFade) {
            if (outSlot != null) {
                teardownSlot(outSlot);
                outSlot = null;
                fading = false;
            }
            Slot incoming = standbySlot();
            outSlot = curSlot;
            curSlot = incoming;
            fading = true;
            fadeClockStarted = false;
            fadeElapsedBeforePause = 0;
            fadeDurationMs = Math.max(50, fadeMs);
            setupSlot(curSlot, target, pos);
        } else {
            if (outSlot != null) {
                teardownSlot(outSlot);
                outSlot = null;
            }
            fading = false;
            setupSlot(curSlot, target, pos);
        }
        if (seekMs > 0) {
            curSlot.pendingSeekMs = seekMs;
        }
        applyVolumes();
        ensureTicker();
        clearPlannedPlan();
        ensureSmartShufflePlan();
        notifyTrack();
        notifyPlayState();
        refreshService();
    }

    private Slot standbySlot() {
        for (Slot s : slots) {
            if (s != curSlot && s != outSlot) {
                return s;
            }
        }
        return curSlot;
    }

    private void setupSlot(final Slot slot, Track track, int queuePos) {
        teardownSlotContents(slot);
        final int generation = ++slot.generation;
        slot.track = track;
        slot.queuePos = queuePos;
        slot.preparing = true;
        try {
            ensurePlayer(slot);
            // Listeners capture this setup's generation: after a fast
            // switch (or a teardown) the generation no longer matches
            // and any late callback from the old track is ignored.
            slot.mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer player) {
                    if (generation == slot.generation) {
                        onSlotPrepared(slot);
                    } else {
                        DiagLog.log("stale onPrepared ignored gen="
                                + generation + "/" + slot.generation);
                    }
                }
            });
            slot.mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer player) {
                    if (generation == slot.generation) {
                        onSlotCompleted(slot);
                    } else {
                        DiagLog.log("stale onCompletion ignored gen="
                                + generation + "/" + slot.generation);
                    }
                }
            });
            slot.mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer player, int what, int extra) {
                    DiagLog.log("onError what=" + what + " extra=" + extra
                            + " gen=" + generation + "/" + slot.generation);
                    if (generation == slot.generation) {
                        onSlotError(slot, what, extra);
                    }
                    return true;
                }
            });
            if (track.isBundled()) {
                try (AssetFileDescriptor afd =
                             appContext.getResources().openRawResourceFd(track.rawResId)) {
                    slot.mp.setDataSource(afd.getFileDescriptor(),
                            afd.getStartOffset(), afd.getLength());
                }
            } else if (track.uri != null) {
                slot.mp.setDataSource(appContext, track.uri);
            } else {
                throw new IOException("Track has no data source");
            }
            final long prepareStart = SystemClock.elapsedRealtime();
            slot.mp.prepareAsync();
            Runnable timeout = new Runnable() {
                @Override
                public void run() {
                    if (generation == slot.generation && slot.preparing
                            && SystemClock.elapsedRealtime() - prepareStart
                                    >= PREPARE_TIMEOUT_MS - 500) {
                        // Neither prepared nor error in time: the file
                        // (or its provider) is stuck; treat as failure
                        // instead of hanging on a silent player forever.
                        DiagLog.log("prepare timeout after "
                                + (SystemClock.elapsedRealtime() - prepareStart)
                                + "ms");
                        handlePlaybackFailure(slot, slot.track, "prepare-timeout");
                    }
                }
            };
            slot.prepareTimeout = timeout;
            handler.postDelayed(timeout, PREPARE_TIMEOUT_MS);
        } catch (Throwable e) {
            slot.prepared = false;
            slot.preparing = false;
            cancelPrepareTimeout(slot);
            DiagLog.log("setup failed: " + e);
            handlePlaybackFailure(slot, track, "setup:" + e);
        }
    }

    private void cancelPrepareTimeout(Slot slot) {
        if (slot.prepareTimeout != null) {
            handler.removeCallbacks(slot.prepareTimeout);
            slot.prepareTimeout = null;
        }
    }

    /** Stops and resets a slot's player, releasing its effects. */
    private void teardownSlotContents(Slot slot) {
        // Invalidate every callback the old setup registered.
        slot.generation++;
        cancelPrepareTimeout(slot);
        if (slot.fx != null) {
            slot.fx.release();
            slot.fx = null;
        }
        if (slot.mp != null) {
            try {
                slot.mp.setNextMediaPlayer(null);
            } catch (Throwable ignored) {
            }
            try {
                slot.mp.reset();
            } catch (Throwable ignored) {
            }
        }
        slot.track = null;
        slot.queuePos = -1;
        slot.prepared = false;
        slot.preparing = false;
        slot.counted = false;
        slot.pendingSeekMs = 0;
        slot.startedElapsed = 0;
        slot.paramsApplied = false;
        slot.completionGuardUsed = false;
        slot.tempoFactor = 1f;
    }

    private void teardownSlot(Slot slot) {
        teardownSlotContents(slot);
    }

    private void ensurePlayer(Slot slot) {
        if (slot.mp != null) {
            return;
        }
        MediaPlayer mp = new MediaPlayer();
        mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        mp.setWakeMode(appContext, PowerManager.PARTIAL_WAKE_LOCK);
        slot.mp = mp;
    }

    private void onSlotPrepared(Slot slot) {
        cancelPrepareTimeout(slot);
        slot.prepared = true;
        slot.preparing = false;
        DiagLog.log("prepared pos=" + slot.queuePos + " playing=" + playing);
        try {
            if (slot == curSlot) {
                if (slot.pendingSeekMs > 0 && slot.mp != null) {
                    try {
                        slot.mp.seekTo((int) slot.pendingSeekMs);
                    } catch (Throwable ignored) {
                    }
                    slot.pendingSeekMs = 0;
                }
                applyVolumes();
                if (playing) {
                    // Start first, plain and simple. Effects are layered
                    // on afterwards, each guarded, so an effect failure
                    // can never keep the song from sounding.
                    startSlot(slot);
                }
                applyEffects(slot);
                maybePrepareGapless();
            } else if (slot == outSlot) {
                // The outgoing track only finished preparing after the
                // switch (fast double-skip): let it sound under the fade
                // instead of leaving a silent gap, without counting it.
                if (fading && playing && slot.mp != null) {
                    applySpeedPitch(slot);
                    try {
                        slot.mp.start();
                        slot.startedElapsed = SystemClock.elapsedRealtime();
                    } catch (Throwable ignored) {
                    }
                    applyVolumes();
                }
                applyEffects(slot);
            } else if (slot.queuePos == automixStandbyPos
                    && automixStandbyPos >= 0) {
                // Automix incoming track: seek to the entry point and
                // wait silently until the outgoing track hits its exit.
                TransitionPlan plan = automixPlan;
                if (plan != null && slot.mp != null) {
                    try {
                        slot.mp.seekTo((int) (plan.entrySec * 1000f));
                    } catch (Throwable ignored) {
                    }
                    setSlotVolume(slot, 0f);
                    applyEffects(slot);
                    automixStandbyReady = true;
                    automixStandbyEntrySec = plan.entrySec;
                    DiagLog.log("automix standby ready pos="
                            + slot.queuePos + " entry=" + plan.entrySec
                            + "s");
                }
            } else if (slot.queuePos == gaplessPos && slot.queuePos >= 0) {
                // Standby player for gapless: hand it to the current player.
                if (curSlot.mp != null && curSlot.prepared
                        && gaplessMode() && sleepMode != SLEEP_END_OF_TRACK) {
                    try {
                        curSlot.mp.setNextMediaPlayer(slot.mp);
                        gaplessReady = true;
                    } catch (Throwable ignored) {
                        gaplessReady = false;
                    }
                }
            }
        } catch (Throwable e) {
            DiagLog.log("onPrepared failed: " + e);
            if (slot == curSlot && playing
                    && (slot.mp == null || !safeIsPlaying(slot))) {
                handlePlaybackFailure(slot, slot.track, "prepared:" + e);
            }
        }
    }

    private boolean safeIsPlaying(Slot slot) {
        try {
            return slot.mp != null && slot.mp.isPlaying();
        } catch (Throwable e) {
            return false;
        }
    }

    private void startSlot(Slot slot) {
        if (slot.mp == null || !slot.prepared) {
            return;
        }
        requestFocus();
        applySpeedPitch(slot);
        applyVolumes();
        try {
            slot.mp.start();
        } catch (Throwable e) {
            DiagLog.log("start() failed: " + e);
            handlePlaybackFailure(slot, slot.track, "start:" + e);
            return;
        }
        slot.startedElapsed = SystemClock.elapsedRealtime();
        DiagLog.log("start() ok pos=" + slot.queuePos
                + " dur=" + durationMs() + "ms");
        consecutiveErrors = 0;
        if (!slot.counted && slot.track != null) {
            slot.counted = true;
            recordPlay(slot.track);
        }
        if (fading && slot == curSlot && !fadeClockStarted) {
            fadeStartElapsed = SystemClock.elapsedRealtime() - fadeElapsedBeforePause;
            fadeClockStarted = true;
        }
        ensureTicker();
        notifyPlayState();
        refreshService();
        maybePrepareGapless();
    }

    private void onSlotCompleted(Slot slot) {
        long playedMs = slot.startedElapsed > 0
                ? SystemClock.elapsedRealtime() - slot.startedElapsed : -1;
        DiagLog.log("onCompletion pos=" + slot.queuePos + " playedMs="
                + playedMs + " position=" + positionMs()
                + " dur=" + durationMs());
        if (slot == curSlot && playing && !slot.completionGuardUsed
                && playedMs >= 0 && playedMs < 2000) {
            long dur = durationMs();
            if (dur > 5000 && positionMs() < dur - 3000) {
                // Spurious completion in the first second of a long
                // track: restart the same track once instead of
                // skipping/stopping.
                slot.completionGuardUsed = true;
                DiagLog.log("spurious early completion: restarting track");
                try {
                    slot.mp.seekTo(0);
                    slot.mp.start();
                    slot.startedElapsed = SystemClock.elapsedRealtime();
                    ensureTicker();
                    return;
                } catch (Throwable e) {
                    DiagLog.log("completion-guard restart failed: " + e);
                }
            }
        }
        if (slot == outSlot) {
            // Outgoing track ended during the fade: fade is over.
            finishFade();
            return;
        }
        if (slot != curSlot) {
            return;
        }
        if (sleepMode == SLEEP_END_OF_TRACK) {
            sleepMode = SLEEP_OFF;
            playing = false;
            if (outSlot != null) {
                teardownSlot(outSlot);
                outSlot = null;
            }
            fading = false;
            fadeClockStarted = false;
            clearGapless();
            notifyPlayState();
            refreshService();
            return;
        }
        Slot standby = standbySlot();
        if (gaplessReady && standby != curSlot && standby.prepared
                && standby.track != null && standby.queuePos >= 0) {
            // Android already started the next player for us.
            int pos = standby.queuePos;
            Slot old = curSlot;
            curSlot = standby;
            gaplessPos = -1;
            gaplessReady = false;
            gaplessFailedPos = -1;
            teardownSlot(old);
            RustCore.setCurrent(pos);
            playing = true;
            consecutiveErrors = 0;
            if (!curSlot.counted && curSlot.track != null) {
                curSlot.counted = true;
                recordPlay(curSlot.track);
            }
            applyEffects(curSlot);
            applySpeedPitch(curSlot);
            applyVolumes();
            ensureTicker();
            notifyTrack();
            notifyPlayState();
            refreshService();
            maybePrepareGapless();
            return;
        }
        int next = RustCore.nextTrack(true);
        if (next < 0) {
            playing = false;
            if (outSlot != null) {
                teardownSlot(outSlot);
                outSlot = null;
            }
            fading = false;
            fadeClockStarted = false;
            notifyPlayState();
            refreshService();
            return;
        }
        startQueuePos(next, 0, true, true);
    }

    private void onSlotError(Slot slot, int what, int extra) {
        handlePlaybackFailure(slot, slot.track,
                "error what=" + what + " extra=" + extra);
    }

    /**
     * One place for every playback failure: synchronous setup errors,
     * MediaPlayer errors, prepare timeouts and start() failures.
     *
     * The outgoing player failing just ends the fade (the incoming
     * track carries on); a gapless standby failing is remembered so it
     * is not retried in a loop and surfaces only if it is actually
     * chosen. The current track failing notifies the ErrorListener
     * exactly once, then auto-skips while playing, up to
     * MAX_CONSECUTIVE_ERRORS failed tracks in a row, and finally stops
     * in a stable state (both players cleaned up, intent paused) from
     * which resume() retries the current queue position.
     */
    private void handlePlaybackFailure(Slot slot, Track track, String reason) {
        DiagLog.log("playback failure (" + reason + ") pos=" + slot.queuePos
                + " track=" + (track == null ? "?" : track.title)
                + " playing=" + playing
                + " consecutiveErrors=" + consecutiveErrors);
        if (slot == outSlot) {
            finishFade();
            return;
        }
        if (slot != curSlot) {
            if (slot.queuePos == automixStandbyPos
                    && automixStandbyPos >= 0) {
                // Incoming track failed to prepare: abandon Automix
                // for this pair, the plain crossfade takes over.
                automixStandbyPos = -1;
                automixStandbyReady = false;
                automixFailedPairKey = automixPlanKey;
                DiagLog.log("automix standby failed, crossfade fallback");
            }
            if (slot.queuePos >= 0) {
                gaplessFailedPos = slot.queuePos;
            }
            if (slot.queuePos == gaplessPos) {
                gaplessPos = -1;
                gaplessReady = false;
                if (curSlot.mp != null) {
                    try {
                        curSlot.mp.setNextMediaPlayer(null);
                    } catch (Throwable ignored) {
                    }
                }
            }
            teardownSlot(slot);
            return;
        }
        cancelPrepareTimeout(slot);
        slot.prepared = false;
        slot.preparing = false;
        String title = track != null && track.title != null
                && !track.title.trim().isEmpty() ? track.title : "Unknown title";
        notifyPlaybackError(title);
        consecutiveErrors++;
        if (sleepMode == SLEEP_END_OF_TRACK) {
            // The user asked playback to end with this track; a failure
            // ends it too instead of skipping into the next one.
            sleepMode = SLEEP_OFF;
        } else if (playing && consecutiveErrors < MAX_CONSECUTIVE_ERRORS) {
            int failedPos = slot.queuePos;
            int next = RustCore.nextTrack(true);
            if (next >= 0 && next == failedPos && queue.size() > 1) {
                // Repeat-one would retry the same broken track forever;
                // step past it instead.
                startQueuePos((next + 1) % queue.size(), 0, true, false);
                return;
            }
            if (next >= 0) {
                startQueuePos(next, 0, true, true);
                return;
            }
        }
        playing = false;
        automixActive = false;
        tempoRampSlot = null;
        if (outSlot != null) {
            teardownSlot(outSlot);
            outSlot = null;
        }
        fading = false;
        fadeClockStarted = false;
        teardownSlotContents(curSlot);
        restorePreviewQueue();
        notifyPlayState();
        refreshService();
    }

    private void notifyPlaybackError(final String trackTitle) {
        final ErrorListener listener = errorListener;
        if (listener == null) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                listener.onPlaybackError(trackTitle);
            } catch (Throwable ignored) {
            }
        } else {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        listener.onPlaybackError(trackTitle);
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
    }

    // ---------------------------------------------------- crossfade / gapless

    private void finishFade() {
        boolean wasAutomix = automixActive;
        if (outSlot != null) {
            teardownSlot(outSlot);
            outSlot = null;
        }
        fading = false;
        fadeClockStarted = false;
        if (wasAutomix) {
            automixActive = false;
            automixStandbyPos = -1;
            automixStandbyReady = false;
            // User EQ/reverb settings back on (or effects released
            // entirely when the user has none), tempo glides home.
            applyEffects(curSlot);
            if (curSlot.tempoFactor != 1f) {
                tempoRampSlot = curSlot;
                tempoRampFrom = curSlot.tempoFactor;
                tempoRampStartElapsed = SystemClock.elapsedRealtime();
            }
            automixPlanKey = null;
            DiagLog.log("automix transition finished");
            if (!customMixMode) {
                restorePreviewQueue();
            }
        }
        applyVolumes();
        maybePrepareGapless();
    }

    /** nativeMixCurve with a plain-crossfade fallback. Channels:
     *  0=volOut 1=volIn 2=bassOut 3=bassIn 4=effect. */
    private float mixCurve(int preset, float t, int channel,
                           float intensity) {
        if (!nativeAutomixBroken) {
            try {
                float value = (float) RustCore.nativeMixCurve(
                        preset, t, channel, intensity);
                if (!Float.isNaN(value)) {
                    return value;
                }
            } catch (Throwable e) {
                nativeAutomixBroken = true;
                DiagLog.log("nativeMixCurve unavailable: " + e);
            }
        }
        switch (channel) {
            case 0:
                return RustCore.crossfadeGain(t, false);
            case 1:
                return RustCore.crossfadeGain(t, true);
            case 4:
                return 0f;
            default:
                return 1f;
        }
    }

    /** User-drawn curve via Rust, smoothstep fallback in Java. */
    float customCurve(float[] points, float t) {
        if (points == null || points.length == 0) {
            return clamp01(t);
        }
        if (!nativeAutomixBroken) {
            try {
                float value = (float) RustCore.nativeCustomCurve(points, t);
                if (!Float.isNaN(value)) {
                    return clamp01(value);
                }
            } catch (Throwable e) {
                nativeAutomixBroken = true;
                DiagLog.log("nativeCustomCurve unavailable: " + e);
            }
        }
        if (points.length == 1) {
            return clamp01(points[0]);
        }
        float x = clamp01(t) * (points.length - 1);
        int i = Math.min(points.length - 2, (int) Math.floor(x));
        float f = x - i;
        float smooth = f * f * (3f - 2f * f);
        return clamp01(points[i] + (points[i + 1] - points[i]) * smooth);
    }

    private static float clamp01(float value) {
        if (Float.isNaN(value)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, value));
    }

    /** Creates effects on a slot if Automix needs them (bass swap /
     *  echo) even when the user has no effects of their own. Guarded:
     *  unsupported effects simply stay null. */
    private void ensureEffects(Slot slot) {
        if (slot == null || slot.mp == null || !slot.prepared
                || slot.fx != null) {
            return;
        }
        try {
            slot.fx = createEffects(slot.mp.getAudioSessionId(), slot.mp);
        } catch (Throwable ignored) {
        }
    }

    /** Bass-swap: factor 1 = user's bass, 0 = bass pulled out. Moves
     *  the lowest EQ band(s) of that player only. */
    private void applyBassFactor(Slot slot, float factor) {
        if (slot == null || slot.mp == null || !slot.prepared) {
            return;
        }
        ensureEffects(slot);
        if (slot.fx == null || slot.fx.eq == null) {
            return;
        }
        try {
            short bands = slot.fx.eq.getNumberOfBands();
            short[] range = slot.fx.eq.getBandLevelRange();
            float f = clamp01(factor);
            int low = clamp(eqLevels[0] + Math.round((f - 1f) * 1200f),
                    range[0], range[1]);
            slot.fx.eq.setBandLevel((short) 0, (short) low);
            if (bands > 1) {
                int next = clamp(eqLevels[1]
                        + Math.round((f - 1f) * 600f), range[0], range[1]);
                slot.fx.eq.setBandLevel((short) 1, (short) next);
            }
            slot.fx.eq.setEnabled(true);
        } catch (Throwable ignored) {
        }
    }

    /** Effect channel: reverb send on the outgoing player, 0..1. */
    private void applyEffectAmount(Slot slot, float amount, int preset) {
        if (slot == null || slot.mp == null || !slot.prepared) {
            return;
        }
        ensureEffects(slot);
        if (slot.fx == null || slot.fx.reverb == null) {
            return;
        }
        try {
            // Echo Out = medium hall wash, Filter Sweep = large
            // room, Drop Cut = plate build, Blend = small room wash,
            // Rise/Custom = large hall shimmer.
            short reverbPreset = (short) (preset == 4 ? 4
                    : preset == 7 ? 3
                    : preset == 8 ? 6
                    : preset == 6 ? 1 : 5);
            slot.fx.reverb.setPreset(reverbPreset);
            float send = clamp01(amount);
            slot.fx.reverb.setEnabled(send > 0.01f);
            slot.mp.setAuxEffectSendLevel(send);
        } catch (Throwable ignored) {
        }
    }

    /** Per-tick Automix EQ/effect channels for the running transition. */
    private void applyAutomixFx(float t) {
        TransitionPlan plan = automixPlan;
        if (plan == null) {
            return;
        }
        if (plan.presetUsed == 5) {
            float eq = customCurve(plan.eqPts, t);
            applyBassFactor(outSlot, eq);
            applyBassFactor(curSlot, 1f - eq);
            applyEffectAmount(outSlot, customCurve(plan.fxPts, t), 2);
        } else {
            // Bass channels: Bass Swap / Blend / Filter Sweep /
            // Drop Cut trade the low end between the two players.
            if (plan.presetUsed == 3 || plan.presetUsed == 6
                    || plan.presetUsed == 7 || plan.presetUsed == 8) {
                applyBassFactor(outSlot,
                        mixCurve(plan.presetUsed, t, 2, plan.eqIntensity));
                applyBassFactor(curSlot,
                        mixCurve(plan.presetUsed, t, 3, plan.eqIntensity));
            }
            // Effect channel: Rise / Echo Out / Blend (light) /
            // Filter Sweep / Drop Cut build.
            if (plan.presetUsed == 2 || plan.presetUsed == 4
                    || plan.presetUsed == 6 || plan.presetUsed == 7
                    || plan.presetUsed == 8) {
                applyEffectAmount(outSlot,
                        mixCurve(plan.presetUsed, t, 4, plan.fxIntensity),
                        plan.presetUsed);
            }
        }
    }

    private void applyVolumes() {
        float curVol = sleepFadeFactor * duckFactor * alarmFadeFactor;
        float outVol = 0f;
        if (fading && automixActive && automixPlan != null) {
            float t = 0f;
            if (fadeClockStarted && fadeDurationMs > 0) {
                long elapsed = playing
                        ? SystemClock.elapsedRealtime() - fadeStartElapsed
                        : fadeElapsedBeforePause;
                t = clamp01((float) elapsed / (float) fadeDurationMs);
            }
            if (automixPlan.presetUsed == 5) {
                curVol = customCurve(automixPlan.volInPts, t)
                        * sleepFadeFactor * duckFactor * alarmFadeFactor;
                outVol = customCurve(automixPlan.volOutPts, t)
                        * sleepFadeFactor * duckFactor * alarmFadeFactor;
            } else {
                curVol = clamp01(mixCurve(automixPlan.presetUsed, t, 1,
                        automixPlan.volIntensity))
                        * sleepFadeFactor * duckFactor * alarmFadeFactor;
                outVol = clamp01(mixCurve(automixPlan.presetUsed, t, 0,
                        automixPlan.volIntensity))
                        * sleepFadeFactor * duckFactor * alarmFadeFactor;
            }
            applyAutomixFx(t);
        } else if (fading) {
            if (fadeClockStarted && fadeDurationMs > 0) {
                long elapsed = playing
                        ? SystemClock.elapsedRealtime() - fadeStartElapsed
                        : fadeElapsedBeforePause;
                float t = (float) elapsed / (float) fadeDurationMs;
                t = Math.max(0f, Math.min(1f, t));
                curVol = RustCore.crossfadeGainStyle(t, true, mixStyle)
                        * sleepFadeFactor * duckFactor * alarmFadeFactor;
                outVol = RustCore.crossfadeGainStyle(t, false, mixStyle)
                        * sleepFadeFactor * duckFactor * alarmFadeFactor;
            } else {
                // Incoming still preparing: outgoing keeps full volume.
                curVol = 0f;
                outVol = sleepFadeFactor * duckFactor * alarmFadeFactor;
            }
        }
        setSlotVolume(curSlot, curVol);
        if (outSlot != null) {
            setSlotVolume(outSlot, outVol);
        }
    }

    private void setSlotVolume(Slot slot, float volume) {
        if (slot.mp != null) {
            try {
                slot.mp.setVolume(volume, volume);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * With the mix off (or crossfade at 0), pre-prepare the known next
     * track and hand it to setNextMediaPlayer so the transition is
     * gapless. In shuffle the planned Smart Shuffle track is the known
     * next, so gapless prepares it like any ordered queue.
     */
    private void maybePrepareGapless() {
        if (!gaplessMode() || fading || outSlot != null
                || sleepMode == SLEEP_END_OF_TRACK) {
            return;
        }
        if (curSlot.mp == null || !curSlot.prepared || queue.isEmpty()) {
            return;
        }
        int peek = RustCore.peekNext(true);
        if (peek < 0 || peek >= queue.size()) {
            clearGapless();
            return;
        }
        if (peek == gaplessFailedPos) {
            // This standby already failed to prepare once; do not retry
            // it every tick. It is attempted for real (with an error
            // message and auto-skip) when playback reaches it.
            return;
        }
        Slot standby = standbySlot();
        if (standby == curSlot) {
            return;
        }
        if (standby.queuePos == peek && standby.track != null) {
            if (standby.prepared && !gaplessReady) {
                try {
                    curSlot.mp.setNextMediaPlayer(standby.mp);
                    gaplessReady = true;
                } catch (Throwable ignored) {
                    gaplessReady = false;
                }
            }
            return;
        }
        gaplessPos = peek;
        gaplessReady = false;
        // Detach the old standby from the current player before
        // resetting it for a different track (shuffle/repeat toggles
        // land here), or Android could auto-start it mid-prepare.
        try {
            curSlot.mp.setNextMediaPlayer(null);
        } catch (Throwable ignored) {
        }
        setupSlot(standby, queue.get(peek), peek);
    }

    private void clearGapless() {
        gaplessPos = -1;
        gaplessReady = false;
        if (curSlot.mp != null) {
            try {
                curSlot.mp.setNextMediaPlayer(null);
            } catch (Throwable ignored) {
            }
        }
        Slot standby = standbySlot();
        if (standby != curSlot && standby != outSlot && standby.track != null
                && !fading && automixStandbyPos < 0) {
            teardownSlot(standby);
        }
    }

    private void ensureTicker() {
        if (!tickerActive) {
            tickerActive = true;
            handler.post(ticker);
        }
    }

    private void tick() {
        long now = SystemClock.elapsedRealtime();
        accumulateListening(now);

        // Sleep timer (minutes): gentle fade over the last 5 seconds.
        if (sleepMode == SLEEP_MINUTES) {
            long remaining = sleepDeadlineElapsed - now;
            if (remaining <= 0) {
                sleepMode = SLEEP_OFF;
                sleepFadeFactor = 1f;
                DiagLog.log("sleep timer fired");
                pause("sleep-timer");
                applyVolumes();
                return;
            }
            sleepFadeFactor = remaining >= 5000
                    ? 1f : Math.max(0f, remaining / 5000f);
            applyVolumes();
        }

        // Wake-up alarm fade-in (Rust smoothstep over ~45 seconds).
        if (alarmActive && alarmFadeDurationMs > 0) {
            float t = (float) (now - alarmFadeStartElapsed)
                    / (float) alarmFadeDurationMs;
            if (t >= 1f) {
                alarmFadeDurationMs = 0;
                alarmFadeFactor = 1f;
            } else {
                alarmFadeFactor = Math.max(0.02f,
                        RustCore.nativeAlarmFadeGain(t));
            }
            applyVolumes();
        }

        // Crossfade progress.
        if (fading) {
            if (playing && fadeClockStarted) {
                float t = (float) (now - fadeStartElapsed) / (float) fadeDurationMs;
                if (t >= 1f) {
                    finishFade();
                } else {
                    applyVolumes();
                }
            }
            return;
        }

        if (!playing || curSlot.mp == null || !curSlot.prepared) {
            return;
        }

        // Tempo glides back to the user's speed after a transition.
        if (tempoRampSlot != null) {
            float t = clamp01((now - tempoRampStartElapsed) / 4000f);
            tempoRampSlot.tempoFactor =
                    tempoRampFrom + (1f - tempoRampFrom) * t;
            applySpeedPitch(tempoRampSlot);
            if (t >= 1f) {
                tempoRampSlot.tempoFactor = 1f;
                applySpeedPitch(tempoRampSlot);
                tempoRampSlot = null;
            }
        }

        // Picked-part stops: a part preview, or the incoming part of
        // a custom mix, ends exactly where the user picked.
        if (playing && partStopSec >= 0f
                && positionMs() >= partStopSec * 1000f) {
            partStopSec = -1f;
            pause("part preview end");
            restorePreviewQueue();
            return;
        }
        if (playing && customMixMode && customToEndSec >= 0f
                && queuePosition() == 1 && !automixActive
                && positionMs() >= customToEndSec * 1000f) {
            customMixMode = false;
            customToEndSec = -1f;
            pause("custom mix end");
            restorePreviewQueue();
            return;
        }

        if (partStopSec >= 0f
                || (customMixMode && queuePosition() == 1)) {
            // A picked part / the incoming part of a custom mix plays
            // to its picked end only: no Automix back into the first
            // song, no crossfade past the end.
            return;
        }

        // Smart Shuffle plans the incoming track ahead of time, so
        // Automix below can prepare a real beat-matched transition
        // in shuffle too. Planning never waits for analysis.
        ensureSmartShufflePlan();

        // Automix first: a planned DJ transition for an analyzed pair.
        // Anything else (unanalyzed pair, failed plan) falls through
        // to the plain crossfade / gapless logic below.
        if ((automixEnabled || previewEdit != null)
                && sleepMode != SLEEP_END_OF_TRACK
                && automixTick(now)) {
            return;
        }

        if (mixEnabled && crossfadeSec > 0) {
            if (sleepMode == SLEEP_END_OF_TRACK) {
                return;
            }
            long dur = durationMs();
            if (dur < 15000) {
                // Short/unknown duration: never guess a fade point.
                return;
            }
            long posMs = positionMs();
            long playedMs = curSlot.startedElapsed > 0
                    ? now - curSlot.startedElapsed : 0;
            if (playedMs < 3000 || posMs < 2000) {
                // A track that just started is never "about to end",
                // whatever position/duration momentarily report.
                return;
            }
            long remaining = dur - posMs;
            long fadeMs = Math.min(crossfadeSec * 1000L, dur / 3);
            if (remaining > 500 && remaining <= fadeMs) {
                DiagLog.log("crossfade trigger remaining=" + remaining
                        + "ms dur=" + dur + "ms pos=" + posMs + "ms");
                int peek = RustCore.peekNext(true);
                if (peek >= 0 && peek < queue.size()) {
                    startQueuePos(peek, remaining, true, false);
                } else if (RustCore.shuffleOn() && queue.size() > 1) {
                    // No plan survived (queue changed under us): pick
                    // now (commits Rust current) so it can still fade in.
                    int pick = RustCore.nextTrack(true);
                    if (pick >= 0 && pick < queue.size()) {
                        startQueuePos(pick, remaining, true, true);
                    }
                }
            }
        } else {
            // Validate / prepare the gapless next player. This also
            // catches shuffle/repeat toggles made through RustCore.
            int peek = RustCore.peekNext(true);
            Slot standby = standbySlot();
            if (peek < 0 || sleepMode == SLEEP_END_OF_TRACK) {
                if (standby.track != null) {
                    clearGapless();
                }
            } else if (standby.queuePos != peek) {
                maybePrepareGapless();
            }
        }
    }

    /**
     * Automix state machine, driven by the 50ms ticker. Returns true
     * when Automix owns this tick (preparing, waiting, or started);
     * false lets the plain crossfade/gapless logic handle the pair.
     * The incoming track is pre-prepared ~8s before the exit point and
     * seeked to its entry point, so the transition starts on the beat
     * with no prepare gap and no extra audio-focus request.
     */
    private boolean automixTick(long now) {
        long dur = durationMs();
        if (dur < 15000) {
            return false;
        }
        long posMs = positionMs();
        long playedMs = curSlot.startedElapsed > 0
                ? now - curSlot.startedElapsed : 0;
        if (previewEdit == null && (playedMs < 3000 || posMs < 2000)) {
            // A track that just started is never about to mix out.
            // Editor previews start 4s before the exit on purpose, so
            // they skip this guard.
            return false;
        }
        TransitionPlan plan = currentAutomixPlan();
        if (plan == null) {
            return false;
        }
        if (automixPlanKey != null
                && automixPlanKey.equals(automixFailedPairKey)) {
            return false;
        }
        long exitMs = (long) (plan.exitSec * 1000f);
        long segmentEndMs = plan.fromEndSec >= 0f
                ? (long) (plan.fromEndSec * 1000f) : dur;
        long remaining = Math.min(dur, segmentEndMs) - posMs;
        if (posMs < exitMs - 8000) {
            if (automixStandbyPos >= 0
                    && automixStandbyPos != automixToPos) {
                cancelAutomixStandby();
            }
            return true;
        }
        if (automixStandbyPos != automixToPos) {
            Slot standby = standbySlot();
            if (standby == curSlot || automixToPos < 0
                    || automixToPos >= queue.size()) {
                return false;
            }
            try {
                curSlot.mp.setNextMediaPlayer(null);
            } catch (Throwable ignored) {
            }
            automixStandbyPos = automixToPos;
            automixStandbyReady = false;
            DiagLog.log("automix preparing incoming pos=" + automixToPos);
            setupSlot(standby, queue.get(automixToPos), automixToPos);
        }
        if (automixStandbyReady
                && Math.abs(automixStandbyEntrySec - plan.entrySec) > 0.05f) {
            // The editor moved the entry point after preparation.
            Slot standby = standbySlot();
            if (standby != curSlot && standby.mp != null
                    && standby.prepared) {
                try {
                    standby.mp.seekTo((int) (plan.entrySec * 1000f));
                    automixStandbyEntrySec = plan.entrySec;
                } catch (Throwable ignored) {
                }
            }
        }
        if (posMs < exitMs) {
            return true;
        }
        if (remaining <= 2500 && plan.fromEndSec < 0f) {
            DiagLog.log("automix abandoned (too close to end), "
                    + "crossfade fallback");
            automixFailedPairKey = automixPlanKey;
            cancelAutomixStandby();
            return false;
        }
        if (!automixStandbyReady) {
            if (posMs > exitMs + 3000) {
                DiagLog.log("automix abandoned (incoming not ready), "
                        + "crossfade fallback");
                automixFailedPairKey = automixPlanKey;
                cancelAutomixStandby();
                return false;
            }
            return true;
        }
        startAutomixTransition(plan, remaining);
        return true;
    }

    /** Commits the incoming track and starts the DJ transition on the
     *  existing fading machinery (curSlot = incoming, outSlot = the
     *  track mixing out), driven by nativeMixCurve in applyVolumes. */
    private void startAutomixTransition(TransitionPlan plan,
                                        long remainingMs) {
        Slot incoming = standbySlot();
        if (incoming == curSlot || incoming.track == null
                || !incoming.prepared) {
            automixFailedPairKey = automixPlanKey;
            cancelAutomixStandby();
            return;
        }
        outSlot = curSlot;
        curSlot = incoming;
        RustCore.setCurrent(automixToPos);
        fading = true;
        automixActive = true;
        fadeClockStarted = false;
        fadeElapsedBeforePause = 0;
        long durationMs = (long) (plan.durationSec * 1000f);
        if (durationMs > remainingMs - 500) {
            durationMs = Math.max(1000L, remainingMs - 500);
        }
        fadeDurationMs = Math.max(1000L, durationMs);
        // Tempo-match the incoming track for the mix; exactly 1.0
        // leaves PlaybackParams completely untouched.
        curSlot.tempoFactor = Math.abs(plan.tempoRatio - 1f) > 0.001f
                ? plan.tempoRatio : 1f;
        tempoRampSlot = null;
        DiagLog.log("automix transition start preset="
                + presetName(plan.presetUsed) + " score="
                + Math.round(plan.score) + " dur=" + fadeDurationMs
                + "ms tempo=" + curSlot.tempoFactor);
        applyVolumes();
        startSlot(curSlot);
        notifyTrack();
        refreshService();
        ensureTicker();
    }

    // ------------------------------------------------------------ audio focus

    /**
     * THE fix for "song stops in the same second": exactly one focus
     * listener and one AudioFocusRequest exist for the whole process.
     * The old code built a brand-new listener/request on every
     * requestFocus() call (and resume() + startSlot() called it twice
     * per play), so each new request made Android deliver
     * AUDIOFOCUS_LOSS to the previous listener, whose handler paused
     * the song that had just started. Re-requesting the same request
     * object is a no-op, and focusHeld skips even that.
     */
    private final AudioManager.OnAudioFocusChangeListener focusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int change) {
                    DiagLog.log("audioFocus change=" + change
                            + " playing=" + playing);
                    if (change == AudioManager.AUDIOFOCUS_GAIN) {
                        focusHeld = true;
                        duckFactor = 1f;
                        applyVolumes();
                        if (resumeAfterFocus) {
                            resumeAfterFocus = false;
                            resume();
                        }
                    } else if (change
                            == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                        duckFactor = 0.25f;
                        applyVolumes();
                    } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        focusHeld = false;
                        resumeAfterFocus = playing;
                        if (playing) {
                            pause("focus-transient-loss");
                        }
                    } else if (change == AudioManager.AUDIOFOCUS_LOSS) {
                        focusHeld = false;
                        resumeAfterFocus = false;
                        if (playing) {
                            pause("focus-loss");
                        }
                    }
                }
            };

    private void requestFocus() {
        if (focusHeld) {
            return;
        }
        try {
            AudioManager am = (AudioManager) appContext
                    .getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            int result;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (focusRequest == null) {
                    focusRequest = new AudioFocusRequest.Builder(
                            AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(
                                            AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .build())
                            .setOnAudioFocusChangeListener(focusListener)
                            .build();
                }
                result = am.requestAudioFocus(focusRequest);
            } else {
                result = am.requestAudioFocus(focusListener,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN);
            }
            focusHeld = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            DiagLog.log("requestFocus result=" + result);
        } catch (Throwable e) {
            // Focus is best-effort; playback proceeds without it.
            DiagLog.log("requestFocus failed: " + e);
        }
    }

    private void abandonFocus() {
        focusHeld = false;
        duckFactor = 1f;
        AudioManager am = (AudioManager) appContext
                .getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && focusRequest != null) {
                am.abandonAudioFocusRequest(focusRequest);
            } else {
                am.abandonAudioFocus(focusListener);
            }
        } catch (Throwable ignored) {
        }
    }

    private void refreshService() {
        try {
            Intent intent = new Intent(appContext, PlaybackService.class);
            intent.setAction(PlaybackService.ACTION_REFRESH);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(intent);
            } else {
                appContext.startService(intent);
            }
        } catch (Throwable ignored) {
            // Playback continues in-process even if the notification
            // service cannot start (e.g. background restrictions).
        }
    }

    // ---------------------------------------------------------------- artwork

    /**
     * Instant artwork for drawing: the cached real cover, or a
     * generated placeholder. Never does IO and never blocks, so it is
     * safe inside list binding and draw loops. Pair with
     * requestArtwork to swap the real cover in when it is decoded.
     */
    Bitmap artworkCached(Track track) {
        if (track == null) {
            return generatedCached(null);
        }
        Bitmap real = realArtworkCached(track);
        return real != null ? real : generatedCached(track);
    }

    /**
     * Legacy accessor, now non-blocking: returns artworkCached
     * immediately and kicks off a background decode if the real cover
     * is not cached yet, so old callers (notification, lists) get the
     * placeholder now and the real cover on their next refresh.
     */
    Bitmap artwork(Track track) {
        Bitmap cached = artworkCached(track);
        if (track != null && realArtworkCached(track) == null) {
            requestArtwork(track, null);
        }
        return cached;
    }

    /**
     * Decodes the real cover on a bounded background pool (2 threads)
     * and calls back on the UI thread. Repeated requests for the same
     * track while one is in flight are deduped into that single decode;
     * tracks known to have no cover answer with the generated
     * placeholder without touching IO again. The callback may be null
     * to simply warm the cache.
     */
    void requestArtwork(final Track track, final ArtworkCallback callback) {
        if (track == null) {
            postArtworkCallback(null, generatedCached(null), callback);
            return;
        }
        Bitmap real = realArtworkCached(track);
        if (real != null) {
            postArtworkCallback(track, real, callback);
            return;
        }
        if (track.id == null || artworkMissed.containsKey(track.id)) {
            postArtworkCallback(track, generatedCached(track), callback);
            return;
        }
        final String id = track.id;
        synchronized (pendingArtwork) {
            List<ArtworkCallback> waiting = pendingArtwork.get(id);
            if (waiting != null) {
                if (callback != null) {
                    waiting.add(callback);
                }
                return;
            }
            waiting = new ArrayList<>();
            if (callback != null) {
                waiting.add(callback);
            }
            pendingArtwork.put(id, waiting);
        }
        final int epoch = artworkEpoch;
        try {
            artworkExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    Bitmap decoded = null;
                    try {
                        decoded = decodeArtwork(track);
                    } catch (Throwable ignored) {
                        decoded = null;
                    }
                    final Bitmap result = decoded;
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            List<ArtworkCallback> waiting;
                            synchronized (pendingArtwork) {
                                waiting = pendingArtwork.remove(id);
                            }
                            Bitmap answer;
                            if (result != null) {
                                if (epoch == artworkEpoch) {
                                    putArtwork(track, result);
                                }
                                answer = result;
                            } else {
                                if (epoch == artworkEpoch) {
                                    artworkMissed.put(id, Boolean.TRUE);
                                    while (artworkMissed.size() > 512) {
                                        String eldest = artworkMissed
                                                .keySet().iterator().next();
                                        artworkMissed.remove(eldest);
                                    }
                                }
                                answer = generatedCached(track);
                            }
                            if (waiting != null) {
                                for (ArtworkCallback cb : waiting) {
                                    try {
                                        cb.onArtwork(track, answer);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }
                    });
                }
            });
        } catch (Throwable e) {
            synchronized (pendingArtwork) {
                pendingArtwork.remove(id);
            }
            postArtworkCallback(track, generatedCached(track), callback);
        }
    }

    private void postArtworkCallback(final Track track, final Bitmap bmp,
                                     final ArtworkCallback callback) {
        if (callback == null) {
            return;
        }
        handler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    callback.onArtwork(track, bmp);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** Drops every cached cover (real, generated and known-missing). */
    void clearArtworkCache() {
        artworkEpoch++;
        artworkCache.clear();
        generatedCache.clear();
        artworkMissed.clear();
        for (Track t : tracks) {
            t.artwork = null;
            t.accent = 0;
        }
        for (Track t : queue) {
            t.artwork = null;
            t.accent = 0;
        }
    }

    /** The real cover if already decoded, else null. No IO. */
    private Bitmap realArtworkCached(Track track) {
        if (track.artwork != null) {
            return track.artwork;
        }
        if (track.id != null) {
            Bitmap cached = artworkCache.get(track.id);
            if (cached != null) {
                track.artwork = cached;
                return cached;
            }
        }
        return null;
    }

    /** Generated placeholder, cached so drawing never re-renders it. */
    private Bitmap generatedCached(Track track) {
        String key = track == null ? "seed:0"
                : track.id != null ? track.id : "seed:" + track.seed;
        Bitmap cached = generatedCache.get(key);
        if (cached != null) {
            return cached;
        }
        Bitmap bmp = generatedArtwork(track == null ? 0 : track.seed);
        generatedCache.put(key, bmp);
        while (generatedCache.size() > ARTWORK_CACHE_MAX) {
            String eldest = generatedCache.keySet().iterator().next();
            generatedCache.remove(eldest);
        }
        return bmp;
    }

    /**
     * Background-thread cover decode: bundled asset, MediaStore
     * thumbnail / album art, or the file's embedded picture. Returns
     * null when the track simply has no cover. Result is capped at
     * ARTWORK_MAX_PX on its longest side.
     */
    private Bitmap decodeArtwork(Track track) {
        Bitmap bmp = null;
        if (track.coverAsset != null) {
            try (InputStream in = appContext.getAssets().open(track.coverAsset)) {
                bmp = BitmapFactory.decodeStream(in);
            } catch (Throwable ignored) {
            }
        }
        if (bmp == null && track.source == 1 && track.uri != null) {
            bmp = mediaStoreArtwork(track);
            if (bmp == null) {
                bmp = embeddedArtwork(track.uri);
            }
        }
        if (bmp == null && track.source == 2 && track.uri != null) {
            bmp = embeddedArtwork(track.uri);
        }
        return capArtwork(bmp);
    }

    /** Scales a cover down to ARTWORK_MAX_PX on its longest side. */
    private Bitmap capArtwork(Bitmap bmp) {
        if (bmp == null) {
            return null;
        }
        int width = bmp.getWidth();
        int height = bmp.getHeight();
        int longest = Math.max(width, height);
        if (longest <= ARTWORK_MAX_PX || width <= 0 || height <= 0) {
            return bmp;
        }
        float scale = (float) ARTWORK_MAX_PX / (float) longest;
        try {
            return Bitmap.createScaledBitmap(bmp,
                    Math.max(1, Math.round(width * scale)),
                    Math.max(1, Math.round(height * scale)), true);
        } catch (Throwable e) {
            return bmp;
        }
    }

    private void putArtwork(Track track, Bitmap bmp) {
        bmp = capArtwork(bmp);
        track.artwork = bmp;
        if (track.id == null || bmp == null) {
            return;
        }
        artworkMissed.remove(track.id);
        generatedCache.remove(track.id);
        artworkCache.put(track.id, bmp);
        while (artworkCache.size() > ARTWORK_CACHE_MAX) {
            Map.Entry<String, Bitmap> eldest =
                    artworkCache.entrySet().iterator().next();
            artworkCache.remove(eldest.getKey());
            Track evicted = byId.get(eldest.getKey());
            if (evicted != null && evicted.artwork == eldest.getValue()) {
                evicted.artwork = null;
            }
        }
    }

    private Bitmap mediaStoreArtwork(Track track) {
        ContentResolver resolver = appContext.getContentResolver();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                return resolver.loadThumbnail(
                        track.uri, new Size(ARTWORK_MAX_PX, ARTWORK_MAX_PX), null);
            } catch (Throwable ignored) {
                // Fall through to the album-art URI below.
            }
        }
        if (track.albumId > 0) {
            Uri artUri = ContentUris.withAppendedId(
                    Uri.parse("content://media/external/audio/albumart"),
                    track.albumId);
            try (InputStream in = resolver.openInputStream(artUri)) {
                if (in != null) {
                    return decodeDownsampled(in);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private Bitmap embeddedArtwork(Uri uri) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(appContext, uri);
            byte[] art = retriever.getEmbeddedPicture();
            return art == null ? null : decodeDownsampled(art);
        } catch (Throwable e) {
            return null;
        } finally {
            try {
                retriever.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private Bitmap decodeDownsampled(byte[] data) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight);
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    private Bitmap decodeDownsampled(InputStream in) throws IOException {
        byte[] data = readAll(in);
        return data.length == 0 ? null : decodeDownsampled(data);
    }

    private byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) > 0) {
            out.write(buffer, 0, read);
            if (out.size() > 4 * 1024 * 1024) {
                break;
            }
        }
        return out.toByteArray();
    }

    private int sampleSize(int width, int height) {
        int sample = 1;
        while (width / (sample * 2) >= ARTWORK_MAX_PX
                || height / (sample * 2) >= ARTWORK_MAX_PX) {
            sample *= 2;
        }
        return sample;
    }

    /**
     * Accent color for a track, computed by the Rust core from the
     * artwork. Never blocks on IO: while the real cover is still
     * decoding, a provisional accent from the generated placeholder is
     * returned (and not stored), so the stored accent always comes
     * from the real cover once it lands.
     */
    int accent(Track track) {
        if (track == null) {
            return Color.rgb(255, 94, 58);
        }
        if (track.accent != 0) {
            return track.accent;
        }
        Bitmap real = realArtworkCached(track);
        if (real != null) {
            track.accent = computeAccent(real);
            return track.accent;
        }
        boolean noCover = track.id != null && artworkMissed.containsKey(track.id);
        if (noCover) {
            track.accent = computeAccent(generatedCached(track));
            return track.accent;
        }
        requestArtwork(track, null);
        return computeAccent(generatedCached(track));
    }

    private int computeAccent(Bitmap bmp) {
        long r = 0, g = 0, b = 0, n = 0;
        int stepX = Math.max(1, bmp.getWidth() / 24);
        int stepY = Math.max(1, bmp.getHeight() / 24);
        for (int y = 0; y < bmp.getHeight(); y += stepY) {
            for (int x = 0; x < bmp.getWidth(); x += stepX) {
                int px = bmp.getPixel(x, y);
                r += Color.red(px);
                g += Color.green(px);
                b += Color.blue(px);
                n++;
            }
        }
        return n == 0
                ? Color.rgb(255, 94, 58)
                : RustCore.accentColor((int) (r / n), (int) (g / n), (int) (b / n));
    }

    private Bitmap generatedArtwork(int seed) {
        int size = 256;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        float hue = Math.abs(seed % 360);
        int c1 = Color.HSVToColor(new float[]{hue, 0.75f, 0.35f});
        int c2 = Color.HSVToColor(new float[]{(hue + 60) % 360, 0.85f, 0.85f});
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new LinearGradient(0, 0, size, size, c1, c2, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, size, size, paint);
        paint.setShader(null);
        paint.setColor(Color.argb(230, 255, 255, 255));
        for (int i = 0; i < 9; i++) {
            float x = size * (0.16f + i * 0.085f);
            float h = size * (0.10f + 0.16f * Math.abs((float) Math.sin(i * 1.4 + seed)));
            canvas.drawRoundRect(x - 4, size / 2f - h / 2, x + 4, size / 2f + h / 2, 4, 4, paint);
        }
        return bmp;
    }

    // ------------------------------------------------- favorites / stats / lists

    boolean isFavorite(Track track) {
        return track != null && track.id != null && favorites.contains(track.id);
    }

    void toggleFavorite(Track track) {
        if (track == null || track.id == null) {
            return;
        }
        if (!favorites.remove(track.id)) {
            favorites.add(track.id);
        }
        saveUserData();
        notifyPlaylist();
        MusicWidgetProvider.publish(appContext, this);
    }

    List<Track> favoriteTracks() {
        List<Track> result = new ArrayList<>();
        for (Track t : tracks) {
            if (isFavorite(t)) {
                result.add(t);
            }
        }
        return result;
    }

    boolean isPinned(Track track) {
        return track != null && track.id != null && pinned.contains(track.id);
    }

    void togglePin(Track track) {
        if (track == null || track.id == null) {
            return;
        }
        String key = "song:" + track.id;
        if (!pinned.remove(track.id)) {
            pinned.add(0, track.id);
            pinnedOrder.remove(key);
            pinnedOrder.add(0, key);
        } else {
            pinnedOrder.remove(key);
        }
        saveUserData();
        notifyPlaylist();
    }

    /** Pinned tracks in pin order (newest pin first). */
    List<Track> pinnedTracks() {
        List<Track> result = new ArrayList<>();
        for (String id : pinned) {
            Track t = byId.get(id);
            if (t != null && !result.contains(t)) {
                result.add(t);
            }
        }
        return result;
    }

    // ------------------------------------- pinned collections (v0.20.0)

    /**
     * "playlist:<name>" / "album:<name>" / "artist:<name>" /
     * "folder:<name>", or null.
     */
    static String collectionPinKey(String type, String name) {
        if (type == null || name == null || name.trim().isEmpty()
                || !("playlist".equals(type) || "album".equals(type)
                        || "artist".equals(type)
                        || "folder".equals(type))) {
            return null;
        }
        return type + ":" + name.trim();
    }

    /** Pinned-key kind from Rust (1 song..5 folder), Java fallback. */
    static int pinnedKeyKind(String key) {
        try {
            return RustCore.nativePinnedKeyKind(key);
        } catch (Throwable ignored) {
            if (key == null) {
                return 0;
            }
            int colon = key.indexOf(':');
            if (colon <= 0
                    || key.substring(colon + 1).trim().isEmpty()) {
                return 0;
            }
            String prefix = key.substring(0, colon);
            if ("song".equals(prefix)) {
                return 1;
            }
            if ("playlist".equals(prefix)) {
                return 2;
            }
            if ("album".equals(prefix)) {
                return 3;
            }
            if ("artist".equals(prefix)) {
                return 4;
            }
            if ("folder".equals(prefix)) {
                return 5;
            }
            return 0;
        }
    }

    boolean isCollectionPinned(String type, String name) {
        String key = collectionPinKey(type, name);
        return key != null && pinnedCollections.contains(key);
    }

    /** Pins (newest first) or unpins a playlist/album/artist/folder. */
    void toggleCollectionPin(String type, String name) {
        String key = collectionPinKey(type, name);
        if (key == null) {
            return;
        }
        if (!pinnedCollections.remove(key)) {
            pinnedCollections.add(0, key);
            pinnedOrder.remove(key);
            pinnedOrder.add(0, key);
        } else {
            pinnedOrder.remove(key);
        }
        saveUserData();
        notifyPlaylist();
    }

    /** Pinned collection keys, most recently pinned first. */
    List<String> pinnedCollectionKeys() {
        return new ArrayList<>(pinnedCollections);
    }

    /**
     * Every pinned key (songs + collections) in display order.
     * Reconciles the unified order with the two source lists first,
     * so data from before v0.20.0 (song pins only) just works.
     */
    List<String> pinnedOrderKeys() {
        ensurePinnedOrder();
        return new ArrayList<>(pinnedOrder);
    }

    private void ensurePinnedOrder() {
        Set<String> valid = new HashSet<>();
        for (String id : pinned) {
            valid.add("song:" + id);
        }
        valid.addAll(pinnedCollections);
        Set<String> seen = new HashSet<>();
        pinnedOrder.removeIf(key -> !valid.contains(key)
                || !seen.add(key));
        for (String key : pinnedCollections) {
            if (!pinnedOrder.contains(key)) {
                pinnedOrder.add(key);
            }
        }
        for (String id : pinned) {
            String key = "song:" + id;
            if (!pinnedOrder.contains(key)) {
                pinnedOrder.add(key);
            }
        }
    }

    /** Rebuilds the song/collection lists from the unified order. */
    private void syncPinnedListsFromOrder() {
        List<String> songs = new ArrayList<>();
        List<String> collections = new ArrayList<>();
        for (String key : pinnedOrder) {
            if (key.startsWith("song:")) {
                String id = key.substring(5);
                if (pinned.contains(id) && !songs.contains(id)) {
                    songs.add(id);
                }
            } else if (pinnedCollections.contains(key)
                    && !collections.contains(key)) {
                collections.add(key);
            }
        }
        for (String id : pinned) {
            if (!songs.contains(id)) {
                songs.add(id);
            }
        }
        for (String key : pinnedCollections) {
            if (!collections.contains(key)) {
                collections.add(key);
            }
        }
        pinned.clear();
        pinned.addAll(songs);
        pinnedCollections.clear();
        pinnedCollections.addAll(collections);
    }

    /**
     * Moves any pinned item (song, playlist, album or artist) one
     * step up/down among the visible pinned keys (v0.20.0). Pins
     * whose songs are temporarily out of the library keep their
     * place. Saved at once.
     */
    boolean movePinnedKey(String key, int delta,
                          List<String> visibleKeys) {
        if (key == null || visibleKeys == null) {
            return false;
        }
        ensurePinnedOrder();
        int from = visibleKeys.indexOf(key);
        int target = reorderTarget(visibleKeys.size(), from, delta);
        if (target < 0) {
            return false;
        }
        String other = visibleKeys.get(target);
        int a = pinnedOrder.indexOf(key);
        int b = pinnedOrder.indexOf(other);
        if (a < 0 || b < 0) {
            return false;
        }
        pinnedOrder.set(a, other);
        pinnedOrder.set(b, key);
        syncPinnedListsFromOrder();
        saveUserData();
        notifyPlaylist();
        return true;
    }

    /**
     * Moves a playlist itself one step up/down in the playlists
     * list (v0.20.0). Saved at once into the existing playlist
     * order storage, so the Library and Android Auto (which reads
     * playlistNames) show the same order.
     */
    boolean movePlaylist(String name, int delta) {
        if (name == null) {
            return false;
        }
        List<String> names = new ArrayList<>(playlists.keySet());
        int from = names.indexOf(name.trim());
        int target = reorderTarget(names.size(), from, delta);
        if (target < 0) {
            return false;
        }
        String other = names.get(target);
        names.set(from, other);
        names.set(target, name.trim());
        LinkedHashMap<String, List<String>> rebuilt =
                new LinkedHashMap<>();
        for (String playlist : names) {
            rebuilt.put(playlist, playlists.get(playlist));
        }
        playlists.clear();
        playlists.putAll(rebuilt);
        saveUserData();
        notifyPlaylist();
        return true;
    }

    /**
     * Manual reorder target from the Rust core, with a plain-Java
     * fallback so reordering never depends on the native library.
     */
    private int reorderTarget(int len, int from, int delta) {
        try {
            return RustCore.nativeReorderTarget(len, from, delta);
        } catch (Throwable ignored) {
            if (len < 2 || from < 0 || from >= len || delta == 0) {
                return -1;
            }
            int target = from + (delta > 0 ? 1 : -1);
            return target < 0 || target >= len ? -1 : target;
        }
    }

    /**
     * Moves a pinned song one step up/down in the user's own pin
     * order (v0.17.0). Works on visible positions, so ids of songs
     * temporarily out of the library keep their place. Saved at once.
     */
    boolean movePinned(Track track, int delta) {
        if (track == null || track.id == null) {
            return false;
        }
        List<Track> visible = pinnedTracks();
        int from = -1;
        for (int i = 0; i < visible.size(); i++) {
            if (track.id.equals(visible.get(i).id)) {
                from = i;
                break;
            }
        }
        int target = reorderTarget(visible.size(), from, delta);
        if (target < 0) {
            return false;
        }
        int a = pinned.indexOf(track.id);
        int b = pinned.indexOf(visible.get(target).id);
        if (a < 0 || b < 0) {
            return false;
        }
        pinned.set(a, visible.get(target).id);
        pinned.set(b, track.id);
        saveUserData();
        notifyPlaylist();
        return true;
    }

    /**
     * Moves a song one step up/down inside its playlist (v0.17.0),
     * on visible positions like movePinned. Saved at once; the
     * Mixed Playlist screen and Automix see the new order too.
     */
    boolean moveInPlaylist(String name, Track track, int delta) {
        if (name == null || track == null || track.id == null) {
            return false;
        }
        List<String> ids = playlists.get(name.trim());
        if (ids == null) {
            return false;
        }
        List<Track> visible = playlistTracks(name);
        int from = -1;
        for (int i = 0; i < visible.size(); i++) {
            if (track.id.equals(visible.get(i).id)) {
                from = i;
                break;
            }
        }
        int target = reorderTarget(visible.size(), from, delta);
        if (target < 0) {
            return false;
        }
        int a = ids.indexOf(track.id);
        int b = ids.indexOf(visible.get(target).id);
        if (a < 0 || b < 0) {
            return false;
        }
        ids.set(a, visible.get(target).id);
        ids.set(b, track.id);
        saveUserData();
        notifyPlaylist();
        return true;
    }

    int playCount(Track track) {
        if (track == null || track.id == null) {
            return 0;
        }
        Integer count = playCounts.get(track.id);
        return count == null ? 0 : count;
    }

    List<Track> mostPlayed(int limit) {
        List<Track> result = new ArrayList<>();
        for (Track t : tracks) {
            if (playCount(t) > 0) {
                result.add(t);
            }
        }
        Collections.sort(result, new Comparator<Track>() {
            @Override
            public int compare(Track a, Track b) {
                int byCount = Integer.compare(playCount(b), playCount(a));
                return byCount != 0 ? byCount : a.title.compareToIgnoreCase(b.title);
            }
        });
        return limitList(result, limit);
    }

    List<Track> recentlyPlayed(int limit) {
        List<Track> result = new ArrayList<>();
        for (String id : recentIds) {
            Track t = byId.get(id);
            if (t != null && !result.contains(t)) {
                result.add(t);
            }
        }
        return limitList(result, limit);
    }

    // Smart mix modes (RustCore.nativeSmartMix).
    static final int MIX_DAILY = 0;
    static final int MIX_LIKE_THIS = 1;
    static final int MIX_REDISCOVER = 2;
    static final int MIX_ENERGY = 3;
    static final int MIX_CHILL = 4;

    /**
     * A "Made for You" smart mix from this library only: taste
     * (plays, favorites, recency) plus Automix analysis (BPM, key,
     * energy), scored and ordered in Rust. The daily seed makes the
     * Daily Mix stable within a day and fresh the next. Unanalyzed
     * tracks stay eligible; nothing waits for analysis.
     */
    List<Track> smartMix(int mode, Track seedTrack, int limit) {
        List<Track> all = tracks();
        List<Track> result = new ArrayList<>();
        if (all.isEmpty() || limit <= 0) {
            return result;
        }
        float[] features = new float[all.size() * 4];
        float[] signals = new float[all.size() * 4];
        int seedIndex = -1;
        for (int i = 0; i < all.size(); i++) {
            Track t = all.get(i);
            AnalysisStore.Analysis a = analysisFor(t);
            if (a != null) {
                features[i * 4] = a.bpm;
                features[i * 4 + 1] = a.camelotNumber;
                features[i * 4 + 2] = a.camelotLetter;
                features[i * 4 + 3] = a.energy;
            }
            signals[i * 4] = playCount(t);
            signals[i * 4 + 1] = isFavorite(t) ? 1f : 0f;
            int recentRank = t.id == null ? -1 : recentIds.indexOf(t.id);
            signals[i * 4 + 2] = recentRank < 0 ? 0f
                    : Math.max(0f, 1f - recentRank / 20f);
            signals[i * 4 + 3] = seedTrack != null && t.artist != null
                    && t.artist.equalsIgnoreCase(seedTrack.artist) ? 1f : 0f;
            if (seedTrack != null && t.id != null
                    && t.id.equals(seedTrack.id)) {
                seedIndex = i;
            }
        }
        long daySeed = System.currentTimeMillis() / 86400000L;
        int[] order = RustCore.nativeSmartMix(features, signals, mode,
                seedIndex, limit, daySeed * 2654435761L + mode);
        if (order != null) {
            for (int index : order) {
                if (index >= 0 && index < all.size()) {
                    result.add(all.get(index));
                }
            }
        }
        return result;
    }

    List<Track> recentlyAdded(int limit) {
        List<Track> result = new ArrayList<>(tracks);
        Collections.sort(result, new Comparator<Track>() {
            @Override
            public int compare(Track a, Track b) {
                int byDate = Long.compare(b.dateAdded, a.dateAdded);
                return byDate != 0 ? byDate : a.title.compareToIgnoreCase(b.title);
            }
        });
        return limitList(result, limit);
    }

    private <T> List<T> limitList(List<T> list, int limit) {
        if (limit <= 0) {
            return new ArrayList<>();
        }
        if (list.size() > limit) {
            return new ArrayList<>(list.subList(0, limit));
        }
        return list;
    }

    private void recordPlay(Track track) {
        if (track.id == null) {
            return;
        }
        Integer count = playCounts.get(track.id);
        playCounts.put(track.id, count == null ? 1 : count + 1);
        recentIds.remove(track.id);
        recentIds.add(0, track.id);
        while (recentIds.size() > RECENT_MAX) {
            recentIds.remove(recentIds.size() - 1);
        }
        ListenEvent event = new ListenEvent();
        event.trackId = track.id;
        event.startedAtMs = System.currentTimeMillis();
        listenEvents.add(event);
        while (listenEvents.size() > LISTEN_EVENTS_MAX) {
            listenEvents.remove(0);
        }
        currentEvent = event;
        saveUserData();
        saveStats();
    }

    /**
     * Adds the real elapsed playback time to the current track's event
     * and all-time total. Driven by the 50ms ticker; deltas over a
     * second (pause, sleep, process stall) never count as listening.
     */
    private void accumulateListening(long nowElapsed) {
        if (!playing || curSlot == null || curSlot.track == null
                || curSlot.track.id == null || !safeIsPlaying(curSlot)) {
            lastStatsTickElapsed = 0;
            return;
        }
        if (lastStatsTickElapsed > 0) {
            long delta = nowElapsed - lastStatsTickElapsed;
            if (delta > 0 && delta <= 1000) {
                String id = curSlot.track.id;
                if (currentEvent == null
                        || !id.equals(currentEvent.trackId)) {
                    currentEvent = null;
                    for (int i = listenEvents.size() - 1; i >= 0; i--) {
                        if (id.equals(listenEvents.get(i).trackId)) {
                            currentEvent = listenEvents.get(i);
                            break;
                        }
                    }
                    if (currentEvent == null) {
                        currentEvent = new ListenEvent();
                        currentEvent.trackId = id;
                        currentEvent.startedAtMs =
                                System.currentTimeMillis();
                        listenEvents.add(currentEvent);
                    }
                }
                currentEvent.listenedMs += delta;
                Long total = listenedByTrack.get(id);
                listenedByTrack.put(id,
                        (total == null ? 0L : total) + delta);
                statsUnsavedMs += delta;
                if (statsUnsavedMs >= 30000) {
                    statsUnsavedMs = 0;
                    saveStats();
                }
            }
        }
        lastStatsTickElapsed = nowElapsed;
    }

    boolean hasListeningStats() {
        return !playCounts.isEmpty() || !listenEvents.isEmpty();
    }

    /** Total listened ms since sinceMs; sinceMs <= 0 = all time. */
    long listenedMsSince(long sinceMs) {
        if (sinceMs <= 0) {
            long total = 0;
            for (long ms : listenedByTrack.values()) {
                total += ms;
            }
            return total;
        }
        long total = 0;
        for (ListenEvent e : listenEvents) {
            if (e.startedAtMs >= sinceMs) {
                total += e.listenedMs;
            }
        }
        return total;
    }

    int playsSince(long sinceMs) {
        if (sinceMs <= 0) {
            int total = 0;
            for (int count : playCounts.values()) {
                total += count;
            }
            return total;
        }
        int total = 0;
        for (ListenEvent e : listenEvents) {
            if (e.startedAtMs >= sinceMs) {
                total++;
            }
        }
        return total;
    }

    int uniqueTracksSince(long sinceMs) {
        Set<String> ids = new HashSet<>();
        if (sinceMs <= 0) {
            ids.addAll(playCounts.keySet());
        } else {
            for (ListenEvent e : listenEvents) {
                if (e.startedAtMs >= sinceMs) {
                    ids.add(e.trackId);
                }
            }
        }
        return ids.size();
    }

    int uniqueArtistsSince(long sinceMs) {
        Set<String> names = new HashSet<>();
        for (TrackStat stat : topTrackStats(sinceMs, Integer.MAX_VALUE)) {
            if (stat.track.artist != null
                    && !stat.track.artist.trim().isEmpty()) {
                names.add(stat.track.artist.trim());
            }
        }
        return names.size();
    }

    /**
     * Top tracks by plays, then listening time. All time uses the
     * lifetime play counts (including listening before v0.9.0);
     * a period uses the dated events.
     */
    List<TrackStat> topTrackStats(long sinceMs, int limit) {
        Map<String, TrackStat> byTrack = new LinkedHashMap<>();
        if (sinceMs <= 0) {
            for (Track t : tracks) {
                int plays = playCount(t);
                if (plays <= 0) {
                    continue;
                }
                TrackStat stat = new TrackStat();
                stat.track = t;
                stat.plays = plays;
                Long ms = listenedByTrack.get(t.id);
                stat.listenedMs = ms == null ? 0L : ms;
                byTrack.put(t.id, stat);
            }
        } else {
            for (ListenEvent e : listenEvents) {
                if (e.startedAtMs < sinceMs) {
                    continue;
                }
                Track t = byId.get(e.trackId);
                if (t == null) {
                    continue;
                }
                TrackStat stat = byTrack.get(e.trackId);
                if (stat == null) {
                    stat = new TrackStat();
                    stat.track = t;
                    byTrack.put(e.trackId, stat);
                }
                stat.plays++;
                stat.listenedMs += e.listenedMs;
            }
        }
        List<TrackStat> result = new ArrayList<>(byTrack.values());
        Collections.sort(result, new Comparator<TrackStat>() {
            @Override
            public int compare(TrackStat a, TrackStat b) {
                int byPlays = Integer.compare(b.plays, a.plays);
                if (byPlays != 0) {
                    return byPlays;
                }
                int byTime = Long.compare(b.listenedMs, a.listenedMs);
                return byTime != 0 ? byTime
                        : a.track.title.compareToIgnoreCase(b.track.title);
            }
        });
        return limitList(result, limit);
    }

    List<NameStat> topArtistStats(long sinceMs, int limit) {
        return topNameStats(sinceMs, limit, true);
    }

    List<NameStat> topAlbumStats(long sinceMs, int limit) {
        return topNameStats(sinceMs, limit, false);
    }

    private List<NameStat> topNameStats(long sinceMs, int limit,
                                        boolean artist) {
        Map<String, NameStat> byName = new LinkedHashMap<>();
        Map<String, Set<String>> tracksByName = new HashMap<>();
        for (TrackStat stat
                : topTrackStats(sinceMs, Integer.MAX_VALUE)) {
            String raw = artist ? stat.track.artist : stat.track.album;
            if (raw == null || raw.trim().isEmpty()) {
                continue;
            }
            String name = raw.trim();
            NameStat agg = byName.get(name);
            if (agg == null) {
                agg = new NameStat();
                agg.name = name;
                byName.put(name, agg);
                tracksByName.put(name, new HashSet<String>());
            }
            agg.plays += stat.plays;
            agg.listenedMs += stat.listenedMs;
            tracksByName.get(name).add(stat.track.id);
        }
        List<NameStat> result = new ArrayList<>(byName.values());
        for (NameStat agg : result) {
            agg.tracks = tracksByName.get(agg.name).size();
        }
        Collections.sort(result, new Comparator<NameStat>() {
            @Override
            public int compare(NameStat a, NameStat b) {
                int byPlays = Integer.compare(b.plays, a.plays);
                if (byPlays != 0) {
                    return byPlays;
                }
                int byTime = Long.compare(b.listenedMs, a.listenedMs);
                return byTime != 0 ? byTime
                        : a.name.compareToIgnoreCase(b.name);
            }
        });
        return limitList(result, limit);
    }

    /**
     * Listened ms per local calendar day, oldest first, ending today.
     * An event counts toward the day it started.
     */
    long[] listenedMsByDay(int days) {
        long[] result = new long[Math.max(0, days)];
        if (days <= 0) {
            return result;
        }
        Calendar start = Calendar.getInstance();
        start.set(Calendar.HOUR_OF_DAY, 0);
        start.set(Calendar.MINUTE, 0);
        start.set(Calendar.SECOND, 0);
        start.set(Calendar.MILLISECOND, 0);
        start.add(Calendar.DAY_OF_YEAR, -(days - 1));
        long[] bounds = new long[days + 1];
        for (int i = 0; i <= days; i++) {
            bounds[i] = start.getTimeInMillis();
            start.add(Calendar.DAY_OF_YEAR, 1);
        }
        for (ListenEvent e : listenEvents) {
            if (e.startedAtMs < bounds[0]
                    || e.startedAtMs >= bounds[days]) {
                continue;
            }
            for (int i = 0; i < days; i++) {
                if (e.startedAtMs >= bounds[i]
                        && e.startedAtMs < bounds[i + 1]) {
                    result[i] += e.listenedMs;
                    break;
                }
            }
        }
        return result;
    }

    void clearListeningStats() {
        playCounts.clear();
        recentIds.clear();
        listenEvents.clear();
        listenedByTrack.clear();
        currentEvent = null;
        statsUnsavedMs = 0;
        saveUserData();
        saveStats();
        notifyPlaylist();
    }

    private void saveStats() {
        try {
            JSONArray events = new JSONArray();
            for (ListenEvent e : listenEvents) {
                JSONArray row = new JSONArray();
                row.put(e.trackId);
                row.put(e.startedAtMs);
                row.put(e.listenedMs);
                events.put(row);
            }
            JSONObject listened = new JSONObject();
            for (Map.Entry<String, Long> e : listenedByTrack.entrySet()) {
                listened.put(e.getKey(), e.getValue().longValue());
            }
            prefs.edit()
                    .putString("v9_listen_events", events.toString())
                    .putString("v9_listened_by_track", listened.toString())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    List<String> playlistNames() {
        return new ArrayList<>(playlists.keySet());
    }

    boolean createPlaylist(String name) {
        if (name == null) {
            return false;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty() || playlists.containsKey(trimmed)) {
            return false;
        }
        playlists.put(trimmed, new ArrayList<String>());
        saveUserData();
        notifyPlaylist();
        return true;
    }

    void deletePlaylist(String name) {
        if (name == null) {
            return;
        }
        String trimmed = name.trim();
        if (playlists.remove(trimmed) != null) {
            String key = "playlist:" + trimmed;
            pinnedCollections.remove(key);
            pinnedOrder.remove(key);
            for (List<String> members : folders.values()) {
                members.remove(trimmed);
            }
            saveUserData();
            notifyPlaylist();
        }
    }

    /**
     * Renames a playlist, keeping its place in the list, its folder
     * membership, its pin and any pending Smart Reorder undo
     * (v0.22.0). False for a blank name or a name another playlist
     * has; renaming to the same name is a no-op success.
     */
    boolean renamePlaylist(String oldName, String newName) {
        if (oldName == null || newName == null) {
            return false;
        }
        String from = oldName.trim();
        String to = newName.trim();
        if (to.isEmpty() || !playlists.containsKey(from)) {
            return false;
        }
        if (from.equals(to)) {
            return true;
        }
        if (playlists.containsKey(to)) {
            return false;
        }
        LinkedHashMap<String, List<String>> rebuilt =
                new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : playlists.entrySet()) {
            rebuilt.put(e.getKey().equals(from) ? to : e.getKey(),
                    e.getValue());
        }
        playlists.clear();
        playlists.putAll(rebuilt);
        for (List<String> members : folders.values()) {
            int at = members.indexOf(from);
            if (at >= 0) {
                members.set(at, to);
            }
        }
        String oldKey = "playlist:" + from;
        String newKey = "playlist:" + to;
        int at = pinnedCollections.indexOf(oldKey);
        if (at >= 0) {
            pinnedCollections.set(at, newKey);
        }
        at = pinnedOrder.indexOf(oldKey);
        if (at >= 0) {
            pinnedOrder.set(at, newKey);
        }
        if (from.equals(playlistUndoName)) {
            playlistUndoName = to;
        }
        saveUserData();
        notifyPlaylist();
        return true;
    }

    /** Every library track on an album, in library order (v0.22.0). */
    List<Track> albumTracks(String album) {
        List<Track> result = new ArrayList<>();
        if (album == null) {
            return result;
        }
        String wanted = album.trim();
        for (Track t : tracks) {
            if (wanted.equals(t.album)) {
                result.add(t);
            }
        }
        return result;
    }

    /** Every library track by an artist, in library order (v0.22.0). */
    List<Track> artistTracks(String artist) {
        List<Track> result = new ArrayList<>();
        if (artist == null) {
            return result;
        }
        String wanted = artist.trim();
        for (Track t : tracks) {
            if (wanted.equals(t.artist)) {
                result.add(t);
            }
        }
        return result;
    }

    List<Track> playlistTracks(String name) {
        List<Track> result = new ArrayList<>();
        if (name == null) {
            return result;
        }
        List<String> ids = playlists.get(name.trim());
        if (ids == null) {
            return result;
        }
        for (String id : ids) {
            Track t = byId.get(id);
            if (t != null) {
                result.add(t);
            }
        }
        return result;
    }

    void addToPlaylist(String name, Track track) {
        if (name == null || track == null || track.id == null) {
            return;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        List<String> ids = playlists.get(trimmed);
        if (ids == null) {
            ids = new ArrayList<>();
            playlists.put(trimmed, ids);
        }
        if (!ids.contains(track.id)) {
            ids.add(track.id);
        }
        saveUserData();
        notifyPlaylist();
    }

    // ------------------------------------------- Mixed Playlist (v0.15.0)

    /** [bpm, camelotNumber, camelotLetter, energy] per track for Rust. */
    private float[] mixedFeatures(List<Track> list) {
        float[] features = new float[list.size() * 4];
        for (int i = 0; i < list.size(); i++) {
            AnalysisStore.Analysis a = analysisFor(list.get(i));
            if (a != null) {
                features[i * 4] = a.bpm;
                features[i * 4 + 1] = a.camelotNumber;
                features[i * 4 + 2] = a.camelotLetter;
                features[i * 4 + 3] = a.energy;
            }
        }
        return features;
    }

    /**
     * Smart Reorder preview for a playlist: every track exactly once,
     * first track kept, ordered for the smoothest consecutive
     * transitions. Returns null when the native order is unavailable
     * or invalid; nothing is saved until applyPlaylistOrder.
     */
    List<Track> mixedOrderPreview(List<Track> list) {
        if (list == null || list.size() < 2 || nativeAutomixBroken) {
            return null;
        }
        int[] order = null;
        try {
            order = RustCore.nativeMixedPlaylistOrder(
                    mixedFeatures(list), 0);
        } catch (Throwable e) {
            nativeAutomixBroken = true;
            DiagLog.log("nativeMixedPlaylistOrder unavailable: " + e);
        }
        if (order == null || order.length != list.size()) {
            return null;
        }
        boolean[] seen = new boolean[list.size()];
        List<Track> result = new ArrayList<>();
        for (int index : order) {
            if (index < 0 || index >= list.size() || seen[index]) {
                return null;
            }
            seen[index] = true;
            result.add(list.get(index));
        }
        return result;
    }

    /** Average transition match 0..100 of a track order, or -1. */
    float mixedAverage(List<Track> list) {
        if (list == null || list.size() < 2 || nativeAutomixBroken) {
            return -1f;
        }
        float[] order = new float[list.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        try {
            float avg = RustCore.nativeMixedPlaylistAverage(
                    mixedFeatures(list), order);
            return avg < 0f || Float.isNaN(avg)
                    ? -1f : Math.min(100f, avg);
        } catch (Throwable e) {
            nativeAutomixBroken = true;
            DiagLog.log("nativeMixedPlaylistAverage unavailable: " + e);
            return -1f;
        }
    }

    /**
     * Persists a new playlist order (Smart Reorder apply). Ids that are
     * in the playlist but not in the visible order (songs temporarily
     * out of the library) are kept at the end, never deleted. The
     * previous order is remembered for one-level undo.
     */
    boolean applyPlaylistOrder(String name, List<Track> ordered) {
        if (name == null || ordered == null) {
            return false;
        }
        String trimmed = name.trim();
        List<String> ids = playlists.get(trimmed);
        if (ids == null) {
            return false;
        }
        playlistUndoName = trimmed;
        playlistUndoIds = new ArrayList<>(ids);
        List<String> next = new ArrayList<>();
        for (Track t : ordered) {
            if (t != null && t.id != null && ids.contains(t.id)
                    && !next.contains(t.id)) {
                next.add(t.id);
            }
        }
        for (String id : ids) {
            if (!next.contains(id)) {
                next.add(id);
            }
        }
        playlists.put(trimmed, next);
        saveUserData();
        DiagLog.log("mixed playlist reorder applied " + trimmed
                + " (" + next.size() + " tracks)");
        notifyPlaylist();
        return true;
    }

    boolean canUndoPlaylistOrder(String name) {
        return playlistUndoIds != null && name != null
                && name.trim().equals(playlistUndoName)
                && playlists.containsKey(playlistUndoName);
    }

    boolean undoPlaylistOrder(String name) {
        if (!canUndoPlaylistOrder(name)) {
            return false;
        }
        playlists.put(playlistUndoName,
                new ArrayList<>(playlistUndoIds));
        playlistUndoName = null;
        playlistUndoIds = null;
        saveUserData();
        DiagLog.log("mixed playlist reorder undone");
        notifyPlaylist();
        return true;
    }

    // ------------------------------------- playlist folders (v0.21.0)

    /** Folder names in creation order. */
    List<String> folderNames() {
        return new ArrayList<>(folders.keySet());
    }

    boolean folderExists(String name) {
        return name != null && folders.containsKey(name.trim());
    }

    /** Creates an empty folder; false for a blank/duplicate name. */
    boolean createFolder(String name) {
        if (name == null) {
            return false;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty() || folders.containsKey(trimmed)) {
            return false;
        }
        folders.put(trimmed, new ArrayList<String>());
        saveUserData();
        notifyPlaylist();
        return true;
    }

    /**
     * Renames a folder, keeping its place, its playlists and its
     * pin. False for a blank name or a name another folder has.
     */
    boolean renameFolder(String oldName, String newName) {
        if (oldName == null || newName == null) {
            return false;
        }
        String from = oldName.trim();
        String to = newName.trim();
        if (to.isEmpty() || !folders.containsKey(from)) {
            return false;
        }
        if (from.equals(to)) {
            return true;
        }
        if (folders.containsKey(to)) {
            return false;
        }
        LinkedHashMap<String, List<String>> rebuilt =
                new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : folders.entrySet()) {
            rebuilt.put(e.getKey().equals(from) ? to : e.getKey(),
                    e.getValue());
        }
        folders.clear();
        folders.putAll(rebuilt);
        String oldKey = "folder:" + from;
        String newKey = "folder:" + to;
        int at = pinnedCollections.indexOf(oldKey);
        if (at >= 0) {
            pinnedCollections.set(at, newKey);
        }
        at = pinnedOrder.indexOf(oldKey);
        if (at >= 0) {
            pinnedOrder.set(at, newKey);
        }
        saveUserData();
        notifyPlaylist();
        return true;
    }

    /**
     * Moves a folder one step up/down among the folders (v0.22.0),
     * with the same Rust reorder target the other lists use. Saved
     * at once into the existing folder order storage, so the
     * Playlists screen, Library and Android Auto agree.
     */
    boolean moveFolder(String name, int delta) {
        if (name == null) {
            return false;
        }
        List<String> names = new ArrayList<>(folders.keySet());
        int from = names.indexOf(name.trim());
        int target = reorderTarget(names.size(), from, delta);
        if (target < 0) {
            return false;
        }
        String other = names.get(target);
        names.set(from, other);
        names.set(target, name.trim());
        LinkedHashMap<String, List<String>> rebuilt =
                new LinkedHashMap<>();
        for (String folder : names) {
            rebuilt.put(folder, folders.get(folder));
        }
        folders.clear();
        folders.putAll(rebuilt);
        saveUserData();
        notifyPlaylist();
        return true;
    }

    /** Deletes the folder only; its playlists stay in the library. */
    void deleteFolder(String name) {
        if (name == null) {
            return;
        }
        String trimmed = name.trim();
        if (folders.remove(trimmed) != null) {
            String key = "folder:" + trimmed;
            pinnedCollections.remove(key);
            pinnedOrder.remove(key);
            saveUserData();
            notifyPlaylist();
        }
    }

    /** Playlists inside a folder that still exist, in folder order. */
    List<String> folderPlaylists(String name) {
        List<String> result = new ArrayList<>();
        if (name == null) {
            return result;
        }
        List<String> members = folders.get(name.trim());
        if (members == null) {
            return result;
        }
        for (String playlist : members) {
            if (playlists.containsKey(playlist)
                    && !result.contains(playlist)) {
                result.add(playlist);
            }
        }
        return result;
    }

    /** The folder a playlist lives in, or null when it is loose. */
    String folderOfPlaylist(String playlist) {
        if (playlist == null) {
            return null;
        }
        String trimmed = playlist.trim();
        for (Map.Entry<String, List<String>> e : folders.entrySet()) {
            if (e.getValue().contains(trimmed)) {
                return e.getKey();
            }
        }
        return null;
    }

    /**
     * Moves a playlist into a folder (null folder = out of any
     * folder). A playlist is in at most one folder, so moving it
     * removes it from the previous one first.
     */
    boolean movePlaylistToFolder(String playlist, String folder) {
        if (playlist == null || !playlists.containsKey(playlist.trim())) {
            return false;
        }
        String trimmed = playlist.trim();
        String target = folder == null ? null : folder.trim();
        if (target != null && !folders.containsKey(target)) {
            return false;
        }
        for (List<String> members : folders.values()) {
            members.remove(trimmed);
        }
        if (target != null) {
            folders.get(target).add(trimmed);
        }
        saveUserData();
        notifyPlaylist();
        return true;
    }

    /**
     * Every song in a folder: its playlists in folder order, each
     * playlist's songs in playlist order, a song that is in two of
     * the folder's playlists only once (first place wins).
     */
    List<Track> folderTracks(String name) {
        List<Track> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String playlist : folderPlaylists(name)) {
            for (Track track : playlistTracks(playlist)) {
                if (track.id == null || seen.add(track.id)) {
                    result.add(track);
                }
            }
        }
        return result;
    }

    /**
     * Moves a loose playlist one step among the visible loose
     * playlists (v0.21.0), so playlists hidden inside folders do
     * not eat an arrow tap. Saved at once.
     */
    boolean movePlaylistAmong(String name, int delta,
                              List<String> visibleNames) {
        if (name == null || visibleNames == null) {
            return false;
        }
        int from = visibleNames.indexOf(name.trim());
        int target = reorderTarget(visibleNames.size(), from, delta);
        if (target < 0) {
            return false;
        }
        String other = visibleNames.get(target);
        List<String> names = new ArrayList<>(playlists.keySet());
        int a = names.indexOf(name.trim());
        int b = names.indexOf(other);
        if (a < 0 || b < 0) {
            return false;
        }
        names.set(a, other);
        names.set(b, name.trim());
        LinkedHashMap<String, List<String>> rebuilt =
                new LinkedHashMap<>();
        for (String playlist : names) {
            rebuilt.put(playlist, playlists.get(playlist));
        }
        playlists.clear();
        playlists.putAll(rebuilt);
        saveUserData();
        notifyPlaylist();
        return true;
    }

    void removeFromPlaylist(String name, Track track) {
        if (name == null || track == null || track.id == null) {
            return;
        }
        List<String> ids = playlists.get(name.trim());
        if (ids != null && ids.remove(track.id)) {
            saveUserData();
            notifyPlaylist();
        }
    }

    // ------------------------------------------------------------- Automix

    void setAnalysisListener(AnalysisListener listener) {
        analysisListener = listener;
    }

    boolean automixEnabled() {
        return automixEnabled;
    }

    void setAutomixEnabled(boolean enabled) {
        if (automixEnabled == enabled) {
            return;
        }
        automixEnabled = enabled;
        saveSettings();
        DiagLog.log("automix " + (enabled ? "on" : "off"));
        if (!enabled) {
            // A transition in flight ends now, on the incoming track.
            if (automixActive) {
                finishFade();
            }
            cancelAutomixStandby();
            maybePrepareGapless();
        } else {
            clearGapless();
        }
    }

    /** Analysis attached to a track, or null when not analyzed yet. */
    AnalysisStore.Analysis analysisFor(Track track) {
        attachCachedAnalysis(track);
        return track == null ? null : track.analysis;
    }

    /** 0 = not analyzed, 1 = queued/analyzing, 2 = analyzed, 3 = failed.
     *  A quick provisional analysis is state 2: it is ready to mix with
     *  while refinement continues in the background. */
    int analysisState(Track track) {
        if (track == null) {
            return 0;
        }
        if (analysisFor(track) != null) {
            return 2;
        }
        String key = AnalysisStore.keyFor(track);
        if (trackAnalyzer.isQueuedOrRunning(key)) {
            return 1;
        }
        return failedAnalysisKeys.contains(key) ? 3 : 0;
    }

    /** True while a usable quick/old analysis is being refined. */
    boolean analysisRefining(Track track) {
        if (track == null) {
            return false;
        }
        AnalysisStore.Analysis a = analysisFor(track);
        return a != null && (!a.complete || !a.hasBands())
                && trackAnalyzer.isQueuedOrRunning(
                        AnalysisStore.keyFor(track));
    }

    int analysisPercent() {
        return trackAnalyzer.batchPercent();
    }

    int analyzedCount() {
        int count = 0;
        for (Track t : tracks) {
            if (analysisFor(t) != null) {
                count++;
            }
        }
        return count;
    }

    boolean analysisBusy() {
        return trackAnalyzer.isBusy();
    }

    int analysisDone() {
        return trackAnalyzer.batchDone();
    }

    int analysisTotal() {
        return trackAnalyzer.batchTotal();
    }

    void stopAnalysis() {
        DiagLog.log("analysis stopped by user");
        trackAnalyzer.cancelAll();
    }

    /**
     * Queues every unanalyzed library track for background analysis:
     * current track first, then what is coming up in the queue, then
     * the rest of the library. Returns how many were queued.
     * forceRetry also re-queues tracks that failed earlier this session
     * (the Auto button); opening the Mix tab passes false so a broken
     * file is not retried on every visit.
     */
    int startAutoAnalysis(boolean forceRetry) {
        List<Track> ordered = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int pos = queuePosition();
        Track current = currentTrack();
        addAnalysisCandidate(ordered, seen, current, forceRetry);
        for (int i = pos + 1; i < queue.size(); i++) {
            addAnalysisCandidate(ordered, seen, queue.get(i), forceRetry);
        }
        for (int i = 0; i < pos && i < queue.size(); i++) {
            addAnalysisCandidate(ordered, seen, queue.get(i), forceRetry);
        }
        for (Track t : tracks) {
            addAnalysisCandidate(ordered, seen, t, forceRetry);
        }
        if (!ordered.isEmpty()) {
            DiagLog.log("analysis queued " + ordered.size() + " tracks");
            // Current + next jump the library queue; everything else is
            // quick-first background work on two workers.
            trackAnalyzer.enqueue(ordered, analyzerBridge, false, 2);
        }
        return ordered.size();
    }

    /** Queues specific tracks urgently (editor pair / play mix). */
    int analyzeTracks(List<Track> toAnalyze) {
        List<Track> ordered = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (toAnalyze != null) {
            for (Track t : toAnalyze) {
                addAnalysisCandidate(ordered, seen, t, true);
            }
        }
        if (!ordered.isEmpty()) {
            trackAnalyzer.enqueue(ordered, analyzerBridge, true, 0);
        }
        return ordered.size();
    }

    private void addAnalysisCandidate(List<Track> ordered, Set<String> seen,
                                      Track track, boolean forceRetry) {
        AnalysisStore.Analysis existing = analysisFor(track);
        if (track == null || (existing != null && existing.complete
                && existing.hasBands())) {
            return;
        }
        String key = AnalysisStore.keyFor(track);
        if (!seen.add(key)) {
            return;
        }
        if (!forceRetry && failedAnalysisKeys.contains(key)) {
            return;
        }
        if (forceRetry) {
            failedAnalysisKeys.remove(key);
        }
        ordered.add(track);
    }

    /** Analyzer callbacks (background thread) re-posted to the UI. */
    private final TrackAnalyzer.Listener analyzerBridge =
            new TrackAnalyzer.Listener() {
                @Override
                public void onProgress(final int done, final int total,
                                       final String currentTitle,
                                       final int percent) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (analysisListener != null) {
                                analysisListener.onAnalysisProgress(
                                        done, total, currentTitle, percent);
                            }
                        }
                    });
                }

                @Override
                public void onTrackAnalyzed(
                        final Track track,
                        final AnalysisStore.Analysis analysis,
                        final boolean cancelled) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            String key = AnalysisStore.keyFor(track);
                            if (analysis != null) {
                                failedAnalysisKeys.remove(key);
                                attachAnalysisByKey(key, analysis);
                            } else if (!cancelled
                                    && analysisStore.get(key) == null) {
                                failedAnalysisKeys.add(key);
                            }
                            automixPlanKey = null;
                            notifyAnalysisTrack(track);
                        }
                    });
                }

                @Override
                public void onBatchFinished(final boolean cancelled,
                                            final int done,
                                            final int total) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            DiagLog.log("analysis batch finished done="
                                    + done + "/" + total
                                    + " cancelled=" + cancelled);
                            if (analysisListener != null) {
                                analysisListener.onAnalysisFinished(
                                        cancelled, done, total);
                            }
                        }
                    });
                }
            };

    private void notifyAnalysisTrack(Track track) {
        if (analysisListener != null) {
            try {
                analysisListener.onAnalysisTrack(track);
            } catch (Throwable ignored) {
            }
        }
    }

    /** The same file can exist as several Track objects (library,
     *  queue, slots after a rescan); attach the result to all of them. */
    private void attachAnalysisByKey(String key,
                                     AnalysisStore.Analysis analysis) {
        for (Track t : tracks) {
            if (key.equals(AnalysisStore.keyFor(t))) {
                t.analysis = analysis;
            }
        }
        for (Track t : queue) {
            if (key.equals(AnalysisStore.keyFor(t))) {
                t.analysis = analysis;
            }
        }
        for (Slot slot : slots) {
            if (slot.track != null
                    && key.equals(AnalysisStore.keyFor(slot.track))) {
                slot.track.analysis = analysis;
            }
        }
    }

    // ------------------------------------------- transition edits and plans

    AnalysisStore.TransitionEdit transitionEditFor(Track from, Track to) {
        if (from == null || to == null) {
            return null;
        }
        return analysisStore.editFor(AnalysisStore.keyFor(from),
                AnalysisStore.keyFor(to));
    }

    void saveTransitionEdit(Track from, Track to,
                            AnalysisStore.TransitionEdit edit) {
        if (from == null || to == null) {
            return;
        }
        analysisStore.putEdit(AnalysisStore.keyFor(from),
                AnalysisStore.keyFor(to), edit);
        automixPlanKey = null;
        automixFailedPairKey = null;
        DiagLog.log("transition edit saved " + from.title + " -> "
                + to.title + (edit == null ? " (cleared)"
                : " preset=" + presetName(edit.preset)
                + " bars=" + edit.bars));
    }

    /** Compatibility 0..100 for a pair, or -1 when unknown. */
    float compatForPair(Track from, Track to) {
        AnalysisStore.Analysis a = analysisFor(from);
        AnalysisStore.Analysis b = analysisFor(to);
        if (a == null || b == null || nativeAutomixBroken) {
            return -1f;
        }
        try {
            float score = (float) RustCore.nativeCompat(
                    a.bpm, a.camelotNumber, a.camelotLetter, a.energy,
                    b.bpm, b.camelotNumber, b.camelotLetter, b.energy);
            return score < 0f || Float.isNaN(score)
                    ? -1f : Math.min(100f, score);
        } catch (Throwable e) {
            nativeAutomixBroken = true;
            DiagLog.log("nativeCompat unavailable: " + e);
            return -1f;
        }
    }

    /** Plan for a pair using its saved editor adjustment, if any. */
    TransitionPlan planForPair(Track from, Track to) {
        AnalysisStore.TransitionEdit edit = null;
        if (previewEdit != null && from != null && to != null
                && (from.id + "|" + to.id).equals(previewPairKey)) {
            edit = previewEdit;
        } else {
            edit = transitionEditFor(from, to);
        }
        return planForPair(from, to, edit, true);
    }

    /**
     * Plans a transition. With an edit, its preset/bars/intensities are
     * honored and (when useEditPoints) its exit/entry points replace
     * the suggestion. Returns null when either track is unanalyzed or
     * the native planner rejects the pair and no edit forces one; the
     * caller then falls back to the plain crossfade.
     */
    TransitionPlan planForPair(Track from, Track to,
                               AnalysisStore.TransitionEdit edit,
                               boolean useEditPoints) {
        AnalysisStore.Analysis a = analysisFor(from);
        AnalysisStore.Analysis b = analysisFor(to);
        if ((a == null || b == null) && edit == null) {
            // Ordinary Automix with no user edit: plain crossfade.
            return null;
        }
        float durA = from.durationMs > 0
                ? from.durationMs / 1000f
                : (a != null ? a.durationSec : 180f);
        float durB = to.durationMs > 0
                ? to.durationMs / 1000f
                : (b != null ? b.durationSec : 180f);
        if (durA <= 0f) {
            durA = 180f;
        }
        if (durB <= 0f) {
            durB = 180f;
        }
        int preset = edit == null ? 0 : clamp(edit.preset, 0, 8);
        int barsOverride = edit == null ? 0 : edit.bars;
        if (barsOverride != 2 && barsOverride != 4 && barsOverride != 8
                && barsOverride != 16 && barsOverride != 32) {
            barsOverride = 0;
        }
        TransitionPlan plan = new TransitionPlan();
        plan.presetRequested = preset;
        plan.fromEdit = edit != null;
        if (edit != null) {
            plan.volIntensity = clampFloat(edit.volIntensity, 0f, 1f);
            plan.eqIntensity = clampFloat(edit.eqIntensity, 0f, 1f);
            plan.fxIntensity = clampFloat(edit.fxIntensity, 0f, 1f);
            plan.volOutPts = edit.volOutPts == null ? null
                    : edit.volOutPts.clone();
            plan.volInPts = edit.volInPts == null ? null
                    : edit.volInPts.clone();
            plan.eqPts = edit.eqPts == null ? null : edit.eqPts.clone();
            plan.fxPts = edit.fxPts == null ? null : edit.fxPts.clone();
            plan.fromStartSec = edit.fromStartSec;
            plan.fromEndSec = edit.fromEndSec;
            plan.toEndSec = edit.toEndSec;
        }
        float[] r = null;
        if (a != null && b != null && !nativeAutomixBroken) {
            try {
                r = RustCore.nativePlanTransition(
                        a.bpm, a.beatPhaseSec, a.camelotNumber,
                        a.camelotLetter, a.energy, a.outroStartSec, durA,
                        b.bpm, b.beatPhaseSec, b.camelotNumber,
                        b.camelotLetter, b.energy, b.introEndSec,
                        // Custom (5) is drawn in Java, so the planner
                        // sees Auto; every other preset goes as-is.
                        preset == 5 ? 0 : preset, barsOverride);
            } catch (Throwable e) {
                nativeAutomixBroken = true;
                DiagLog.log("nativePlanTransition unavailable: " + e);
            }
        }
        boolean nativeOk = r != null && r.length >= 7
                && r[4] > 0.5f && r[4] <= 90f && r[1] >= 0f && r[2] >= 0f
                && !Float.isNaN(r[1]) && !Float.isNaN(r[2]);
        if (nativeOk) {
            plan.score = clampFloat(r[0], 0f, 100f);
            plan.exitSec = r[1];
            plan.entrySec = r[2];
            plan.durationBeats = r[3];
            plan.durationSec = r[4];
            plan.tempoRatio = Float.isNaN(r[5]) ? 1f : r[5];
            plan.presetUsed = preset == 5 ? 5
                    : clamp(Math.round(r[6]), 0, 8);
            if (plan.presetUsed == 0) {
                plan.presetUsed = preset != 0 ? preset : 1;
            }
        } else if (edit != null || nativeAutomixBroken) {
            // Manual/fallback plan. This is what makes Play Mix start
            // immediately while analysis is still running: the user's
            // picked parts/curves/bars are honored with a clean timed
            // transition, then the plan upgrades itself when BPM/key
            // land (the analysis callback clears the cached plan).
            // Fallback length respects the chosen preset's shape:
            // Drop Cut short, Filter Sweep medium, the rest 8 bars.
            int bars = barsOverride != 0 ? barsOverride
                    : preset == 8 ? 2
                    : preset == 7 ? 4 : 8;
            float bpmA = a != null && a.bpm > 0f ? a.bpm : 120f;
            float bpmB = b != null && b.bpm > 0f ? b.bpm : bpmA;
            plan.durationBeats = bars * 4f;
            plan.durationSec = plan.durationBeats * 60f / bpmA;
            plan.exitSec = Math.max(0f, durA - plan.durationSec);
            plan.entrySec = b != null
                    ? Math.max(0f, b.introEndSec) : 0f;
            plan.tempoRatio = a != null && b != null
                    ? clampFloat(bpmA / bpmB, 0.92f, 1.08f) : 1f;
            plan.presetUsed = preset != 0 ? preset : 1;
            plan.score = compatForPair(from, to);
        } else {
            return null;
        }
        plan.bars = barsOverride != 0 ? barsOverride
                : Math.max(1, Math.round(plan.durationBeats / 4f));
        plan.durationSec = clampFloat(plan.durationSec, 1f, 60f);
        plan.tempoRatio = clampFloat(plan.tempoRatio, 0.85f, 1.18f);
        boolean manualPoints = useEditPoints && edit != null
                && edit.entrySec >= 0f
                && (edit.exitSec >= 0f || edit.fromEndSec >= 0f);
        if (manualPoints) {
            plan.entrySec = edit.entrySec;
            if (edit.fromEndSec >= 0f) {
                // The picked outgoing part ends where the mix ends.
                plan.exitSec = Math.max(0f,
                        edit.fromEndSec - plan.durationSec);
            } else {
                plan.exitSec = edit.exitSec;
            }
        } else {
            // Sanity clamps for suggested points: never start mixing
            // absurdly early in the outgoing track (a truncated
            // analysis can misplace the outro) or deep into the next.
            float earliestExit = durA
                    - Math.max(45f, plan.durationSec * 2f);
            if (earliestExit > 0f) {
                plan.exitSec = Math.max(plan.exitSec, earliestExit);
            }
            if (durB > 30f) {
                plan.entrySec = Math.min(plan.entrySec,
                        Math.min(60f, durB / 3f));
            }
        }
        plan.exitSec = clampFloat(plan.exitSec, 0f,
                Math.max(0f, durA - 1f));
        plan.entrySec = clampFloat(plan.entrySec, 0f,
                Math.max(0f, durB - 1f));
        return plan;
    }

    /**
     * The plan for the track playing now into the known next track
     * (in shuffle: the planned Smart Shuffle track), or null
     * (unanalyzed pair, end of queue). Cached per pair +
     * edit; used by the ticker and by the Mix / Now Playing UI.
     */
    TransitionPlan currentAutomixPlan() {
        if (queue.isEmpty()) {
            return null;
        }
        ensureSmartShufflePlan();
        int pos = queuePosition();
        int peek = RustCore.peekNext(true);
        if (pos < 0 || peek < 0 || peek >= queue.size()) {
            automixPlan = null;
            automixPlanKey = null;
            return null;
        }
        Track from = queue.get(pos);
        Track to = queue.get(peek);
        AnalysisStore.TransitionEdit edit = null;
        if (previewEdit != null
                && (from.id + "|" + to.id).equals(previewPairKey)) {
            edit = previewEdit;
        } else {
            edit = transitionEditFor(from, to);
        }
        String key = from.id + "|" + to.id + "|" + pos + "|" + peek + "|"
                + (edit == null ? "auto" : edit.signature())
                + (previewEdit != null ? "|preview" : "");
        if (key.equals(automixPlanKey)) {
            return automixPlan;
        }
        automixPlan = planForPair(from, to, edit, true);
        automixPlanKey = key;
        automixFromPos = pos;
        automixToPos = peek;
        if (automixPlan != null) {
            DiagLog.log("automix plan " + from.title + " -> " + to.title
                    + " score=" + Math.round(automixPlan.score)
                    + " preset=" + presetName(automixPlan.presetUsed)
                    + " bars=" + automixPlan.bars
                    + " exit=" + automixPlan.exitSec + "s entry="
                    + automixPlan.entrySec + "s dur="
                    + automixPlan.durationSec + "s tempo="
                    + automixPlan.tempoRatio);
        }
        return automixPlan;
    }

    boolean automixTransitionActive() {
        return automixActive;
    }

    // -------------------------------------------------------- Smart Order

    /**
     * Reorders the upcoming queue for smooth Automix transitions,
     * keeping the current track where it is. Returns how many upcoming
     * positions changed, or a negative reason: -1 shuffle is on,
     * -2 nothing to reorder, -3 native order invalid/unavailable,
     * -4 fewer than two upcoming tracks are analyzed.
     */
    int smartReorder() {
        if (RustCore.shuffleOn()) {
            return -1;
        }
        int pos = queuePosition();
        if (pos < 0 || queue.size() - pos < 3) {
            return -2;
        }
        List<Track> suffix = new ArrayList<>(
                queue.subList(pos, queue.size()));
        int analyzed = 0;
        float[] features = new float[suffix.size() * 4];
        for (int i = 0; i < suffix.size(); i++) {
            AnalysisStore.Analysis a = analysisFor(suffix.get(i));
            if (a != null) {
                if (i > 0) {
                    analyzed++;
                }
                features[i * 4] = a.bpm;
                features[i * 4 + 1] = a.camelotNumber;
                features[i * 4 + 2] = a.camelotLetter;
                features[i * 4 + 3] = a.energy;
            }
        }
        if (analyzed < 2) {
            return -4;
        }
        int[] order = null;
        if (!nativeAutomixBroken) {
            try {
                order = RustCore.nativeSmartOrder(features, 0);
            } catch (Throwable e) {
                nativeAutomixBroken = true;
                DiagLog.log("nativeSmartOrder unavailable: " + e);
            }
        }
        if (order == null || order.length != suffix.size()) {
            return -3;
        }
        boolean[] seen = new boolean[suffix.size()];
        seen[0] = true;
        for (int index : order) {
            if (index < 0 || index >= suffix.size() || seen[index]) {
                if (index == 0 && seen[0]) {
                    continue;
                }
                return -3;
            }
            seen[index] = true;
        }
        syncManualSize();
        List<Track> newSuffix = new ArrayList<>();
        List<Boolean> newSuffixManual = new ArrayList<>();
        newSuffix.add(suffix.get(0));
        newSuffixManual.add(queueManual.get(pos));
        // Manually queued songs keep the user's order, right after
        // the current track; Smart Order only rearranges the rest.
        for (int i = 1; i < suffix.size(); i++) {
            if (isManualQueued(pos + i)) {
                newSuffix.add(suffix.get(i));
                newSuffixManual.add(Boolean.TRUE);
            }
        }
        for (int index : order) {
            if (index > 0 && !isManualQueued(pos + index)) {
                newSuffix.add(suffix.get(index));
                newSuffixManual.add(Boolean.FALSE);
            }
        }
        if (newSuffix.size() != suffix.size()) {
            return -3;
        }
        int moved = 0;
        for (int i = 0; i < suffix.size(); i++) {
            if (newSuffix.get(i) != suffix.get(i)) {
                moved++;
            }
        }
        smartUndoQueue = new ArrayList<>(queue);
        smartUndoManual = new ArrayList<>(queueManual);
        List<Track> newQueue = new ArrayList<>(queue.subList(0, pos));
        newQueue.addAll(newSuffix);
        List<Boolean> newManual =
                new ArrayList<>(queueManual.subList(0, pos));
        newManual.addAll(newSuffixManual);
        queue.clear();
        queue.addAll(newQueue);
        queueManual.clear();
        queueManual.addAll(newManual);
        RustCore.setCurrent(pos);
        DiagLog.log("smart reorder moved=" + moved + " of "
                + (suffix.size() - 1) + " upcoming");
        afterQueueEdit();
        return moved;
    }

    boolean canUndoSmartOrder() {
        return smartUndoQueue != null;
    }

    boolean undoSmartOrder() {
        if (smartUndoQueue == null) {
            return false;
        }
        Track current = currentTrack();
        queue.clear();
        queue.addAll(smartUndoQueue);
        smartUndoQueue = null;
        queueManual.clear();
        if (smartUndoManual != null) {
            queueManual.addAll(smartUndoManual);
        }
        smartUndoManual = null;
        syncManualSize();
        RustCore.setPlaylistSize(queue.size());
        int pos = 0;
        if (current != null) {
            for (int i = 0; i < queue.size(); i++) {
                if (current.id != null && current.id.equals(queue.get(i).id)) {
                    pos = i;
                    break;
                }
            }
        }
        RustCore.setCurrent(pos);
        curSlot.queuePos = pos;
        DiagLog.log("smart reorder undone");
        afterQueueEdit();
        return true;
    }

    // ----------------------------------------------------- editor preview

    /**
     * Plays a transition exactly as the editor configured it: starts
     * the outgoing track 4 seconds before the exit point and mixes
     * into the incoming track at its entry point. The real queue is
     * saved and restored when the transition completes (or when the
     * user skips), so previewing never loses their place.
     */
    boolean previewTransition(Track from, Track to,
                              AnalysisStore.TransitionEdit edit) {
        if (from == null || to == null) {
            return false;
        }
        // Never wait for analysis: urgent quick analysis runs behind
        // playback and the fallback plan covers the first transition.
        analyzeTracks(java.util.Arrays.asList(from, to));
        if (automixActive) {
            finishFade();
        }
        cancelAutomixStandby();
        if (!previewRestorePending) {
            previewSavedQueue = new ArrayList<>(queue);
            syncManualSize();
            previewSavedManual = new ArrayList<>(queueManual);
            previewSavedFollowsLibrary = queueFollowsLibrary;
            previewRestorePending = true;
        }
        previewEdit = edit == null
                ? new AnalysisStore.TransitionEdit() : edit.copy();
        previewPairKey = from.id + "|" + to.id;
        if (RustCore.shuffleOn()) {
            RustCore.toggleShuffle();
        }
        TransitionPlan plan = planForPair(from, to, previewEdit, true);
        float exitSec = plan != null ? plan.exitSec
                : Math.max(0f, from.durationMs / 1000f - 10f);
        queue.clear();
        queue.add(from);
        queue.add(to);
        resetManual();
        queueFollowsLibrary = false;
        RustCore.setPlaylistSize(queue.size());
        RustCore.setCurrent(0);
        automixPlanKey = null;
        automixFailedPairKey = null;
        clearGapless();
        long seekMs = Math.max(0L, (long) ((exitSec - 4f) * 1000f));
        DiagLog.log("automix preview " + from.title + " -> " + to.title
                + " exit=" + exitSec + "s");
        startQueuePos(0, 0, true, true, seekMs);
        return true;
    }

    /**
     * Plays a user-built mix exactly as picked: the chosen part of
     * the first song, the transition with its curves/bars, then the
     * chosen part of the second song, then a clean stop with the
     * previous queue restored.
     */
    boolean playCustomMix(Track from, Track to,
                          AnalysisStore.TransitionEdit edit) {
        if (from == null || to == null) {
            return false;
        }
        analyzeTracks(java.util.Arrays.asList(from, to));
        if (automixActive) {
            finishFade();
        }
        cancelAutomixStandby();
        if (!previewRestorePending) {
            previewSavedQueue = new ArrayList<>(queue);
            syncManualSize();
            previewSavedManual = new ArrayList<>(queueManual);
            previewSavedFollowsLibrary = queueFollowsLibrary;
            previewRestorePending = true;
        }
        previewEdit = edit == null
                ? new AnalysisStore.TransitionEdit() : edit.copy();
        previewPairKey = from.id + "|" + to.id;
        customMixMode = true;
        customToEndSec = previewEdit.toEndSec;
        if (RustCore.shuffleOn()) {
            RustCore.toggleShuffle();
        }
        partStopSec = -1f;
        queue.clear();
        queue.add(from);
        queue.add(to);
        resetManual();
        queueFollowsLibrary = false;
        RustCore.setPlaylistSize(queue.size());
        RustCore.setCurrent(0);
        automixPlanKey = null;
        automixFailedPairKey = null;
        clearGapless();
        long seekMs = previewEdit.fromStartSec >= 0f
                ? (long) (previewEdit.fromStartSec * 1000f) : 0L;
        DiagLog.log("custom mix play " + from.title + " -> " + to.title
                + " from=" + seekMs + "ms");
        startQueuePos(0, 0, true, true, seekMs);
        return true;
    }

    /** Plays just the picked part of one song, then pauses. */
    boolean previewPart(Track track, float startSec, float endSec) {
        if (track == null) {
            return false;
        }
        if (automixActive) {
            finishFade();
        }
        cancelAutomixStandby();
        if (!previewRestorePending) {
            previewSavedQueue = new ArrayList<>(queue);
            syncManualSize();
            previewSavedManual = new ArrayList<>(queueManual);
            previewSavedFollowsLibrary = queueFollowsLibrary;
            previewRestorePending = true;
        }
        previewEdit = null;
        previewPairKey = null;
        customMixMode = false;
        customToEndSec = -1f;
        partStopSec = endSec;
        queue.clear();
        queue.add(track);
        resetManual();
        queueFollowsLibrary = false;
        RustCore.setPlaylistSize(queue.size());
        RustCore.setCurrent(0);
        automixPlanKey = null;
        clearGapless();
        startQueuePos(0, 0, true, true,
                Math.max(0L, (long) (startSec * 1000f)));
        return true;
    }

    boolean customMixPlaying() {
        return customMixMode || previewEdit != null || partStopSec >= 0f;
    }

    // -------------------------------------------------------- saved mixes

    java.util.List<AnalysisStore.SavedMix> savedMixes() {
        return analysisStore.savedMixes();
    }

    void saveMix(AnalysisStore.SavedMix mix) {
        analysisStore.putMix(mix);
    }

    void deleteMix(String id) {
        analysisStore.removeMix(id);
    }

    /** Finds a library track by its stable analysis key. */
    Track trackByKey(String key) {
        if (key == null) {
            return null;
        }
        for (Track t : tracks) {
            if (key.equals(AnalysisStore.keyFor(t))) {
                return t;
            }
        }
        return null;
    }

    String keyForTrack(Track track) {
        return AnalysisStore.keyFor(track);
    }

    /** Restores the queue saved by previewTransition, keeping the
     *  currently playing track current when it exists in that queue. */
    private void restorePreviewQueue() {
        if (!previewRestorePending) {
            return;
        }
        previewRestorePending = false;
        previewEdit = null;
        previewPairKey = null;
        customMixMode = false;
        customToEndSec = -1f;
        partStopSec = -1f;
        Track current = currentTrack();
        if (previewSavedQueue != null && !previewSavedQueue.isEmpty()) {
            queue.clear();
            queue.addAll(previewSavedQueue);
            queueManual.clear();
            if (previewSavedManual != null) {
                queueManual.addAll(previewSavedManual);
            }
            syncManualSize();
            queueFollowsLibrary = previewSavedFollowsLibrary;
            RustCore.setPlaylistSize(queue.size());
            int pos = -1;
            if (current != null) {
                for (int i = 0; i < queue.size(); i++) {
                    if (current.id != null
                            && current.id.equals(queue.get(i).id)) {
                        pos = i;
                        break;
                    }
                }
            }
            if (pos < 0) {
                pos = clamp(curSlot.queuePos, 0, queue.size() - 1);
            }
            RustCore.setCurrent(pos);
            curSlot.queuePos = pos;
            afterQueueEdit();
        }
        previewSavedQueue = null;
        previewSavedManual = null;
    }

    private void clearPreview() {
        previewRestorePending = false;
        previewEdit = null;
        previewPairKey = null;
        previewSavedQueue = null;
        previewSavedManual = null;
        customMixMode = false;
        customToEndSec = -1f;
        partStopSec = -1f;
    }

    /** Drops a pre-prepared Automix standby player (queue changed,
     *  Automix turned off, manual skip...). Never touches a transition
     *  that is already executing. */
    private void cancelAutomixStandby() {
        if (automixActive) {
            return;
        }
        automixStandbyPos = -1;
        automixStandbyReady = false;
        Slot standby = standbySlot();
        if (standby != curSlot && standby != outSlot
                && standby.track != null) {
            teardownSlot(standby);
        }
    }

    /** Cleanly ends Automix state before a manual start (skip, seek,
     *  new queue): volumes/EQ/reverb/tempo return to user settings. */
    private void cancelAutomixForManualStart() {
        if (tempoRampSlot != null) {
            tempoRampSlot.tempoFactor = 1f;
            tempoRampSlot = null;
        }
        if (automixActive) {
            automixActive = false;
            curSlot.tempoFactor = 1f;
            applyEffects(curSlot);
            DiagLog.log("automix transition cancelled (manual)");
        }
        cancelAutomixStandby();
        automixPlanKey = null;
    }


    // ------------------------------------------------------------- settings

    int crossfadeSeconds() {
        return crossfadeSec;
    }

    void setCrossfadeSeconds(int seconds) {
        crossfadeSec = clamp(seconds, 0, 12);
        saveSettings();
        if (gaplessMode()) {
            maybePrepareGapless();
        } else {
            clearGapless();
        }
    }

    /**
     * The mix (crossfade) master switch. Off means no crossfade at
     * all, automatic or manual: transitions are gapless/instant. The
     * crossfade duration above is kept as-is for when it returns.
     */
    boolean mixEnabled() {
        return mixEnabled;
    }

    void setMixEnabled(boolean enabled) {
        if (mixEnabled == enabled) {
            return;
        }
        mixEnabled = enabled;
        saveSettings();
        if (!enabled) {
            // A plain crossfade in flight ends now, on the incoming
            // track. An Automix transition is governed by its own
            // switch and is left alone.
            if (fading && !automixActive) {
                finishFade();
            }
            maybePrepareGapless();
        } else if (crossfadeSec > 0) {
            clearGapless();
        } else {
            maybePrepareGapless();
        }
    }

    /** 0 = smooth equal-power, 1 = linear, 2 = sharp. */
    int mixStyle() {
        return mixStyle;
    }

    void setMixStyle(int style) {
        int clamped = clamp(style, 0, 2);
        if (mixStyle == clamped) {
            return;
        }
        mixStyle = clamped;
        saveSettings();
        if (fading) {
            applyVolumes();
        }
    }

    /** Glass surface opacity for the UI, 0.35..0.95. */
    float glassAlpha() {
        return glassAlpha;
    }

    void setGlassAlpha(float alpha) {
        glassAlpha = Float.isNaN(alpha) ? 0.72f : clampFloat(alpha, 0.35f, 0.95f);
        saveSettings();
    }

    boolean showShortTracks() {
        return showShort;
    }

    void setShowShortTracks(boolean show) {
        if (showShort == show) {
            return;
        }
        showShort = show;
        saveSettings();
        scanMediaStoreAsync();
    }

    int[] eqBandLevels() {
        return eqLevels.clone();
    }

    void setEqBand(int band, int millibels) {
        if (band < 0 || band >= eqLevels.length) {
            return;
        }
        eqLevels[band] = clamp(millibels, -1500, 1500);
        eqPresetName = "Custom";
        saveSettings();
        applyEffectsToSlots();
    }

    String eqPreset() {
        return eqPresetName;
    }

    void applyEqPreset(String name) {
        if (name == null) {
            return;
        }
        for (int i = 0; i < EQ_PRESETS.length; i++) {
            if (EQ_PRESETS[i].equalsIgnoreCase(name.trim())) {
                for (int band = 0; band < eqLevels.length; band++) {
                    eqLevels[band] = clamp(RustCore.eqPresetBand(i, band), -1500, 1500);
                }
                eqPresetName = EQ_PRESETS[i];
                saveSettings();
                applyEffectsToSlots();
                return;
            }
        }
    }

    int bassStrength() {
        return bassStrength;
    }

    void setBassStrength(int strength) {
        bassStrength = clamp(strength, 0, 1000);
        saveSettings();
        applyEffectsToSlots();
    }

    int virtualizerStrength() {
        return virtualizerStrength;
    }

    void setVirtualizerStrength(int strength) {
        virtualizerStrength = clamp(strength, 0, 1000);
        saveSettings();
        applyEffectsToSlots();
    }

    int loudnessGain() {
        return loudnessGain;
    }

    void setLoudnessGain(int millibels) {
        loudnessGain = clamp(millibels, 0, 1500);
        saveSettings();
        applyEffectsToSlots();
    }

    int reverbPreset() {
        return reverbPreset;
    }

    void setReverbPreset(int preset) {
        reverbPreset = clamp(preset, -1, 6);
        saveSettings();
        applyEffectsToSlots();
    }

    /** [eq, bass, virtualizer, loudness, reverb] device support. */
    boolean[] effectsAvailable() {
        if (!effectsProbed) {
            probeEffects();
        }
        return effectsOk.clone();
    }

    float speed() {
        return speed;
    }

    void setSpeed(float value) {
        speed = clampFloat(value, 0.5f, 2f);
        saveSettings();
        applySpeedPitch(curSlot);
        if (outSlot != null) {
            applySpeedPitch(outSlot);
        }
    }

    float pitch() {
        return pitch;
    }

    void setPitch(float value) {
        pitch = clampFloat(value, 0.5f, 2f);
        saveSettings();
        applySpeedPitch(curSlot);
        if (outSlot != null) {
            applySpeedPitch(outSlot);
        }
    }

    // ------------------------------------------------ wake-up alarm

    boolean alarmActive() {
        return alarmActive;
    }

    /**
     * Alarm fired: scan the library first on a cold start (like the
     * car browse tree), then play the configured source with a
     * gentle fade-in. Playback itself never waits on analysis.
     */
    void startWakeAlarm() {
        DiagLog.log("wake alarm fired");
        scanMediaStoreAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                long deadline = System.currentTimeMillis() + 6000;
                while (isScanningLibrary()
                        && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(150);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        playWakeAlarmQueue();
                    }
                });
            }
        }, "rustmusic-alarm").start();
    }

    private void playWakeAlarmQueue() {
        List<Track> queue = wakeAlarmQueue();
        if (queue.isEmpty()) {
            DiagLog.log("wake alarm: no tracks to play");
            return;
        }
        // A sleep timer must never kill the wake-up music.
        setSleepTimer(0);
        alarmActive = true;
        raiseAlarmVolume();
        if (WakeAlarm.fadeIn(appContext)) {
            alarmFadeDurationMs = 45_000L;
            alarmFadeStartElapsed = SystemClock.elapsedRealtime();
            alarmFadeFactor = 0.02f;
        } else {
            alarmFadeDurationMs = 0;
            alarmFadeFactor = 1f;
        }
        playQueue(queue, 0);
        applyVolumes();
        ensureTicker();
        DiagLog.log("wake alarm playing " + queue.size() + " tracks");
    }

    private List<Track> wakeAlarmQueue() {
        List<Track> result = new ArrayList<>();
        switch (WakeAlarm.source(appContext)) {
            case WakeAlarm.SOURCE_SONG: {
                String id = WakeAlarm.trackId(appContext);
                Track chosen = null;
                for (Track t : tracks) {
                    if (id != null && id.equals(t.id)) {
                        chosen = t;
                        break;
                    }
                }
                if (chosen != null) {
                    result.add(chosen);
                    for (Track t : tracks) {
                        if (t != chosen) {
                            result.add(t);
                        }
                    }
                    return result;
                }
                break;
            }
            case WakeAlarm.SOURCE_FAVORITES:
                result = favoriteTracks();
                break;
            case WakeAlarm.SOURCE_MOST:
                result = mostPlayed(50);
                break;
            case WakeAlarm.SOURCE_DAILY:
            default:
                result = smartMix(MIX_DAILY, null, 30);
                break;
        }
        if (result == null || result.isEmpty()) {
            result = smartMix(MIX_DAILY, null, 30);
        }
        if (result == null || result.isEmpty()) {
            result = new ArrayList<>(tracks);
        }
        return result;
    }

    /** Dismiss: alarm over, music keeps playing at full volume. */
    void dismissWakeAlarm() {
        alarmActive = false;
        alarmFadeDurationMs = 0;
        alarmFadeFactor = 1f;
        restoreAlarmVolume();
        applyVolumes();
        DiagLog.log("wake alarm dismissed");
    }

    /** Snooze/stop: alarm over and playback pauses. */
    void stopWakeAlarm(boolean pausePlayback) {
        dismissWakeAlarm();
        if (pausePlayback && playing) {
            pause("wake-alarm");
        }
    }

    /**
     * An alarm nobody hears is useless: if the music stream is
     * nearly silent, raise it to a hearable level for the alarm and
     * remember to put it back on dismiss/snooze/stop.
     */
    private void raiseAlarmVolume() {
        try {
            AudioManager am = (AudioManager) appContext
                    .getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int current = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int target = Math.max(1, Math.round(max * 0.6f));
            if (current < target) {
                alarmPreviousVolume = current;
                alarmRaisedVolume = target;
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                DiagLog.log("wake alarm raised music volume "
                        + current + " -> " + target + "/" + max);
            }
        } catch (Throwable ignored) {
        }
    }

    private void restoreAlarmVolume() {
        if (alarmRaisedVolume < 0) {
            return;
        }
        try {
            AudioManager am = (AudioManager) appContext
                    .getSystemService(Context.AUDIO_SERVICE);
            // Only undo our raise if nobody changed the volume since.
            if (am != null && am.getStreamVolume(
                    AudioManager.STREAM_MUSIC) == alarmRaisedVolume) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC,
                        Math.max(0, alarmPreviousVolume), 0);
            }
        } catch (Throwable ignored) {
        }
        alarmRaisedVolume = -1;
        alarmPreviousVolume = -1;
    }

    /** 0 = off, -1 = end of track, otherwise minutes remaining (approx). */
    int sleepTimerMinutes() {
        if (sleepMode == SLEEP_END_OF_TRACK) {
            return -1;
        }
        if (sleepMode == SLEEP_MINUTES) {
            long remaining = sleepDeadlineElapsed - SystemClock.elapsedRealtime();
            if (remaining <= 0) {
                return 0;
            }
            return (int) Math.max(1, (remaining + 59_999) / 60_000);
        }
        return 0;
    }

    /** 0 cancels, -1 stops at end of track, positive = minutes. */
    void setSleepTimer(int minutes) {
        if (minutes > 240) {
            minutes = 240;
        }
        DiagLog.log("setSleepTimer minutes=" + minutes);
        if (minutes == 0) {
            sleepMode = SLEEP_OFF;
            sleepFadeFactor = 1f;
            applyVolumes();
            maybePrepareGapless();
        } else if (minutes < 0) {
            sleepMode = SLEEP_END_OF_TRACK;
            sleepFadeFactor = 1f;
            // No crossfade / gapless into the next track anymore.
            clearGapless();
            applyVolumes();
        } else {
            sleepMode = SLEEP_MINUTES;
            sleepDeadlineElapsed = SystemClock.elapsedRealtime() + minutes * 60_000L;
            sleepFadeFactor = 1f;
            applyVolumes();
            ensureTicker();
        }
    }

    // --------------------------------------------------------------- effects

    private void probeEffects() {
        // createEffects flips effectsProbed at the end; setting it
        // here first would make the known-broken skip reject all.
        MediaPlayer probe = null;
        Effects fx = new Effects();
        try {
            probe = new MediaPlayer();
            int session = probe.getAudioSessionId();
            fx = createEffects(session, null);
        } catch (Throwable ignored) {
            // effectsOk stays as createEffects left it.
        } finally {
            fx.release();
            if (probe != null) {
                try {
                    probe.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Creates every effect on the given session; unsupported ones stay
     * null and flip their effectsAvailable flag to false. Never throws.
     */
    private Effects createEffects(int sessionId, MediaPlayer player) {
        Effects fx = new Effects();
        try {
            if (effectsProbed && !effectsOk[0]) {
                throw new IllegalStateException("known unsupported");
            }
            fx.eq = new Equalizer(0, sessionId);
            effectsOk[0] = true;
        } catch (Throwable e) {
            fx.eq = null;
            effectsOk[0] = false;
        }
        try {
            if (effectsProbed && !effectsOk[1]) {
                throw new IllegalStateException("known unsupported");
            }
            fx.bass = new BassBoost(0, sessionId);
            effectsOk[1] = true;
        } catch (Throwable e) {
            fx.bass = null;
            effectsOk[1] = false;
        }
        try {
            if (effectsProbed && !effectsOk[2]) {
                throw new IllegalStateException("known unsupported");
            }
            fx.virtualizer = new Virtualizer(0, sessionId);
            effectsOk[2] = true;
        } catch (Throwable e) {
            fx.virtualizer = null;
            effectsOk[2] = false;
        }
        try {
            if (effectsProbed && !effectsOk[3]) {
                throw new IllegalStateException("known unsupported");
            }
            fx.loudness = new LoudnessEnhancer(sessionId);
            effectsOk[3] = true;
        } catch (Throwable e) {
            fx.loudness = null;
            effectsOk[3] = false;
        }
        try {
            if (effectsProbed && !effectsOk[4]) {
                throw new IllegalStateException("known unsupported");
            }
            fx.reverb = new PresetReverb(0, sessionId);
            if (player != null) {
                player.attachAuxEffect(fx.reverb.getId());
            }
            int status = AudioEffect.SUCCESS;
            if (status != AudioEffect.SUCCESS) {
                fx.reverb.release();
                fx.reverb = null;
                effectsOk[4] = false;
            } else {
                effectsOk[4] = true;
            }
        } catch (Throwable e) {
            if (fx.reverb != null) {
                try { fx.reverb.release(); } catch (Throwable ignored) { }
                fx.reverb = null;
            }
            effectsOk[4] = false;
        }
        effectsProbed = true;
        return fx;
    }

    private void applyEffectsToSlots() {
        applyEffects(curSlot);
        if (outSlot != null) {
            applyEffects(outSlot);
        }
    }

    private boolean effectsNeeded() {
        if (bassStrength > 0 || virtualizerStrength > 0
                || loudnessGain > 0 || reverbPreset >= 0) {
            return true;
        }
        for (int level : eqLevels) {
            if (level != 0) {
                return true;
            }
        }
        return false;
    }

    private void applyEffects(Slot slot) {
        if (slot.mp == null || !slot.prepared) {
            return;
        }
        if (!effectsNeeded()) {
            // Plain playback path: no effect objects on the session at
            // all, so nothing can cut the audio. Release leftovers if
            // the user just reset everything to flat/off.
            if (slot.fx != null) {
                slot.fx.release();
                slot.fx = null;
            }
            return;
        }
        if (slot.fx == null) {
            try {
                slot.fx = createEffects(slot.mp.getAudioSessionId(), slot.mp);
            } catch (Throwable e) {
                return;
            }
        }
        Effects fx = slot.fx;
        if (fx.eq != null) {
            try {
                short bands = fx.eq.getNumberOfBands();
                short[] range = fx.eq.getBandLevelRange();
                for (short band = 0; band < bands; band++) {
                    int src = bands <= 1 ? 2
                            : Math.round(band * (eqLevels.length - 1f) / (bands - 1f));
                    int level = clamp(eqLevels[src], range[0], range[1]);
                    fx.eq.setBandLevel(band, (short) level);
                }
                fx.eq.setEnabled(true);
            } catch (Throwable ignored) {
            }
        }
        if (fx.bass != null) {
            try {
                fx.bass.setStrength((short) bassStrength);
                fx.bass.setEnabled(bassStrength > 0);
            } catch (Throwable ignored) {
            }
        }
        if (fx.virtualizer != null) {
            try {
                fx.virtualizer.setStrength((short) virtualizerStrength);
                fx.virtualizer.setEnabled(virtualizerStrength > 0);
            } catch (Throwable ignored) {
            }
        }
        if (fx.loudness != null) {
            try {
                fx.loudness.setTargetGain(loudnessGain);
                fx.loudness.setEnabled(loudnessGain > 0);
            } catch (Throwable ignored) {
            }
        }
        if (fx.reverb != null) {
            try {
                if (reverbPreset >= 0) {
                    fx.reverb.setPreset((short) reverbPreset);
                    fx.reverb.setEnabled(true);
                    slot.mp.setAuxEffectSendLevel(1.0f);
                } else {
                    fx.reverb.setEnabled(false);
                    slot.mp.setAuxEffectSendLevel(0f);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void applySpeedPitch(Slot slot) {
        if (slot.mp == null || !slot.prepared) {
            return;
        }
        if (!playing) {
            // Deferred: startSlot applies it right before start().
            // Applying a non-zero speed to a paused player can
            // restart it on some devices.
            return;
        }
        float effectiveSpeed = speed * slot.tempoFactor;
        if (effectiveSpeed == 1f && pitch == 1f && !slot.paramsApplied) {
            // Default speed/pitch (and no Automix tempo-match): never
            // touch PlaybackParams on the plain path (a stray speed=0
            // here silences playback).
            return;
        }
        try {
            PlaybackParams params = new PlaybackParams();
            params.setSpeed(clampFloat(effectiveSpeed, 0.5f, 2f));
            params.setPitch(pitch);
            slot.mp.setPlaybackParams(params);
            slot.paramsApplied = true;
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ persistence

    private void loadSettings() {
        crossfadeSec = clamp(prefs.getInt("v2_crossfade", 6), 0, 12);
        mixEnabled = prefs.getBoolean("v3_mix_enabled", true);
        automixEnabled = prefs.getBoolean("v4_automix", mixEnabled);
        mixStyle = clamp(prefs.getInt("v3_mix_style", 0), 0, 2);
        float storedGlass = prefs.getFloat("v3_glass_alpha", 0.72f);
        glassAlpha = Float.isNaN(storedGlass)
                ? 0.72f : clampFloat(storedGlass, 0.35f, 0.95f);
        showShort = prefs.getBoolean("v2_show_short", false);
        String levels = prefs.getString("v2_eq_levels", null);
        if (levels != null) {
            String[] parts = levels.split(",");
            for (int i = 0; i < Math.min(parts.length, eqLevels.length); i++) {
                try {
                    eqLevels[i] = clamp(Integer.parseInt(parts[i].trim()), -1500, 1500);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        eqPresetName = prefs.getString("v2_eq_preset", EQ_PRESETS[0]);
        bassStrength = clamp(prefs.getInt("v2_bass", 0), 0, 1000);
        virtualizerStrength = clamp(prefs.getInt("v2_virtualizer", 0), 0, 1000);
        loudnessGain = clamp(prefs.getInt("v2_loudness", 0), 0, 1500);
        reverbPreset = clamp(prefs.getInt("v2_reverb", -1), -1, 6);
        speed = clampFloat(prefs.getFloat("v2_speed", 1f), 0.5f, 2f);
        pitch = clampFloat(prefs.getFloat("v2_pitch", 1f), 0.5f, 2f);
    }

    private void saveSettings() {
        StringBuilder levels = new StringBuilder();
        for (int i = 0; i < eqLevels.length; i++) {
            if (i > 0) {
                levels.append(',');
            }
            levels.append(eqLevels[i]);
        }
        prefs.edit()
                .putInt("v2_crossfade", crossfadeSec)
                .putBoolean("v3_mix_enabled", mixEnabled)
                .putBoolean("v4_automix", automixEnabled)
                .putInt("v3_mix_style", mixStyle)
                .putFloat("v3_glass_alpha", glassAlpha)
                .putBoolean("v2_show_short", showShort)
                .putString("v2_eq_levels", levels.toString())
                .putString("v2_eq_preset", eqPresetName)
                .putInt("v2_bass", bassStrength)
                .putInt("v2_virtualizer", virtualizerStrength)
                .putInt("v2_loudness", loudnessGain)
                .putInt("v2_reverb", reverbPreset)
                .putFloat("v2_speed", speed)
                .putFloat("v2_pitch", pitch)
                .apply();
    }

    private void loadUserData() {
        try {
            JSONArray fav = new JSONArray(prefs.getString("v2_favorites", "[]"));
            for (int i = 0; i < fav.length(); i++) {
                favorites.add(fav.getString(i));
            }
        } catch (Throwable ignored) {
        }
        try {
            JSONArray pin = new JSONArray(prefs.getString("v13_pinned", "[]"));
            for (int i = 0; i < pin.length(); i++) {
                String id = pin.getString(i);
                if (!pinned.contains(id)) {
                    pinned.add(id);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            JSONArray collections = new JSONArray(
                    prefs.getString("v20_pinned_collections", "[]"));
            for (int i = 0; i < collections.length(); i++) {
                String key = collections.optString(i, null);
                int kind = pinnedKeyKind(key);
                if (kind >= 2 && kind <= 5
                        && !pinnedCollections.contains(key)) {
                    pinnedCollections.add(key);
                }
            }
            JSONArray order = new JSONArray(
                    prefs.getString("v20_pinned_order", "[]"));
            for (int i = 0; i < order.length(); i++) {
                String key = order.optString(i, null);
                if (pinnedKeyKind(key) >= 1
                        && !pinnedOrder.contains(key)) {
                    pinnedOrder.add(key);
                }
            }
            ensurePinnedOrder();
        } catch (Throwable ignored) {
        }
        try {
            JSONObject counts = new JSONObject(prefs.getString("v2_counts", "{}"));
            JSONArray names = counts.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String id = names.getString(i);
                    playCounts.put(id, counts.optInt(id, 0));
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            JSONArray recent = new JSONArray(prefs.getString("v2_recent", "[]"));
            for (int i = 0; i < recent.length() && i < RECENT_MAX; i++) {
                recentIds.add(recent.getString(i));
            }
        } catch (Throwable ignored) {
        }
        try {
            JSONObject lists = new JSONObject(prefs.getString("v2_playlists", "{}"));
            JSONArray order = new JSONArray(prefs.getString("v2_playlist_order", "[]"));
            for (int i = 0; i < order.length(); i++) {
                String name = order.getString(i);
                JSONArray ids = lists.optJSONArray(name);
                if (ids != null && !playlists.containsKey(name)) {
                    playlists.put(name, jsonToList(ids));
                }
            }
            JSONArray names = lists.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String name = names.getString(i);
                    if (!playlists.containsKey(name)) {
                        JSONArray ids = lists.optJSONArray(name);
                        playlists.put(name, ids == null
                                ? new ArrayList<String>() : jsonToList(ids));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            // Playlist folders (v0.21.0): absent before this version,
            // so the defaults below simply start with no folders.
            JSONObject folderMap = new JSONObject(
                    prefs.getString("v21_folders", "{}"));
            JSONArray folderOrder = new JSONArray(
                    prefs.getString("v21_folder_order", "[]"));
            for (int i = 0; i < folderOrder.length(); i++) {
                String name = folderOrder.optString(i, null);
                JSONArray members = name == null ? null
                        : folderMap.optJSONArray(name);
                if (name != null && !name.trim().isEmpty()
                        && !folders.containsKey(name)) {
                    folders.put(name, members == null
                            ? new ArrayList<String>()
                            : jsonToList(members));
                }
            }
            JSONArray folderNames = folderMap.names();
            if (folderNames != null) {
                for (int i = 0; i < folderNames.length(); i++) {
                    String name = folderNames.getString(i);
                    if (!folders.containsKey(name)) {
                        JSONArray members = folderMap.optJSONArray(name);
                        folders.put(name, members == null
                                ? new ArrayList<String>()
                                : jsonToList(members));
                    }
                }
            }
            // Membership only ever names real playlists, once each.
            Set<String> claimed = new HashSet<>();
            for (List<String> members : folders.values()) {
                members.removeIf(playlist ->
                        !playlists.containsKey(playlist)
                                || !claimed.add(playlist));
            }
        } catch (Throwable ignored) {
        }
        try {
            JSONArray events = new JSONArray(
                    prefs.getString("v9_listen_events", "[]"));
            for (int i = 0; i < events.length(); i++) {
                JSONArray row = events.optJSONArray(i);
                if (row == null || row.length() < 3) {
                    continue;
                }
                ListenEvent event = new ListenEvent();
                event.trackId = row.optString(0, null);
                event.startedAtMs = row.optLong(1, 0);
                event.listenedMs = row.optLong(2, 0);
                if (event.trackId != null && event.startedAtMs > 0) {
                    listenEvents.add(event);
                }
            }
            while (listenEvents.size() > LISTEN_EVENTS_MAX) {
                listenEvents.remove(0);
            }
        } catch (Throwable ignored) {
        }
        try {
            JSONObject listened = new JSONObject(
                    prefs.getString("v9_listened_by_track", "{}"));
            JSONArray names = listened.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String id = names.getString(i);
                    listenedByTrack.put(id, listened.optLong(id, 0));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private List<String> jsonToList(JSONArray array) {
        List<String> list = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, null);
            if (value != null) {
                list.add(value);
            }
        }
        return list;
    }

    private void saveUserData() {
        try {
            JSONArray fav = new JSONArray();
            for (String id : favorites) {
                fav.put(id);
            }
            JSONArray pin = new JSONArray();
            for (String id : pinned) {
                pin.put(id);
            }
            ensurePinnedOrder();
            JSONArray pinnedCollectionsJson = new JSONArray();
            for (String key : pinnedCollections) {
                pinnedCollectionsJson.put(key);
            }
            JSONArray pinnedOrderJson = new JSONArray();
            for (String key : pinnedOrder) {
                pinnedOrderJson.put(key);
            }
            JSONObject counts = new JSONObject();
            for (Map.Entry<String, Integer> e : playCounts.entrySet()) {
                counts.put(e.getKey(), e.getValue().intValue());
            }
            JSONArray recent = new JSONArray();
            for (String id : recentIds) {
                recent.put(id);
            }
            JSONObject lists = new JSONObject();
            JSONArray order = new JSONArray();
            for (Map.Entry<String, List<String>> e : playlists.entrySet()) {
                JSONArray ids = new JSONArray();
                for (String id : e.getValue()) {
                    ids.put(id);
                }
                lists.put(e.getKey(), ids);
                order.put(e.getKey());
            }
            JSONObject folderMap = new JSONObject();
            JSONArray folderOrder = new JSONArray();
            for (Map.Entry<String, List<String>> e : folders.entrySet()) {
                JSONArray members = new JSONArray();
                for (String playlist : e.getValue()) {
                    members.put(playlist);
                }
                folderMap.put(e.getKey(), members);
                folderOrder.put(e.getKey());
            }
            prefs.edit()
                    .putString("v2_favorites", fav.toString())
                    .putString("v13_pinned", pin.toString())
                    .putString("v20_pinned_collections",
                            pinnedCollectionsJson.toString())
                    .putString("v20_pinned_order",
                            pinnedOrderJson.toString())
                    .putString("v2_counts", counts.toString())
                    .putString("v2_recent", recent.toString())
                    .putString("v2_playlists", lists.toString())
                    .putString("v2_playlist_order", order.toString())
                    .putString("v21_folders", folderMap.toString())
                    .putString("v21_folder_order", folderOrder.toString())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    // ----------------------------------------------------------------- notify

    private void notifyTrack() {
        MusicWidgetProvider.publish(appContext, this);
        int index = currentIndex();
        for (Listener l : new ArrayList<>(listeners)) {
            try {
                l.onTrackChanged(index);
            } catch (Throwable ignored) {
            }
        }
    }

    private void notifyPlayState() {
        MusicWidgetProvider.publish(appContext, this);
        for (Listener l : new ArrayList<>(listeners)) {
            try {
                l.onPlayStateChanged(playing);
            } catch (Throwable ignored) {
            }
        }
    }

    private void notifyPlaylist() {
        for (Listener l : new ArrayList<>(listeners)) {
            try {
                l.onPlaylistChanged();
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float clampFloat(float value, float min, float max) {
        if (Float.isNaN(value)) {
            return 1f;
        }
        return Math.max(min, Math.min(max, value));
    }

}
