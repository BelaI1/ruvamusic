package com.belal.rustmusic;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Arabic / English UI strings for RuvaMusic.
 *
 * <p>The UI is built programmatically and its source strings are mostly
 * English, with a few friendly Egyptian-Arabic toasts and buttons mixed in.
 * {@link #tr(String)} is therefore a lookup, not a resource system:
 *
 * <ul>
 *   <li>Arabic effective language: a known English string becomes its
 *       Arabic translation; a known Arabic source string becomes its
 *       (sometimes cleaner) Arabic form; a known composite shape
 *       ("16 bars", "Next transition: …", "Added to …") is rebuilt in
 *       Arabic; anything else — song titles, artist and playlist names —
 *       is returned untouched.</li>
 *   <li>English effective language: a known Arabic source string becomes
 *       its English equivalent; English strings and unknown strings are
 *       returned untouched.</li>
 * </ul>
 *
 * <p>DJ vocabulary stays in English in Arabic mode, as DJs actually say
 * it: preset names (Auto / Fade / Rise / Bass Swap / Echo Out /
 * Blend / Filter Sweep / Drop Cut), BPM and
 * Camelot codes are never translated. "Custom" is the one exception
 * (مخصص).
 *
 * <p>Composite patterns are deliberately conservative: a pattern only
 * fires when the whole string has the known UI shape, so a track title
 * that merely contains a word like "bars" is never mangled.
 */
final class L10n {

    static final int MODE_SYSTEM = 0;
    static final int MODE_ARABIC = 1;
    static final int MODE_ENGLISH = 2;

    private static final String PREFS = "rustmusic";
    private static final String KEY_MODE = "language_mode";

    private static int mode = MODE_SYSTEM;
    private static boolean arabic = systemIsArabic();

    private L10n() {
    }

    // ------------------------------------------------------------- state

    /** Reads the saved language mode; call once early (e.g. onCreate). */
    static void init(Context ctx) {
        int saved = MODE_SYSTEM;
        if (ctx != null) {
            SharedPreferences prefs =
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (prefs != null) {
                saved = prefs.getInt(KEY_MODE, MODE_SYSTEM);
            }
        }
        mode = sanitize(saved);
        arabic = effectiveArabic(mode);
    }

    static int mode() {
        return mode;
    }

    static boolean isArabic() {
        return arabic;
    }

    /** Saves the mode and updates the effective language immediately. */
    static void setMode(Context ctx, int newMode) {
        mode = sanitize(newMode);
        arabic = effectiveArabic(mode);
        if (ctx != null) {
            SharedPreferences prefs =
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (prefs != null) {
                prefs.edit().putInt(KEY_MODE, mode).apply();
            }
        }
    }

    private static int sanitize(int value) {
        return (value == MODE_ARABIC || value == MODE_ENGLISH)
                ? value : MODE_SYSTEM;
    }

    private static boolean effectiveArabic(int forMode) {
        if (forMode == MODE_ARABIC) {
            return true;
        }
        if (forMode == MODE_ENGLISH) {
            return false;
        }
        return systemIsArabic();
    }

    private static boolean systemIsArabic() {
        String language = Locale.getDefault().getLanguage();
        return language != null && language.equalsIgnoreCase("ar");
    }

    // --------------------------------------------------------- translate

    /**
     * Translates one UI string into the effective language. Null in,
     * null out; unknown strings (titles, names) pass through unchanged.
     */
    static String tr(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        return arabic ? toArabic(s) : toEnglish(s);
    }

    private static String toArabic(String s) {
        String hit = AR.get(s);
        if (hit != null) {
            return hit;
        }
        // Arabic source string: return its cleaner Arabic form.
        String canonical = EN_ALIAS.get(s);
        if (canonical != null) {
            String clean = AR.get(canonical);
            return clean != null ? clean : s;
        }
        String patterned = arabicPattern(s);
        if (patterned != null) {
            return patterned;
        }
        return translateLines(s, true);
    }

    private static String toEnglish(String s) {
        String hit = EN_ALIAS.get(s);
        if (hit != null) {
            return hit;
        }
        // Already a known English UI string.
        if (AR.containsKey(s)) {
            return s;
        }
        // An Arabic translation handed back in: reverse it.
        String reversed = REVERSE.get(s);
        if (reversed != null) {
            return reversed;
        }
        String patterned = englishPattern(s);
        if (patterned != null) {
            return patterned;
        }
        return translateLines(s, false);
    }

    /**
     * Multi-line strings (empty states, the editor summary) translate
     * line by line when the whole string is not a dictionary entry.
     * Lines that match nothing — a title on its own line — stay as-is.
     */
    private static String translateLines(String s, boolean toArabic) {
        if (s.indexOf('\n') < 0) {
            return s;
        }
        String[] lines = s.split("\n", -1);
        StringBuilder out = new StringBuilder(s.length());
        boolean changed = false;
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                out.append('\n');
            }
            String line = lines[i];
            String done = line.isEmpty() ? line
                    : (toArabic ? toArabic(line) : toEnglish(line));
            if (!done.equals(line)) {
                changed = true;
            }
            out.append(done);
        }
        return changed ? out.toString() : s;
    }

    // -------------------------------------------------- composite shapes

    private static final String PRESET =
            "(Auto|Fade|Rise|Bass Swap|Echo Out|Blend|Filter Sweep"
                    + "|Drop Cut|Custom)";

    private static final Pattern P_BARS =
            Pattern.compile("^(\\d+(?:\\.\\d+)?) bars?$");
    private static final Pattern P_SEC =
            Pattern.compile("^(\\d+(?:\\.\\d+)?) (?:sec|secs|second|seconds)$");
    private static final Pattern P_MIN =
            Pattern.compile("^(\\d+) (?:min|mins|minute|minutes)$");
    private static final Pattern P_SONGS =
            Pattern.compile("^(\\d+) songs?$");
    private static final Pattern P_MIX_STARTS = Pattern.compile(
            "^(\\d+) songs? · starts with (.+)$");
    private static final Pattern P_SONGS_OF =
            Pattern.compile("^(\\d+) / (\\d+) songs?$");
    private static final Pattern P_PLAYLISTS =
            Pattern.compile("^(\\d+) playlists?$");
    private static final Pattern P_PLAYLISTS_OF =
            Pattern.compile("^(\\d+) / (\\d+) playlists$");
    private static final Pattern P_PINNED_ITEMS =
            Pattern.compile("^(\\d+) pinned items?$");
    private static final Pattern P_PINNED_ITEMS_OF =
            Pattern.compile("^(\\d+) / (\\d+) pinned items$");
    private static final Pattern P_KIND_SONGS = Pattern.compile(
            "^(Song|Playlist|Album|Artist|Folder) · (\\d+) songs?$");
    private static final Pattern P_FOLDERS =
            Pattern.compile("^(\\d+) folders?$");
    private static final Pattern P_FOLDERS_PLAYLISTS = Pattern.compile(
            "^(\\d+) folders? · (\\d+) playlists?$");
    private static final Pattern P_PLAYLISTS_SONGS = Pattern.compile(
            "^(\\d+) playlists? · (\\d+) songs?$");
    private static final Pattern P_KIND_FOLDER_SUB = Pattern.compile(
            "^Folder · (\\d+) playlists? · (\\d+) songs?$");
    private static final Pattern P_SONGS_IN = Pattern.compile(
            "^(\\d+) songs? · (.+)$");
    private static final Pattern P_ITEMS_OF = Pattern.compile(
            "^(\\d+) / (\\d+) items$");
    private static final Pattern P_MOVED_TO =
            Pattern.compile("^Moved to (.+)$");
    private static final Pattern P_IN_FOLDER =
            Pattern.compile("^In Folder: (.+)$");
    private static final Pattern P_FOLDER_REMOVED = Pattern.compile(
            "^“(.+)” will be removed\\. The playlists inside stay "
                    + "in your library\\.$");
    private static final Pattern P_TRACKS =
            Pattern.compile("^(\\d+) tracks?$");
    private static final Pattern P_PLAYS =
            Pattern.compile("^(\\d+) plays?$");
    private static final Pattern P_HR_MIN =
            Pattern.compile("^(\\d+) hr (\\d+) min$");
    private static final Pattern P_PLAYS_TIME = Pattern.compile(
            "^(\\d+) plays? · (?:(\\d+) hr )?(\\d+) min$");
    private static final Pattern P_LISTENED_THIS_MONTH = Pattern.compile(
            "^(?:(\\d+) hr )?(\\d+) min · (\\d+) plays? this month$");
    private static final Pattern P_DAYS =
            Pattern.compile("^(\\d+) days?$");
    private static final Pattern P_MATCH =
            Pattern.compile("^(\\d+)% match$");
    private static final Pattern P_ANALYZED =
            Pattern.compile("^(\\d+(?:/\\d+)?) analyzed$");
    private static final Pattern P_MORE_QUEUE =
            Pattern.compile("^\\+(\\d+) more in queue$");
    private static final Pattern P_ADDED_TRACKS =
            Pattern.compile("^Added (\\d+) tracks?$");
    private static final Pattern P_ADDED_TO =
            Pattern.compile("^Added to (.+)$");
    private static final Pattern P_PLAYING_NEXT =
            Pattern.compile("^Playing next: (.+)$");
    private static final Pattern P_ADDED_TO_QUEUE =
            Pattern.compile("^Added to queue: (.+)$");
    private static final Pattern P_PLAYING_NOW =
            Pattern.compile("^Playing now: (.+)$");
    private static final Pattern P_REMOVED_FROM_QUEUE =
            Pattern.compile("^Removed from queue: (.+)$");
    private static final Pattern P_ANALYZING_BG_PERCENT = Pattern.compile(
            "^Analyzing in background · (\\d+)%"
                    + "(?: · you can play now)?$");
    private static final Pattern P_ANALYZING =
            Pattern.compile("^Analyzing (.+)$");
    private static final Pattern P_STOP_IN =
            Pattern.compile("^Music will stop in (\\d+) minutes?$");
    private static final Pattern P_NEXT_TRANSITION = Pattern.compile(
            "^Next transition: " + PRESET + " into “(.*)”"
                    + "(?: · (\\d+)% match)?"
                    + "(?: · (\\d+) bars, starting at (.+))?\\.$");
    private static final Pattern P_NOT_ANALYZED = Pattern.compile(
            "^“(.*)” is not analyzed yet, so this switch uses the "
                    + "fallback crossfade\\. Tap Auto to analyze your "
                    + "library\\.$");
    private static final Pattern P_PLAYLIST_REMOVED = Pattern.compile(
            "^“(.+)” will be removed\\. The songs stay in your library\\.$");
    private static final Pattern P_BADGE = Pattern.compile(
            "^(?:(\\d+)% · )?" + PRESET + " · (\\d+) bars( · Edited)?$");
    private static final Pattern P_MIXED_BADGE = Pattern.compile(
            "^(?:(\\d+)% · )?" + PRESET
                    + " · (\\d+) bars · (\\d+) sec( · Edited)?$");
    private static final Pattern P_MIXED_HERO_SUB = Pattern.compile(
            "^(\\d+) songs? · Mixed Playlist$");
    private static final Pattern P_MIXED_MISSING = Pattern.compile(
            "^(\\d+) songs? not analyzed yet$");
    private static final Pattern P_MIXED_REORDER = Pattern.compile(
            "^Average match (\\d+)% → (\\d+)%\\. The first song stays "
                    + "first, and unanalyzed songs stay in the "
                    + "playlist\\.$");
    private static final Pattern P_EDITOR_SUMMARY = Pattern.compile(
            "^(?:(\\d+)% match · )?" + PRESET
                    + " · (\\d+) bars \\((\\d+(?:\\.\\d+)?) sec\\)"
                    + "\\nExit (\\S+) → Entry (\\S+) · Tempo (\\d+)%$");
    private static final Pattern P_EDITOR_SUMMARY_HEAD = Pattern.compile(
            "^(?:(\\d+)% match · )?" + PRESET
                    + " · (\\d+) bars \\((\\d+(?:\\.\\d+)?) sec\\)$");
    private static final Pattern P_EXIT_ENTRY = Pattern.compile(
            "^Exit (\\S+) → Entry (\\S+) · Tempo (\\d+)%$");
    private static final Pattern P_CHIP = Pattern.compile(
            "^Automix · " + PRESET + "(?: · (\\d+)%)? · (\\d+) bars$");
    private static final Pattern P_CHIP_CROSSFADE =
            Pattern.compile("^Automix on · crossfade (\\d+)s$");
    private static final Pattern P_AUTOMIX_OFF_CROSSFADE = Pattern.compile(
            "^Automix is off\\. Songs crossfade for (\\d+) seconds "
                    + "instead\\.$");
    private static final Pattern P_GREETING = Pattern.compile(
            "^(Up late|Good morning|Good afternoon|Good evening), (.+)$");
    private static final Pattern P_KEY =
            Pattern.compile("^([A-G]#?) (major|minor)$");
    private static final Pattern P_BPM_KEY = Pattern.compile(
            "^(.+ BPM · \\d{1,2}[AB]) · ([A-G]#?) (major|minor)$");
    private static final Pattern P_OUT_IN =
            Pattern.compile("^(OUT|IN) · (.+)$");
    private static final Pattern P_NAME_COUNT =
            Pattern.compile("^(.+) · (\\d+) songs?$");
    private static final Pattern P_SONGS_SHUFFLE =
            Pattern.compile("^(\\d+) songs? · (?:Smart )?Shuffle on$");
    private static final Pattern P_SMART_SHUFFLE_STATUS = Pattern.compile(
            "^Smart Shuffle is on: Automix planned “(.*)” next"
                    + "(?: · (.+ BPM) · (\\d{1,2}[AB]))?"
                    + "(?: · (\\d+)% match)?"
                    + "(?:, with a (\\d+)-bar " + PRESET + " transition"
                    + "|\\. Analysis continues in the background)\\.$");
    private static final Pattern P_SMART_CHIP = Pattern.compile(
            "^Smart Shuffle · Automix · " + PRESET
                    + "(?: · (\\d+)%)? · (\\d+) bars$");
    private static final Pattern P_SMART_NEXT = Pattern.compile(
            "^Smart Shuffle · next “(.*)”$");
    private static final Pattern P_SNOOZED = Pattern.compile(
            "^Snoozed for (\\d+) minutes?$");
    private static final Pattern P_ALARM_SET = Pattern.compile(
            "^Alarm set for (.+)$");
    private static final Pattern P_WAKE_SONG_SET = Pattern.compile(
            "^Wake-up song set · alarm (.+)$");

    /** English composite UI shape → Arabic, or null when no shape fits. */
    private static String arabicPattern(String s) {
        Matcher m;
        if ((m = P_EDITOR_SUMMARY.matcher(s)).matches()) {
            StringBuilder out = new StringBuilder();
            if (m.group(1) != null) {
                out.append("توافق ").append(m.group(1)).append("% · ");
            }
            out.append(presetArabic(m.group(2)))
                    .append(" · ").append(m.group(3)).append(" بار (")
                    .append(m.group(4)).append(" ثانية)")
                    .append("\nالخروج ").append(m.group(5))
                    .append(" ← الدخول ").append(m.group(6))
                    .append(" · الإيقاع ").append(m.group(7)).append('%');
            return out.toString();
        }
        if ((m = P_NEXT_TRANSITION.matcher(s)).matches()) {
            StringBuilder out = new StringBuilder("الدخلة التالية: ");
            out.append(presetArabic(m.group(1)))
                    .append(" إلى «").append(m.group(2)).append('»');
            if (m.group(3) != null) {
                out.append(" · توافق ").append(m.group(3)).append('%');
            }
            if (m.group(4) != null) {
                out.append(" · ").append(m.group(4))
                        .append(" بار، تبدأ عند ").append(m.group(5));
            }
            return out.append('.').toString();
        }
        if ((m = P_NOT_ANALYZED.matcher(s)).matches()) {
            return "«" + m.group(1) + "» لم تُحلَّل بعد، لذا يستخدم هذا "
                    + "التبديل الكروس فيد الاحتياطي. اضغط Auto لتحليل "
                    + "مكتبتك.";
        }
        if ((m = P_PLAYLIST_REMOVED.matcher(s)).matches()) {
            return "ستُحذف «" + m.group(1)
                    + "». ستبقى الأغاني في مكتبتك.";
        }
        if ((m = P_EDITOR_SUMMARY_HEAD.matcher(s)).matches()) {
            StringBuilder out = new StringBuilder();
            if (m.group(1) != null) {
                out.append("توافق ").append(m.group(1)).append("% · ");
            }
            return out.append(presetArabic(m.group(2)))
                    .append(" · ").append(m.group(3)).append(" بار (")
                    .append(m.group(4)).append(" ثانية)").toString();
        }
        if ((m = P_EXIT_ENTRY.matcher(s)).matches()) {
            return "الخروج " + m.group(1) + " ← الدخول " + m.group(2)
                    + " · الإيقاع " + m.group(3) + "%";
        }
        if ((m = P_CHIP.matcher(s)).matches()) {
            StringBuilder out = new StringBuilder("الميكس التلقائي · ");
            out.append(presetArabic(m.group(1)));
            if (m.group(2) != null) {
                out.append(" · ").append(m.group(2)).append('%');
            }
            return out.append(" · ").append(m.group(3))
                    .append(" بار").toString();
        }
        if ((m = P_CHIP_CROSSFADE.matcher(s)).matches()) {
            return "الميكس التلقائي يعمل · كروس فيد "
                    + secondsArabic(m.group(1));
        }
        if ((m = P_AUTOMIX_OFF_CROSSFADE.matcher(s)).matches()) {
            return "الميكس التلقائي متوقف. تتقاطع الأغاني بالكروس فيد "
                    + "لمدة " + secondsArabic(m.group(1)) + " بدلًا من ذلك.";
        }
        if ((m = P_MIXED_BADGE.matcher(s)).matches()) {
            StringBuilder out = new StringBuilder();
            if (m.group(1) != null) {
                out.append(m.group(1)).append("% · ");
            }
            out.append(presetArabic(m.group(2)))
                    .append(" · ").append(m.group(3)).append(" بار · ")
                    .append(secondsArabic(m.group(4)));
            if (m.group(5) != null) {
                out.append(" · معدَّلة");
            }
            return out.toString();
        }
        if ((m = P_MIXED_HERO_SUB.matcher(s)).matches()) {
            return songsArabic(m.group(1)) + " · قائمة ميكس";
        }
        if ((m = P_MIXED_MISSING.matcher(s)).matches()) {
            return songsArabic(m.group(1)) + " لسه مش محللة";
        }
        if ((m = P_MIXED_REORDER.matcher(s)).matches()) {
            return "متوسط التوافق " + m.group(1) + "% ← " + m.group(2)
                    + "%. أول أغنية هتفضل الأولى، والأغاني غير "
                    + "المحللة هتفضل في القائمة.";
        }
        if ((m = P_BADGE.matcher(s)).matches()) {
            StringBuilder out = new StringBuilder();
            if (m.group(1) != null) {
                out.append(m.group(1)).append("% · ");
            }
            out.append(presetArabic(m.group(2)))
                    .append(" · ").append(m.group(3)).append(" بار");
            if (m.group(4) != null) {
                out.append(" · معدَّلة");
            }
            return out.toString();
        }
        if ((m = P_SNOOZED.matcher(s)).matches()) {
            return "اتأجل " + minutesArabic(m.group(1));
        }
        if ((m = P_ALARM_SET.matcher(s)).matches()) {
            return "المنبّه مضبوط على " + m.group(1);
        }
        if ((m = P_WAKE_SONG_SET.matcher(s)).matches()) {
            return "اتظبطت أغنية الاستيقاظ · المنبّه " + m.group(1);
        }
        if ((m = P_GREETING.matcher(s)).matches()) {
            String greeting = AR.get(m.group(1));
            return (greeting != null ? greeting : m.group(1)) + " يا " + m.group(2);
        }
        if ((m = P_BPM_KEY.matcher(s)).matches()) {
            return m.group(1) + " · " + m.group(2) + " "
                    + ("major".equals(m.group(3)) ? "ماجور" : "مينور");
        }
        if ((m = P_KEY.matcher(s)).matches()) {
            return m.group(1) + " "
                    + ("major".equals(m.group(2)) ? "ماجور" : "مينور");
        }
        if ((m = P_SONGS_SHUFFLE.matcher(s)).matches()) {
            return songsArabic(m.group(1)) + " · الشفل الذكي يعمل";
        }
        if ((m = P_SMART_SHUFFLE_STATUS.matcher(s)).matches()) {
            StringBuilder out = new StringBuilder(
                    "الشفل الذكي يعمل: الميكس التلقائي خطّط «");
            out.append(m.group(1)).append("» بعد كده");
            if (m.group(2) != null) {
                out.append(" · ").append(m.group(2))
                        .append(" · ").append(m.group(3));
            }
            if (m.group(4) != null) {
                out.append(" · توافق ").append(m.group(4)).append('%');
            }
            if (m.group(5) != null) {
                out.append("، بدخلة ").append(presetArabic(m.group(6)))
                        .append(" من ").append(m.group(5)).append(" بار.");
            } else {
                out.append(". التحليل مكمل في الخلفية.");
            }
            return out.toString();
        }
        if ((m = P_SMART_CHIP.matcher(s)).matches()) {
            StringBuilder out = new StringBuilder(
                    "شفل ذكي · الميكس التلقائي · ");
            out.append(presetArabic(m.group(1)));
            if (m.group(2) != null) {
                out.append(" · ").append(m.group(2)).append('%');
            }
            return out.append(" · ").append(m.group(3))
                    .append(" بار").toString();
        }
        if ((m = P_SMART_NEXT.matcher(s)).matches()) {
            return "شفل ذكي · اللي جاي «" + m.group(1) + "»";
        }
        if ((m = P_BARS.matcher(s)).matches()) {
            return m.group(1) + " بار";
        }
        if ((m = P_SEC.matcher(s)).matches()) {
            return secondsArabic(m.group(1));
        }
        if ((m = P_MIN.matcher(s)).matches()) {
            return minutesArabic(m.group(1));
        }
        if ((m = P_MIX_STARTS.matcher(s)).matches()) {
            return songsArabic(m.group(1)) + " · يبدأ بـ" + m.group(2);
        }
        if ((m = P_SONGS.matcher(s)).matches()) {
            return songsArabic(m.group(1));
        }
        if ((m = P_SONGS_OF.matcher(s)).matches()) {
            return m.group(1) + " / " + songsArabic(m.group(2));
        }
        if ((m = P_PLAYLISTS.matcher(s)).matches()) {
            return playlistsArabic(m.group(1));
        }
        if ((m = P_PLAYLISTS_OF.matcher(s)).matches()) {
            return m.group(1) + " / " + playlistsArabic(m.group(2));
        }
        if ((m = P_PINNED_ITEMS.matcher(s)).matches()) {
            return pinnedItemsArabic(m.group(1));
        }
        if ((m = P_PINNED_ITEMS_OF.matcher(s)).matches()) {
            return m.group(1) + " / " + pinnedItemsArabic(m.group(2));
        }
        if ((m = P_KIND_FOLDER_SUB.matcher(s)).matches()) {
            return "مجلد · " + playlistsArabic(m.group(1))
                    + " · " + songsArabic(m.group(2));
        }
        if ((m = P_KIND_SONGS.matcher(s)).matches()) {
            String kind = "Playlist".equals(m.group(1)) ? "قائمة تشغيل"
                    : "Album".equals(m.group(1)) ? "ألبوم"
                    : "Artist".equals(m.group(1)) ? "فنان"
                    : "Folder".equals(m.group(1)) ? "مجلد" : "أغنية";
            return kind + " · " + songsArabic(m.group(2));
        }
        if ((m = P_FOLDERS_PLAYLISTS.matcher(s)).matches()) {
            return foldersArabic(m.group(1)) + " · "
                    + playlistsArabic(m.group(2));
        }
        if ((m = P_PLAYLISTS_SONGS.matcher(s)).matches()) {
            return playlistsArabic(m.group(1)) + " · "
                    + songsArabic(m.group(2));
        }
        if ((m = P_FOLDERS.matcher(s)).matches()) {
            return foldersArabic(m.group(1));
        }
        if ((m = P_ITEMS_OF.matcher(s)).matches()) {
            return m.group(1) + " / " + m.group(2) + " عناصر";
        }
        if ((m = P_MOVED_TO.matcher(s)).matches()) {
            return "اتنقلت إلى " + m.group(1);
        }
        if ((m = P_IN_FOLDER.matcher(s)).matches()) {
            return "في مجلد: " + m.group(1);
        }
        if ((m = P_FOLDER_REMOVED.matcher(s)).matches()) {
            return "سيُحذف «" + m.group(1)
                    + "». القوائم اللي جواه هتفضل في مكتبتك.";
        }
        if ((m = P_SONGS_IN.matcher(s)).matches()) {
            // "<n> songs · <folder>" (search result inside a folder).
            return songsArabic(m.group(1)) + " · في " + m.group(2);
        }
        if ((m = P_TRACKS.matcher(s)).matches()) {
            return tracksArabic(m.group(1));
        }
        if ((m = P_PLAYS.matcher(s)).matches()) {
            return "1".equals(m.group(1))
                    ? "مرة تشغيل واحدة"
                    : m.group(1) + " مرات تشغيل";
        }
        if ((m = P_HR_MIN.matcher(s)).matches()) {
            return hoursArabic(m.group(1)) + " و"
                    + minutesArabic(m.group(2));
        }
        if ((m = P_PLAYS_TIME.matcher(s)).matches()) {
            String time = m.group(2) != null
                    ? hoursArabic(m.group(2)) + " و"
                            + minutesArabic(m.group(3))
                    : minutesArabic(m.group(3));
            return ("1".equals(m.group(1))
                    ? "مرة تشغيل واحدة" : m.group(1) + " مرات تشغيل")
                    + " · " + time;
        }
        if ((m = P_LISTENED_THIS_MONTH.matcher(s)).matches()) {
            String time = m.group(1) != null
                    ? hoursArabic(m.group(1)) + " و"
                            + minutesArabic(m.group(2))
                    : minutesArabic(m.group(2));
            return time + " · " + ("1".equals(m.group(3))
                    ? "مرة تشغيل واحدة" : m.group(3) + " مرات تشغيل")
                    + " الشهر ده";
        }
        if ((m = P_DAYS.matcher(s)).matches()) {
            return "1".equals(m.group(1)) ? "يوم واحد"
                    : "2".equals(m.group(1)) ? "يومان"
                    : m.group(1) + " أيام";
        }
        if ((m = P_MATCH.matcher(s)).matches()) {
            return "توافق " + m.group(1) + "%";
        }
        if ((m = P_ANALYZED.matcher(s)).matches()) {
            return "تم تحليل " + m.group(1);
        }
        if ((m = P_MORE_QUEUE.matcher(s)).matches()) {
            return "+" + m.group(1) + " أخرى في القائمة";
        }
        if ((m = P_ADDED_TRACKS.matcher(s)).matches()) {
            return "أُضيف " + tracksArabic(m.group(1));
        }
        if ((m = P_ADDED_TO.matcher(s)).matches()) {
            return "أُضيف إلى " + m.group(1);
        }
        if ((m = P_PLAYING_NEXT.matcher(s)).matches()) {
            return "هيشتغل بعد دي: " + m.group(1);
        }
        if ((m = P_ADDED_TO_QUEUE.matcher(s)).matches()) {
            return "اتضافت للطابور: " + m.group(1);
        }
        if ((m = P_PLAYING_NOW.matcher(s)).matches()) {
            return "بيشتغل دلوقتي: " + m.group(1);
        }
        if ((m = P_REMOVED_FROM_QUEUE.matcher(s)).matches()) {
            return "اتشالت من الطابور: " + m.group(1);
        }
        if ((m = P_STOP_IN.matcher(s)).matches()) {
            return "ستتوقف الموسيقى بعد " + minutesArabic(m.group(1));
        }
        if ((m = P_ANALYZING_BG_PERCENT.matcher(s)).matches()) {
            return "بيتحلل في الخلفية · " + m.group(1)
                    + "% · تقدر تشغّل دلوقتي";
        }
        if ((m = P_ANALYZING.matcher(s)).matches()) {
            // "Analyzing <title>" — the title itself is never translated.
            return "جارٍ تحليل " + m.group(1);
        }
        if ((m = P_OUT_IN.matcher(s)).matches()) {
            return ("OUT".equals(m.group(1)) ? "خروج" : "دخول")
                    + " · " + m.group(2);
        }
        if ((m = P_NAME_COUNT.matcher(s)).matches()) {
            // Artist/album row: "<name> · 5 songs"; name stays untouched.
            return m.group(1) + " · " + songsArabic(m.group(2));
        }
        return null;
    }

    // Arabic composite source shapes (the Egyptian toasts/status lines
    // already in the code) → English. In Arabic mode these strings are
    // already Arabic and friendly, so they pass through unchanged.
    private static final Pattern P_AR_ANALYSIS_DONE =
            Pattern.compile("^خلص التحليل · (\\d+) تراك جاهز$");
    private static final Pattern P_AR_CANNOT_PLAY =
            Pattern.compile("^مش قادر أشغّل الملف ده: (.+)$");
    private static final Pattern P_AR_ANALYZING_BG =
            Pattern.compile("^بيتحلل (\\d+) تراك في الخلفية…$");
    private static final Pattern P_AR_REORDERED =
            Pattern.compile("^اترتّب Up Next · (\\d+) تراك اتحرك$");
    private static final Pattern P_AR_ANALYZING_COUNT =
            Pattern.compile("^بيتحلل (\\d+/\\d+)(?: · (.+))?$");
    private static final Pattern P_AR_ALL_READY =
            Pattern.compile("^كل التراكات محللة · (\\d+) تراك جاهز للميكس$");
    private static final Pattern P_AR_ANALYZED_OF =
            Pattern.compile("^اتحلل (\\d+) من (\\d+) تراك · دوس Auto للباقي$");
    private static final Pattern P_AR_PREVIEW_FROM =
            Pattern.compile("^بيشغّل من قبل الخروج بـ (\\d+) ثواني…$");

    /** Arabic composite source shape → English, or null. */
    private static String englishPattern(String s) {
        Matcher m;
        if ((m = P_AR_ANALYSIS_DONE.matcher(s)).matches()) {
            return "Analysis finished · " + m.group(1) + " "
                    + ("1".equals(m.group(1)) ? "track" : "tracks")
                    + " ready";
        }
        if ((m = P_AR_CANNOT_PLAY.matcher(s)).matches()) {
            return "Couldn't play this file: " + m.group(1);
        }
        if ((m = P_AR_ANALYZING_BG.matcher(s)).matches()) {
            return "Analyzing " + m.group(1) + " "
                    + ("1".equals(m.group(1)) ? "track" : "tracks")
                    + " in the background…";
        }
        if ((m = P_AR_REORDERED.matcher(s)).matches()) {
            return "Up Next reordered · " + m.group(1) + " "
                    + ("1".equals(m.group(1)) ? "track" : "tracks")
                    + " moved";
        }
        if ((m = P_AR_ANALYZING_COUNT.matcher(s)).matches()) {
            return "Analyzing " + m.group(1)
                    + (m.group(2) != null ? " · " + m.group(2) : "");
        }
        if ((m = P_AR_ALL_READY.matcher(s)).matches()) {
            return "All tracks analyzed · " + m.group(1) + " "
                    + ("1".equals(m.group(1)) ? "track" : "tracks")
                    + " ready to mix";
        }
        if ((m = P_AR_ANALYZED_OF.matcher(s)).matches()) {
            return "Analyzed " + m.group(1) + " of " + m.group(2)
                    + " tracks · tap Auto for the rest";
        }
        if ((m = P_AR_PREVIEW_FROM.matcher(s)).matches()) {
            return "Playing from " + m.group(1)
                    + " seconds before the exit point…";
        }
        return null;
    }

    /** Preset names stay English in Arabic mode; only Custom localizes. */
    private static String presetArabic(String preset) {
        return "Custom".equals(preset) ? "مخصص" : preset;
    }

    // Simplified Arabic counted-noun forms (1 / 2 / 3–10 / 11+).
    private static String counted(String number, String one, String two,
                                  String few, String many) {
        int n;
        try {
            n = Integer.parseInt(number);
        } catch (NumberFormatException e) {
            return number + " " + many;
        }
        if (n == 1) {
            return number + " " + one;
        }
        if (n == 2) {
            return number + " " + two;
        }
        if (n >= 3 && n <= 10) {
            return number + " " + few;
        }
        return number + " " + many;
    }

    private static String secondsArabic(String number) {
        if (number.indexOf('.') >= 0) {
            return number + " ثانية";
        }
        return counted(number, "ثانية", "ثانيتين", "ثوانٍ", "ثانية");
    }

    private static String hoursArabic(String number) {
        return "1".equals(number) ? "ساعة واحدة"
                : "2".equals(number) ? "ساعتان"
                : number + " ساعات";
    }

    private static String minutesArabic(String number) {
        return counted(number, "دقيقة", "دقيقتين", "دقائق", "دقيقة");
    }

    private static String songsArabic(String number) {
        return counted(number, "أغنية", "أغنيتين", "أغانٍ", "أغنية");
    }

    private static String foldersArabic(String number) {
        return counted(number, "مجلد", "مجلدين", "مجلدات", "مجلدًا");
    }

    private static String playlistsArabic(String number) {
        return counted(number, "قائمة تشغيل", "قائمتين", "قوائم",
                "قائمة تشغيل");
    }

    private static String pinnedItemsArabic(String number) {
        return counted(number, "عنصر مثبّت", "عنصرين مثبّتين",
                "عناصر مثبّتة", "عنصرًا مثبّتًا");
    }

    private static String tracksArabic(String number) {
        return counted(number, "مقطع", "مقطعين", "مقاطع", "مقطع");
    }

    // -------------------------------------------------------- dictionary

    /** English UI string → Arabic. */
    private static final Map<String, String> AR = new HashMap<>();

    /**
     * Arabic source strings already in the code → their canonical
     * English. Takes precedence over the automatic reverse dictionary,
     * which matters where one Arabic word serves two English strings
     * (إيقاف is both the Stop button and "Off"; الصوت is Sound/Volume).
     */
    private static final Map<String, String> EN_ALIAS = new HashMap<>();

    /** Arabic translation → English, built from {@link #AR}. */
    private static final Map<String, String> REVERSE = new HashMap<>();

    private static void put(String english, String arabic) {
        AR.put(english, arabic);
    }

    private static void alias(String arabicSource, String english) {
        EN_ALIAS.put(arabicSource, english);
    }

    static {
        // ---- tabs & navigation
        put("Home screen widget", "ويدجت الشاشة الرئيسية");
        put("Cover, controls and favorite on Home",
                "الغلاف والتحكم والمفضلة على الشاشة الرئيسية");
        put("Controls and Made for You mixes on Home",
                "التحكم وميكسات اتعمل عشانك على الشاشة الرئيسية");
        put("Tap a mix to play it", "دوس على ميكس عشان يشتغل");
        put("Add more songs to unlock", "زوّد أغاني عشان يتفتح");
        put("Confirm to add the widget, then resize it taller for Made for You",
                "أكّد إضافة الويدجت، وبعدين كبّره لفوق عشان ميكسات اتعمل عشانك");
        put("Add", "إضافة");
        put("Confirm to add the widget", "أكّد إضافة الويدجت");
        put("Long-press Home, tap Widgets, choose RuvaMusic",
                "اضغط مطولًا على الشاشة الرئيسية، اختر Widgets ثم RuvaMusic");
        put("Tap play to start", "اضغط تشغيل للبدء");
        put("Paused", "متوقف مؤقتًا");
        put("Listen Now", "استمع الآن");
        put("Library", "المكتبة");
        put("Mix", "الميكس");
        put("Search", "البحث");
        put("Settings", "الإعدادات");
        put("Up Next", "التالي");
        put("Play Next", "شغّلها بعد دي");
        put("Add to Queue", "ضيفها للطابور");
        put("Queued by you", "ضفتها بنفسك");
        put("Remove from queue", "شيلها من الطابور");
        put("Clear", "مسح");
        put("Clear queued songs", "امسح الأغاني اللي ضفتها");
        put("Songs you queued will be removed. "
                        + "The rest of Up Next stays.",
                "الأغاني اللي ضفتها بنفسك هتتشال، وباقي التالي هيفضل زي ما هو.");
        put("Queued songs cleared", "اتمسحت الأغاني اللي ضفتها");
        put("Now playing", "يُشغَّل الآن");
        put("NOW PLAYING", "يُشغَّل الآن");
        put("Next", "التالي");
        put("Previous", "السابق");
        put("Pause", "إيقاف مؤقت");
        put("Play", "تشغيل");
        put("Playback", "التشغيل");
        put("RuvaMusic playback controls", "عناصر التحكم في تشغيل RuvaMusic");

        // ---- library, songs, artists, albums, playlists, favorites
        put("Playlists", "قوائم التشغيل");
        put("Artists", "الفنانون");
        put("Albums", "الألبومات");
        put("Songs", "الأغاني");
        put("Favorites", "المفضلة");
        put("Add music", "إضافة موسيقى");
        put("Adding music…", "جارٍ إضافة الموسيقى…");
        put("Added 1 track", "أُضيف مقطع واحد");
        put("Couldn't add those files", "تعذّر إضافة تلك الملفات");
        put("Rescan library", "إعادة فحص المكتبة");
        put("Scan my music", "فحص موسيقاي");
        put("Scanning your music…", "جارٍ فحص موسيقاك…");
        put("Songs on this phone appear here automatically.",
                "تظهر أغاني هذا الهاتف هنا تلقائيًا.");
        put("Allow access and RuvaMusic will find the songs on this phone.",
                "اسمح بالوصول وسيجد RuvaMusic الأغاني الموجودة على هذا الهاتف.");
        put("Recently Added", "أُضيفت حديثًا");
        put("See All", "عرض الكل");
        put("Search songs", "البحث في الأغاني");
        put("No songs match your search.", "لا توجد أغاني تطابق بحثك.");
        put("Unknown artist", "فنان غير معروف");
        put("Unknown album", "ألبوم غير معروف");
        put("Unknown title", "عنوان غير معروف");
        put("No songs by this artist.", "لا توجد أغاني لهذا الفنان.");
        put("No songs on this album.", "لا توجد أغاني في هذا الألبوم.");
        put("New Playlist", "قائمة تشغيل جديدة");
        put("New Playlist…", "قائمة تشغيل جديدة…");
        put("Playlist name", "اسم قائمة التشغيل");
        put("A playlist with that name already exists",
                "توجد قائمة تشغيل بهذا الاسم بالفعل");
        put("Create", "إنشاء");
        put("Give it a name first", "اكتب اسمًا أولًا");
        put("Cancel", "إلغاء");
        put("Delete", "حذف");
        put("Delete Playlist", "حذف قائمة التشغيل");
        put("This playlist is empty", "قائمة التشغيل هذه فارغة");
        put("No playlists yet.\nCreate one and add songs with the … button.",
                "لا توجد قوائم تشغيل بعد.\n"
                        + "أنشئ واحدة وأضف الأغاني بزر ….");
        put("This playlist is empty.\n"
                        + "Add songs with the … button on any song.",
                "قائمة التشغيل هذه فارغة.\n"
                        + "أضف أغاني بزر … على أي أغنية.");
        put("Add to Favorites", "إضافة إلى المفضلة");
        put("Remove from Favorites", "إزالة من المفضلة");
        put("Add to Playlist", "إضافة إلى قائمة تشغيل");
        put("Add to Playlist…", "إضافة إلى قائمة تشغيل…");
        put("Remove from this Playlist", "إزالة من قائمة التشغيل هذه");
        put("No favorites yet.", "لا أغاني مفضلة بعد.");
        put("No favorites yet.\n"
                        + "Tap the heart on any song and it will live here.",
                "لا أغاني مفضلة بعد.\n"
                        + "اضغط القلب على أي أغنية وستظهر هنا.");
        put("Your library is empty.\nAdd music from the Library tab.",
                "مكتبتك فارغة.\nأضف موسيقى من تبويب المكتبة.");

        // ---- listen now & search
        put("Up late", "لسه صاحي");
        put("Good morning", "صباح الخير");
        put("Good afternoon", "نهارك سعيد");
        put("Good evening", "مساء الخير");
        put("Shuffle", "عشوائي");
        put("Shuffle All", "تشغيل عشوائي");
        put("Shuffle on", "العشوائي يعمل");
        put("Recently Played", "شُغّلت حديثًا");
        put("Heavy Rotation", "الأكثر تكرارًا");
        put("Most Played", "الأكثر تشغيلًا");
        put("Picked for You", "اخترناها لك");
        put("Made for You", "اتعمل عشانك");
        put("Your Daily Mix", "ميكسك اليومي");
        put("Rediscover", "اكتشفها تاني");
        put("High Energy", "طاقة عالية");
        put("Chill Mix", "ميكس هادي");
        put("Play more like this", "شغّل زي دي");
        put("More Like This", "زي دي");
        put("Your favorites and heavy rotation, blended to mix smoothly. Refreshes daily.",
                "مفضلاتك وأكتر ما بتسمعه، مترتبة عشان الدخلات تبقى ناعمة. بيتجدد كل يوم.");
        put("Songs you loved and have not played in a while.",
                "أغاني حبيتها ومسمعتهاش من زمان.");
        put("Your fastest, most energetic tracks.",
                "أسرع أغانيك وأعلاها طاقة.");
        put("Slow tempos and low energy, for winding down.",
                "إيقاع بطيء وطاقة هادية، لوقت الروقان.");
        put("Built from your plays, favorites and Automix analysis. Everything stays on this phone.",
                "مبني على استماعك ومفضلاتك وتحليل الميكس. وكل حاجة بتفضل على موبايلك.");
        put("Based on this song: same key, tempo and energy first.",
                "على أساس الأغنية دي: نفس المفتاح والإيقاع والطاقة الأول.");
        put("Not enough songs yet.\nAdd more music and your mixes appear here.",
                "لسه الأغاني مش كفاية.\nزوّد موسيقى وميكساتك هتظهر هنا.");
        put("Replay", "إحصائيات الاستماع");
        put("Your Replay", "إحصائيات استماعك");
        put("Your top songs, artists and listening time",
                "أكتر أغاني وفنانين سمعتهم ووقت استماعك");
        put("This Month", "الشهر ده");
        put("This Year", "السنة دي");
        put("All Time", "كل الوقت");
        put("Listening time", "وقت الاستماع");
        put("Plays", "مرات التشغيل");
        put("Streak", "أيام متتالية");
        put("Last 7 Days", "آخر 7 أيام");
        put("Top Songs", "أكتر أغاني");
        put("Top Artists", "أكتر فنانين");
        put("Top Albums", "أكتر ألبومات");
        put("No listening yet in this period.\n"
                        + "Play a song and your Replay starts here.",
                "لسه مفيش استماع في الفترة دي.\n"
                        + "شغّل أغنية وإحصائياتك هتبدأ من هنا.");
        put("Listening time starts counting from v0.9.0. "
                        + "Play counts include your earlier listening. "
                        + "Everything stays on this phone.",
                "وقت الاستماع بيتحسب من v0.9.0. "
                        + "مرات التشغيل شاملة استماعك اللي قبل كده. "
                        + "وكل حاجة بتفضل على موبايلك.");
        put("Reset listening stats", "تصفير إحصائيات الاستماع");
        put("Reset stats", "تصفير الإحصائيات");
        put("Play counts, listening time and Recently Played "
                        + "will be cleared. Your songs, favorites and "
                        + "playlists stay.",
                "مرات التشغيل ووقت الاستماع و«شُغّلت حديثًا» "
                        + "هيتمسحوا. أغانيك والمفضلة وقوائم التشغيل "
                        + "هتفضل زي ما هي.");
        put("Listening stats reset", "اتصفّرت إحصائيات الاستماع");
        put("Songs, artists, albums", "أغانٍ، فنانون، ألبومات");
        put("Nothing found.\nTry a song, artist or album name.",
                "لم يُعثر على شيء.\nجرّب اسم أغنية أو فنان أو ألبوم.");
        // ---- advanced search & pins (v0.13.0)
        put("All", "الكل");
        put("Pinned", "المثبّتة");
        put("Pin to Library", "ثبّت في المكتبة");
        put("Unpin from Library", "إلغاء التثبيت");
        put("No pinned songs yet.\nLong-press any song and tap Pin to Library.",
                "لسه مفيش أغاني مثبّتة.\nاضغط مطولًا على أي أغنية واختار «ثبّت في المكتبة».");
        put("Any BPM", "أي BPM");
        put("Any key", "أي مقام");
        put("Minor keys", "مقامات مينور");
        put("Major keys", "مقامات ماجور");
        put("Pick a key…", "اختر مقامًا…");
        put("Pick a key", "اختر مقامًا");
        // ---- manual reorder & in-list search (v0.17.0)
        put("Reorder", "إعادة ترتيب");
        put("Search in playlist", "ابحث في القائمة");
        put("Search pinned songs", "ابحث في المثبّتة");
        put("Move up", "حرّك لفوق");
        put("Move down", "حرّك لتحت");
        put("Your order. Tap the arrows to move songs — "
                        + "every move is saved automatically.",
                "ترتيبك انت. دوس الأسهم عشان تحرّك الأغاني — "
                        + "كل حركة بتتحفظ لوحدها.");
        // ---- pinned collections & playlist order (v0.20.0)
        put("Song", "أغنية");
        put("Playlist", "قائمة تشغيل");
        put("Album", "ألبوم");
        put("Artist", "فنان");
        put("Pin Playlist", "ثبّت القائمة");
        put("Unpin Playlist", "إلغاء تثبيت القائمة");
        put("Pin Album", "ثبّت الألبوم");
        put("Unpin Album", "إلغاء تثبيت الألبوم");
        put("Pin Artist", "ثبّت الفنان");
        put("Unpin Artist", "إلغاء تثبيت الفنان");
        put("Search pinned", "ابحث في المثبّتة");
        put("Search playlists", "ابحث في قوائم التشغيل");
        put("Nothing pinned yet.\n"
                        + "Pin songs, playlists, albums and artists and "
                        + "they will live here.",
                "لسه مفيش حاجة مثبّتة.\n"
                        + "ثبّت أغاني وقوائم وألبومات وفنانين "
                        + "وهتلاقيهم هنا.");
        put("No pinned items match your search.",
                "مفيش عناصر مثبّتة مطابقة لبحثك.");
        put("No playlists match your search.",
                "مفيش قوائم مطابقة لبحثك.");
        put("No songs here yet", "مفيش أغاني هنا لسه");
        put("Your order. Tap the arrows to move pinned items — "
                        + "every move is saved automatically.",
                "ترتيبك انت. دوس الأسهم عشان تحرّك العناصر "
                        + "المثبّتة — كل حركة بتتحفظ لوحدها.");
        put("Your order. Tap the arrows to move playlists — "
                        + "every move is saved automatically.",
                "ترتيبك انت. دوس الأسهم عشان تحرّك قوائم "
                        + "التشغيل — كل حركة بتتحفظ لوحدها.");
        // ---- playlist folders (v0.21.0)
        put("Folders", "المجلدات");
        put("Folder", "مجلد");
        put("New Folder", "مجلد جديد");
        put("New Folder…", "مجلد جديد…");
        put("Folder name", "اسم المجلد");
        put("Rename", "إعادة تسمية");
        put("Rename Folder", "إعادة تسمية المجلد");
        put("Delete Folder", "حذف المجلد");
        put("Folder renamed", "اتغيّر اسم المجلد");
        // ---- playlist rename + folder reorder (v0.22.0)
        put("Rename Playlist", "إعادة تسمية قائمة التشغيل");
        put("Playlist renamed", "اتغيّر اسم قائمة التشغيل");
        put("Your order. Tap the arrows to move folders and playlists "
                        + "— every move is saved automatically.",
                "ترتيبك انت. دوس الأسهم عشان تحرّك المجلدات وقوائم "
                        + "التشغيل — كل حركة بتتحفظ لوحدها.");
        put("Folder deleted", "اتحذف المجلد");
        put("Pin Folder", "ثبّت المجلد");
        put("Unpin Folder", "إلغاء تثبيت المجلد");
        put("Move to Folder", "انقل لمجلد");
        put("Move to Folder…", "انقل لمجلد…");
        put("Remove from Folder", "اخرج من المجلد");
        put("Removed from folder", "خرجت من المجلد");
        put("Add Playlists", "ضيف قوائم");
        put("Add Playlists…", "ضيف قوائم…");
        put("Search folders and playlists", "ابحث في المجلدات والقوائم");
        put("Search in folder", "ابحث في المجلد");
        put("A folder with that name already exists",
                "في مجلد بالاسم ده أصلًا");
        put("This folder is empty", "المجلد ده فاضي");
        put("No folders yet. Create one to group playlists together.",
                "لسه مفيش مجلدات. اعمل مجلد عشان تجمّع قوائمك مع بعض.");
        put("Every playlist is already in this folder.",
                "كل القوائم موجودة في المجلد ده أصلًا.");
        put("No folders or playlists match your search.",
                "مفيش مجلدات أو قوائم مطابقة لبحثك.");
        put("No playlists in this folder match your search.",
                "مفيش قوائم في المجلد ده مطابقة لبحثك.");
        put("This folder is empty.\n"
                        + "Tap Add Playlists, or long-press a playlist and "
                        + "choose Move to Folder.",
                "المجلد ده فاضي.\n"
                        + "دوس «ضيف قوائم»، أو اضغط مطولًا على قائمة "
                        + "واختار «انقل لمجلد».");
        put("This folder is gone.\n"
                        + "It may have been renamed or deleted.",
                "المجلد ده مش موجود.\n"
                        + "ممكن يكون اتغيّر اسمه أو اتحذف.");
        put("Nothing pinned yet.\n"
                        + "Pin songs, playlists, folders, albums and artists and "
                        + "they will live here.",
                "لسه مفيش حاجة مثبّتة.\n"
                        + "ثبّت أغاني وقوائم ومجلدات وألبومات وفنانين "
                        + "وهتلاقيهم هنا.");
        // ---- Android Auto / Wear (v0.14.0)
        put("Android Auto & Wear", "Android Auto والساعة");
        put("Your library on the car screen and watch",
                "مكتبتك على شاشة العربية والساعة");
        put("Ready", "جاهز");
        put("Connect your phone to the car (USB or wireless) and open "
                        + "Android Auto: RuvaMusic appears with Your Daily "
                        + "Mix, Favorites, Pinned, playlists and all your "
                        + "songs. Pick a song and it plays through the same "
                        + "Automix engine. Ask Google to play a song in "
                        + "RuvaMusic, or tap the heart on the car screen to "
                        + "favorite it. On a Wear OS watch, RuvaMusic shows "
                        + "up in the media controls while it plays.",
                "وصّل موبايلك بالعربية (كابل أو وايرلس) وافتح Android "
                        + "Auto: هتلاقي RuvaMusic بميكسك اليومي والمفضلة "
                        + "والمثبّتة وقوائمك وكل أغانيك. اختار أغنية وهتشتغل "
                        + "بنفس محرك Automix. اطلب من Google يشغّل أغنية في "
                        + "RuvaMusic، أو دوس القلب على شاشة العربية عشان "
                        + "تضيفها للمفضلة. وعلى ساعة Wear OS هيظهر RuvaMusic "
                        + "في أزرار التحكم وهي شغالة.");
        put("No analyzed songs yet.\nOpen Mix and tap Auto to analyze BPM and key.",
                "لسه مفيش أغاني محللة.\nافتح الميكس واضغط Auto لتحليل BPM والمقام.");
        put("Best match", "الأقرب");
        put("Newest", "الأحدث");
        put("Most played", "الأكثر تشغيلًا");
        put("Clear filters", "مسح الفلاتر");
        put("No songs match these filters.\nTry widening the BPM or key filter.",
                "مفيش أغاني مطابقة للفلاتر دي.\nجرّب توسّع فلتر BPM أو المقام.");

        // ---- Mixed Playlist (v0.15.0)
        put("Mixed Playlist", "قائمة ميكس");
        put("BPM, key and a transition between every two songs. "
                        + "Tap a transition to design it.",
                "BPM والمقام ودخلة بين كل أغنيتين. دوس على أي دخلة "
                        + "عشان تصمّمها.");
        put("Avg BPM", "متوسط BPM");
        put("Avg match", "متوسط التوافق");
        put("Smart Reorder", "الترتيب الذكي");
        put("Apply order", "طبّق الترتيب");
        put("Analyze", "حلّل");
        put("Analyzing in background…", "بيتحلل في الخلفية…");
        put("Analysis runs in the background. You can play now.",
                "التحليل شغال في الخلفية. تقدر تشغّل دلوقتي.");
        put("Analyzing in background · you can play now",
                "بيتحلل في الخلفية · تقدر تشغّل دلوقتي");
        put("All songs analyzed", "كل الأغاني محللة");
        put("Add at least 3 songs to reorder",
                "زوّد 3 أغاني على الأقل عشان الترتيب الذكي");
        put("Smart Reorder is unavailable right now",
                "الترتيب الذكي مش متاح دلوقتي");
        put("This order already mixes best",
                "الترتيب ده هو الأفضل للدخلات أصلًا");
        put("Playlist reordered · Undo is available",
                "اترتّبت القائمة · التراجع متاح");
        put("Playlist order restored", "رجع ترتيب القائمة");
        put("Edit transition", "عدّل الدخلة");
        put("Preview transition", "معاينة الدخلة");
        put("Remove saved transition", "شيل الدخلة المحفوظة");
        put("Saved transition removed", "اتشالت الدخلة المحفوظة");
        put("Design transition · not analyzed yet",
                "صمّم الدخلة · لسه مش محللة");
        put("Design transition · analyzing in background",
                "صمّم الدخلة · بيتحلل في الخلفية");
        put("Tap a transition to edit it. Long-press it to preview "
                        + "or remove a saved edit.",
                "دوس على أي دخلة عشان تعدّلها. دوس مطولًا عليها "
                        + "للمعاينة أو شيل دخلة محفوظة.");
        put("This playlist is empty.\nAdd songs with the … button on "
                        + "any song, then mix them here.",
                "قائمة التشغيل دي فاضية.\nزوّد أغاني بزر … على أي "
                        + "أغنية، وبعدين اعملها ميكس هنا.");
        put("Add at least one more song.\nA mixed playlist needs two "
                        + "songs for its first transition.",
                "زوّد أغنية كمان على الأقل.\nقائمة الميكس محتاجة "
                        + "أغنيتين عشان أول دخلة.");

        // ---- permission onboarding
        put("Your music, automatically", "موسيقاك تلقائيًا");
        put("Allow access", "السماح بالوصول");
        put("Not now", "ليس الآن");
        put("RuvaMusic can find the songs already on this phone "
                        + "and add them to your library. "
                        + "Nothing leaves your device.",
                "يستطيع RuvaMusic العثور على الأغاني الموجودة على هذا "
                        + "الهاتف وإضافتها إلى مكتبتك. لا شيء يغادر جهازك.");

        // ---- welcome & name
        put("Welcome to RuvaMusic", "أهلًا بيك في RuvaMusic");
        put("What should we call you?", "نناديك بإيه؟");
        put("Your name", "اسمك");
        put("Continue", "متابعة");
        put("Skip", "تخطي");
        put("Name", "الاسم");
        put("Display name", "اسم العرض");
        put("Shown in your greeting", "يظهر في تحيتك");
        put("Save name", "حفظ الاسم");
        put("Name saved", "اتحفظ الاسم");
        put("Pick two songs", "اختر أغنيتين");
        put("My mixes", "دخلاتي المحفوظة");
        put("Play mix", "تشغيل الميكس");
        put("Save mix", "حفظ الميكس");
        put("Delete mix", "حذف الميكس");
        put("Mix saved", "اتحفظ الميكس");
        put("Mix deleted", "اتحذف الميكس");
        put("Choose the first song", "اختر الأغنية الأولى");
        put("Choose the second song", "اختر الأغنية الثانية");
        put("First song (outgoing)", "الأغنية الأولى (الخارجة)");
        put("Second song (incoming)", "الأغنية الثانية (الداخلة)");
        put("Part to take", "الجزء المأخوذ");
        put("Preview part", "معاينة الجزء");
        put("Analyzing both songs…", "جارٍ تحليل الأغنيتين…");
        put("No saved mixes yet. Pick two songs and design your first transition.",
                "لسه مفيش دخلات محفوظة. اختر أغنيتين وصمّم أول دخلة.");
        put("This song is no longer in your library.",
                "الأغنية دي مش موجودة في مكتبتك دلوقتي.");
        put("Language", "اللغة");
        put("System", "النظام");
        put("Arabic", "العربية");
        put("Custom", "مخصص");
        put("Volume", "الصوت");
        put("Effect", "المؤثر");
        put("From", "من");
        put("To", "إلى");

        put("Presets", "إعدادات جاهزة");
        // Preset guidance lines under the editor chips (v0.19.0);
        // preset names stay in English, as DJs say them.
        put("Auto picks the transition for this pair: Blend "
                        + "for calm matches, Bass Swap for energetic "
                        + "ones, Echo Out when they clash.",
                "يختار Auto الدخلة المناسبة للزوج ده: Blend للأغاني "
                        + "الهادية المتوافقة، وBass Swap للطاقة العالية، "
                        + "وEcho Out لما يتصادموا.");
        put("Fade: a clean equal-power crossfade. "
                        + "The safe choice for any pair.",
                "Fade: كروس فيد نضيف ومتوازن. الاختيار الآمن لأي زوج أغاني.");
        put("Rise: the next song takes over early under a "
                        + "swelling effect. Best when the energy is building.",
                "Rise: الأغنية الجاية تسيطر بدري تحت مؤثر بيعلا. "
                        + "أحسن لما الطاقة بتتصاعد.");
        put("Bass Swap: the low end changes hands halfway, "
                        + "so the bass never doubles. Best for two "
                        + "confident, energetic songs.",
                "Bass Swap: الباس يتبادل في النص عشان ما يتضاعفش. "
                        + "أحسن لأغنيتين واثقين وطاقتهم عالية.");
        put("Echo Out: the first song dissolves into an echo "
                        + "tail. Best when the pair clashes or the mood changes.",
                "Echo Out: الأغنية الأولى تذوب في ذيل صدى. أحسن لما "
                        + "الزوج يتصادم أو المزاج يتغير.");
        put("Custom: your own hand-drawn volume, EQ and "
                        + "effect curves.",
                "مخصص: منحنيات الصوت والإيكولايزر والمؤثر اللي رسمتها بإيدك.");
        put("Blend: a long, gentle harmonic blend with the "
                        + "bass trading places slowly. Best for calm "
                        + "songs that match well.",
                "Blend: اندماج هارموني طويل وهادي والباس يتبادل ببطء. "
                        + "أحسن للأغاني الهادية المتوافقة كويس.");
        put("Filter Sweep: the first song thins out like a "
                        + "DJ filter while the next opens up late. Best "
                        + "for a smooth, club-style handover.",
                "Filter Sweep: الأغنية الأولى ترفّع زي فلتر الدي جي "
                        + "والتانية تفتح متأخر. أحسن لتسليم ناعم بروح النوادي.");
        put("Drop Cut: the first song plays to the last "
                        + "moment, then the next drops in at full power. "
                        + "Best for a sudden energy jump.",
                "Drop Cut: الأغنية الأولى تكمل لآخر لحظة وبعدين "
                        + "التانية تنزل بقوتها الكاملة. أحسن لقفزة طاقة مفاجئة.");
        put("Nothing found.", "مش لاقي حاجة.");
        put("Drag the points on the board to shape the curve.",
                "اسحب النقاط على اللوحة عشان تشكّل المنحنى.");

        // ---- mix & automix
        put("Automix", "الميكس التلقائي");
        put("Automix analyzes BPM and key on this phone, "
                        + "then mixes each song into the next like a DJ set.",
                "يحلّل الميكس التلقائي BPM والمقام على هذا الهاتف، ثم "
                        + "يمزج كل أغنية في التالية كأنها حفلة DJ.");
        put("DJ transitions between analyzed songs",
                "دخلات DJ بين الأغاني المحللة");
        put("DJ transitions · BPM & key analysis",
                "دخلات DJ · تحليل BPM والمقام");
        put("Smart order", "الترتيب الذكي");
        put("Undo", "تراجع");
        put("Stop", "إيقاف");
        put("Fallback crossfade", "الكروس فيد الاحتياطي");
        put("Used when a song is not analyzed yet, or Automix is off.",
                "يُستخدم عندما لا تكون الأغنية محللة بعد، أو عندما يكون "
                        + "الميكس التلقائي متوقفًا.");
        put("Mix duration", "مدة الميكس");
        put("Blend style", "أسلوب المزج");
        put("Smooth", "ناعم");
        put("Linear", "خطي");
        put("Sharp", "حاد");
        put("Current fades out", "الحالية تتلاشى");
        put("Next fades in", "التالية تدخل تدريجيًا");
        put("Queue is empty.", "القائمة فارغة.");
        put("Analyzed", "محلَّل");
        put("Analyzing…", "جارٍ التحليل…");
        put("Could not analyze", "تعذّر التحليل");
        put("Not analyzed", "غير محلَّل");
        put("Tap to design this transition", "اضغط لتصميم هذه الدخلة");
        put("Analyze to unlock transition", "حلّل لفتح الدخلة");
        put("Edited", "معدَّلة");
        put("Automix off", "الميكس التلقائي متوقف");
        put("Automix mixing…", "الميكس التلقائي يمزج الآن…");
        put("Automix is on, but nothing is queued next.",
                "الميكس التلقائي يعمل، لكن لا شيء في القائمة بعده.");
        put("Automix is off. Songs switch instantly at the end.",
                "الميكس التلقائي متوقف. تتبدّل الأغاني فورًا عند النهاية.");
        put("Shuffle is on, so the next song is a surprise: "
                        + "Automix cannot plan ahead and the fallback "
                        + "crossfade handles the switch.",
                "التشغيل العشوائي يعمل، لذا الأغنية التالية مفاجأة: لا "
                        + "يستطيع الميكس التلقائي التخطيط مسبقًا، ويتولى "
                        + "الكروس فيد الاحتياطي التبديل.");
        put("Tap Auto to analyze your library.",
                "اضغط Auto لتحليل مكتبتك.");
        put("Analyzing BPM & key…", "جارٍ تحليل BPM والمقام…");
        put("BPM & key not analyzed yet · open Mix",
                "لم يُحلَّل BPM والمقام بعد · افتح الميكس");
        put("major", "ماجور");
        put("minor", "مينور");
        put("Tempo", "الإيقاع");
        put("bars", "بارات");

        // ---- transition editor
        put("Transition", "الدخلة");
        put("Style", "الأسلوب");
        put("Length", "الطول");
        put("Exit point", "نقطة الخروج");
        put("Entry point", "نقطة الدخول");
        put("Exit", "الخروج");
        put("Entry", "الدخول");
        put("OUT", "خروج");
        put("IN", "دخول");
        put("Volume curve", "منحنى الصوت");
        put("EQ curve", "منحنى الإيكولايزر");
        put("Effect curve", "منحنى المؤثر");
        put("No plan for this pair yet. "
                        + "Save an edit to force this transition.",
                "لا خطة لهذا الزوج بعد. احفظ تعديلًا لفرض هذه الدخلة.");
        put("Save", "حفظ");
        put("Preview", "معاينة");
        put("Play / Pause", "تشغيل / إيقاف مؤقت");
        put("Reset to Auto", "إعادة إلى Auto");

        // ---- settings
        put("Sound", "الصوت");
        put("Appearance", "المظهر");
        put("General", "عام");
        put("Find songs added to this phone",
                "العثور على الأغاني المضافة إلى هذا الهاتف");
        put("Show short tracks", "إظهار المقاطع القصيرة");
        put("Include ringtones and clips under 20 seconds",
                "يشمل النغمات والمقاطع أقل من 20 ثانية");
        put("Audio permission", "إذن الصوت");
        put("RuvaMusic can see songs on this phone",
                "يستطيع RuvaMusic رؤية أغاني هذا الهاتف");
        put("Needed to find songs on this phone",
                "مطلوب للعثور على أغاني هذا الهاتف");
        put("Granted", "ممنوح");
        put("Not granted", "غير ممنوح");
        put("Audio access is already granted", "إذن الصوت ممنوح بالفعل");
        put("Glass transparency", "شفافية الزجاج");
        put("Sleep Timer", "مؤقّت النوم");
        put("Stop playback automatically", "إيقاف التشغيل تلقائيًا");
        put("Off", "إيقاف");
        put("End of track", "نهاية المقطع");
        put("Music will stop at the end of this track",
                "ستتوقف الموسيقى عند نهاية هذا المقطع");
        put("Clear artwork cache", "مسح ذاكرة الأغلفة المؤقتة");
        put("Covers reload as you browse", "تُعاد تحميل الأغلفة أثناء التصفح");
        put("Artwork cache cleared", "تم مسح ذاكرة الأغلفة المؤقتة");
        put("Diagnostics", "التشخيص");
        put("Playback diagnostics", "تشخيص التشغيل");
        put("Last playback events (for bug reports)",
                "آخر أحداث التشغيل (لتقارير الأخطاء)");
        put("If a song stops by itself, screenshot this and send it.",
                "إذا توقفت أغنية من تلقاء نفسها، التقط صورة للشاشة وأرسلها.");
        put("No playback events yet.\n"
                        + "Play a song, then come back here.",
                "لا أحداث تشغيل بعد.\nشغّل أغنية ثم عد إلى هنا.");
        put("About", "حول");
        put("Rust core music player", "مشغّل موسيقى بقلب Rust");
        put("A music player with glass surfaces "
                        + "and Automix DJ transitions. BPM, key and "
                        + "transition planning run in a Rust core, "
                        + "analyzed on this phone; your music never "
                        + "leaves the device.",
                "مشغّل موسيقى بأسطح زجاجية ودخلات DJ بالميكس التلقائي. "
                        + "يعمل تحليل BPM والمقام وتخطيط الدخلات في قلب "
                        + "Rust على هذا الهاتف؛ وموسيقاك لا تغادر الجهاز أبدًا.");

        // ---- audio effects
        put("Audio Effects", "المؤثرات الصوتية");
        put("Equalizer, bass, reverb, speed & pitch",
                "الإيكولايزر والباس والصدى والسرعة ودرجة الصوت");
        put("Done", "تم");
        put("Equalizer", "الإيكولايزر");
        put("EQ", "الإيكولايزر");
        put("Enhance", "التحسين");
        put("Bass Boost", "تعزيز الباس");
        put("Spatial", "الصوت المكاني");
        put("Virtualizer", "المحيطي");
        put("Loudness", "جهارة الصوت");
        put("Loudness Gain", "رفع جهارة الصوت");
        put("Reverb", "الصدى");
        put("Small Room", "غرفة صغيرة");
        put("Medium Room", "غرفة متوسطة");
        put("Large Room", "غرفة كبيرة");
        put("Medium Hall", "قاعة متوسطة");
        put("Large Hall", "قاعة كبيرة");
        put("Plate", "صدى لوحي");
        put("Cathedral", "كاتدرائية");
        put("Crossfade", "الكروس فيد");
        put("Songs blend into each other for this long. "
                        + "Blend style lives in the Mix tab.",
                "تمتزج الأغاني في بعضها لهذه المدة. "
                        + "أسلوب المزج موجود في تبويب الميكس.");
        put("Speed & Pitch", "السرعة ودرجة الصوت");
        put("Speed", "السرعة");
        put("Pitch", "درجة الصوت");
        put("Reset speed & pitch", "إعادة ضبط السرعة ودرجة الصوت");
        put("Not available on this device", "غير متاح على هذا الجهاز");
        // EQ preset names (Bass Boost above doubles as a preset).
        put("Flat", "مسطح");
        put("Treble", "التريبل");
        put("Vocal", "الغناء");
        put("Rock", "روك");
        put("Pop", "بوب");
        put("Jazz", "جاز");
        put("Classical", "كلاسيكي");
        put("Electronic", "إلكتروني");

        // ---- canonical English for the Arabic strings already in code.
        // The Arabic value is the form shown in Arabic mode: the friendly
        // Egyptian toasts mostly keep their voice, buttons get cleaner.
        put("Try the transition now", "جرّب الدخلة الآن");
        put("Preview transition", "معاينة الدخلة");
        put("Save transition", "حفظ الدخلة");
        put("Transition saved", "اتحفظت الدخلة دي");
        put("Transition reset to Auto", "رجعت الدخلة لـ Auto");
        put("Couldn't preview this transition", "مش قادر أعاين الدخلة دي");
        put("Couldn't play this file", "مش قادر أشغّل الملف ده");
        put("Analyzing both tracks…", "بيتحلل التراكين…");
        put("Analyzing both tracks first…", "بيتحلل التراكين الأول…");
        put("There's no next song in the queue",
                "مفيش أغنية جاية في القائمة");
        put("All tracks are analyzed and ready",
                "كل التراكات محللة وجاهزة");
        put("The current order is already the best",
                "الترتيب الحالي هو الأفضل أصلًا");
        put("Turn off Shuffle first so the order sticks",
                "اقفل Shuffle الأول عشان الترتيب يثبت");
        put("Analyze at least two tracks first with Auto",
                "حلّل تراكين على الأقل الأول بـ Auto");
        put("Not enough upcoming tracks to reorder",
                "مفيش تراكات جاية كفاية للترتيب");
        put("Couldn't reorder right now", "مش قادر أرتّب دلوقتي");
        put("Previous order restored", "رجع الترتيب اللي قبله");
        put("No tracks yet", "مفيش تراكات لسه");

        // ---- more v0.5.0 strings (the rest are with welcome & name)
        put("First song", "الأغنية الأولى");
        put("Second song", "الأغنية الثانية");
        put("Outgoing", "الخارجة");
        put("Incoming", "الداخلة");
        put("English", "English");
        put("Mix name", "اسم الميكس");
        put("No mixes yet.", "لا دخلات محفوظة بعد.");

        // ---- Arabic source strings → canonical English
        alias("جرّب الدخلة دلوقتي", "Try the transition now");
        alias("معاينة الدخلة", "Preview transition");
        alias("حفظ الدخلة", "Save transition");
        alias("اتحفظت الدخلة دي", "Transition saved");
        alias("رجعت الدخلة لـ Auto", "Transition reset to Auto");
        alias("مش قادر أعاين الدخلة دي", "Couldn't preview this transition");
        alias("مش قادر أشغّل الملف ده", "Couldn't play this file");
        alias("بيتحلل التراكين…", "Analyzing both tracks…");
        alias("بيتحلل التراكين الأول…", "Analyzing both tracks first…");
        alias("مفيش أغنية جاية في القائمة",
                "There's no next song in the queue");
        alias("كل التراكات محللة وجاهزة",
                "All tracks are analyzed and ready");
        alias("الترتيب الحالي هو الأفضل أصلًا",
                "The current order is already the best");
        alias("اقفل Shuffle الأول عشان الترتيب يثبت",
                "Turn off Shuffle first so the order sticks");
        alias("حلّل تراكين على الأقل الأول بـ Auto",
                "Analyze at least two tracks first with Auto");
        alias("مفيش تراكات جاية كفاية للترتيب",
                "Not enough upcoming tracks to reorder");
        alias("مش قادر أرتّب دلوقتي", "Couldn't reorder right now");
        alias("رجع الترتيب اللي قبله", "Previous order restored");
        alias("مفيش تراكات لسه", "No tracks yet");
        alias("إيقاف", "Stop");
        // The bilingual onboarding body collapses to one language.
        alias("RuvaMusic can find the songs already on this phone "
                        + "and add them to your library. "
                        + "Nothing leaves your device.\n\n"
                        + "RuvaMusic يقدر يتعرف على أغانيك الموجودة على "
                        + "الموبايل ويضيفها لمكتبتك تلقائيًا، من غير ما أي "
                        + "حاجة تطلع بره جهازك.",
                "RuvaMusic can find the songs already on this phone "
                        + "and add them to your library. "
                        + "Nothing leaves your device.");
        // Ambiguous Arabic words: pick the meaning the spec names.
        alias("الصوت", "Volume");
        alias("الإيكولايزر", "Equalizer");
        alias("يُشغَّل الآن", "Now playing");
        alias("التالي", "Next");


        // ---- v0.6.0 themes, fonts and non-blocking analysis
        put("Theme", "الثيم");
        put("Ten complete themes. The transition editor stays black.",
                "عشرة ثيمات كاملة. محرر الدخلة يفضل أسود.");
        put("Dark theme", "ثيم داكن");
        put("Light theme", "ثيم فاتح");
        put("Midnight", "منتصف الليل");
        put("Ocean", "المحيط");
        put("Sunset", "الغروب");
        put("Forest", "الغابة");
        put("Violet", "البنفسجي");
        put("Gold", "الذهبي");
        put("Crimson", "القرمزي");
        put("Arctic", "القطبي");
        put("Sand", "الرمال");
        put("Mono", "أحادي");
        put("Font", "الخط");
        put("System fonts with live preview. Arabic stays readable.",
                "خطوط النظام مع معاينة حية. العربي يفضل مقروء.");
        put("Default", "الافتراضي");
        put("Light", "خفيف");
        put("Medium", "متوسط");
        put("Condensed", "مكثف");
        put("Serif", "سيريف");
        put("Monospace", "أحادي المسافة");
        put("Casual", "كاجوال");
        put("Cursive", "يدوي");
        put("Rounded", "مستدير");
        put("Font size", "حجم الخط");
        put("Small", "صغير");
        put("Large", "كبير");
        put("Playing now · analysis continues in background",
                "بيشتغل دلوقتي · التحليل مكمل في الخلفية");
        put("Ready to play · analysis continues in background",
                "جاهز للتشغيل · التحليل مكمل في الخلفية");
        put("Analysis ready", "التحليل جاهز");
        put("Quick analysis", "تحليل سريع");
        put("Quick analysis · refining", "تحليل سريع · بيتدقق");
        put("Design transition", "صمّم الدخلة");
        put("Design transition · analyzing in background",
                "صمّم الدخلة · التحليل في الخلفية");
        put("Stop", "إيقاف");

        // ---- lyrics (v0.8.0)
        put("Lyrics", "الكلمات");

        // ---- Now Playing / mini-player style + accessibility (v0.23.0)
        put("Close player", "اقفل المشغّل");
        put("Shuffle off", "العشوائي واقف");
        put("Repeat", "تكرار");
        put("Repeat one", "تكرار أغنية واحدة");
        put("Repeat off", "التكرار واقف");
        put("Audio effects", "مؤثرات الصوت");

        // ---- Wider accessibility + loading skeletons (v0.24.0)
        put("Selected", "مختار");
        put("Not selected", "مش مختار");
        put("Back", "رجوع");
        put("Back to", "رجوع لـ");
        put("Close", "اقفل");
        put("More options", "خيارات أكتر");
        put("Favorite", "مفضلة");
        put("Song", "أغنية");
        put("On", "شغال");
        put("Off", "واقف");
        put("Scanning your library", "جارٍ فحص مكتبتك");
        put("Your songs appear as they are found. "
                        + "You can keep listening.",
                "أغانيك هتظهر أول ما تتوجد. تقدر تكمّل استماع.");
        put("Analyzing your songs", "جارٍ تحليل أغانيك");
        put("BPM and key are detected on this phone. "
                        + "You can play now.",
                "الـ BPM والمقام بيتحسبوا على الموبايل ده. "
                        + "تقدر تشغّل دلوقتي.");
        put("Add .lrc", "إضافة .lrc");
        put("Replace", "استبدال");
        put("Loading…", "جارٍ التحميل…");
        put("Loading lyrics…", "جارٍ تحميل الكلمات…");
        put("No lyrics yet", "لا كلمات بعد");
        put("Import a .lrc file for this song and the words "
                        + "will light up in time with the music. "
                        + "Lyrics inside the file work too.",
                "استورد ملف .lrc للأغنية دي والكلمات هتنوّر مع "
                        + "الموسيقى في وقتها. والكلمات المدمجة في "
                        + "الملف نفسه بتشتغل كمان.");
        put("Import .lrc file", "استيراد ملف .lrc");
        put("Play a song first, then add its lyrics",
                "شغّل أغنية الأول وبعدين ضيف كلماتها");
        put("Adding lyrics…", "جارٍ إضافة الكلمات…");
        put("Lyrics added", "اتضافت الكلمات");
        put("Couldn't read lyrics from that file",
                "معرفتش أقرأ كلمات من الملف ده");
        put("Imported .lrc · Synced", ".lrc مستورد · متزامنة");
        put("Imported .lrc · Not synced", ".lrc مستورد · غير متزامنة");
        put("Sidecar .lrc · Synced", ".lrc بجانب الملف · متزامنة");
        put("Sidecar .lrc · Not synced", ".lrc بجانب الملف · غير متزامنة");
        put("From file tags · Synced", "من وسوم الملف · متزامنة");
        put("From file tags · Not synced", "من وسوم الملف · غير متزامنة");
        put("Demo lyrics · Synced", "كلمات تجريبية · متزامنة");
        put("Demo lyrics · Not synced", "كلمات تجريبية · غير متزامنة");
        put("Lyrics · Synced", "الكلمات · متزامنة");
        put("Lyrics · Not synced", "الكلمات · غير متزامنة");

        // ---- get lyrics online (v0.10.0)
        put("Get lyrics", "هات الكلمات");
        put("Searching…", "بيبحث…");
        put("Searching lyrics…", "بيبحث عن الكلمات…");
        put("Tap Get lyrics to fetch them online, or import "
                        + "a .lrc file and the words will light up "
                        + "in time with the music.",
                "دوس هات الكلمات عشان يجيبها من النت، أو استورد "
                        + "ملف .lrc والكلمات هتنوّر مع الموسيقى "
                        + "في وقتها.");
        put("Search lyrics on web", "ابحث عن الكلمات على الويب");
        put("Lyrics found and saved", "لقى الكلمات وحفظها");
        put("No lyrics found online", "ما لقاش كلمات على النت");
        put("No lyrics found online. Try a web search or import a .lrc.",
                "ما لقاش كلمات على النت. جرّب البحث على الويب أو استورد .lrc.");
        put("No internet connection", "مفيش اتصال بالنت");
        put("No internet connection. "
                        + "Check your connection and try again.",
                "مفيش اتصال بالنت. اتأكد من الاتصال وجرّب تاني.");
        put("This track looks instrumental.",
                "شكل التراك ده موسيقى بس من غير كلمات.");
        put("Couldn't fetch lyrics right now",
                "معرفش يجيب الكلمات دلوقتي");
        put("Couldn't fetch lyrics right now. Try again later.",
                "معرفش يجيب الكلمات دلوقتي. جرّب بعد شوية.");
        put("Couldn't open the browser", "معرفش يفتح المتصفح");
        put("From LRCLIB · Synced", "من LRCLIB · متزامنة");
        put("From LRCLIB · Not synced", "من LRCLIB · غير متزامنة");

        // ---- wake-up alarm (v0.16.0)
        put("Wake-up alarm", "منبّه الاستيقاظ");
        put("Wake up to your music", "اصحى على موسيقاك");
        put("Wake up", "اصحى");
        put("Wake up to", "اصحى على");
        put("Next alarm", "المنبّه الجاي");
        put("Alarm is off", "المنبّه مقفول");
        put("Today", "النهارده");
        put("Tomorrow", "بكره");
        put("in", "بعد");
        put("AM", "ص");
        put("PM", "م");
        put("Hour", "الساعة");
        put("Minute", "الدقائق");
        put("Minutes move in 5-minute steps",
                "الدقائق بتتحرك 5 دقائق في كل دوسة");
        put("Alarm on", "المنبّه شغال");
        put("Repeat daily", "يتكرر كل يوم");
        put("Same time every day", "نفس المعاد كل يوم");
        put("Gentle fade-in", "صوت بيعلا بهدوء");
        put("Volume rises slowly over 45 seconds",
                "الصوت بيعلا ببطء خلال 45 ثانية");
        put("Vibrate", "اهتزاز");
        put("Buzz with the music", "يهتز مع الموسيقى");
        put("A song", "أغنية");
        put("Choose a song", "اختار أغنية");
        put("Tap to pick from your library",
                "دوس عشان تختار من مكتبتك");
        put("Change", "غيّر");
        put("Use current song", "استخدم الأغنية الحالية");
        put("Set as wake-up song", "خليها أغنية الاستيقاظ");
        put("Wake-up song set", "اتظبطت أغنية الاستيقاظ");
        put("Plays from your library on this phone. "
                        + "Automix blends the songs that follow.",
                "بيشغّل من مكتبتك على الموبايل ده. "
                        + "وAutomix بيمزج الأغاني اللي بعدها.");
        put("Test alarm now", "جرّب المنبّه دلوقتي");
        put("Alarm test started", "بدأت تجربة المنبّه");
        put("Snooze 5 min", "أجّل 5 دقائق");
        put("Snooze 10 min", "أجّل 10 دقائق");
        put("Keep playing", "كمّل تشغيل");
        put("Stop alarm", "وقّف المنبّه");
        put("Search songs", "ابحث في الأغاني");
        put("No songs match.\nTry another name.",
                "مفيش أغاني مطابقة.\nجرّب اسم تاني.");
        put("The alarm uses Android's alarm-clock scheduling, so "
                        + "it rings on time even with the screen off "
                        + "and after a restart. If the music volume is "
                        + "very low, RuvaMusic raises it for the alarm "
                        + "and puts it back after.",
                "المنبّه بيستخدم جدولة منبّه أندرويد نفسه، فبيرن "
                        + "في معاده حتى والشاشة مقفولة وبعد إعادة "
                        + "التشغيل. ولو صوت الموسيقى واطي قوي، "
                        + "RuvaMusic بيعليه للمنبّه ويرجّعه بعدها.");

        // ---- automatic reverse dictionary (unambiguous entries only)
        Set<String> ambiguous = new HashSet<>();
        for (Map.Entry<String, String> e : AR.entrySet()) {
            String english = e.getKey();
            String arabicText = e.getValue();
            if (english.equals(arabicText)) {
                continue;
            }
            String existing = REVERSE.get(arabicText);
            if (existing == null && !ambiguous.contains(arabicText)) {
                REVERSE.put(arabicText, english);
            } else if (!english.equals(existing)) {
                REVERSE.remove(arabicText);
                ambiguous.add(arabicText);
            }
        }
    }
}
