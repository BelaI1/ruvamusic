package com.belal.rustmusic;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lyrics for RuvaMusic. Local sources first; the only network use
 * is the explicit "Get lyrics" button (v0.10.0), which asks the
 * free LRCLIB API (lrclib.net) for this track and caches the result
 * on-device. Nothing is fetched automatically in the background:
 *
 * <ol>
 *   <li>a .lrc the user imported for this track (kept in the app's
 *       private storage, so it survives restarts and updates);</li>
 *   <li>a sidecar .lrc with the same name next to the audio file,
 *       when Android still lets the app read that path (scoped
 *       storage blocks this for most MediaStore files on modern
 *       Android, so it is best-effort, never required);</li>
 *   <li>lyrics embedded in the file itself: ID3v2 USLT (plain or
 *       LRC text) and SYLT (timestamped) in MP3, Vorbis-comment
 *       LYRICS in FLAC/Ogg, and the ©lyr atom in MP4/M4A, parsed
 *       by hand with no libraries;</li>
 *   <li>original demo lyrics for the four bundled tracks, so the
 *       feature can be tried immediately.</li>
 * </ol>
 *
 * LRC parsing itself lives in the Rust core
 * ({@link RustCore#nativeParseLrc}); this class only finds text,
 * decodes it, and caches the result per track. Loading runs on a
 * background thread and never delays playback.
 */
final class LyricsStore {

    static final int SOURCE_NONE = 0;
    static final int SOURCE_IMPORTED = 1;
    static final int SOURCE_SIDECAR = 2;
    static final int SOURCE_EMBEDDED = 3;
    static final int SOURCE_DEMO = 4;
    static final int SOURCE_ONLINE = 5;

    // fetchOnline() outcomes
    static final int FETCH_FOUND = 0;
    static final int FETCH_NOT_FOUND = 1;
    static final int FETCH_NO_NETWORK = 2;
    static final int FETCH_ERROR = 3;
    static final int FETCH_INSTRUMENTAL = 4;

    /** Cap for a lyric text / embedded-tag scan; lyrics are small. */
    private static final int MAX_TEXT_BYTES = 512 * 1024;
    private static final int MAX_TAG_SCAN_BYTES = 16 * 1024 * 1024;

    static final class Line {
        final long timeMs; // -1 = unsynced plain line
        final String text;

        Line(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

    static final class Lyrics {
        final List<Line> lines;
        final int source;
        final boolean synced;
        /** Sorted line stamps for the Rust active-line lookup. */
        final int[] timesMs;

        Lyrics(List<Line> lines, int source, boolean synced) {
            this.lines = lines;
            this.source = source;
            this.synced = synced;
            this.timesMs = new int[lines.size()];
            for (int i = 0; i < lines.size(); i++) {
                long t = lines.get(i).timeMs;
                timesMs[i] = t < 0 ? 0 : (int) Math.min(t, Integer.MAX_VALUE);
            }
        }

        boolean isEmpty() {
            return lines.isEmpty();
        }
    }

    interface Callback {
        void onLyrics(String trackId, Lyrics lyrics);
    }

    interface FetchCallback {
        void onFetch(int status, Lyrics lyrics);
    }

    private final Context appContext;
    private final Map<String, Lyrics> cache = new HashMap<>();
    private final Map<String, List<Callback>> pending = new HashMap<>();

    LyricsStore(Context context) {
        this.appContext = context.getApplicationContext();
    }

    // ------------------------------------------------------------- loading

    /**
     * Load lyrics for a track off the UI thread. The callback runs
     * on the UI thread via the caller's handler posting; here it is
     * invoked from the loader thread, so callers must hop threads.
     * Cached results are delivered synchronously.
     */
    void load(PlayerEngine.Track track, Callback callback) {
        if (track == null || track.id == null) {
            callback.onLyrics(null, empty());
            return;
        }
        synchronized (cache) {
            Lyrics hit = cache.get(track.id);
            if (hit != null) {
                callback.onLyrics(track.id, hit);
                return;
            }
            List<Callback> waiters = pending.get(track.id);
            if (waiters != null) {
                waiters.add(callback);
                return;
            }
            waiters = new ArrayList<>();
            waiters.add(callback);
            pending.put(track.id, waiters);
        }
        final PlayerEngine.Track target = track;
        new Thread(() -> {
            Lyrics result;
            try {
                result = loadBlocking(target);
            } catch (Throwable ignored) {
                result = empty();
            }
            List<Callback> waiters;
            synchronized (cache) {
                cache.put(target.id, result);
                waiters = pending.remove(target.id);
            }
            if (waiters != null) {
                for (Callback waiter : waiters) {
                    waiter.onLyrics(target.id, result);
                }
            }
        }, "rustmusic-lyrics").start();
    }

    /** Forget the cached lyrics for one track (after an import). */
    void invalidate(String trackId) {
        synchronized (cache) {
            cache.remove(trackId);
        }
    }

    private Lyrics loadBlocking(PlayerEngine.Track track) {
        // 1. Imported .lrc kept in private storage.
        String imported = readImported(track.id);
        if (imported != null) {
            Lyrics lyrics = fromText(imported, SOURCE_IMPORTED);
            if (!lyrics.isEmpty()) {
                return lyrics;
            }
        }
        // 2. Lyrics fetched earlier with "Get lyrics" (cached).
        String online = readOnline(track.id);
        if (online != null) {
            Lyrics lyrics = fromText(online, SOURCE_ONLINE);
            if (!lyrics.isEmpty()) {
                return lyrics;
            }
        }
        // 3. Sidecar .lrc next to the audio file, when readable.
        String sidecar = readSidecar(track);
        if (sidecar != null) {
            Lyrics lyrics = fromText(sidecar, SOURCE_SIDECAR);
            if (!lyrics.isEmpty()) {
                return lyrics;
            }
        }
        // 4. Embedded tags (USLT/SYLT, Vorbis LYRICS, ©lyr).
        if (track.uri != null) {
            String embedded = readEmbedded(track.uri);
            if (embedded != null) {
                Lyrics lyrics = fromText(embedded, SOURCE_EMBEDDED);
                if (!lyrics.isEmpty()) {
                    return lyrics;
                }
            }
        }
        // 5. Bundled demo tracks carry original demo lyrics.
        if (track.isBundled()) {
            String demo = demoLyrics(track.title);
            if (demo != null) {
                return fromText(demo, SOURCE_DEMO);
            }
        }
        return empty();
    }

    private static Lyrics empty() {
        return new Lyrics(Collections.emptyList(), SOURCE_NONE, false);
    }

    /**
     * Turn raw lyric text into lines: synced when the Rust LRC
     * parser finds timestamps, otherwise plain unsynced lines.
     */
    static Lyrics fromText(String text, int source) {
        if (text == null || text.trim().isEmpty()) {
            return new Lyrics(Collections.emptyList(), source, false);
        }
        String parsed = RustCore.nativeParseLrc(text);
        if (parsed != null && !parsed.isEmpty()) {
            List<Line> lines = new ArrayList<>();
            for (String row : parsed.split("\n")) {
                int tab = row.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                try {
                    long timeMs = Long.parseLong(row.substring(0, tab));
                    lines.add(new Line(timeMs, row.substring(tab + 1)));
                } catch (NumberFormatException ignored) {
                }
            }
            if (!lines.isEmpty()) {
                return new Lyrics(lines, source, true);
            }
        }
        // Unsynced plain lyrics: keep non-empty lines, drop any
        // leftover [metadata] tags so they never show as lyrics.
        List<Line> lines = new ArrayList<>();
        for (String row : text.split("\\r?\\n")) {
            String line = row.trim();
            if (line.isEmpty() || (line.startsWith("[") && line.endsWith("]"))) {
                continue;
            }
            lines.add(new Line(-1, line));
            if (lines.size() >= 400) {
                break;
            }
        }
        return new Lyrics(lines, source, false);
    }

    // ------------------------------------------------------------- import

    /**
     * Save an imported .lrc (or plain lyrics text) for a track in
     * private storage. Returns true when the text held lyrics.
     */
    boolean importLyrics(String trackId, String text) {
        if (trackId == null || text == null
                || fromText(text, SOURCE_IMPORTED).isEmpty()) {
            return false;
        }
        try {
            File dir = lyricsDir();
            if (dir == null) {
                return false;
            }
            File file = new File(dir, fileNameFor(trackId));
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            invalidate(trackId);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private File lyricsDir() {
        File dir = new File(appContext.getFilesDir(), "lyrics");
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        return dir;
    }

    private static String fileNameFor(String trackId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(trackId.getBytes(StandardCharsets.UTF_8));
            StringBuilder name = new StringBuilder();
            for (byte b : digest) {
                name.append(String.format(Locale.US, "%02x", b));
            }
            return name.append(".lrc").toString();
        } catch (Exception ignored) {
            return Integer.toHexString(trackId.hashCode()) + ".lrc";
        }
    }

    private String readImported(String trackId) {
        try {
            File dir = lyricsDir();
            if (dir == null) {
                return null;
            }
            File file = new File(dir, fileNameFor(trackId));
            if (!file.isFile()) {
                return null;
            }
            try (InputStream in = new FileInputStream(file)) {
                return decodeText(readCapped(in, MAX_TEXT_BYTES));
            }
        } catch (Exception ignored) {
            return null;
        }
    }


    // ---------------------------------------------------- get lyrics online

    /**
     * "Get lyrics" (v0.10.0): search LRCLIB (free, no key, returns
     * synced + plain lyrics) by title/artist, pick the best match
     * (title/artist similarity + duration + synced bonus), save it
     * in private storage tied to the track, and hand it back.
     * Runs only from the user's button press, on a background
     * thread; playback never waits. No lyrics site is scraped;
     * the UI offers a plain web search link as the fallback instead.
     */
    void fetchOnline(PlayerEngine.Track track, FetchCallback callback) {
        if (track == null || track.id == null
                || track.title == null || track.title.trim().isEmpty()) {
            callback.onFetch(FETCH_NOT_FOUND, null);
            return;
        }
        final PlayerEngine.Track target = track;
        new Thread(() -> {
            int status;
            Lyrics found = null;
            HttpURLConnection conn = null;
            try {
                String title = cleanForSearch(target.title);
                String artist = cleanForSearch(target.artist);
                StringBuilder url = new StringBuilder(
                        "https://lrclib.net/api/search?");
                if (artist.isEmpty()) {
                    url.append("q=").append(enc(title));
                } else {
                    url.append("track_name=").append(enc(title))
                            .append("&artist_name=").append(enc(artist));
                }
                conn = (HttpURLConnection) new URL(url.toString())
                        .openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(12000);
                conn.setRequestProperty("Accept", "application/json");
                // LRCLIB asks clients to identify themselves.
                conn.setRequestProperty("User-Agent",
                        "RuvaMusic v0.10.0 (Android local music player)");
                int code = conn.getResponseCode();
                if (code == 404) {
                    status = FETCH_NOT_FOUND;
                } else if (code != 200) {
                    status = FETCH_ERROR;
                } else {
                    StringBuilder body = new StringBuilder();
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(),
                                    StandardCharsets.UTF_8))) {
                        char[] buf = new char[4096];
                        int n;
                        while ((n = reader.read(buf)) > 0
                                && body.length() < MAX_TEXT_BYTES * 4) {
                            body.append(buf, 0, n);
                        }
                    }
                    JSONArray results = new JSONArray(body.toString());
                    JSONObject best = null;
                    int bestScore = -1;
                    for (int i = 0; i < results.length(); i++) {
                        JSONObject item = results.optJSONObject(i);
                        if (item == null) {
                            continue;
                        }
                        int score = matchScore(target, item);
                        if (score > bestScore) {
                            bestScore = score;
                            best = item;
                        }
                    }
                    if (best == null || bestScore < 40) {
                        status = FETCH_NOT_FOUND;
                    } else if (best.optBoolean("instrumental", false)
                            && isBlank(best.optString("syncedLyrics"))
                            && isBlank(best.optString("plainLyrics"))) {
                        status = FETCH_INSTRUMENTAL;
                    } else {
                        String text = best.optString("syncedLyrics");
                        if (isBlank(text)) {
                            text = best.optString("plainLyrics");
                        }
                        if (isBlank(text)) {
                            status = FETCH_NOT_FOUND;
                        } else {
                            found = fromText(text, SOURCE_ONLINE);
                            if (found.isEmpty()) {
                                found = null;
                                status = FETCH_NOT_FOUND;
                            } else {
                                saveOnline(target.id, text);
                                invalidate(target.id);
                                synchronized (cache) {
                                    cache.put(target.id, found);
                                }
                                status = FETCH_FOUND;
                            }
                        }
                    }
                }
            } catch (java.io.IOException e) {
                status = FETCH_NO_NETWORK;
            } catch (Exception e) {
                status = FETCH_ERROR;
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
            callback.onFetch(status, found);
        }, "rustmusic-lyrics-fetch").start();
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty() || "null".equals(s);
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    /** Strip feat./remaster/bracket noise that breaks exact search. */
    private static String cleanForSearch(String s) {
        if (s == null) {
            return "";
        }
        String out = s.trim();
        String lower = out.toLowerCase(Locale.ROOT);
        if (lower.equals("<unknown>") || lower.equals("unknown artist")
                || lower.equals("unknown")) {
            return "";
        }
        int feat = lower.indexOf(" feat");
        if (feat > 0) {
            out = out.substring(0, feat).trim();
        }
        return out;
    }

    private static String normalize(String s) {
        if (s == null) {
            return "";
        }
        String out = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\(feat[^)]*\\)", " ")
                .replaceAll("\\[[^]]*\\]", " ")
                .replaceAll("[^\\p{L}\\p{N} ]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return out;
    }

    /** 0..~130; a real match needs a strong title hit (>= 40). */
    private static int matchScore(PlayerEngine.Track track,
                                  JSONObject item) {
        String wantTitle = normalize(cleanForSearch(track.title));
        String gotTitle = normalize(item.optString("trackName"));
        String wantArtist = normalize(cleanForSearch(track.artist));
        String gotArtist = normalize(item.optString("artistName"));
        int score = 0;
        if (!wantTitle.isEmpty() && wantTitle.equals(gotTitle)) {
            score += 60;
        } else if (!wantTitle.isEmpty() && !gotTitle.isEmpty()
                && (gotTitle.contains(wantTitle)
                        || wantTitle.contains(gotTitle))) {
            score += 40;
        } else {
            return 0; // wrong song: never show someone else's lyrics
        }
        if (!wantArtist.isEmpty() && wantArtist.equals(gotArtist)) {
            score += 30;
        } else if (!wantArtist.isEmpty() && !gotArtist.isEmpty()
                && (gotArtist.contains(wantArtist)
                        || wantArtist.contains(gotArtist))) {
            score += 18;
        }
        double duration = item.optDouble("duration", 0);
        if (track.durationMs > 0 && duration > 0) {
            double diff = Math.abs(duration - track.durationMs / 1000.0);
            if (diff <= 2) {
                score += 20;
            } else if (diff <= 6) {
                score += 10;
            } else if (diff > 20) {
                score -= 15;
            }
        }
        if (!isBlank(item.optString("syncedLyrics"))) {
            score += 10;
        } else if (!isBlank(item.optString("plainLyrics"))) {
            score += 4;
        }
        return score;
    }

    private File onlineFileFor(String trackId) {
        File dir = lyricsDir();
        if (dir == null) {
            return null;
        }
        String name = fileNameFor(trackId);
        return new File(dir, name.substring(0, name.length() - 4)
                + ".online.lrc");
    }

    private boolean saveOnline(String trackId, String text) {
        try {
            File file = onlineFileFor(trackId);
            if (file == null) {
                return false;
            }
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private String readOnline(String trackId) {
        try {
            File file = onlineFileFor(trackId);
            if (file == null || !file.isFile()) {
                return null;
            }
            try (InputStream in = new FileInputStream(file)) {
                return decodeText(readCapped(in, MAX_TEXT_BYTES));
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------- sidecar

    /**
     * Best-effort sidecar lookup: same folder, same base name,
     * ".lrc" extension. Works when the audio path is a real file
     * the app may read; scoped storage denies most other cases and
     * the import path above covers those.
     */
    private String readSidecar(PlayerEngine.Track track) {
        String path = audioPath(track);
        if (path == null) {
            return null;
        }
        int dot = path.lastIndexOf('.');
        int slash = path.lastIndexOf('/');
        if (dot <= slash) {
            return null;
        }
        String base = path.substring(0, dot);
        for (String candidate : new String[]{base + ".lrc", base + ".LRC"}) {
            try {
                File file = new File(candidate);
                if (file.isFile() && file.canRead()) {
                    try (InputStream in = new FileInputStream(file)) {
                        String text = decodeText(readCapped(in, MAX_TEXT_BYTES));
                        if (text != null && !text.trim().isEmpty()) {
                            return text;
                        }
                    }
                }
            } catch (Exception ignored) {
                // Scoped storage said no; import still works.
            }
        }
        return null;
    }

    private String audioPath(PlayerEngine.Track track) {
        if (track.uri == null) {
            return null;
        }
        if ("file".equals(track.uri.getScheme())) {
            return track.uri.getPath();
        }
        // MediaStore rows still expose DATA on many devices; the
        // column is deprecated and often empty under scoped
        // storage, which simply means "no sidecar path".
        try (Cursor cursor = appContext.getContentResolver().query(
                track.uri,
                new String[]{MediaStore.Audio.Media.DATA},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String path = cursor.getString(0);
                if (path != null && !path.isEmpty()) {
                    return path;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------- embedded

    /**
     * Extract embedded lyrics by sniffing the container: ID3v2
     * (MP3), FLAC Vorbis comment, Ogg Vorbis comment, MP4 ©lyr.
     * Returns LRC text when timestamps exist (SYLT), otherwise the
     * plain lyric text, or null. Reads are capped and the scan
     * runs on the loader thread, never before playback.
     */
    private String readEmbedded(Uri uri) {
        try {
            ContentResolver resolver = appContext.getContentResolver();
            byte[] head;
            try (InputStream in = resolver.openInputStream(uri)) {
                if (in == null) {
                    return null;
                }
                head = readCapped(in, MAX_TAG_SCAN_BYTES);
            }
            if (head == null || head.length < 10) {
                return null;
            }
            String lyrics = null;
            if (startsWith(head, "ID3")) {
                lyrics = id3Lyrics(head);
            } else if (startsWith(head, "fLaC")) {
                lyrics = flacLyrics(head);
            } else if (startsWith(head, "OggS")) {
                lyrics = oggLyrics(head);
            }
            if (lyrics == null && head.length > 8
                    && head[4] == 'f' && head[5] == 't'
                    && head[6] == 'y' && head[7] == 'p') {
                lyrics = mp4Lyrics(head);
            }
            return lyrics;
        } catch (Exception ignored) {
            return null;
        }
    }

    // ---- ID3v2 (USLT / SYLT)

    private static String id3Lyrics(byte[] data) {
        if (data.length < 10) {
            return null;
        }
        int major = data[3] & 0xFF;
        int tagSize = syncSafe(data, 6);
        int end = Math.min(data.length, 10 + Math.max(0, tagSize));
        int pos = 10;
        // Extended header (v2.3/v2.4 flag) — skip it when present.
        if ((data[5] & 0x40) != 0 && pos + 4 <= end) {
            int ext = major >= 4 ? syncSafe(data, pos) : be32(data, pos);
            pos += Math.max(0, ext) + (major >= 4 ? 0 : 4);
        }
        String plain = null;
        while (pos + 10 <= end) {
            String id = ascii(data, pos, 4);
            if (id.trim().isEmpty() || data[pos] == 0) {
                break;
            }
            int size = major >= 4 ? syncSafe(data, pos + 4)
                    : be32(data, pos + 4);
            int frameStart = pos + 10;
            if (size < 0 || frameStart + size > data.length) {
                break;
            }
            if ("SYLT".equals(id)) {
                String synced = parseSylt(data, frameStart, size);
                if (synced != null) {
                    return synced; // timestamps beat plain text
                }
            } else if ("USLT".equals(id) && plain == null) {
                plain = parseUslt(data, frameStart, size);
            }
            pos = frameStart + size;
        }
        return plain;
    }

    /** USLT: encoding byte, language(3), descriptor, then text. */
    private static String parseUslt(byte[] data, int start, int size) {
        if (size < 5) {
            return null;
        }
        int encoding = data[start] & 0xFF;
        int textStart = skipDescriptor(data, start + 4, start + size, encoding);
        if (textStart < 0 || textStart >= start + size) {
            return null;
        }
        String text = decodeId3Text(data, textStart, start + size - textStart,
                encoding);
        return text == null || text.trim().isEmpty() ? null : text.trim();
    }

    /**
     * SYLT: encoding, language(3), timestamp format(1; 2 = ms),
     * content type(1), descriptor, then (text, 32-bit time) pairs.
     * Converted to LRC so the Rust parser owns the result.
     */
    private static String parseSylt(byte[] data, int start, int size) {
        if (size < 7) {
            return null;
        }
        int encoding = data[start] & 0xFF;
        int format = data[start + 4] & 0xFF;
        if (format != 2) {
            return null; // only millisecond stamps are usable here
        }
        int pos = skipDescriptor(data, start + 6, start + size, encoding);
        if (pos < 0) {
            return null;
        }
        int end = start + size;
        StringBuilder lrc = new StringBuilder();
        while (pos < end) {
            int textEnd = findTerminator(data, pos, end, encoding);
            if (textEnd < 0 || textEnd + terminatorSize(encoding) + 4 > end) {
                break;
            }
            String text = decodeId3Text(data, pos, textEnd - pos, encoding);
            int timePos = textEnd + terminatorSize(encoding);
            long timeMs = be32(data, timePos) & 0xFFFFFFFFL;
            if (text != null) {
                long minutes = timeMs / 60000;
                long seconds = (timeMs % 60000) / 1000;
                long centis = (timeMs % 1000) / 10;
                lrc.append(String.format(Locale.US, "[%02d:%02d.%02d]",
                        minutes, seconds, centis));
                lrc.append(text.trim()).append('\n');
            }
            pos = timePos + 4;
        }
        return lrc.length() == 0 ? null : lrc.toString();
    }

    private static int terminatorSize(int encoding) {
        return (encoding == 1 || encoding == 2) ? 2 : 1;
    }

    private static int findTerminator(byte[] data, int start, int end,
                                      int encoding) {
        if (terminatorSize(encoding) == 2) {
            for (int i = start; i + 1 < end; i += 2) {
                if (data[i] == 0 && data[i + 1] == 0) {
                    return i;
                }
            }
            return -1;
        }
        for (int i = start; i < end; i++) {
            if (data[i] == 0) {
                return i;
            }
        }
        return -1;
    }

    private static int skipDescriptor(byte[] data, int start, int end,
                                      int encoding) {
        int term = findTerminator(data, start, end, encoding);
        return term < 0 ? -1 : term + terminatorSize(encoding);
    }

    private static String decodeId3Text(byte[] data, int start, int length,
                                        int encoding) {
        if (length <= 0) {
            return null;
        }
        try {
            switch (encoding) {
                case 0: // ISO-8859-1
                    return new String(data, start, length,
                            StandardCharsets.ISO_8859_1);
                case 1: // UTF-16 with BOM
                    return new String(data, start, length,
                            Charset.forName("UTF-16"));
                case 2: // UTF-16BE
                    return new String(data, start, length,
                            StandardCharsets.UTF_16BE);
                default: // 3 = UTF-8
                    return new String(data, start, length,
                            StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    // ---- FLAC / Ogg Vorbis comments

    private static String flacLyrics(byte[] data) {
        int pos = 4;
        while (pos + 4 <= data.length) {
            boolean last = (data[pos] & 0x80) != 0;
            int type = data[pos] & 0x7F;
            int length = ((data[pos + 1] & 0xFF) << 16)
                    | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            int blockStart = pos + 4;
            if (length < 0 || blockStart + length > data.length) {
                return null;
            }
            if (type == 4) { // Vorbis comment block
                return vorbisCommentLyrics(data, blockStart, length);
            }
            if (last) {
                break;
            }
            pos = blockStart + length;
        }
        return null;
    }

    private static String oggLyrics(byte[] data) {
        // The comment packet starts with \x03vorbis; scan for it in
        // the capped head instead of demuxing Ogg pages by hand.
        byte[] marker = {3, 'v', 'o', 'r', 'b', 'i', 's'};
        int at = indexOf(data, marker, 0);
        if (at < 0) {
            return null;
        }
        int start = at + marker.length;
        return vorbisCommentLyrics(data, start, data.length - start);
    }

    /** Vorbis comment: vendor len+text, count, then KEY=value pairs. */
    private static String vorbisCommentLyrics(byte[] data, int start,
                                              int length) {
        int end = Math.min(data.length, start + length);
        int pos = start;
        if (pos + 4 > end) {
            return null;
        }
        int vendorLength = le32(data, pos);
        pos += 4 + Math.max(0, vendorLength);
        if (pos + 4 > end) {
            return null;
        }
        int count = le32(data, pos);
        pos += 4;
        String fallback = null;
        for (int i = 0; i < count && pos + 4 <= end; i++) {
            int entryLength = le32(data, pos);
            pos += 4;
            if (entryLength < 0 || pos + entryLength > end) {
                break;
            }
            String entry = new String(data, pos, entryLength,
                    StandardCharsets.UTF_8);
            pos += entryLength;
            int eq = entry.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = entry.substring(0, eq).trim()
                    .toUpperCase(Locale.US);
            String value = entry.substring(eq + 1).trim();
            if (value.isEmpty()) {
                continue;
            }
            if (key.equals("LYRICS") || key.equals("UNSYNCEDLYRICS")
                    || key.equals("SYNCEDLYRICS")) {
                return value;
            }
            if (key.contains("LYRIC") && fallback == null) {
                fallback = value;
            }
        }
        return fallback;
    }

    // ---- MP4 / M4A ©lyr atom

    private static String mp4Lyrics(byte[] data) {
        // © is 0xA9 in the atom name; search "©lyr" then its data
        // atom. A full box walk is unnecessary for one text atom.
        byte[] marker = {(byte) 0xA9, 'l', 'y', 'r'};
        int at = indexOf(data, marker, 0);
        while (at >= 4) {
            int boxSize = be32(data, at - 4);
            int boxEnd = boxSize > 8
                    ? Math.min(data.length, at - 4 + boxSize) : data.length;
            int dataAt = indexOf(data, new byte[]{'d', 'a', 't', 'a'}, at);
            if (dataAt > 0 && dataAt + 12 <= boxEnd) {
                // data atom: size(4) 'data' type(4) locale(4) text…
                int textStart = dataAt + 12;
                int dataSize = be32(data, dataAt - 4);
                int textEnd = dataSize > 16
                        ? Math.min(boxEnd, dataAt - 4 + dataSize) : boxEnd;
                if (textEnd > textStart) {
                    String text = new String(data, textStart,
                            textEnd - textStart, StandardCharsets.UTF_8)
                            .trim();
                    if (!text.isEmpty()) {
                        return text;
                    }
                }
            }
            at = indexOf(data, marker, at + 4);
        }
        return null;
    }

    // ------------------------------------------------------------- demo

    /**
     * Original demo lyrics written for the bundled tracks, timed
     * to each clip so synced lyrics can be tried right away.
     */
    private static String demoLyrics(String title) {
        if (title == null) {
            return null;
        }
        switch (title) {
            case "Neon Skyline":
                return "[00:01.00]City lights are waking up\n"
                        + "[00:05.50]Neon rivers on the avenue\n"
                        + "[00:10.00]Every window hums a tune\n"
                        + "[00:14.50]And the skyline sings it back to you\n"
                        + "[00:19.00]Hold the rhythm, let it glow\n"
                        + "[00:23.50]Silver streets in afterglow\n"
                        + "[00:28.00]We are brighter than we know\n"
                        + "[00:32.50]Neon skyline, here we go\n";
            case "Midnight Espresso":
                return "[00:01.50]Midnight espresso, steam on the glass\n"
                        + "[00:07.00]City is sleeping, the hours slip past\n"
                        + "[00:12.50]One more sip and the ideas flow\n"
                        + "[00:18.00]Paper moons in a velvet glow\n"
                        + "[00:23.50]Stay a little longer, stay\n"
                        + "[00:29.00]Till the blue of early day\n"
                        + "[00:34.50]Midnight espresso, warm and slow\n"
                        + "[00:40.00]Every dream begins to grow\n";
            case "Solar Bloom":
                return "[00:01.00]Morning opens like a flower\n"
                        + "[00:05.50]Golden light in every hour\n"
                        + "[00:10.00]Petals dancing on the breeze\n"
                        + "[00:14.50]Summer humming through the trees\n"
                        + "[00:19.00]Solar bloom, rise and shine\n"
                        + "[00:23.50]Every color, every line\n"
                        + "[00:28.00]Turn your face up to the sun\n"
                        + "[00:32.50]The brightest day has just begun\n";
            case "Deep Orbit":
                return "[00:02.00]Drifting out beyond the blue\n"
                        + "[00:08.50]Stars are spelling something new\n"
                        + "[00:15.00]Gravity can wait a while\n"
                        + "[00:21.50]Comets trace a silver smile\n"
                        + "[00:28.00]Deep orbit, slow and free\n"
                        + "[00:34.50]Earth is singing under me\n"
                        + "[00:41.00]Round and round the quiet sea\n"
                        + "[00:47.50]Deep orbit, carry me\n";
            default:
                return null;
        }
    }

    // ------------------------------------------------------------- helpers

    /** Decode lyric bytes: strict UTF-8, else Arabic Windows-1256. */
    static String decodeText(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        int offset = 0;
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xFE) {
            return new String(bytes, StandardCharsets.UTF_16LE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE
                && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, StandardCharsets.UTF_16BE);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset,
                            bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException ignored) {
            // Many Arabic .lrc files are Windows-1256.
            try {
                return new String(bytes, offset, bytes.length - offset,
                        Charset.forName("windows-1256"));
            } catch (Exception ignoredAgain) {
                return new String(bytes, offset, bytes.length - offset,
                        StandardCharsets.ISO_8859_1);
            }
        }
    }

    static byte[] readCapped(InputStream in, int cap) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while (out.size() < cap
                && (read = in.read(buffer, 0,
                        Math.min(buffer.length, cap - out.size()))) > 0) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static boolean startsWith(byte[] data, String prefix) {
        if (data.length < prefix.length()) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if (data[i] != (byte) prefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static int indexOf(byte[] data, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i + needle.length <= data.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static String ascii(byte[] data, int start, int length) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length && start + i < data.length; i++) {
            sb.append((char) (data[start + i] & 0xFF));
        }
        return sb.toString();
    }

    private static int syncSafe(byte[] data, int start) {
        return ((data[start] & 0x7F) << 21) | ((data[start + 1] & 0x7F) << 14)
                | ((data[start + 2] & 0x7F) << 7) | (data[start + 3] & 0x7F);
    }

    private static int be32(byte[] data, int start) {
        return ((data[start] & 0xFF) << 24) | ((data[start + 1] & 0xFF) << 16)
                | ((data[start + 2] & 0xFF) << 8) | (data[start + 3] & 0xFF);
    }

    private static int le32(byte[] data, int start) {
        return (data[start] & 0xFF) | ((data[start + 1] & 0xFF) << 8)
                | ((data[start + 2] & 0xFF) << 16)
                | ((data[start + 3] & 0xFF) << 24);
    }
}
