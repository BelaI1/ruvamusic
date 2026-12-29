package com.belal.rustmusic;

import android.Manifest;
import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.animation.DecelerateInterpolator;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * RuvaMusic v0.28.1 shell. Design system: 20dp side margins, 4/8/12/16/24
 * spacing grid, 20dp card radius, 64dp song rows, 24dp vector glyphs with
 * one stroke weight, 30/22/17/15/13 type scale, >=48dp touch targets.
 * Ten complete themes and system font choices drive every surface from
 * one palette; the transition editor alone stays pure black by explicit
 * user request. Five tabs: Listen Now, Library, Mix, Search, Settings.
 * The Mix tab is the Automix editor: on-device BPM/key analysis,
 * an Up Next list with transition badges, and a per-pair transition
 * editor (waveforms, beat grid, preset, bars, curve intensities).
 * No artwork decoding or file IO ever happens on the UI thread here:
 * covers come from engine.artworkCached() instantly and
 * engine.requestArtwork() asynchronously, SAF imports go through
 * engine.addUserTracksAsync(), and track changes only rebind visible
 * rows instead of rebuilding screens.
 */
public class MainActivity extends Activity implements PlayerEngine.Listener {
    private static final int REQUEST_PICK_AUDIO = 7;
    private static final int REQUEST_PICK_LRC = 10;
    private static final int REQUEST_NOTIFICATIONS = 8;
    private static final int REQUEST_AUDIO_PERMISSION = 9;
    private static final String PREFS = "rustmusic";
    private static final String PREF_USER_TRACKS = "user_tracks";
    private static final String PREF_ASKED_AUDIO = "asked_audio_permission";
    private static final String PREF_USER_NAME = "user_name";
    private static final String PREF_WELCOME_DONE = "welcome_done";
    private static final String PREF_THEME = "theme_index";
    private static final String PREF_FONT = "font_index";
    private static final String PREF_FONT_SIZE = "font_size_index";
    private static final String PREF_LYRICS_SHOW = "lyrics_show";

    // Palette: one theme system drives the whole app. Values are
    // loaded from preferences before any view is built; changing a
    // theme/font recreates the activity so no stale color survives.
    static int C_BG = Color.BLACK;
    static int C_SURFACE = Color.rgb(28, 28, 30);
    static int C_SURFACE_2 = Color.rgb(44, 44, 46);
    static int C_TEXT = Color.WHITE;
    static int C_SECONDARY = Color.rgb(161, 161, 166);
    static int C_TERTIARY = Color.rgb(110, 110, 115);
    static int C_ACCENT = Color.rgb(250, 45, 72);
    static int C_ON_ACCENT = Color.WHITE;
    static int C_SUCCESS = Color.rgb(48, 209, 88);
    static int C_WARNING = Color.rgb(255, 159, 10);
    static int C_GLOW = Color.rgb(250, 45, 72);
    static int C_HAIRLINE = Color.argb(28, 255, 255, 255);
    static boolean C_LIGHT_THEME;

    // The transition editor is always pure black (explicit user
    // request), even under a light app theme. Its accents follow the
    // selected theme; its text/surfaces never do.
    static final int ED_TEXT = Color.WHITE;
    static final int ED_SECONDARY = Color.rgb(174, 174, 182);
    static final int ED_TERTIARY = Color.rgb(125, 125, 135);
    static final int ED_SURFACE = Color.rgb(23, 23, 26);
    static final int ED_SURFACE_2 = Color.rgb(42, 42, 47);

    private static final class ThemeDef {
        final String name;
        final int bg, surface, surface2, text, secondary, tertiary;
        final int accent, onAccent, success, warning, glow;
        final boolean light;

        ThemeDef(String name, int bg, int surface, int surface2, int text,
                 int secondary, int tertiary, int accent, int onAccent,
                 int success, int warning, int glow, boolean light) {
            this.name = name;
            this.bg = bg;
            this.surface = surface;
            this.surface2 = surface2;
            this.text = text;
            this.secondary = secondary;
            this.tertiary = tertiary;
            this.accent = accent;
            this.onAccent = onAccent;
            this.success = success;
            this.warning = warning;
            this.glow = glow;
            this.light = light;
        }
    }

    private static int rgb(int r, int g, int b) {
        return Color.rgb(r, g, b);
    }

    private static final ThemeDef[] THEMES = {
            new ThemeDef("Midnight", rgb(0, 0, 0), rgb(28, 28, 30),
                    rgb(44, 44, 46), rgb(255, 255, 255),
                    rgb(174, 174, 182), rgb(125, 125, 135),
                    rgb(250, 45, 72), rgb(255, 255, 255),
                    rgb(48, 209, 88), rgb(255, 159, 10),
                    rgb(250, 45, 72), false),
            new ThemeDef("Ocean", rgb(3, 19, 31), rgb(11, 36, 54),
                    rgb(18, 52, 77), rgb(242, 250, 255),
                    rgb(169, 198, 216), rgb(122, 155, 175),
                    rgb(0, 180, 216), rgb(3, 32, 43),
                    rgb(46, 230, 168), rgb(255, 183, 3),
                    rgb(0, 119, 182), false),
            new ThemeDef("Sunset", rgb(24, 11, 18), rgb(43, 20, 32),
                    rgb(61, 29, 45), rgb(255, 245, 240),
                    rgb(216, 180, 174), rgb(170, 135, 132),
                    rgb(255, 122, 69), rgb(42, 18, 8),
                    rgb(123, 216, 143), rgb(255, 209, 102),
                    rgb(255, 94, 98), false),
            new ThemeDef("Forest", rgb(7, 19, 13), rgb(16, 36, 26),
                    rgb(24, 54, 38), rgb(242, 255, 247),
                    rgb(168, 195, 178), rgb(125, 155, 136),
                    rgb(53, 208, 127), rgb(6, 33, 20),
                    rgb(140, 233, 154), rgb(255, 200, 87),
                    rgb(27, 122, 74), false),
            new ThemeDef("Violet", rgb(16, 8, 31), rgb(29, 18, 51),
                    rgb(42, 27, 71), rgb(247, 242, 255),
                    rgb(189, 176, 216), rgb(145, 130, 175),
                    rgb(155, 93, 229), rgb(255, 255, 255),
                    rgb(0, 245, 212), rgb(254, 228, 64),
                    rgb(123, 44, 191), false),
            new ThemeDef("Gold", rgb(20, 16, 5), rgb(38, 28, 8),
                    rgb(56, 42, 14), rgb(255, 248, 230),
                    rgb(214, 195, 154), rgb(165, 145, 108),
                    rgb(232, 179, 61), rgb(36, 26, 4),
                    rgb(123, 216, 143), rgb(255, 138, 61),
                    rgb(184, 134, 11), false),
            new ThemeDef("Crimson", rgb(23, 5, 7), rgb(42, 11, 16),
                    rgb(61, 18, 25), rgb(255, 242, 243),
                    rgb(216, 167, 173), rgb(172, 128, 135),
                    rgb(255, 51, 85), rgb(255, 255, 255),
                    rgb(48, 209, 88), rgb(255, 179, 64),
                    rgb(190, 18, 60), false),
            new ThemeDef("Arctic", rgb(244, 247, 250), rgb(255, 255, 255),
                    rgb(231, 238, 245), rgb(16, 24, 32),
                    rgb(82, 98, 115), rgb(92, 108, 124),
                    rgb(0, 110, 220), rgb(255, 255, 255),
                    rgb(22, 138, 76), rgb(178, 94, 0),
                    rgb(150, 200, 245), true),
            new ThemeDef("Sand", rgb(250, 243, 232), rgb(255, 253, 248),
                    rgb(240, 226, 206), rgb(43, 33, 24),
                    rgb(111, 93, 75), rgb(124, 104, 82),
                    rgb(138, 62, 18), rgb(255, 247, 237),
                    rgb(46, 125, 50), rgb(154, 98, 0),
                    rgb(232, 197, 154), true),
            new ThemeDef("Mono", rgb(5, 5, 5), rgb(23, 23, 23),
                    rgb(38, 38, 38), rgb(255, 255, 255),
                    rgb(184, 184, 184), rgb(135, 135, 135),
                    rgb(255, 255, 255), rgb(0, 0, 0),
                    rgb(48, 209, 88), rgb(255, 159, 10),
                    rgb(90, 90, 90), false),
    };

    private static final String[] FONT_NAMES = {
            "Default", "Light", "Medium", "Condensed", "Serif",
            "Monospace", "Casual", "Cursive", "Rounded"
    };
    private static final String[] FONT_FAMILIES = {
            "sans-serif", "sans-serif-light", "sans-serif-medium",
            "sans-serif-condensed", "serif", "monospace", "casual",
            "cursive", "sans-serif-rounded"
    };
    private static final float[] FONT_SCALES = {0.92f, 1f, 1.12f};

    private int themeIndex;
    private int fontIndex;
    private int fontSizeIndex = 1;
    private boolean appearanceRecreate;

    // Glyph kinds for IconView / drawGlyph.
    static final int G_PLAY = 1, G_PAUSE = 2, G_NEXT = 3, G_PREV = 4, G_HEART = 5,
            G_SHUFFLE = 6, G_REPEAT = 7, G_REPEAT_ONE = 8, G_QUEUE = 9, G_SLIDERS = 10,
            G_CHEVRON_R = 11, G_CHEVRON_D = 12, G_CHEVRON_L = 13, G_PLUS = 14, G_X = 15,
            G_CHECK = 16, G_SEARCH = 17, G_NOTE = 18, G_MIC = 19, G_DISC = 20,
            G_PLAYLIST = 21, G_GRID = 22, G_LISTEN = 23, G_LIBRARY = 24, G_DOTS = 25,
            G_MOON = 26, G_TRASH = 27, G_WAVE = 28, G_MIX = 29, G_SETTINGS = 30,
            G_INFO = 31, G_REFRESH = 32, G_SHIELD = 33, G_LAYERS = 34,
            G_STATS = 35, G_SPARKLE = 36, G_PIN = 37, G_CAR = 38,
            G_ALARM = 39, G_CHEVRON_U = 40, G_GRIP = 41, G_FOLDER = 42;

    private static final int TAB_LISTEN = 0, TAB_LIBRARY = 1, TAB_MIX = 2,
            TAB_SEARCH = 3, TAB_SETTINGS = 4;

    private PlayerEngine engine;
    private LyricsStore lyricsStore;
    private FrameLayout root;
    private FrameLayout contentHost;
    private LinearLayout miniPlayer;
    private ImageView miniArt;
    private TextView miniTitle;
    private TextView miniArtist;
    private IconView miniPlayIcon;
    private ProgressView miniProgress;
    private final IconView[] tabIcons = new IconView[5];
    private final LinearLayout[] tabItems = new LinearLayout[5];
    private final TextView[] tabLabels = new TextView[5];
    private LinearLayout tabBar;
    private GlowView glow;
    private TrackAdapter queueAdapter;
    private FrameLayout nowPlayingHost;
    private FrameLayout queueHost;
    private FrameLayout effectsHost;
    private FrameLayout editorHost;
    private FrameLayout sheetHost;
    private FrameLayout welcomeHost;
    private FrameLayout pickerHost;

    private int currentTab = TAB_LISTEN;
    private final List<Screen> stack = new ArrayList<>();
    private final List<TrackAdapter> liveAdapters = new ArrayList<>();
    private boolean onboardingShown;
    private boolean notificationsRequested;
    private long lastScanMs;

    private final Handler ticker = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateProgressViews();
            ticker.postDelayed(this, 400);
        }
    };

    /** One pushed screen; factory rebuilds it fresh when data changes. */
    private static final class Screen {
        final String id;
        final Supplier<View> factory;
        final boolean rebuildOnDataChange;
        View view;

        Screen(String id, Supplier<View> factory, boolean rebuildOnDataChange) {
            this.id = id;
            this.factory = factory;
            this.rebuildOnDataChange = rebuildOnDataChange;
            this.view = factory.get();
        }
    }

    // =============================================================== lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        L10n.init(this);
        loadAppearance();
        boolean restoringAppearance = savedInstanceState != null
                && savedInstanceState.getBoolean("appearance", false);
        int restoredTab = savedInstanceState == null ? TAB_LISTEN
                : savedInstanceState.getInt("tab", TAB_LISTEN);
        engine = PlayerEngine.get(this);
        lyricsStore = new LyricsStore(this);
        engine.setAnalysisListener(new PlayerEngine.AnalysisListener() {
            @Override
            public void onAnalysisProgress(int done, int total,
                                           String currentTitle,
                                           int percent) {
                lastAnalysisTitle = currentTitle;
                lastAnalysisPercent = percent;
                updateAnalysisProgress();
                updateEditorAnalysisProgress();
            }

            @Override
            public void onAnalysisTrack(PlayerEngine.Track track) {
                // BPM/key landed: refresh rows in place, never rebuild
                // the screen under the user.
                notifyLiveAdapters();
                if (currentTab == TAB_MIX) {
                    refreshMixUpNext();
                    updateAnalysisProgress();
                    updateMixStatus();
                }
                refreshMixedScreenIfTop();
                updateNowPlaying();
                if (editorHost != null
                        && editorHost.getVisibility() == View.VISIBLE
                        && editorFrom != null
                        && (track == editorFrom || track == editorTo
                        || (track.id != null && (track.id.equals(
                                editorFrom.id)
                                || track.id.equals(editorTo.id))))) {
                    if (!editorHadAnalysis) {
                        editorHadAnalysis =
                                engine.analysisFor(editorFrom) != null
                                        || engine.analysisFor(editorTo)
                                                != null;
                        buildTransitionEditor();
                    } else {
                        // Refinement landed: update waveform/summary in
                        // place instead of rebuilding under the user's
                        // finger while they drag curves or segments.
                        if (editorBoard != null) {
                            editorBoard.invalidate();
                        }
                        if (editorStripFrom != null) {
                            editorStripFrom.invalidate();
                        }
                        if (editorStripTo != null) {
                            editorStripTo.invalidate();
                        }
                        updateEditorSummary();
                        updateEditorAnalysisProgress();
                    }
                }
            }

            @Override
            public void onAnalysisFinished(boolean cancelled, int done,
                                           int total) {
                updateAnalysisProgress();
                if (currentTab == TAB_MIX) {
                    refreshMixUpNext();
                    updateMixStatus();
                    if (!cancelled && total > 0) {
                        toast("خلص التحليل · "
                                + engine.analyzedCount() + " تراك جاهز");
                    }
                }
            }
        });
        engine.setErrorListener(title -> runOnUiThread(() -> toast(
                title == null || title.isEmpty()
                        ? "مش قادر أشغّل الملف ده"
                        : "مش قادر أشغّل الملف ده: " + title)));
        restoreUserTracks();
        engine.addListener(this);

        getWindow().setStatusBarColor(C_BG);
        getWindow().setNavigationBarColor(C_BG);
        int systemUi = getWindow().getDecorView()
                .getSystemUiVisibility();
        if (C_LIGHT_THEME) {
            systemUi |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            systemUi &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            systemUi &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(systemUi);

        root = new FrameLayout(this);
        root.setBackgroundColor(C_BG);
        root.setLayoutDirection(L10n.isArabic()
                ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        glow = new GlowView();
        root.addView(glow, matchParent());
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            int bottom = insets.getSystemWindowInsetBottom();
            v.setPadding(0, top, 0, bottom);
            return insets;
        });

        // Base layer: content + mini player + tab bar.
        LinearLayout base = new LinearLayout(this);
        base.setOrientation(LinearLayout.VERTICAL);
        contentHost = new FrameLayout(this);
        contentHost.setPadding(0, dp(8), 0, 0);
        base.addView(contentHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        base.addView(buildMiniPlayer());
        base.addView(buildTabBar());
        root.addView(base, matchParent());

        // Full-screen overlays.
        nowPlayingHost = overlayHost();
        queueHost = overlayHost();
        effectsHost = overlayHost();
        editorHost = overlayHost();
        root.addView(nowPlayingHost, matchParent());
        root.addView(queueHost, matchParent());
        root.addView(effectsHost, matchParent());
        root.addView(editorHost, matchParent());

        // Bottom sheets sit above everything.
        sheetHost = overlayHost();
        root.addView(sheetHost, matchParent());
        welcomeHost = overlayHost();
        root.addView(welcomeHost, matchParent());
        pickerHost = overlayHost();
        root.addView(pickerHost, matchParent());

        setContentView(root);
        switchTab(restoredTab);
        updateMiniPlayer();
        // Heal the wake-up alarm schedule on every cold start, and
        // open its screen when the alarm notification brought us here.
        WakeAlarm.schedule(this);
        if (getIntent() != null && getIntent().getBooleanExtra(
                WakeAlarm.EXTRA_OPEN_ALARM, false)) {
            openAlarm("Listen Now");
        }

        if (restoringAppearance) {
            // Theme/font change: stay exactly where the user was.
        } else if (!getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean(PREF_WELCOME_DONE, false)) {
            showWelcome();
        } else if (!hasAudioPermission()
                && !getSharedPreferences(PREFS, MODE_PRIVATE)
                        .getBoolean(PREF_ASKED_AUDIO, false)) {
            showPermissionOnboarding();
        } else {
            maybeRequestNotifications();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(
                WakeAlarm.EXTRA_OPEN_ALARM, false)
                && (stack.isEmpty()
                        || !"alarm".equals(stack.get(stack.size() - 1).id))) {
            openAlarm("Listen Now");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ticker.removeCallbacks(tick);
        ticker.post(tick);
        if (hasAudioPermission()) {
            scanLibrary(false);
        }
        updateMiniPlayer();
    }

    @Override
    protected void onPause() {
        ticker.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("tab", currentTab);
        outState.putBoolean("appearance", appearanceRecreate);
    }

    @Override
    protected void onDestroy() {
        engine.removeListener(this);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (welcomeHost != null
                && welcomeHost.getVisibility() == View.VISIBLE) {
            finishWelcome(null);
        } else if (pickerHost != null
                && pickerHost.getVisibility() == View.VISIBLE) {
            hideOverlay(pickerHost);
        } else if (editorHost.getVisibility() == View.VISIBLE) {
            hideOverlay(editorHost);
        } else if (sheetHost.getVisibility() == View.VISIBLE) {
            dismissSheet();
        } else if (queueHost.getVisibility() == View.VISIBLE) {
            hideOverlay(queueHost);
        } else if (effectsHost.getVisibility() == View.VISIBLE) {
            closeEffects();
        } else if (nowPlayingHost.getVisibility() == View.VISIBLE) {
            hideOverlay(nowPlayingHost);
        } else if (stack.size() > 1) {
            popScreen();
        } else if (currentTab != TAB_LISTEN) {
            switchTab(TAB_LISTEN);
        } else {
            super.onBackPressed();
        }
    }

    private FrameLayout overlayHost() {
        FrameLayout host = new FrameLayout(this);
        // v0.28.1: pages opened over the main pages are fully opaque.
        // The host paints the theme background itself, so no text or
        // lines from the page underneath can bleed through, whatever
        // the page content draws (or leaves transparent) on top.
        host.setBackgroundColor(C_BG);
        host.setClickable(true);
        host.setFocusable(true);
        host.setVisibility(View.GONE);
        return host;
    }

    private FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private void showOverlay(FrameLayout host) {
        host.setVisibility(View.VISIBLE);
        host.setTranslationY(dp(48));
        host.setAlpha(1f);
        host.animate().translationY(0).setDuration(280).start();
    }

    private void hideOverlay(FrameLayout host) {
        host.animate().translationY(dp(48)).setDuration(220)
                .withEndAction(() -> {
                    host.setVisibility(View.GONE);
                    host.setTranslationY(0);
                    host.setAlpha(1f);
                }).start();
    }

    // ============================================================ permissions

    private String audioPermission() {
        return Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasAudioPermission() {
        return checkSelfPermission(audioPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestAudioPermission() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(PREF_ASKED_AUDIO, true).apply();
        requestPermissions(new String[]{audioPermission()}, REQUEST_AUDIO_PERMISSION);
    }

    private void scanLibrary(boolean announce) {
        long now = SystemClock.uptimeMillis();
        if (now - lastScanMs < 8000) {
            return;
        }
        lastScanMs = now;
        engine.scanMediaStoreAsync();
        if (announce) {
            toast("Scanning your music…");
        }
    }

// ================================================================ appearance

    private void loadAppearance() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        themeIndex = clampIndex(prefs.getInt(PREF_THEME, 0),
                THEMES.length);
        fontIndex = clampIndex(prefs.getInt(PREF_FONT, 0),
                FONT_FAMILIES.length);
        fontSizeIndex = clampIndex(prefs.getInt(PREF_FONT_SIZE, 1),
                FONT_SCALES.length);
        ThemeDef theme = THEMES[themeIndex];
        C_BG = theme.bg;
        C_SURFACE = theme.surface;
        C_SURFACE_2 = theme.surface2;
        C_TEXT = theme.text;
        C_SECONDARY = theme.secondary;
        C_TERTIARY = theme.tertiary;
        C_ACCENT = theme.accent;
        C_ON_ACCENT = theme.onAccent;
        C_SUCCESS = theme.success;
        C_WARNING = theme.warning;
        C_GLOW = theme.glow;
        C_LIGHT_THEME = theme.light;
        C_HAIRLINE = theme.light
                ? Color.argb(34, 16, 24, 32)
                : Color.argb(30, 255, 255, 255);
    }

    private int clampIndex(int value, int count) {
        return Math.max(0, Math.min(count - 1, value));
    }

    private void applyAppearanceChange() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt(PREF_THEME, themeIndex)
                .putInt(PREF_FONT, fontIndex)
                .putInt(PREF_FONT_SIZE, fontSizeIndex)
                .apply();
        appearanceRecreate = true;
        recreate();
    }

    private Typeface appTypeface(boolean bold) {
        return appTypeface(fontIndex, bold);
    }

    private Typeface appTypeface(int index, boolean bold) {
        String family = FONT_FAMILIES[clampIndex(index,
                FONT_FAMILIES.length)];
        if (bold && index == 0) {
            family = "sans-serif-medium";
        }
        Typeface typeface = Typeface.create(family,
                bold ? Typeface.BOLD : Typeface.NORMAL);
        return typeface == null ? Typeface.DEFAULT : typeface;
    }

    private float scaledTextSize(float sizeSp) {
        return sizeSp * FONT_SCALES[fontSizeIndex];
    }

    private void styleInput(EditText input, float sizeSp, boolean bold) {
        input.setTextColor(C_TEXT);
        input.setHintTextColor(C_TERTIARY);
        input.setTextSize(scaledTextSize(sizeSp));
        input.setTypeface(appTypeface(bold));
        input.setIncludeFontPadding(false);
    }

    private int withAlpha(int color, int alpha) {
        return Color.argb(Math.max(0, Math.min(255, alpha)),
                Color.red(color), Color.green(color), Color.blue(color));
    }

    private int onColorFor(int background) {
        double luminance = (0.299 * Color.red(background)
                + 0.587 * Color.green(background)
                + 0.114 * Color.blue(background)) / 255.0;
        return luminance > 0.62 ? Color.rgb(20, 20, 22) : Color.WHITE;
    }

// ================================================================ welcome & name

    private String userName() {
        String name = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(PREF_USER_NAME, "");
        return name == null ? "" : name.trim();
    }

    /** First-launch welcome: app logo, name field, continue / skip.
     *  Shown once; the name replaces the greeting name everywhere. */
    private void showWelcome() {
        welcomeHost.removeAllViews();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        page.setBackgroundColor(C_BG);
        page.setPadding(dp(32), dp(64), dp(32), dp(40));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher_foreground);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        roundCorners(logo, 28);
        page.addView(logo, new LinearLayout.LayoutParams(dp(112), dp(112)));

        TextView title = text("Welcome to RuvaMusic", 28, C_TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(28), 0, dp(8));
        page.addView(title);
        TextView ask = text("What should we call you?", 17,
                C_SECONDARY, false);
        ask.setGravity(Gravity.CENTER);
        ask.setPadding(0, 0, 0, dp(28));
        page.addView(ask);

        EditText input = new EditText(this);
        input.setHint(L10n.tr("Your name"));
        input.setHintTextColor(C_TERTIARY);
        styleInput(input, 17, false);
        input.setSingleLine(true);
        input.setGravity(Gravity.CENTER);
        input.setBackground(glassBg(16));
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setPadding(dp(20), dp(16), dp(20), dp(16));
        page.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView continueButton = accentButton("Continue");
        LinearLayout.LayoutParams continueParams =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        continueParams.topMargin = dp(20);
        continueButton.setOnClickListener(v -> {
            haptic(v);
            finishWelcome(input.getText().toString());
        });
        page.addView(continueButton, continueParams);
        input.setOnEditorActionListener((v, actionId, event) -> {
            finishWelcome(input.getText().toString());
            return true;
        });

        TextView skip = text("Skip", 15, C_SECONDARY, false);
        skip.setGravity(Gravity.CENTER);
        skip.setMinimumHeight(dp(48));
        skip.setPadding(dp(24), dp(14), dp(24), dp(14));
        skip.setOnClickListener(v -> {
            haptic(v);
            finishWelcome(null);
        });
        page.addView(skip);

        welcomeHost.addView(page, matchParent());
        showOverlay(welcomeHost);
    }

    private void finishWelcome(String rawName) {
        SharedPreferences.Editor editor =
                getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        String name = rawName == null ? "" : rawName.trim();
        if (name.length() > 40) {
            name = name.substring(0, 40).trim();
        }
        editor.putString(PREF_USER_NAME, name);
        editor.putBoolean(PREF_WELCOME_DONE, true);
        editor.apply();
        hideOverlay(welcomeHost);
        switchTab(currentTab);
        if (!hasAudioPermission()
                && !getSharedPreferences(PREFS, MODE_PRIVATE)
                        .getBoolean(PREF_ASKED_AUDIO, false)) {
            showPermissionOnboarding();
        } else {
            maybeRequestNotifications();
        }
    }

    private void showNameSheet() {
        LinearLayout sheet = sheetContainer();
        TextView title = text("Display name", 20, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(8));
        sheet.addView(title);
        EditText input = new EditText(this);
        input.setText(userName());
        input.setHint(L10n.tr("Your name"));
        input.setHintTextColor(C_TERTIARY);
        styleInput(input, 17, false);
        input.setSingleLine(true);
        input.setBackground(glassBg(14));
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setPadding(dp(16), dp(14), dp(16), dp(14));
        sheet.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView save = accentButton("Save name");
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        saveParams.topMargin = dp(16);
        save.setOnClickListener(v -> {
            haptic(v);
            String name = input.getText().toString().trim();
            if (name.length() > 40) {
                name = name.substring(0, 40).trim();
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(PREF_USER_NAME, name)
                    .putBoolean(PREF_WELCOME_DONE, true)
                    .apply();
            dismissSheet();
            toast("Name saved");
            rebuildTopScreen();
        });
        sheet.addView(save, saveParams);
        showSheet(sheet);
    }

    private void showLanguageSheet() {
        LinearLayout sheet = sheetContainer();
        TextView title = text("Language", 20, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(8));
        sheet.addView(title);
        String[] labels = {"System", "Arabic", "English"};
        int[] modes = {L10n.MODE_SYSTEM, L10n.MODE_ARABIC,
                L10n.MODE_ENGLISH};
        for (int i = 0; i < labels.length; i++) {
            final int mode = modes[i];
            boolean selected = L10n.mode() == mode;
            sheet.addView(sheetOption(selected ? G_CHECK : G_LAYERS,
                    labels[i], selected ? C_ACCENT : C_TEXT, () -> {
                        L10n.setMode(this, mode);
                        dismissSheet();
                        recreate();
                    }));
            if (i < labels.length - 1) {
                sheet.addView(hairline(44));
            }
        }
        showSheet(sheet);
    }

    private void showPermissionOnboarding() {
        onboardingShown = true;
        LinearLayout sheet = sheetContainer();
        IconView note = new IconView(G_NOTE, C_ACCENT, true);
        note.setBackground(glassAccentBg(32));
        note.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(dp(64), dp(64));
        noteParams.gravity = Gravity.CENTER_HORIZONTAL;
        sheet.addView(note, noteParams);

        TextView title = text("Your music, automatically", 20, C_TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(16), 0, dp(8));
        sheet.addView(title);

        TextView body = text("RuvaMusic can find the songs already on this phone "
                + "and add them to your library. Nothing leaves your device.\n\n"
                + "RuvaMusic يقدر يتعرف على أغانيك الموجودة على الموبايل "
                + "ويضيفها لمكتبتك تلقائيًا، من غير ما أي حاجة تطلع بره جهازك.",
                15, C_SECONDARY, false);
        body.setGravity(Gravity.CENTER);
        body.setLineSpacing(dp(3), 1f);
        sheet.addView(body);

        TextView allow = accentButton("Allow access");
        LinearLayout.LayoutParams allowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        allowParams.topMargin = dp(22);
        allow.setOnClickListener(v -> {
            dismissSheet();
            requestAudioPermission();
        });
        sheet.addView(allow, allowParams);

        TextView notNow = text("Not now", 15, C_ACCENT, false);
        notNow.setMinimumHeight(dp(48));
        notNow.setGravity(Gravity.CENTER);
        notNow.setPadding(0, dp(16), 0, dp(4));
        notNow.setOnClickListener(v -> {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(PREF_ASKED_AUDIO, true).apply();
            dismissSheet();
            maybeRequestNotifications();
        });
        sheet.addView(notNow);
        showSheet(sheet);
    }

    private void maybeRequestNotifications() {
        if (notificationsRequested) {
            return;
        }
        notificationsRequested = true;
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_AUDIO_PERMISSION) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                lastScanMs = 0;
                scanLibrary(true);
            }
            refreshTopScreen();
            maybeRequestNotifications();
        }
    }

    // =============================================================== SAF files

    private void pickAudio() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_PICK_AUDIO);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK_LRC) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                importLyricsFile(data.getData());
            }
            return;
        }
        if (requestCode != REQUEST_PICK_AUDIO || resultCode != RESULT_OK || data == null) {
            return;
        }
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                uris.add(clip.getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        List<String> picked = new ArrayList<>();
        for (Uri uri : uris) {
            try {
                getContentResolver().takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored) {
            }
            picked.add(uri.toString());
        }
        if (uris.isEmpty()) {
            return;
        }
        toast("Adding music…");
        // Metadata probing happens off the UI thread inside the engine.
        final int beforeCount = engine.tracks().size();
        engine.addUserTracksAsync(uris, () -> {
            int added = engine.tracks().size() - beforeCount;
            if (added > 0) {
                rememberUserTracks(picked);
                toast(added == 1 ? "Added 1 track" : "Added " + added + " tracks");
            } else {
                toast("Couldn't add those files");
            }
        });
    }

    private void restoreUserTracks() {
        String saved = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(PREF_USER_TRACKS, "");
        if (saved == null || saved.isEmpty()) {
            return;
        }
        List<Uri> uris = new ArrayList<>();
        for (String line : saved.split("\n")) {
            if (!line.trim().isEmpty()) {
                uris.add(Uri.parse(line.trim()));
            }
        }
        if (!uris.isEmpty()) {
            engine.addUserTracksAsync(uris, () -> { });
        }
    }

    /** Merge newly picked SAF uris into prefs (MediaStore tracks are not
     *  stored here; they are rediscovered by scanning). */
    private void rememberUserTracks(List<String> picked) {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String saved = prefs.getString(PREF_USER_TRACKS, "");
        StringBuilder sb = new StringBuilder(saved == null ? "" : saved);
        for (String uri : picked) {
            if (!sb.toString().contains(uri)) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(uri);
            }
        }
        prefs.edit().putString(PREF_USER_TRACKS, sb.toString()).apply();
    }

    // ============================================================ engine events

    @Override
    public void onTrackChanged(int index) {
        runOnUiThread(() -> {
            // Cheap, targeted updates only: visible list rows rebind with
            // cached/async artwork; screens are never rebuilt per track.
            updateMiniPlayer();
            updateNowPlaying();
            notifyLiveAdapters();
            if (queueHost.getVisibility() == View.VISIBLE && queueAdapter != null) {
                queueAdapter.refresh();
            }
            updateMixCard();
        });
    }

    @Override
    public void onPlayStateChanged(boolean playing) {
        runOnUiThread(() -> {
            updateMiniPlayer();
            updateNowPlaying();
            notifyLiveAdapters();
        });
    }

    @Override
    public void onPlaylistChanged() {
        runOnUiThread(() -> {
            updateMiniPlayer();
            updateNowPlaying();
            if (currentTab == TAB_MIX || currentTab == TAB_SETTINGS) {
                // These screens update in place; never rebuild under the user.
                updateMixCard();
                notifyLiveAdapters();
            } else {
                refreshTopScreen();
            }
        });
    }

    private void notifyLiveAdapters() {
        for (TrackAdapter adapter : new ArrayList<>(liveAdapters)) {
            adapter.notifyDataSetChanged();
        }
    }

    /** Data changed: rebuild dynamic root screens, refresh lists in place. */
    private void refreshTopScreen() {
        if (stack.isEmpty()) {
            return;
        }
        Screen top = stack.get(stack.size() - 1);
        if (top.rebuildOnDataChange) {
            liveAdapters.clear();
            top.view = top.factory.get();
            contentHost.removeAllViews();
            contentHost.addView(top.view, matchParent());
        } else {
            for (TrackAdapter adapter : new ArrayList<>(liveAdapters)) {
                adapter.refresh();
            }
        }
    }

    /** Rebuild the visible screen in place (e.g. after glass alpha change). */
    private void rebuildTopScreen() {
        if (stack.isEmpty()) {
            return;
        }
        Screen top = stack.get(stack.size() - 1);
        int scrollY = top.view instanceof ScrollView
                ? ((ScrollView) top.view).getScrollY() : 0;
        liveAdapters.clear();
        top.view = top.factory.get();
        contentHost.removeAllViews();
        contentHost.addView(top.view, matchParent());
        if (scrollY > 0 && top.view instanceof ScrollView) {
            ScrollView scroll = (ScrollView) top.view;
            scroll.post(() -> scroll.scrollTo(0, scrollY));
        }
    }

    private void updateProgressViews() {
        long position = engine.positionMs();
        long duration = engine.durationMs();
        float fraction = duration > 0 ? (float) position / (float) duration : 0f;
        if (miniProgress != null) {
            miniProgress.setFraction(fraction);
        }
        if (editorBoard != null && editorHost != null
                && editorHost.getVisibility() == View.VISIBLE) {
            editorBoard.invalidate();
            if (editorPlayIcon != null) {
                editorPlayIcon.setKind(engine.isPlaying()
                        ? G_PAUSE : G_PLAY);
            }
        }
        if (nowPlayingHost.getVisibility() == View.VISIBLE && npProgress != null
                && !npProgress.isDragging()) {
            npProgress.setFraction(fraction);
            npElapsed.setText(RustCore.formatTime(position));
            npRemaining.setText(RustCore.formatRemaining(position, duration));
            updateLyricsActive();
        }
    }

    // ================================================================ helpers

    int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, L10n.tr(message), Toast.LENGTH_SHORT).show();
    }

    /** Asks the launcher to pin the home-screen widget (v0.12.0). */
    private void requestAddWidget() {
        boolean asked = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                AppWidgetManager manager =
                        AppWidgetManager.getInstance(this);
                if (manager != null
                        && manager.isRequestPinAppWidgetSupported()) {
                    asked = manager.requestPinAppWidget(
                            new ComponentName(this,
                                    MusicWidgetProvider.class),
                            null, null);
                }
            } catch (Throwable ignored) {
            }
        }
        String message = asked
                ? "Confirm to add the widget, then resize it taller for Made for You"
                : "Long-press Home, tap Widgets, choose RuvaMusic";
        Toast.makeText(this, L10n.tr(message), Toast.LENGTH_LONG).show();
        MusicWidgetProvider.publish(this, engine);
    }

    private void haptic(View view) {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    TextView text(String value, float sizeSp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(L10n.tr(value));
        view.setTextColor(color);
        view.setTextSize(scaledTextSize(sizeSp));
        view.setTypeface(appTypeface(bold));
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(2), 1.04f);
        if (sizeSp >= 22f) {
            view.setLetterSpacing(-0.015f);
        }
        return view;
    }

    private TextView singleLine(String value, float sizeSp, int color, boolean bold) {
        TextView view = text(value, sizeSp, color, bold);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    GradientDrawable roundedBg(int color, float radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radiusDp));
        return bg;
    }

    /**
     * Translucent glass surface: engine.glassAlpha() opacity, a lighter
     * top edge (gloss gradient) and a hairline light border.
     */
    GradientDrawable glassBg(float radiusDp) {
        float alpha = Math.max(0.35f, Math.min(0.95f, engine.glassAlpha()));
        int a = Math.round(alpha * 255f);
        int top = blend(C_SURFACE_2, C_SURFACE, 0.35f);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{withAlpha(top, a), withAlpha(C_SURFACE, a)});
        bg.setCornerRadius(dp(radiusDp));
        bg.setStroke(Math.max(1, dp(0.75f)),
                withAlpha(C_TEXT, C_LIGHT_THEME ? 26 : 34));
        return bg;
    }

    /** Glass with an accent tint, for selected/active surfaces. */
    GradientDrawable glassAccentBg(float radiusDp) {
        float alpha = Math.max(0.35f, Math.min(0.95f, engine.glassAlpha()));
        int a = Math.round(alpha * 255f);
        int top = blend(C_ACCENT, C_SURFACE, 0.62f);
        int bottom = blend(C_ACCENT, C_SURFACE, 0.82f);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{withAlpha(top, a), withAlpha(bottom, a)});
        bg.setCornerRadius(dp(radiusDp));
        bg.setStroke(Math.max(1, dp(0.75f)), withAlpha(C_ACCENT, 110));
        return bg;
    }

    /** Re-apply glass to the always-visible chrome (tab bar + mini player). */
    private void refreshChromeGlass() {
        if (tabBar != null) {
            tabBar.setBackground(glassBg(28));
        }
        for (int i = 0; i < tabItems.length; i++) {
            if (tabItems[i] != null) {
                tabItems[i].setBackground(i == currentTab
                        ? glassAccentBg(20) : null);
            }
        }
        if (miniPlayer != null) {
            miniPlayer.setBackground(glassBg(22));
        }
    }

    /** Cached accent for a track; never triggers artwork decoding. */
    private int cachedAccent(PlayerEngine.Track track) {
        return track != null && track.accent != 0 ? track.accent : C_ACCENT;
    }

    private GradientDrawable circleBg(int color) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(color);
        return bg;
    }

    private View hairline(int leftMarginDp) {
        View line = new View(this);
        line.setBackgroundColor(C_HAIRLINE);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
        params.leftMargin = dp(leftMarginDp);
        line.setLayoutParams(params);
        return line;
    }

    private TextView accentButton(String label) {
        TextView button = text(label, 15, C_ON_ACCENT, true);
        button.setGravity(Gravity.CENTER);
        button.setBackground(roundedBg(C_ACCENT, 16));
        button.setMinimumHeight(dp(52));
        button.setPadding(dp(18), dp(13), dp(18), dp(13));
        return button;
    }

    /** Play / Shuffle pair used on collection screens. Shuffle is accent. */
    private LinearLayout playShuffleRow(Supplier<List<PlayerEngine.Track>> source) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(20), dp(8), dp(20), dp(16));

        LinearLayout play = iconTextButton(G_PLAY, "Play", C_SURFACE, C_ACCENT);
        play.setOnClickListener(v -> {
            List<PlayerEngine.Track> tracks = source.get();
            if (!tracks.isEmpty()) {
                haptic(v);
                engine.playQueue(tracks, 0);
            }
        });
        row.addView(play, new LinearLayout.LayoutParams(0, dp(48), 1f));

        View gap = new View(this);
        row.addView(gap, new LinearLayout.LayoutParams(dp(16), 1));

        LinearLayout shuffle = iconTextButton(G_SHUFFLE, "Shuffle", C_ACCENT, Color.WHITE);
        shuffle.setOnClickListener(v -> {
            List<PlayerEngine.Track> tracks = source.get();
            if (!tracks.isEmpty()) {
                haptic(v);
                if (!RustCore.shuffleOn()) {
                    RustCore.toggleShuffle();
                    engine.onShuffleToggled();
                }
                engine.playQueue(tracks, new Random().nextInt(tracks.size()));
            }
        });
        row.addView(shuffle, new LinearLayout.LayoutParams(0, dp(48), 1f));
        return row;
    }

    private LinearLayout iconTextButton(int glyph, String label, int bg, int fg) {
        LinearLayout button = new LinearLayout(this);
        button.setOrientation(LinearLayout.HORIZONTAL);
        button.setGravity(Gravity.CENTER);
        button.setBackground(bg == C_ACCENT ? roundedBg(C_ACCENT, 16) : glassBg(16));
        int iconColor = bg == C_ACCENT ? C_ON_ACCENT : fg;
        IconView icon = new IconView(glyph, iconColor, true);
        button.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView text = singleLine(label, 15,
                bg == C_ACCENT ? C_ON_ACCENT
                        : (fg == C_ACCENT ? C_TEXT : fg), true);
        text.setPadding(dp(7), 0, 0, 0);
        button.addView(text);
        button.setContentDescription(L10n.tr(label));
        hideFromA11y(icon);
        hideFromA11y(text);
        return button;
    }

    private boolean isCurrent(PlayerEngine.Track track) {
        PlayerEngine.Track current = engine.currentTrack();
        return current != null && track != null
                && current.id != null && current.id.equals(track.id);
    }

    private int seedOf(PlayerEngine.Track track) {
        String key = track.id != null ? track.id : track.title;
        return key == null ? 0 : key.hashCode();
    }

    /**
     * Bind a cover without touching the disk: cached bitmap instantly,
     * otherwise placeholder + async request. The tag guard makes row
     * recycling safe — a late bitmap only lands if the view still shows
     * the same track.
     */
    private void bindArt(ImageView view, PlayerEngine.Track track) {
        bindArt(view, track, null);
    }

    private void bindArt(ImageView view, PlayerEngine.Track track, Runnable after) {
        view.setTag(track == null ? null : track.id);
        Bitmap cached = track == null ? null : engine.artworkCached(track);
        view.setImageBitmap(cached != null ? cached : placeholderArt());
        if (track == null) {
            return;
        }
        if (cached != null) {
            if (after != null) {
                after.run();
            }
            return;
        }
        engine.requestArtwork(track, (t, bmp) -> {
            if (bmp != null && t != null && t.id != null
                    && t.id.equals(view.getTag())) {
                view.setImageBitmap(bmp);
                if (after != null) {
                    after.run();
                }
            }
        });
    }

    private Bitmap placeholderBitmap;

    private Bitmap placeholderArt() {
        if (placeholderBitmap == null) {
            int size = dp(96);
            placeholderBitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(placeholderBitmap);
            canvas.drawColor(C_SURFACE_2);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            drawGlyph(canvas, G_NOTE, size / 2f, size / 2f, size * 0.22f,
                    C_TERTIARY, true, paint);
        }
        return placeholderBitmap;
    }

    private void roundCorners(View view, float radiusDp) {
        final float radius = dp(radiusDp);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        view.setClipToOutline(true);
    }

    private void circleClip(View view) {
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline outline) {
                outline.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        view.setClipToOutline(true);
    }

    private ImageView artView(PlayerEngine.Track track, float radiusDp) {
        ImageView art = new ImageView(this);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        roundCorners(art, radiusDp);
        bindArt(art, track);
        return art;
    }

    /** Search field in the iOS style: surface pill, magnifier, no underline. */
    private LinearLayout searchField(String hint, TextWatcher watcher) {
        LinearLayout field = new LinearLayout(this);
        field.setOrientation(LinearLayout.HORIZONTAL);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setBackground(glassBg(14));
        field.setPadding(dp(12), 0, dp(12), 0);
        field.setMinimumHeight(dp(48));
        IconView icon = new IconView(G_SEARCH, C_SECONDARY, false);
        hideFromA11y(icon);
        field.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));
        EditText input = new EditText(this);
        input.setHint(L10n.tr(hint));
        input.setContentDescription(L10n.tr(hint));
        input.setHintTextColor(C_TERTIARY);
        styleInput(input, 15, false);
        input.setSingleLine(true);
        input.setBackground(null);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setPadding(dp(7), dp(9), 0, dp(9));
        if (watcher != null) {
            input.addTextChangedListener(watcher);
        }
        field.addView(input, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        field.setTag(input);
        return field;
    }

    private boolean matches(PlayerEngine.Track track, String queryLower) {
        if (queryLower.isEmpty()) {
            return true;
        }
        return contains(track.title, queryLower)
                || contains(track.artist, queryLower)
                || contains(track.album, queryLower);
    }

    private boolean contains(String value, String queryLower) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(queryLower);
    }

    private List<PlayerEngine.Track> filterTracks(
            List<PlayerEngine.Track> tracks, String query) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<PlayerEngine.Track> result = new ArrayList<>();
        for (PlayerEngine.Track track : tracks) {
            if (matches(track, q)) {
                result.add(track);
            }
        }
        return result;
    }

    private TextWatcher onQueryChanged(Runnable action) {
        return new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                action.run();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        };
    }

    // ============================================================ glyph drawing

    /** Thin, elegant line glyphs drawn on Canvas. size = half-extent. */
    void drawGlyph(Canvas canvas, int kind, float cx, float cy, float size,
                   int color, boolean filled, Paint paint) {
        paint.reset();
        paint.setAntiAlias(true);
        paint.setColor(color);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        float stroke = Math.max(dp(1.4f), Math.min(dp(2.2f), size * 0.17f));
        Path path = new Path();
        switch (kind) {
            case G_PLAY:
                paint.setStyle(Paint.Style.FILL);
                path.moveTo(cx - size * 0.62f, cy - size * 0.92f);
                path.lineTo(cx - size * 0.62f, cy + size * 0.92f);
                path.lineTo(cx + size * 0.98f, cy);
                path.close();
                canvas.drawPath(path, paint);
                break;
            case G_PAUSE: {
                paint.setStyle(Paint.Style.FILL);
                float barW = size * 0.52f;
                float gap = size * 0.42f;
                canvas.drawRoundRect(cx - gap / 2 - barW, cy - size * 0.92f,
                        cx - gap / 2, cy + size * 0.92f, size * 0.16f, size * 0.16f, paint);
                canvas.drawRoundRect(cx + gap / 2, cy - size * 0.92f,
                        cx + gap / 2 + barW, cy + size * 0.92f,
                        size * 0.16f, size * 0.16f, paint);
                break;
            }
            case G_NEXT:
            case G_PREV: {
                int dir = kind == G_NEXT ? 1 : -1;
                paint.setStyle(Paint.Style.FILL);
                path.moveTo(cx - dir * size * 0.95f, cy - size * 0.9f);
                path.lineTo(cx - dir * size * 0.95f, cy + size * 0.9f);
                path.lineTo(cx + dir * size * 0.42f, cy);
                path.close();
                canvas.drawPath(path, paint);
                float barX = cx + dir * size * 0.78f;
                canvas.drawRoundRect(barX - size * 0.14f, cy - size * 0.9f,
                        barX + size * 0.14f, cy + size * 0.9f,
                        size * 0.12f, size * 0.12f, paint);
                break;
            }
            case G_HEART: {
                path.moveTo(cx, cy + size * 0.95f);
                path.cubicTo(cx - size * 1.25f, cy + size * 0.05f,
                        cx - size * 0.72f, cy - size * 1.05f, cx, cy - size * 0.38f);
                path.cubicTo(cx + size * 0.72f, cy - size * 1.05f,
                        cx + size * 1.25f, cy + size * 0.05f, cx, cy + size * 0.95f);
                path.close();
                if (filled) {
                    paint.setStyle(Paint.Style.FILL);
                } else {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(stroke);
                }
                canvas.drawPath(path, paint);
                break;
            }
            case G_SHUFFLE: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                float w = size * 0.95f;
                float h = size * 0.62f;
                path.moveTo(cx - w, cy - h);
                path.cubicTo(cx - w * 0.15f, cy - h, cx + w * 0.15f, cy + h, cx + w, cy + h);
                canvas.drawPath(path, paint);
                path.reset();
                path.moveTo(cx - w, cy + h);
                path.cubicTo(cx - w * 0.15f, cy + h, cx + w * 0.15f, cy - h, cx + w, cy - h);
                canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.FILL);
                drawArrowHead(canvas, cx + w, cy + h, size, paint);
                drawArrowHead(canvas, cx + w, cy - h, size, paint);
                break;
            }
            case G_REPEAT:
            case G_REPEAT_ONE: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                RectF arc = new RectF(cx - size * 0.95f, cy - size * 0.78f,
                        cx + size * 0.95f, cy + size * 0.78f);
                canvas.drawArc(arc, -38, 252, false, paint);
                paint.setStyle(Paint.Style.FILL);
                drawArrowHead(canvas, cx + size * 0.86f, cy - size * 0.6f, size, paint);
                if (kind == G_REPEAT_ONE) {
                    paint.setTypeface(appTypeface(true));
                    paint.setTextSize(size * 1.05f);
                    String one = "1";
                    canvas.drawText(one, cx - paint.measureText(one) / 2,
                            cy + size * 0.38f, paint);
                }
                break;
            }
            case G_QUEUE: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                for (int i = 0; i < 3; i++) {
                    float y = cy - size * 0.72f + i * size * 0.52f;
                    canvas.drawLine(cx - size * 0.15f, y, cx + size * 0.95f, y, paint);
                }
                paint.setStyle(Paint.Style.FILL);
                float ty = cy + size * 0.72f;
                path.moveTo(cx - size * 0.95f, ty - size * 0.34f);
                path.lineTo(cx - size * 0.95f, ty + size * 0.34f);
                path.lineTo(cx - size * 0.38f, ty);
                path.close();
                canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawLine(cx - size * 0.15f, ty, cx + size * 0.95f, ty, paint);
                break;
            }
            case G_SLIDERS: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                float[] knobX = {0.35f, -0.4f, 0.55f};
                for (int i = 0; i < 3; i++) {
                    float y = cy - size * 0.68f + i * size * 0.68f;
                    canvas.drawLine(cx - size * 0.95f, y, cx + size * 0.95f, y, paint);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(C_SURFACE);
                    canvas.drawCircle(cx + knobX[i] * size, y, size * 0.3f, paint);
                    paint.setColor(color);
                    paint.setStyle(Paint.Style.STROKE);
                    canvas.drawCircle(cx + knobX[i] * size, y, size * 0.3f, paint);
                }
                break;
            }
            case G_CHEVRON_R:
            case G_CHEVRON_L:
            case G_CHEVRON_D:
            case G_CHEVRON_U: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                if (kind == G_CHEVRON_D || kind == G_CHEVRON_U) {
                    int dir = kind == G_CHEVRON_D ? 1 : -1;
                    path.moveTo(cx - size * 0.62f, cy - dir * size * 0.34f);
                    path.lineTo(cx, cy + dir * size * 0.42f);
                    path.lineTo(cx + size * 0.62f, cy - dir * size * 0.34f);
                } else {
                    int dir = kind == G_CHEVRON_R ? 1 : -1;
                    path.moveTo(cx - dir * size * 0.34f, cy - size * 0.66f);
                    path.lineTo(cx + dir * size * 0.42f, cy);
                    path.lineTo(cx - dir * size * 0.34f, cy + size * 0.66f);
                }
                canvas.drawPath(path, paint);
                break;
            }
            case G_GRIP: {
                // Drag-grip: two columns of three dots (reorder mode).
                paint.setStyle(Paint.Style.FILL);
                for (int col = -1; col <= 1; col += 2) {
                    for (int rowI = -1; rowI <= 1; rowI++) {
                        canvas.drawCircle(cx + col * size * 0.34f,
                                cy + rowI * size * 0.58f,
                                size * 0.16f, paint);
                    }
                }
                break;
            }
            case G_PLUS:
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawLine(cx - size * 0.8f, cy, cx + size * 0.8f, cy, paint);
                canvas.drawLine(cx, cy - size * 0.8f, cx, cy + size * 0.8f, paint);
                break;
            case G_X:
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawLine(cx - size * 0.62f, cy - size * 0.62f,
                        cx + size * 0.62f, cy + size * 0.62f, paint);
                canvas.drawLine(cx + size * 0.62f, cy - size * 0.62f,
                        cx - size * 0.62f, cy + size * 0.62f, paint);
                break;
            case G_CHECK:
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                path.moveTo(cx - size * 0.85f, cy + size * 0.05f);
                path.lineTo(cx - size * 0.28f, cy + size * 0.68f);
                path.lineTo(cx + size * 0.9f, cy - size * 0.72f);
                canvas.drawPath(path, paint);
                break;
            case G_SEARCH:
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawCircle(cx - size * 0.22f, cy - size * 0.22f, size * 0.66f, paint);
                canvas.drawLine(cx + size * 0.3f, cy + size * 0.3f,
                        cx + size * 0.92f, cy + size * 0.92f, paint);
                break;
            case G_NOTE: {
                paint.setStyle(Paint.Style.FILL);
                canvas.save();
                canvas.rotate(-18, cx - size * 0.42f, cy + size * 0.66f);
                canvas.drawOval(cx - size * 0.82f, cy + size * 0.38f,
                        cx - size * 0.02f, cy + size * 0.94f, paint);
                canvas.restore();
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(dp(1.8f), size * 0.19f));
                canvas.drawLine(cx - size * 0.06f, cy + size * 0.62f,
                        cx - size * 0.06f, cy - size * 0.92f, paint);
                path.moveTo(cx - size * 0.06f, cy - size * 0.92f);
                path.cubicTo(cx + size * 0.55f, cy - size * 0.78f,
                        cx + size * 0.72f, cy - size * 0.32f,
                        cx + size * 0.6f, cy + size * 0.08f);
                canvas.drawPath(path, paint);
                break;
            }
            case G_MIC: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                RectF capsule = new RectF(cx - size * 0.36f, cy - size * 0.95f,
                        cx + size * 0.36f, cy + size * 0.28f);
                canvas.drawRoundRect(capsule, size * 0.36f, size * 0.36f, paint);
                RectF arc = new RectF(cx - size * 0.72f, cy - size * 0.42f,
                        cx + size * 0.72f, cy + size * 0.62f);
                canvas.drawArc(arc, 15, 150, false, paint);
                canvas.drawLine(cx, cy + size * 0.62f, cx, cy + size * 0.95f, paint);
                break;
            }
            case G_DISC:
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawCircle(cx, cy, size * 0.92f, paint);
                canvas.drawCircle(cx, cy, size * 0.34f, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, size * 0.1f, paint);
                break;
            case G_PLAYLIST: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                for (int i = 0; i < 3; i++) {
                    float y = cy - size * 0.68f + i * size * 0.44f;
                    canvas.drawLine(cx - size * 0.95f, y, cx + size * 0.25f, y, paint);
                }
                drawGlyph(canvas, G_NOTE, cx + size * 0.52f, cy + size * 0.42f,
                        size * 0.52f, color, filled, paint);
                break;
            }
            case G_GRID: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                float cell = size * 0.78f;
                float gap = size * 0.3f;
                for (int r = 0; r < 2; r++) {
                    for (int c = 0; c < 2; c++) {
                        float x = cx - cell - gap / 2 + c * (cell + gap);
                        float y = cy - cell - gap / 2 + r * (cell + gap);
                        canvas.drawRoundRect(x, y, x + cell, y + cell,
                                size * 0.18f, size * 0.18f, paint);
                    }
                }
                break;
            }
            case G_LISTEN:
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawCircle(cx, cy, size * 0.94f, paint);
                drawGlyph(canvas, G_PLAY, cx + size * 0.08f, cy, size * 0.52f,
                        color, true, paint);
                break;
            case G_LIBRARY: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawRoundRect(cx - size * 0.92f, cy - size * 0.88f,
                        cx - size * 0.42f, cy + size * 0.88f, size * 0.12f, size * 0.12f, paint);
                canvas.drawRoundRect(cx - size * 0.28f, cy - size * 0.88f,
                        cx + size * 0.22f, cy + size * 0.88f, size * 0.12f, size * 0.12f, paint);
                canvas.save();
                canvas.rotate(14, cx + size * 0.58f, cy + size * 0.88f);
                canvas.drawRoundRect(cx + size * 0.36f, cy - size * 0.82f,
                        cx + size * 0.82f, cy + size * 0.88f, size * 0.12f, size * 0.12f, paint);
                canvas.restore();
                break;
            }
            case G_DOTS: {
                paint.setStyle(Paint.Style.FILL);
                for (int i = -1; i <= 1; i++) {
                    canvas.drawCircle(cx + i * size * 0.72f, cy, size * 0.17f, paint);
                }
                break;
            }
            case G_MOON: {
                // Crescent: outer arc swept the long way, inner arc back.
                path.addArc(new RectF(cx - size * 0.88f, cy - size * 0.92f,
                        cx + size * 0.88f, cy + size * 0.92f), 60, 240);
                path.arcTo(new RectF(cx - size * 0.28f, cy - size * 0.92f,
                        cx + size * 1.28f, cy + size * 0.72f), -108, -204);
                path.close();
                if (filled) {
                    paint.setStyle(Paint.Style.FILL);
                } else {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(stroke);
                }
                canvas.drawPath(path, paint);
                break;
            }
            case G_TRASH: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawLine(cx - size * 0.85f, cy - size * 0.62f,
                        cx + size * 0.85f, cy - size * 0.62f, paint);
                path.moveTo(cx - size * 0.62f, cy - size * 0.62f);
                path.lineTo(cx - size * 0.5f, cy + size * 0.88f);
                path.lineTo(cx + size * 0.5f, cy + size * 0.88f);
                path.lineTo(cx + size * 0.62f, cy - size * 0.62f);
                canvas.drawPath(path, paint);
                canvas.drawLine(cx - size * 0.3f, cy - size * 0.62f,
                        cx - size * 0.3f, cy - size * 0.92f, paint);
                canvas.drawLine(cx + size * 0.3f, cy - size * 0.62f,
                        cx + size * 0.3f, cy - size * 0.92f, paint);
                canvas.drawLine(cx - size * 0.3f, cy - size * 0.92f,
                        cx + size * 0.3f, cy - size * 0.92f, paint);
                break;
            }
            case G_WAVE: {
                paint.setStyle(Paint.Style.FILL);
                float[] heights = {0.45f, 0.95f, 0.62f, 1.0f, 0.5f};
                float barW = size * 0.24f;
                float gap = size * 0.17f;
                float x = cx - (heights.length * barW + (heights.length - 1) * gap) / 2;
                for (float h : heights) {
                    float bh = size * 1.7f * h;
                    canvas.drawRoundRect(x, cy - bh / 2, x + barW, cy + bh / 2,
                            barW / 2, barW / 2, paint);
                    x += barW + gap;
                }
                break;
            }
            case G_MIX: {
                // Automix: two S-curves crossing — one track fading out
                // as the next fades in, dots marking the four ends.
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                float w = size * 0.92f;
                float h = size * 0.66f;
                path.moveTo(cx - w, cy - h);
                path.cubicTo(cx - w * 0.1f, cy - h, cx + w * 0.1f, cy + h, cx + w, cy + h);
                canvas.drawPath(path, paint);
                path.reset();
                path.moveTo(cx - w, cy + h);
                path.cubicTo(cx - w * 0.1f, cy + h, cx + w * 0.1f, cy - h, cx + w, cy - h);
                canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.FILL);
                float dot = size * 0.17f;
                canvas.drawCircle(cx - w, cy - h, dot, paint);
                canvas.drawCircle(cx - w, cy + h, dot, paint);
                canvas.drawCircle(cx + w, cy - h, dot, paint);
                canvas.drawCircle(cx + w, cy + h, dot, paint);
                break;
            }
            case G_SETTINGS: {
                // Gear: eight rounded teeth, rim and hub, one stroke weight.
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    float x1 = cx + (float) Math.cos(a) * size * 0.66f;
                    float y1 = cy + (float) Math.sin(a) * size * 0.66f;
                    float x2 = cx + (float) Math.cos(a) * size * 0.95f;
                    float y2 = cy + (float) Math.sin(a) * size * 0.95f;
                    canvas.drawLine(x1, y1, x2, y2, paint);
                }
                canvas.drawCircle(cx, cy, size * 0.62f, paint);
                canvas.drawCircle(cx, cy, size * 0.24f, paint);
                break;
            }
            case G_INFO:
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawCircle(cx, cy, size * 0.92f, paint);
                canvas.drawLine(cx, cy - size * 0.08f, cx, cy + size * 0.52f, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy - size * 0.44f, size * 0.13f, paint);
                break;
            case G_REFRESH: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                RectF arc = new RectF(cx - size * 0.82f, cy - size * 0.82f,
                        cx + size * 0.82f, cy + size * 0.82f);
                canvas.drawArc(arc, -30, 290, false, paint);
                paint.setStyle(Paint.Style.FILL);
                // Arrow head at the arc start (upper right), pointing right-down.
                float ax = cx + size * 0.71f;
                float ay = cy - size * 0.41f;
                path.moveTo(ax + size * 0.34f, ay + size * 0.1f);
                path.lineTo(ax - size * 0.28f, ay - size * 0.3f);
                path.lineTo(ax - size * 0.18f, ay + size * 0.42f);
                path.close();
                canvas.drawPath(path, paint);
                break;
            }
            case G_SHIELD:
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                path.moveTo(cx, cy - size * 0.95f);
                path.cubicTo(cx + size * 0.45f, cy - size * 0.72f,
                        cx + size * 0.78f, cy - size * 0.68f,
                        cx + size * 0.78f, cy - size * 0.68f);
                path.cubicTo(cx + size * 0.78f, cy + size * 0.25f,
                        cx + size * 0.45f, cy + size * 0.72f, cx, cy + size * 0.95f);
                path.cubicTo(cx - size * 0.45f, cy + size * 0.72f,
                        cx - size * 0.78f, cy + size * 0.25f,
                        cx - size * 0.78f, cy - size * 0.68f);
                path.cubicTo(cx - size * 0.78f, cy - size * 0.68f,
                        cx - size * 0.45f, cy - size * 0.72f, cx, cy - size * 0.95f);
                path.close();
                canvas.drawPath(path, paint);
                path.reset();
                path.moveTo(cx - size * 0.34f, cy + size * 0.02f);
                path.lineTo(cx - size * 0.1f, cy + size * 0.3f);
                path.lineTo(cx + size * 0.38f, cy - size * 0.3f);
                canvas.drawPath(path, paint);
                break;
            case G_LAYERS: {
                // Stacked glass sheets (appearance / transparency).
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                for (int i = 0; i < 2; i++) {
                    float yy = cy - size * 0.34f + i * size * 0.62f;
                    path.reset();
                    path.moveTo(cx, yy - size * 0.42f);
                    path.lineTo(cx + size * 0.95f, yy);
                    path.lineTo(cx, yy + size * 0.42f);
                    path.lineTo(cx - size * 0.95f, yy);
                    path.close();
                    canvas.drawPath(path, paint);
                }
                break;
            }
            case G_STATS: {
                // Replay bars: three ascending rounded columns.
                paint.setStyle(Paint.Style.FILL);
                float barW = size * 0.42f;
                float base = cy + size * 0.88f;
                float[] heights = {0.62f, 1.12f, 1.72f};
                for (int i = 0; i < 3; i++) {
                    float x = cx + (i - 1) * size * 0.68f - barW / 2;
                    float h = size * heights[i];
                    canvas.drawRoundRect(x, base - h, x + barW, base,
                            barW / 2, barW / 2, paint);
                }
                break;
            }
            case G_SPARKLE: {
                // Four-point sparkle + a small companion star (Made
                // for You / smart mixes).
                paint.setStyle(Paint.Style.FILL);
                float r = size * 0.95f;
                float w = size * 0.26f;
                path.moveTo(cx, cy - r);
                path.quadTo(cx + w * 0.4f, cy - w * 0.4f, cx + r, cy);
                path.quadTo(cx + w * 0.4f, cy + w * 0.4f, cx, cy + r);
                path.quadTo(cx - w * 0.4f, cy + w * 0.4f, cx - r, cy);
                path.quadTo(cx - w * 0.4f, cy - w * 0.4f, cx, cy - r);
                path.close();
                canvas.drawPath(path, paint);
                float sx = cx + size * 0.78f;
                float sy = cy - size * 0.78f;
                float sr = size * 0.34f;
                float sw = size * 0.1f;
                path.reset();
                path.moveTo(sx, sy - sr);
                path.quadTo(sx + sw * 0.4f, sy - sw * 0.4f, sx + sr, sy);
                path.quadTo(sx + sw * 0.4f, sy + sw * 0.4f, sx, sy + sr);
                path.quadTo(sx - sw * 0.4f, sy + sw * 0.4f, sx - sr, sy);
                path.quadTo(sx - sw * 0.4f, sy - sw * 0.4f, sx, sy - sr);
                path.close();
                canvas.drawPath(path, paint);
                break;
            }
            case G_PIN: {
                // Push-pin: round head, collar, diagonal needle.
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawCircle(cx + size * 0.34f, cy - size * 0.34f,
                        size * 0.46f, paint);
                path.moveTo(cx + size * 0.05f, cy - size * 0.05f);
                path.lineTo(cx - size * 0.82f, cy + size * 0.82f);
                canvas.drawPath(path, paint);
                path.reset();
                path.moveTo(cx - size * 0.28f, cy + size * 0.28f);
                path.lineTo(cx + size * 0.28f, cy - size * 0.28f);
                canvas.drawPath(path, paint);
                if (filled) {
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(cx + size * 0.34f,
                            cy - size * 0.34f, size * 0.2f, paint);
                }
                break;
            }
            case G_CAR: {
                // Car: cabin arc, body bar, two wheels (Android Auto).
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                path.moveTo(cx - size * 0.62f, cy + size * 0.18f);
                path.lineTo(cx - size * 0.42f, cy - size * 0.42f);
                path.quadTo(cx - size * 0.36f, cy - size * 0.58f,
                        cx - size * 0.18f, cy - size * 0.58f);
                path.lineTo(cx + size * 0.22f, cy - size * 0.58f);
                path.quadTo(cx + size * 0.42f, cy - size * 0.58f,
                        cx + size * 0.5f, cy - size * 0.4f);
                path.lineTo(cx + size * 0.66f, cy + size * 0.18f);
                canvas.drawPath(path, paint);
                path.reset();
                path.moveTo(cx - size * 0.92f, cy + size * 0.18f);
                path.lineTo(cx + size * 0.92f, cy + size * 0.18f);
                path.lineTo(cx + size * 0.92f, cy + size * 0.52f);
                path.lineTo(cx - size * 0.92f, cy + size * 0.52f);
                path.close();
                canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx - size * 0.55f, cy + size * 0.66f,
                        size * 0.17f, paint);
                canvas.drawCircle(cx + size * 0.55f, cy + size * 0.66f,
                        size * 0.17f, paint);
                canvas.drawCircle(cx - size * 0.68f, cy + size * 0.34f,
                        size * 0.09f, paint);
                canvas.drawCircle(cx + size * 0.68f, cy + size * 0.34f,
                        size * 0.09f, paint);
                break;
            }
            case G_ALARM: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                // Bells.
                path.moveTo(cx - size * 0.95f, cy - size * 0.55f);
                path.quadTo(cx - size * 0.78f, cy - size * 0.98f,
                        cx - size * 0.42f, cy - size * 0.82f);
                canvas.drawPath(path, paint);
                path.reset();
                path.moveTo(cx + size * 0.95f, cy - size * 0.55f);
                path.quadTo(cx + size * 0.78f, cy - size * 0.98f,
                        cx + size * 0.42f, cy - size * 0.82f);
                canvas.drawPath(path, paint);
                // Face.
                canvas.drawCircle(cx, cy + size * 0.08f, size * 0.72f,
                        paint);
                // Hands: hour to ten, minute to two (wake-up time).
                path.reset();
                path.moveTo(cx, cy + size * 0.08f);
                path.lineTo(cx - size * 0.34f, cy - size * 0.18f);
                path.moveTo(cx, cy + size * 0.08f);
                path.lineTo(cx + size * 0.4f, cy - size * 0.34f);
                canvas.drawPath(path, paint);
                // Feet.
                path.reset();
                path.moveTo(cx - size * 0.48f, cy + size * 0.68f);
                path.lineTo(cx - size * 0.72f, cy + size * 0.95f);
                path.moveTo(cx + size * 0.48f, cy + size * 0.68f);
                path.lineTo(cx + size * 0.72f, cy + size * 0.95f);
                canvas.drawPath(path, paint);
                if (filled) {
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(cx, cy + size * 0.08f,
                            size * 0.11f, paint);
                }
                break;
            }
            case G_FOLDER: {
                // Playlist folder: tabbed outline, soft fill when active.
                path.moveTo(cx - size * 0.92f, cy + size * 0.78f);
                path.lineTo(cx - size * 0.92f, cy - size * 0.6f);
                path.quadTo(cx - size * 0.92f, cy - size * 0.78f,
                        cx - size * 0.74f, cy - size * 0.78f);
                path.lineTo(cx - size * 0.3f, cy - size * 0.78f);
                path.lineTo(cx - size * 0.1f, cy - size * 0.46f);
                path.lineTo(cx + size * 0.74f, cy - size * 0.46f);
                path.quadTo(cx + size * 0.92f, cy - size * 0.46f,
                        cx + size * 0.92f, cy - size * 0.28f);
                path.lineTo(cx + size * 0.92f, cy + size * 0.6f);
                path.quadTo(cx + size * 0.92f, cy + size * 0.78f,
                        cx + size * 0.74f, cy + size * 0.78f);
                path.close();
                if (filled) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setAlpha(72);
                    canvas.drawPath(path, paint);
                    paint.setAlpha(255);
                }
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                canvas.drawPath(path, paint);
                // Front flap line.
                path.reset();
                path.moveTo(cx - size * 0.92f, cy - size * 0.02f);
                path.lineTo(cx + size * 0.92f, cy - size * 0.02f);
                canvas.drawPath(path, paint);
                break;
            }
            default:
                break;
        }
    }

    private void drawArrowHead(Canvas canvas, float x, float y, float size, Paint paint) {
        Path head = new Path();
        head.moveTo(x + size * 0.16f, y);
        head.lineTo(x - size * 0.42f, y - size * 0.3f);
        head.lineTo(x - size * 0.42f, y + size * 0.3f);
        head.close();
        canvas.drawPath(head, paint);
    }

    /** A view that draws one glyph; optional active dot underneath. */
    final class IconView extends View {
        private int kind;
        private int color;
        private boolean filled;
        private boolean dot;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconView(int kind, int color, boolean filled) {
            super(MainActivity.this);
            this.kind = kind;
            this.color = color;
            this.filled = filled;
        }

        void setKind(int kind) {
            this.kind = kind;
            invalidate();
        }

        void setColor(int color) {
            this.color = color;
            invalidate();
        }

        void setFilled(boolean filled) {
            this.filled = filled;
            invalidate();
        }

        void setDot(boolean dot) {
            this.dot = dot;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float contentW = getWidth() - getPaddingLeft() - getPaddingRight();
            float contentH = getHeight() - getPaddingTop() - getPaddingBottom();
            float size = Math.min(contentW, contentH) * 0.38f;
            drawGlyph(canvas, kind,
                    getPaddingLeft() + contentW / 2f,
                    getPaddingTop() + contentH / 2f,
                    size, color, filled, paint);
            if (dot) {
                paint.reset();
                paint.setAntiAlias(true);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(C_ACCENT);
                canvas.drawCircle(getWidth() / 2f, getHeight() - dp(4), dp(2.2f), paint);
            }
        }
    }

    /**
     * Backdrop: pure black with a soft radial glow in the current
     * track's accent (top) and a whisper of brand red (bottom), so the
     * translucent glass surfaces have something to refract.
     */
    final class GlowView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int accent = C_ACCENT;

        GlowView() {
            super(MainActivity.this);
        }

        void setAccent(int color) {
            if (color != accent) {
                accent = color;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawColor(C_BG);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            int glowColor = withAlpha(accent, C_LIGHT_THEME ? 42 : 84);
            paint.setShader(new RadialGradient(w * 0.82f, -h * 0.08f, w * 0.95f,
                    glowColor, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h * 0.62f, paint);
            paint.setShader(new RadialGradient(w * 0.05f, h * 1.04f, w * 0.85f,
                    withAlpha(C_GLOW, C_LIGHT_THEME ? 30 : 52),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP));
            canvas.drawRect(0, h * 0.45f, w, h, paint);
            paint.setShader(null);
        }
    }

    /** ImageView that stays square. */
    final class SquareImageView extends ImageView {
        SquareImageView() {
            super(MainActivity.this);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = MeasureSpec.getSize(heightSpec);
            int size = MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY
                    && height > 0 ? Math.min(width, height) : width;
            int spec = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY);
            super.onMeasure(spec, spec);
        }
    }

    interface OnSeek {
        void onSeek(float fraction);
    }

    interface OnToggle {
        void onToggle(boolean on);
    }

    /** Thin progress bar, optionally draggable (Now Playing). */
    final class ProgressView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float fraction;
        private boolean dragging;
        private OnSeek listener;
        private int fillColor = C_TEXT;

        ProgressView() {
            super(MainActivity.this);
        }

        void setFraction(float fraction) {
            this.fraction = Math.max(0f, Math.min(1f, fraction));
            invalidate();
        }

        void setFillColor(int color) {
            fillColor = color;
            invalidate();
        }

        void setOnSeek(OnSeek listener) {
            this.listener = listener;
            setClickable(true);
        }

        boolean isDragging() {
            return dragging;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cy = getHeight() / 2f;
            float trackH = listener == null ? dp(2.5f) : dp(5);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(withAlpha(C_TEXT, 52));
            canvas.drawRoundRect(0, cy - trackH / 2, getWidth(), cy + trackH / 2,
                    trackH / 2, trackH / 2, paint);
            float fillX = getWidth() * fraction;
            paint.setColor(fillColor);
            if (fillX > 0) {
                canvas.drawRoundRect(0, cy - trackH / 2, fillX, cy + trackH / 2,
                        trackH / 2, trackH / 2, paint);
            }
            if (dragging) {
                paint.setColor(C_TEXT);
                canvas.drawCircle(fillX, cy, dp(9), paint);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (listener == null) {
                return super.onTouchEvent(event);
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_MOVE:
                    dragging = true;
                    setFraction(event.getX() / Math.max(1f, getWidth()));
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    dragging = false;
                    setFraction(event.getX() / Math.max(1f, getWidth()));
                    listener.onSeek(fraction);
                    haptic(this);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    invalidate();
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }
    }

    /** iOS-style switch. */
    final class ToggleView extends View {
        private boolean on;
        private String a11yLabel;
        private float anim;
        private OnToggle listener;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ToggleView(boolean initial) {
            super(MainActivity.this);
            on = initial;
            anim = on ? 1f : 0f;
            setOnClickListener(v -> {
                on = !on;
                haptic(v);
                refreshA11y();
                animateKnob();
                if (listener != null) {
                    listener.onToggle(on);
                }
            });
        }

        void setOnToggle(OnToggle listener) {
            this.listener = listener;
        }

        void setA11yLabel(String label) {
            a11yLabel = label;
            refreshA11y();
        }

        private void refreshA11y() {
            if (a11yLabel != null) {
                setContentDescription(a11yLabel + ", "
                        + L10n.tr(on ? "On" : "Off"));
            }
            setSelected(on);
        }

        void setOn(boolean value) {
            if (on != value) {
                on = value;
                refreshA11y();
                animateKnob();
            }
        }

        private void animateKnob() {
            final float from = anim;
            final float to = on ? 1f : 0f;
            final long start = SystemClock.uptimeMillis();
            postOnAnimation(new Runnable() {
                @Override
                public void run() {
                    float t = Math.min(1f, (SystemClock.uptimeMillis() - start) / 200f);
                    anim = from + (to - from) * t;
                    invalidate();
                    if (t < 1f) {
                        postOnAnimation(this);
                    }
                }
            });
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            // v0.27.0: always draw a standard 52x32 switch centered in
            // whatever box the row gave us. Before, a 52x48 box drew a
            // giant white knob and the state was unreadable. ON is the
            // accent color, OFF is a dull gray track with a hairline
            // border, so the state reads at a glance in every theme.
            float trackW = Math.min(getWidth(), dp(52));
            float trackH = Math.min(getHeight(), dp(32));
            float left = (getWidth() - trackW) / 2f;
            float top = (getHeight() - trackH) / 2f;
            int offTrack = blend(C_SURFACE_2, C_TERTIARY, 0.35f);
            int track = blend(offTrack, C_ACCENT, anim);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(track);
            canvas.drawRoundRect(left, top, left + trackW, top + trackH,
                    trackH / 2, trackH / 2, paint);
            if (anim < 1f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(1)));
                paint.setColor(withAlpha(C_TEXT,
                        Math.round(70 * (1f - anim))));
                float inset = paint.getStrokeWidth() / 2f;
                canvas.drawRoundRect(left + inset, top + inset,
                        left + trackW - inset, top + trackH - inset,
                        trackH / 2, trackH / 2, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            float knobR = trackH / 2 - dp(3);
            float knobX = left + trackH / 2
                    + anim * (trackW - trackH);
            paint.setColor(Color.WHITE);
            paint.setShadowLayer(dp(3), 0, dp(1), Color.argb(90, 0, 0, 0));
            canvas.drawCircle(knobX, top + trackH / 2, knobR, paint);
            paint.clearShadowLayer();
        }
    }

    private int blend(int a, int b, float t) {
        return Color.rgb(
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    private int darken(int color, float factor) {
        return Color.rgb(
                Math.round(Color.red(color) * factor),
                Math.round(Color.green(color) * factor),
                Math.round(Color.blue(color) * factor));
    }

    // ============================================================ bottom sheets

    /** Fully opaque sheet surface (v0.28.1): same gradient family as
     *  the glass surfaces, but alpha 255 so nothing underneath shows. */
    private GradientDrawable opaqueSheetBg(float radiusDp) {
        int top = blend(C_SURFACE, C_TEXT, C_LIGHT_THEME ? 0.02f : 0.06f);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, C_SURFACE});
        bg.setCornerRadius(dp(radiusDp));
        bg.setStroke(Math.max(1, dp(0.75f)),
                withAlpha(C_TEXT, C_LIGHT_THEME ? 26 : 34));
        return bg;
    }

    private LinearLayout sheetContainer() {
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(opaqueSheetBg(20));
        sheet.setPadding(dp(20), dp(16), dp(20), dp(24));
        // Grabber.
        View grabber = new View(this);
        grabber.setBackground(roundedBg(withAlpha(C_TERTIARY, 150), 3));
        LinearLayout.LayoutParams grabberParams = new LinearLayout.LayoutParams(dp(38), dp(5));
        grabberParams.gravity = Gravity.CENTER_HORIZONTAL;
        grabberParams.bottomMargin = dp(16);
        sheet.addView(grabber, grabberParams);
        return sheet;
    }

    private void showSheet(View sheetContent) {
        sheetHost.removeAllViews();
        View dim = new View(this);
        dim.setBackgroundColor(Color.argb(C_LIGHT_THEME ? 110 : 150, 0, 0, 0));
        dim.setOnClickListener(v -> {
            if (onboardingShown) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean(PREF_ASKED_AUDIO, true).apply();
                maybeRequestNotifications();
            }
            dismissSheet();
        });
        sheetHost.addView(dim, matchParent());
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        params.leftMargin = dp(12);
        params.rightMargin = dp(12);
        params.bottomMargin = dp(12);
        sheetHost.addView(sheetContent, params);
        sheetHost.setVisibility(View.VISIBLE);
        sheetContent.setTranslationY(dp(80));
        sheetContent.setAlpha(1f);
        sheetContent.animate().translationY(0).setDuration(260).start();
    }

    private void dismissSheet() {
        sheetHost.setVisibility(View.GONE);
        sheetHost.removeAllViews();
        if (onboardingShown) {
            onboardingShown = false;
        }
    }

    private View sheetOption(int glyph, String label, int color, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(12), dp(4), dp(12));
        row.setMinimumHeight(dp(48));
        IconView icon = new IconView(glyph, color, false);
        row.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView text = text(label, 17, color, false);
        text.setPadding(dp(16), 0, 0, 0);
        row.addView(text);
        row.setOnClickListener(v -> {
            haptic(v);
            action.run();
        });
        hideFromA11y(icon);
        hideFromA11y(text);
        labelA11y(row, L10n.tr(label));
        return row;
    }

    /** Track context options: favorite, add to playlist, remove (in playlist). */
    private void showTrackOptions(PlayerEngine.Track track, String playlistName) {
        LinearLayout sheet = sheetContainer();
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(10));
        header.addView(artView(track, 8), new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, 0, 0);
        titles.addView(singleLine(track.title, 17, C_TEXT, true));
        TextView sub = singleLine(track.artist
                + (track.album != null && !track.album.isEmpty() ? " — " + track.album : ""),
                13, C_SECONDARY, false);
        sub.setPadding(0, dp(3), 0, 0);
        titles.addView(sub);
        header.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sheet.addView(header);
        sheet.addView(hairline(0));

        sheet.addView(sheetOption(G_NEXT, "Play Next", C_TEXT, () -> {
            int result = engine.playNext(track);
            dismissSheet();
            toast(result == PlayerEngine.QUEUE_STARTED
                    ? "Playing now: " + track.title
                    : "Playing next: " + track.title);
            if (queueHost.getVisibility() == View.VISIBLE) {
                buildQueue();
            }
            updateNowPlaying();
        }));
        sheet.addView(hairline(44));
        sheet.addView(sheetOption(G_QUEUE, "Add to Queue", C_TEXT, () -> {
            int result = engine.addToQueue(track);
            dismissSheet();
            toast(result == PlayerEngine.QUEUE_STARTED
                    ? "Playing now: " + track.title
                    : "Added to queue: " + track.title);
            if (queueHost.getVisibility() == View.VISIBLE) {
                buildQueue();
            }
            updateNowPlaying();
        }));
        sheet.addView(hairline(44));
        boolean favorite = engine.isFavorite(track);
        sheet.addView(sheetOption(G_HEART,
                favorite ? "Remove from Favorites" : "Add to Favorites",
                C_TEXT, () -> {
                    engine.toggleFavorite(track);
                    dismissSheet();
                    notifyLiveAdapters();
                    updateNowPlaying();
                    if (!stack.isEmpty()
                            && "favorites".equals(stack.get(stack.size() - 1).id)) {
                        refreshTopScreen();
                    }
                }));
        sheet.addView(hairline(44));
        boolean pinned = engine.isPinned(track);
        sheet.addView(sheetOption(G_PIN,
                pinned ? "Unpin from Library" : "Pin to Library",
                C_TEXT, () -> {
                    engine.togglePin(track);
                    dismissSheet();
                    notifyLiveAdapters();
                    if (!stack.isEmpty()) {
                        String top = stack.get(stack.size() - 1).id;
                        if ("library".equals(top) || "pinned".equals(top)) {
                            refreshTopScreen();
                        }
                    }
                }));
        sheet.addView(hairline(44));
        sheet.addView(sheetOption(G_ALARM, "Set as wake-up song",
                C_TEXT, () -> {
                    WakeAlarm.saveTrack(this, track);
                    WakeAlarm.save(this, true, WakeAlarm.hour(this),
                            WakeAlarm.minute(this),
                            WakeAlarm.repeatDaily(this),
                            WakeAlarm.SOURCE_SONG,
                            WakeAlarm.fadeIn(this),
                            WakeAlarm.vibrate(this));
                    dismissSheet();
                    toast("Wake-up song set · alarm "
                            + WakeAlarm.formatTime(this));
                }));
        sheet.addView(hairline(44));
        sheet.addView(sheetOption(G_SPARKLE, "Play more like this", C_TEXT,
                () -> {
                    dismissSheet();
                    openSmartMix(PlayerEngine.MIX_LIKE_THIS, track,
                            currentTabLabel());
                }));
        sheet.addView(hairline(44));
        sheet.addView(sheetOption(G_PLAYLIST, "Add to Playlist…", C_TEXT,
                () -> showAddToPlaylist(track)));
        if (playlistName != null) {
            sheet.addView(hairline(44));
            sheet.addView(sheetOption(G_X, "Remove from this Playlist", C_ACCENT, () -> {
                engine.removeFromPlaylist(playlistName, track);
                dismissSheet();
                refreshTopScreen();
            }));
        }
        sheet.addView(hairline(0));
        TextView cancel = text("Cancel", 17, C_ACCENT, true);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(15), 0, dp(2));
        cancel.setOnClickListener(v -> dismissSheet());
        sheet.addView(cancel);
        showSheet(sheet);
    }

    private void showAddToPlaylist(PlayerEngine.Track track) {
        LinearLayout sheet = sheetContainer();
        TextView title = text("Add to Playlist", 20, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(8));
        sheet.addView(title);
        List<String> names = engine.playlistNames();
        if (names != null) {
            for (String name : names) {
                final String playlist = name;
                sheet.addView(sheetOption(G_PLAYLIST, playlist, C_TEXT, () -> {
                    engine.addToPlaylist(playlist, track);
                    dismissSheet();
                    toast("Added to " + playlist);
                }));
                sheet.addView(hairline(44));
            }
        }
        sheet.addView(sheetOption(G_PLUS, "New Playlist…", C_ACCENT, () ->
                showNameInput("New Playlist", "Playlist name", name -> {
                    if (engine.createPlaylist(name)) {
                        engine.addToPlaylist(name, track);
                        dismissSheet();
                        toast("Added to " + name);
                        refreshTopScreen();
                    } else {
                        toast("A playlist with that name already exists");
                    }
                })));
        showSheet(sheet);
    }

    private interface NameCallback {
        void onName(String name);
    }

    private void showNameInput(String title, String hint, NameCallback callback) {
        showNameInput(title, hint, "", "Create", callback);
    }

    private void showNameInput(String title, String hint, String initial,
                               String buttonLabel, NameCallback callback) {
        LinearLayout sheet = sheetContainer();
        TextView heading = text(title, 20, C_TEXT, true);
        heading.setPadding(0, 0, 0, dp(14));
        sheet.addView(heading);
        EditText input = new EditText(this);
        input.setHint(L10n.tr(hint));
        input.setHintTextColor(C_TERTIARY);
        styleInput(input, 17, false);
        input.setSingleLine(true);
        input.setBackground(glassBg(12));
        input.setPadding(dp(16), dp(12), dp(16), dp(12));
        input.setMinimumHeight(dp(48));
        if (initial != null && !initial.isEmpty()) {
            input.setText(initial);
            input.setSelection(initial.length());
        }
        sheet.addView(input);
        TextView create = accentButton(buttonLabel);
        LinearLayout.LayoutParams createParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        createParams.topMargin = dp(16);
        create.setOnClickListener(v -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty()) {
                toast("Give it a name first");
                return;
            }
            callback.onName(name);
        });
        sheet.addView(create, createParams);
        showSheet(sheet);
        input.requestFocus();
    }

    private void showConfirm(String title, String message, String confirmLabel,
                             Runnable action) {
        LinearLayout sheet = sheetContainer();
        TextView heading = text(title, 20, C_TEXT, true);
        sheet.addView(heading);
        TextView body = text(message, 15, C_SECONDARY, false);
        body.setPadding(0, dp(8), 0, dp(18));
        body.setLineSpacing(dp(3), 1f);
        sheet.addView(body);
        TextView confirm = accentButton(confirmLabel);
        confirm.setOnClickListener(v -> {
            dismissSheet();
            action.run();
        });
        sheet.addView(confirm, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));
        TextView cancel = text("Cancel", 16, C_ACCENT, false);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(15), 0, dp(2));
        cancel.setOnClickListener(v -> dismissSheet());
        sheet.addView(cancel);
        showSheet(sheet);
    }

    // ============================================================ chips & sliders

    /** Horizontally scrolling chip row; returns the row for selection updates. */
    private LinearLayout chipRow(List<String> labels, String selected,
                                 java.util.function.Consumer<String> onPick) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(2), dp(2), dp(2), dp(2));
        for (String label : labels) {
            TextView chip = text(label, 13, C_TEXT, false);
            chip.setPadding(dp(16), dp(12), dp(16), dp(12));
            chip.setMinimumHeight(dp(48));
            chip.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.rightMargin = dp(8);
            chip.setTag(label);
            chip.setOnClickListener(v -> {
                haptic(v);
                onPick.accept(label);
            });
            row.addView(chip, params);
        }
        scroll.addView(row);
        updateChipSelection(row, selected);
        // Keep the selected chip on screen (filter rows rebuild on
        // every pick, which would otherwise reset the scroll).
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (selected != null && selected.equals(child.getTag())) {
                final View target = child;
                scroll.post(() -> scroll.smoothScrollTo(
                        Math.max(0, target.getLeft() - dp(18)), 0));
                break;
            }
        }
        // Wrap so callers add one view; tag carries the inner row.
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.addView(scroll);
        wrapper.setTag(row);
        return wrapper;
    }

    private void updateChipSelection(LinearLayout row, String selected) {
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (child instanceof TextView) {
                boolean isSelected = selected != null && selected.equals(child.getTag());
                ((TextView) child).setTextColor(isSelected ? C_ON_ACCENT : C_SECONDARY);
                child.setBackground(isSelected ? roundedBg(C_ACCENT, 16) : glassBg(16));
                child.setSelected(isSelected);
                child.setContentDescription(L10n.tr(String.valueOf(child.getTag()))
                        + ", " + L10n.tr(isSelected
                                ? "Selected" : "Not selected"));
            }
        }
    }

    private SeekBar styledSeekBar(int max, int progress) {
        return styledSeekBar(max, progress, false);
    }

    private SeekBar styledSeekBar(int max, int progress, boolean dark) {
        SeekBar bar = new SeekBar(this);
        bar.setMax(max);
        bar.setProgress(progress);
        bar.setPadding(dp(6), dp(12), dp(6), dp(12));
        bar.setMinimumHeight(dp(48));

        GradientDrawable trackBg = roundedBg(
                dark ? ED_SURFACE_2 : C_SURFACE_2, 3);
        trackBg.setSize(0, dp(5));
        GradientDrawable trackFill = roundedBg(C_ACCENT, 3);
        trackFill.setSize(0, dp(5));
        ClipDrawable clip = new ClipDrawable(trackFill, Gravity.START,
                ClipDrawable.HORIZONTAL);
        LayerDrawable layers = new LayerDrawable(
                new android.graphics.drawable.Drawable[]{trackBg, clip});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        bar.setProgressDrawable(layers);

        GradientDrawable thumb = circleBg(dark ? ED_TEXT : C_TEXT);
        thumb.setSize(dp(22), dp(22));
        thumb.setStroke(Math.max(1, dp(0.5f)), withAlpha(C_BG, 70));
        bar.setThumb(thumb);
        bar.setThumbOffset(dp(11));
        return bar;
    }

    private interface SliderCallback {
        void onValue(int progress);
    }

    /** Label + value + slider block used across Audio Effects. */
    private LinearLayout sliderBlock(String label, int max, int progress,
                                     java.util.function.Function<Integer, String> format,
                                     SliderCallback callback) {
        return sliderBlock(label, max, progress, format, callback, null);
    }

    private LinearLayout sliderBlock(String label, int max, int progress,
                                     java.util.function.Function<Integer, String> format,
                                     SliderCallback callback, Runnable onStop) {
        return sliderBlock(label, max, progress, format, callback, onStop,
                false);
    }

    private LinearLayout sliderBlock(String label, int max, int progress,
                                     java.util.function.Function<Integer, String> format,
                                     SliderCallback callback, Runnable onStop,
                                     boolean dark) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(0, dp(8), 0, dp(4));
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        TextView name = text(label, 15, dark ? ED_TEXT : C_TEXT, false);
        header.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView value = text(format.apply(progress), 13,
                dark ? ED_SECONDARY : C_SECONDARY, false);
        header.addView(value);
        block.addView(header);
        SeekBar bar = styledSeekBar(max, progress, dark);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                value.setText(L10n.tr(format.apply(p)));
                if (fromUser) {
                    callback.onValue(p);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (onStop != null) {
                    onStop.run();
                }
            }
        });
        block.addView(bar);
        block.setTag(bar);
        return block;
    }

    // ================================================================ navigation

    private void switchTab(int tab) {
        int previousTab = currentTab;
        currentTab = tab;
        stack.clear();
        liveAdapters.clear();
        Screen rootScreen;
        switch (tab) {
            case TAB_LIBRARY:
                rootScreen = new Screen("library", this::buildLibrary, true);
                break;
            case TAB_MIX:
                rootScreen = new Screen("mix", this::buildMix, false);
                break;
            case TAB_SEARCH:
                rootScreen = new Screen("search", this::buildSearch, false);
                break;
            case TAB_SETTINGS:
                rootScreen = new Screen("settings", this::buildSettings, false);
                break;
            case TAB_LISTEN:
            default:
                rootScreen = new Screen("listen", this::buildListenNow, true);
                break;
        }
        stack.add(rootScreen);
        contentHost.removeAllViews();
        contentHost.addView(rootScreen.view, matchParent());
        updateTabBar();
        if (tab != previousTab) {
            int direction = tab > previousTab ? 1 : -1;
            if (L10n.isArabic()) {
                direction = -direction;
            }
            rootScreen.view.setTranslationX(dp(28) * direction);
            rootScreen.view.setAlpha(0f);
            rootScreen.view.animate().translationX(0).alpha(1f)
                    .setDuration(240)
                    .setInterpolator(new DecelerateInterpolator(1.6f))
                    .start();
            IconView icon = tabIcons[tab];
            if (icon != null) {
                icon.setScaleX(0.75f);
                icon.setScaleY(0.75f);
                icon.animate().scaleX(1f).scaleY(1f).setDuration(260)
                        .setInterpolator(new DecelerateInterpolator(2f))
                        .start();
            }
        }
        if (tab == TAB_MIX) {
            // Analyze in the background: current, upcoming, then the
            // rest of the library. Cached tracks are skipped.
            engine.startAutoAnalysis(false);
            updateAnalysisProgress();
        }
    }

    private void pushScreen(Screen screen) {
        if (screen.view.getBackground() == null) {
            screen.view.setBackgroundColor(C_BG);
        }
        stack.add(screen);
        contentHost.removeAllViews();
        contentHost.addView(screen.view, matchParent());
        screen.view.setTranslationX(dp(40) * (L10n.isArabic() ? -1 : 1));
        screen.view.setAlpha(0f);
        screen.view.setScaleX(0.985f);
        screen.view.setScaleY(0.985f);
        screen.view.animate().translationX(0).alpha(1f)
                .scaleX(1f).scaleY(1f).setDuration(240)
                .setInterpolator(new DecelerateInterpolator(1.6f)).start();
    }

    private void popScreen() {
        if (stack.size() <= 1) {
            return;
        }
        stack.remove(stack.size() - 1);
        Screen top = stack.get(stack.size() - 1);
        // Rebuild the revealed screen so counts/highlights are fresh.
        liveAdapters.clear();
        top.view = top.factory.get();
        contentHost.removeAllViews();
        contentHost.addView(top.view, matchParent());
        top.view.setTranslationX(-dp(24) * (L10n.isArabic() ? -1 : 1));
        top.view.setAlpha(0f);
        top.view.setScaleX(0.99f);
        top.view.setScaleY(0.99f);
        top.view.animate().translationX(0).alpha(1f)
                .scaleX(1f).scaleY(1f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator(1.6f)).start();
    }

    private LinearLayout buildTabBar() {
        LinearLayout bar = new LinearLayout(this);
        tabBar = bar;
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackground(glassBg(28));
        bar.setElevation(dp(12));
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        barParams.leftMargin = dp(12);
        barParams.rightMargin = dp(12);
        barParams.topMargin = dp(2);
        barParams.bottomMargin = dp(10);
        bar.setLayoutParams(barParams);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(6), dp(6), dp(6), dp(6));
        String[] labels = {"Listen Now", "Library", "Mix", "Search", "Settings"};
        int[] glyphs = {G_LISTEN, G_LIBRARY, G_MIX, G_SEARCH, G_SETTINGS};
        for (int i = 0; i < 5; i++) {
            final int tab = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(dp(54));
            item.setPadding(dp(1), dp(7), dp(1), dp(7));
            tabItems[i] = item;
            tabIcons[i] = new IconView(glyphs[i], C_SECONDARY, false);
            LinearLayout.LayoutParams iconParams =
                    new LinearLayout.LayoutParams(dp(24), dp(24));
            iconParams.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(tabIcons[i], iconParams);
            // v0.27.0: label spans the whole cell and centers its text
            // under the icon. A wrap-content label wider than the cell
            // ("Listen Now", "Settings") used to sit off-center and
            // hug the capsule edge.
            tabLabels[i] = text(labels[i], 10.5f, C_SECONDARY, false);
            tabLabels[i].setSingleLine(true);
            tabLabels[i].setEllipsize(TextUtils.TruncateAt.END);
            tabLabels[i].setGravity(Gravity.CENTER);
            tabLabels[i].setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            tabLabels[i].setPadding(dp(1), dp(4), dp(1), 0);
            LinearLayout.LayoutParams labelParams =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            labelParams.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(tabLabels[i], labelParams);
            item.setOnClickListener(v -> {
                haptic(v);
                if (tab != currentTab || stack.size() > 1) {
                    switchTab(tab);
                }
            });
            LinearLayout.LayoutParams itemParams =
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            itemParams.leftMargin = dp(1);
            itemParams.rightMargin = dp(1);
            row.addView(item, itemParams);
        }
        bar.addView(row);
        return bar;
    }

    private void updateTabBar() {
        String[] labels = {"Listen Now", "Library", "Mix", "Search",
                "Settings"};
        for (int i = 0; i < 5; i++) {
            int color = i == currentTab ? C_ACCENT : C_SECONDARY;
            tabIcons[i].setColor(color);
            tabLabels[i].setTextColor(color);
            if (tabItems[i] != null) {
                boolean selected = i == currentTab;
                tabItems[i].setSelected(selected);
                tabItems[i].setBackground(selected
                        ? glassAccentBg(20) : null);
                tabItems[i].setContentDescription(L10n.tr(labels[i])
                        + ", " + L10n.tr(selected
                                ? "Selected" : "Not selected"));
                hideFromA11y(tabIcons[i]);
                hideFromA11y(tabLabels[i]);
            }
        }
    }

    // ================================================================ mini player

    private View buildMiniPlayer() {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(12), dp(8), dp(12), dp(8));
        miniPlayer = new LinearLayout(this);
        miniPlayer.setOrientation(LinearLayout.HORIZONTAL);
        miniPlayer.setGravity(Gravity.CENTER_VERTICAL);
        miniPlayer.setBackground(glassBg(22));
        // v0.27.0: extra bottom padding so the artist line never
        // sticks to the progress bar along the card's bottom edge.
        miniPlayer.setPadding(dp(10), dp(10), dp(6), dp(17));
        miniPlayer.setElevation(dp(10));

        miniArt = new ImageView(this);
        miniArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        roundCorners(miniArt, 12);
        miniPlayer.addView(miniArt, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, dp(6), 0);
        miniTitle = singleLine("", 15.5f, C_TEXT, true);
        miniArtist = singleLine("", 13, C_SECONDARY, false);
        miniArtist.setPadding(0, dp(3), 0, dp(2));
        titles.addView(miniTitle);
        titles.addView(miniArtist);
        miniPlayer.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        miniPlayIcon = new IconView(G_PLAY, C_ON_ACCENT, true);
        miniPlayIcon.setBackground(circleBg(C_ACCENT));
        miniPlayIcon.setElevation(dp(4));
        miniPlayIcon.setPadding(dp(13), dp(13), dp(13), dp(13));
        miniPlayIcon.setContentDescription(L10n.tr("Play"));
        miniPlayIcon.setOnClickListener(v -> {
            haptic(v);
            engine.toggle();
        });
        miniPlayer.addView(miniPlayIcon, new LinearLayout.LayoutParams(dp(48), dp(48)));

        IconView next = new IconView(G_NEXT, C_TEXT, true);
        next.setPadding(dp(12), dp(12), dp(12), dp(12));
        next.setContentDescription(L10n.tr("Next"));
        next.setOnClickListener(v -> {
            haptic(v);
            engine.next(false);
        });
        miniPlayer.addView(next, new LinearLayout.LayoutParams(dp(48), dp(48)));

        miniPlayer.setOnClickListener(v -> openNowPlaying());
        wrap.addView(miniPlayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        miniProgress = new ProgressView();
        miniProgress.setFillColor(C_ACCENT);
        // v0.27.0: progress sits on the card's bottom edge (wrap
        // padding is 8dp), clear of the artist text above it and
        // inset from both ends so it does not run under the art.
        FrameLayout.LayoutParams progressParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.BOTTOM);
        progressParams.leftMargin = dp(36);
        progressParams.rightMargin = dp(36);
        progressParams.bottomMargin = dp(8);
        wrap.addView(miniProgress, progressParams);
        return wrap;
    }

    private void updateMiniPlayer() {
        PlayerEngine.Track track = engine.currentTrack();
        if (track == null || miniPlayer == null) {
            return;
        }
        bindArt(miniArt, track, () -> {
            if (glow != null) {
                glow.setAccent(cachedAccent(engine.currentTrack()));
            }
        });
        if (glow != null) {
            glow.setAccent(cachedAccent(track));
        }
        miniTitle.setText(track.title);
        miniArtist.setText(track.artist);
        miniPlayIcon.setKind(engine.isPlaying() ? G_PAUSE : G_PLAY);
        miniPlayIcon.setContentDescription(
                L10n.tr(engine.isPlaying() ? "Pause" : "Play"));
        miniPlayer.setContentDescription(L10n.tr("Now playing") + ": "
                + track.title + " · " + track.artist);
        updateProgressViews();
    }

    // ================================================================ headers

    private LinearLayout screenRoot() {
        LinearLayout rootView = new LinearLayout(this);
        rootView.setOrientation(LinearLayout.VERTICAL);
        // Transparent: the accent glow backdrop shows through the glass.
        return rootView;
    }

    private ScrollView scrollOf(View content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content);
        return scroll;
    }

    /** Large title header, optionally with a right-side action view. */
    private LinearLayout largeHeader(String title, View rightAction) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.BOTTOM);
        header.setPadding(dp(20), dp(12), dp(20), dp(16));
        TextView heading = text(title, 30, C_TEXT, true);
        header.addView(heading, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (rightAction != null) {
            header.addView(rightAction);
        }
        return header;
    }

    /** Back chevron + small parent label, then a large title. */
    private LinearLayout detailHeader(String title, String backLabel) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(12), dp(4), dp(20), dp(4));
        LinearLayout back = new LinearLayout(this);
        back.setOrientation(LinearLayout.HORIZONTAL);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setPadding(0, dp(8), dp(16), dp(8));
        back.setMinimumHeight(dp(48));
        IconView chevron = new IconView(L10n.isArabic() ? G_CHEVRON_R : G_CHEVRON_L, C_ACCENT, false);
        back.addView(chevron, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView label = text(backLabel, 15, C_ACCENT, false);
        back.addView(label);
        back.setOnClickListener(v -> {
            haptic(v);
            popScreen();
        });
        back.setContentDescription(L10n.tr("Back to") + " "
                + L10n.tr(backLabel));
        hideFromA11y(chevron);
        hideFromA11y(label);
        header.addView(back);
        TextView heading = text(title, 28, C_TEXT, true);
        heading.setPadding(dp(8), dp(4), 0, dp(8));
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(heading);
        return header;
    }

    private LinearLayout sectionHeader(String title, String actionLabel, Runnable action) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.BOTTOM);
        header.setPadding(dp(20), dp(28), dp(20), dp(10));
        TextView heading = text(title, 22, C_TEXT, true);
        header.addView(heading, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (actionLabel != null && action != null) {
            TextView link = text(actionLabel, 15, C_ACCENT, false);
            link.setPadding(dp(8), dp(8), 0, dp(8));
            link.setOnClickListener(v -> action.run());
            header.addView(link);
        }
        return header;
    }

    private TextView emptyState(String message) {
        TextView empty = text(message, 15, C_SECONDARY, false);
        empty.setGravity(Gravity.CENTER);
        empty.setBackground(glassBg(20));
        empty.setPadding(dp(32), dp(32), dp(32), dp(36));
        int medallion = Math.max(1, dp(64));
        Bitmap badge = Bitmap.createBitmap(medallion, medallion,
                Bitmap.Config.ARGB_8888);
        Canvas badgeCanvas = new Canvas(badge);
        Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        badgePaint.setColor(withAlpha(C_ACCENT, C_LIGHT_THEME ? 34 : 46));
        badgeCanvas.drawCircle(medallion / 2f, medallion / 2f,
                medallion / 2f, badgePaint);
        badgePaint.setStyle(Paint.Style.STROKE);
        badgePaint.setStrokeWidth(Math.max(1f, dp(1)));
        badgePaint.setColor(withAlpha(C_ACCENT, 110));
        badgeCanvas.drawCircle(medallion / 2f, medallion / 2f,
                medallion / 2f - dp(1), badgePaint);
        drawGlyph(badgeCanvas, G_NOTE, medallion / 2f, medallion / 2f,
                medallion * 0.26f, C_ACCENT, true, new Paint());
        BitmapDrawable badgeDrawable =
                new BitmapDrawable(getResources(), badge);
        badgeDrawable.setBounds(0, 0, medallion, medallion);
        empty.setCompoundDrawables(null, badgeDrawable, null, null);
        empty.setCompoundDrawablePadding(dp(16));
        empty.setLineSpacing(dp(6), 1f);
        ViewGroup.MarginLayoutParams params = new ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(20);
        params.rightMargin = dp(20);
        params.topMargin = dp(16);
        params.bottomMargin = dp(16);
        empty.setLayoutParams(params);
        return empty;
    }

    // ==================================================== accessibility

    /** Decorative fragment: TalkBack skips it (parent speaks instead). */
    private void hideFromA11y(View view) {
        if (view == null) {
            return;
        }
        view.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    /** One clear TalkBack label for a tappable row/card. */
    private void labelA11y(View view, String description) {
        view.setContentDescription(description);
        view.setFocusable(true);
    }

    /**
     * v0.27.0: pressed-state background for list rows, so a tap is
     * visibly answered even before playback starts.
     */
    private StateListDrawable rowPressBg() {
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_pressed},
                glassAccentBg(14));
        bg.addState(new int[]{},
                roundedBg(Color.TRANSPARENT, 14));
        return bg;
    }

    /**
     * v0.27.0: make a whole list row tappable by itself instead of
     * relying only on the ListView item click. Playlist songs could
     * end up with no press response at all; an explicit row listener
     * (with haptics + pressed state) fixes every list that uses it.
     * Child buttons (dots, arrows) still consume their own taps.
     */
    private void makeRowTappable(View row, Runnable action) {
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackground(rowPressBg());
        row.setOnClickListener(v -> {
            haptic(v);
            action.run();
        });
    }

    /** "Title, Artist, Album, 3:24, Now playing, Favorite, Pinned". */
    private String trackA11y(PlayerEngine.Track track) {
        StringBuilder out = new StringBuilder();
        out.append(track.title == null ? "" : track.title);
        if (track.artist != null && !track.artist.isEmpty()) {
            out.append(", ").append(track.artist);
        }
        if (track.album != null && !track.album.isEmpty()) {
            out.append(", ").append(track.album);
        }
        if (track.durationMs > 0) {
            out.append(", ").append(RustCore.formatTime(track.durationMs));
        }
        if (isCurrent(track)) {
            out.append(", ").append(L10n.tr(engine.isPlaying()
                    ? "Now playing" : "Paused"));
        }
        if (engine.isFavorite(track)) {
            out.append(", ").append(L10n.tr("Favorite"));
        }
        if (engine.isPinned(track)) {
            out.append(", ").append(L10n.tr("Pinned"));
        }
        return out.toString();
    }

    /** "Playlist, Name, 12 songs, Pinned" for collection rows/cards. */
    private String collectionA11y(String kindLabel, String name,
                                  String subtitle, boolean pinned) {
        StringBuilder out = new StringBuilder();
        if (kindLabel != null && !kindLabel.isEmpty()) {
            out.append(L10n.tr(kindLabel)).append(", ");
        }
        out.append(name == null ? "" : name);
        if (subtitle != null && !subtitle.isEmpty()) {
            out.append(", ").append(L10n.tr(subtitle));
        }
        if (pinned) {
            out.append(", ").append(L10n.tr("Pinned"));
        }
        return out.toString();
    }

    // ==================================================== loading skeleton

    /**
     * Shimmering placeholder rows (artwork square + title/subtitle
     * bars) in the app's glass language. Purely decorative: the card
     * around it carries the TalkBack label.
     */
    final class SkeletonView extends View {
        private final int rows;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        SkeletonView(int rows) {
            super(MainActivity.this);
            this.rows = Math.max(1, rows);
            hideFromA11y(this);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            setMeasuredDimension(width, dp(64) * rows);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            if (w <= 0) {
                return;
            }
            boolean rtl = L10n.isArabic();
            float phase = (SystemClock.uptimeMillis() % 1400L) / 1400f;
            float pulse = 0.5f + 0.5f * (float) Math.sin(
                    phase * Math.PI * 2.0);
            int base = withAlpha(C_TEXT, C_LIGHT_THEME ? 26 : 34);
            int shine = withAlpha(C_TEXT,
                    Math.round((C_LIGHT_THEME ? 40 : 52) + pulse * 34));
            float art = dp(48);
            float barH = dp(13);
            float subH = dp(10);
            for (int i = 0; i < rows; i++) {
                float top = i * dp(64) + dp(8);
                float artX = rtl ? w - art : 0f;
                paint.setColor(i % 2 == 0 ? shine : base);
                rect.set(artX, top, artX + art, top + art);
                canvas.drawRoundRect(rect, dp(10), dp(10), paint);
                float textX = rtl ? 0f : art + dp(14);
                float textW = w - art - dp(14);
                float titleW = textW * (0.72f - (i % 3) * 0.14f);
                float subW = textW * (0.44f - (i % 2) * 0.1f);
                float titleX = rtl ? textW - titleW : textX;
                float subX = rtl ? textW - subW : textX;
                paint.setColor(shine);
                rect.set(titleX, top + dp(6), titleX + titleW,
                        top + dp(6) + barH);
                canvas.drawRoundRect(rect, barH / 2, barH / 2, paint);
                paint.setColor(base);
                rect.set(subX, top + dp(27), subX + subW,
                        top + dp(27) + subH);
                canvas.drawRoundRect(rect, subH / 2, subH / 2, paint);
            }
            if (getVisibility() == View.VISIBLE && isAttachedToWindow()) {
                postInvalidateDelayed(60);
            }
        }
    }

    /** Glass card with a loading label + skeleton rows. */
    private LinearLayout skeletonCard(String title, String note, int rows) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(glassBg(20));
        card.setPadding(dp(18), dp(16), dp(18), dp(10));
        TextView heading = text(title, 16, C_TEXT, true);
        card.addView(heading);
        if (note != null && !note.isEmpty()) {
            TextView sub = text(note, 13, C_SECONDARY, false);
            sub.setPadding(0, dp(3), 0, dp(6));
            sub.setLineSpacing(dp(3), 1f);
            card.addView(sub);
            hideFromA11y(sub);
        }
        card.addView(new SkeletonView(rows), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setContentDescription(L10n.tr(title));
        hideFromA11y(heading);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(20);
        params.rightMargin = dp(20);
        params.topMargin = dp(12);
        params.bottomMargin = dp(12);
        card.setLayoutParams(params);
        return card;
    }

    /**
     * Scan skeleton that fades itself out when the scan ends, even
     * when the library did not change (no screen rebuild then).
     */
    private View scanSkeletonCard() {
        LinearLayout card = skeletonCard("Scanning your library",
                "Your songs appear as they are found. "
                        + "You can keep listening.", 3);
        Runnable[] check = new Runnable[1];
        check[0] = () -> {
            if (engine.isScanningLibrary()) {
                card.postDelayed(check[0], 700);
            } else if (card.getVisibility() == View.VISIBLE) {
                card.animate().alpha(0f).setDuration(350)
                        .withEndAction(() -> card.setVisibility(View.GONE))
                        .start();
            }
        };
        card.postDelayed(check[0], 700);
        return card;
    }

    // ================================================================ track list

    /**
     * Reusable track rows. The source supplier re-fetches on refresh, and
     * tapping a row plays the displayed list as the queue.
     */
    final class TrackAdapter extends BaseAdapter {
        private final Supplier<List<PlayerEngine.Track>> source;
        private final boolean showAlbum;
        private final String playlistName;
        private final boolean queueMode;
        private List<PlayerEngine.Track> items;
        // v0.17.0 manual reorder: arrows + position numbers replace
        // the dots/duration while editing an ordered list.
        boolean reorderMode;
        BiConsumer<PlayerEngine.Track, Integer> mover;

        TrackAdapter(Supplier<List<PlayerEngine.Track>> source, boolean showAlbum,
                     String playlistName, boolean queueMode) {
            this.source = source;
            this.showAlbum = showAlbum;
            this.playlistName = playlistName;
            this.queueMode = queueMode;
            List<PlayerEngine.Track> fetched = source.get();
            this.items = fetched == null ? new ArrayList<>() : new ArrayList<>(fetched);
            liveAdapters.add(this);
        }

        void refresh() {
            List<PlayerEngine.Track> fetched = source.get();
            items = fetched == null ? new ArrayList<>() : new ArrayList<>(fetched);
            notifyDataSetChanged();
        }

        List<PlayerEngine.Track> items() {
            return items;
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder holder;
            if (convertView == null) {
                convertView = buildRow();
                holder = (Holder) convertView.getTag();
            } else {
                holder = (Holder) convertView.getTag();
            }
            PlayerEngine.Track track = items.get(position);
            boolean current = isCurrent(track);
            bindArt(holder.art, track);
            holder.title.setText(track.title);
            holder.title.setTextColor(current ? C_ACCENT : C_TEXT);
            String subtitle = track.artist == null ? "" : track.artist;
            if (showAlbum && track.album != null && !track.album.isEmpty()) {
                subtitle = subtitle.isEmpty() ? track.album
                        : subtitle + " — " + track.album;
            }
            holder.subtitle.setText(L10n.tr(subtitle));
            holder.duration.setText(RustCore.formatTime(track.durationMs));
            holder.meta.setText(analysisMetaShort(track));
            holder.heart.setVisibility(engine.isFavorite(track)
                    ? View.VISIBLE : View.GONE);
            holder.pin.setVisibility(engine.isPinned(track)
                    ? View.VISIBLE : View.GONE);
            holder.wave.setVisibility(current && !reorderMode
                    ? View.VISIBLE : View.GONE);
            holder.wave.setSeed(seedOf(track));
            boolean manual = queueMode
                    && engine.isManualQueued(position);
            boolean manualUpcoming = manual
                    && position > engine.queuePosition();
            holder.badge.setVisibility(manual
                    ? View.VISIBLE : View.GONE);
            holder.dots.setVisibility(reorderMode || manualUpcoming
                    ? View.GONE : View.VISIBLE);
            holder.rightCol.setVisibility(reorderMode || manualUpcoming
                    ? View.GONE : View.VISIBLE);
            holder.pos.setVisibility(reorderMode
                    ? View.VISIBLE : View.GONE);
            holder.pos.setText(String.valueOf(position + 1));
            boolean showArrows = reorderMode || manualUpcoming;
            holder.up.setVisibility(showArrows
                    ? View.VISIBLE : View.GONE);
            holder.down.setVisibility(showArrows
                    ? View.VISIBLE : View.GONE);
            holder.remove.setVisibility(manualUpcoming
                    ? View.VISIBLE : View.GONE);
            if (manualUpcoming) {
                holder.up.setAlpha(engine.isManualQueued(position - 1)
                        && position - 1 > engine.queuePosition()
                        ? 1f : 0.25f);
                holder.down.setAlpha(engine.isManualQueued(position + 1)
                        ? 1f : 0.25f);
            } else {
                holder.up.setAlpha(position == 0 ? 0.25f : 1f);
                holder.down.setAlpha(position == items.size() - 1
                        ? 0.25f : 1f);
            }
            holder.up.setOnClickListener(v -> {
                haptic(v);
                if (manualUpcoming) {
                    if (engine.moveManualQueued(position, -1)) {
                        refresh();
                    }
                } else if (mover != null && position > 0) {
                    mover.accept(track, -1);
                }
            });
            holder.down.setOnClickListener(v -> {
                haptic(v);
                if (manualUpcoming) {
                    if (engine.moveManualQueued(position, 1)) {
                        refresh();
                    }
                } else if (mover != null
                        && position < items.size() - 1) {
                    mover.accept(track, 1);
                }
            });
            holder.remove.setOnClickListener(v -> {
                haptic(v);
                if (engine.removeManualQueued(position)) {
                    toast("Removed from queue: " + track.title);
                    buildQueue();
                }
            });
            holder.dots.setOnClickListener(v -> showTrackOptions(track, playlistName));
            holder.dots.setContentDescription(L10n.tr("More options")
                    + ": " + track.title);
            holder.up.setContentDescription(L10n.tr("Move up")
                    + ": " + track.title);
            holder.down.setContentDescription(L10n.tr("Move down")
                    + ": " + track.title);
            holder.remove.setContentDescription(
                    L10n.tr("Remove from queue") + ": " + track.title);
            labelA11y(convertView, trackA11y(track) + (manual
                    ? ", " + L10n.tr("Queued by you") : ""));
            // v0.27.0: the row itself plays the song (playlists
            // included); reorder mode keeps taps inert as before.
            final int rowPosition = position;
            makeRowTappable(convertView, () -> {
                if (reorderMode) {
                    return;
                }
                if (queueMode) {
                    if (isCurrent(track)) {
                        engine.toggle();
                    } else {
                        engine.jumpToQueuePosition(rowPosition);
                    }
                } else if (isCurrent(track)) {
                    engine.toggle();
                } else {
                    engine.playQueue(new ArrayList<>(items), rowPosition);
                }
            });
            convertView.setOnLongClickListener(v -> {
                haptic(v);
                showTrackOptions(track, playlistName);
                return true;
            });
            return convertView;
        }

        private View buildRow() {
            LinearLayout container = new LinearLayout(MainActivity.this);
            container.setOrientation(LinearLayout.VERTICAL);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(20), dp(9), dp(8), dp(9));
            row.setMinimumHeight(dp(66));

            Holder holder = new Holder();
            holder.pos = text("", 15, C_ACCENT, true);
            holder.pos.setGravity(Gravity.CENTER);
            holder.pos.setVisibility(View.GONE);
            row.addView(holder.pos, new LinearLayout.LayoutParams(
                    dp(30), ViewGroup.LayoutParams.WRAP_CONTENT));
            holder.art = new ImageView(MainActivity.this);
            holder.art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            roundCorners(holder.art, 10);
            row.addView(holder.art, new LinearLayout.LayoutParams(dp(48), dp(48)));

            LinearLayout titles = new LinearLayout(MainActivity.this);
            titles.setOrientation(LinearLayout.VERTICAL);
            titles.setPadding(dp(12), 0, dp(8), 0);
            holder.title = singleLine("", 17, C_TEXT, false);
            holder.subtitle = singleLine("", 13, C_SECONDARY, false);
            holder.subtitle.setPadding(0, dp(3), 0, 0);
            titles.addView(holder.title);
            titles.addView(holder.subtitle);
            holder.badge = text("Queued by you", 11, C_ACCENT, true);
            holder.badge.setGravity(Gravity.CENTER);
            holder.badge.setBackground(glassAccentBg(10));
            holder.badge.setPadding(dp(8), dp(3), dp(8), dp(3));
            holder.badge.setVisibility(View.GONE);
            LinearLayout.LayoutParams badgeParams =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeParams.topMargin = dp(5);
            titles.addView(holder.badge, badgeParams);
            row.addView(titles, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            holder.wave = new MiniWaveView(0);
            row.addView(holder.wave, new LinearLayout.LayoutParams(dp(26), dp(20)));

            holder.heart = new IconView(G_HEART, C_ACCENT, true);
            row.addView(holder.heart, new LinearLayout.LayoutParams(dp(18), dp(18)));

            holder.pin = new IconView(G_PIN, C_ACCENT, true);
            row.addView(holder.pin, new LinearLayout.LayoutParams(dp(18), dp(18)));

            LinearLayout rightCol = new LinearLayout(MainActivity.this);
            holder.rightCol = rightCol;
            rightCol.setOrientation(LinearLayout.VERTICAL);
            rightCol.setGravity(Gravity.END);
            rightCol.setPadding(dp(8), 0, dp(2), 0);
            holder.duration = text("", 13, C_SECONDARY, false);
            holder.duration.setGravity(Gravity.END);
            rightCol.addView(holder.duration);
            holder.meta = text("", 11, C_TERTIARY, false);
            holder.meta.setGravity(Gravity.END);
            holder.meta.setPadding(0, dp(2), 0, 0);
            rightCol.addView(holder.meta);
            row.addView(rightCol);

            holder.dots = new IconView(G_DOTS, C_SECONDARY, true);
            holder.dots.setPadding(dp(12), dp(12), dp(12), dp(12));
            row.addView(holder.dots, new LinearLayout.LayoutParams(dp(48), dp(48)));
            hideFromA11y(holder.pos);
            hideFromA11y(holder.art);
            hideFromA11y(titles);
            hideFromA11y(holder.wave);
            hideFromA11y(holder.heart);
            hideFromA11y(holder.pin);
            hideFromA11y(rightCol);

            holder.up = new IconView(G_CHEVRON_U, C_ACCENT, false);
            holder.up.setBackground(glassBg(12));
            holder.up.setPadding(dp(10), dp(12), dp(10), dp(12));
            holder.up.setContentDescription(L10n.tr("Move up"));
            holder.up.setVisibility(View.GONE);
            LinearLayout.LayoutParams upParams =
                    new LinearLayout.LayoutParams(dp(44), dp(48));
            upParams.leftMargin = dp(4);
            row.addView(holder.up, upParams);
            holder.down = new IconView(G_CHEVRON_D, C_ACCENT, false);
            holder.down.setBackground(glassBg(12));
            holder.down.setPadding(dp(10), dp(12), dp(10), dp(12));
            holder.down.setContentDescription(L10n.tr("Move down"));
            holder.down.setVisibility(View.GONE);
            LinearLayout.LayoutParams downParams =
                    new LinearLayout.LayoutParams(dp(44), dp(48));
            downParams.leftMargin = dp(8);
            downParams.rightMargin = dp(8);
            row.addView(holder.down, downParams);
            holder.remove = new IconView(G_X, C_ACCENT, false);
            holder.remove.setBackground(glassBg(12));
            holder.remove.setPadding(dp(12), dp(12), dp(12), dp(12));
            holder.remove.setContentDescription(
                    L10n.tr("Remove from queue"));
            holder.remove.setVisibility(View.GONE);
            LinearLayout.LayoutParams removeParams =
                    new LinearLayout.LayoutParams(dp(48), dp(48));
            removeParams.rightMargin = dp(8);
            row.addView(holder.remove, removeParams);

            container.addView(row);
            container.addView(hairline(80));
            container.setTag(holder);
            return container;
        }

        private final class Holder {
            ImageView art;
            TextView title;
            TextView subtitle;
            TextView duration;
            TextView meta;
            TextView pos;
            LinearLayout rightCol;
            IconView heart;
            IconView pin;
            IconView dots;
            IconView up;
            IconView down;
            IconView remove;
            TextView badge;
            MiniWaveView wave;
        }
    }

    private ListView trackListView(TrackAdapter adapter, String playlistName) {
        ListView list = new ListView(this);
        list.setBackgroundColor(Color.TRANSPARENT);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(android.R.color.transparent);
        list.setPadding(0, dp(4), 0, dp(20));
        list.setClipToPadding(false);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (adapter.reorderMode) {
                return;
            }
            haptic(view);
            PlayerEngine.Track track = adapter.items().get(position);
            if (adapter.queueMode) {
                if (isCurrent(track)) {
                    engine.toggle();
                } else {
                    engine.jumpToQueuePosition(position);
                }
            } else if (isCurrent(track)) {
                engine.toggle();
            } else {
                engine.playQueue(new ArrayList<>(adapter.items()), position);
            }
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            haptic(view);
            showTrackOptions(adapter.items().get(position), playlistName);
            return true;
        });
        return list;
    }

    /** Generic collection screen: header, Play/Shuffle, track list. */
    private View buildTrackCollection(String title, String backLabel,
                                      Supplier<List<PlayerEngine.Track>> source,
                                      boolean showAlbum, String playlistName,
                                      String emptyMessage) {
        return buildTrackCollection(title, backLabel, source, showAlbum,
                playlistName, emptyMessage, null);
    }

    private View buildTrackCollection(String title, String backLabel,
                                      Supplier<List<PlayerEngine.Track>> source,
                                      boolean showAlbum, String playlistName,
                                      String emptyMessage,
                                      View extraBelowHeader) {
        LinearLayout rootView = screenRoot();
        rootView.addView(detailHeader(title, backLabel));
        rootView.addView(playShuffleRow(source));
        if (extraBelowHeader != null) {
            rootView.addView(extraBelowHeader);
        }
        TrackAdapter adapter = new TrackAdapter(source, showAlbum, playlistName, false);
        FrameLayout listWrap = new FrameLayout(this);
        ListView list = trackListView(adapter, playlistName);
        listWrap.addView(list, matchParent());
        TextView empty = emptyState(emptyMessage);
        listWrap.addView(empty, matchParent());
        list.setEmptyView(empty);
        rootView.addView(listWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return rootView;
    }

    /**
     * Ordered collection screen (v0.17.0): search inside the list
     * plus a Reorder mode with position numbers and up/down arrows.
     * Used for Pinned and for a playlist's own detail; every move is
     * saved by the engine at once. Playback taps pause while
     * reordering, and search hides while editing so positions stay
     * unambiguous.
     */
    private View buildOrderedCollection(String title, String backLabel,
            Supplier<List<PlayerEngine.Track>> source, String playlistName,
            String searchHint, String emptyMessage,
            BiConsumer<PlayerEngine.Track, Integer> mover,
            View extraBelowHeader) {
        LinearLayout rootView = screenRoot();
        rootView.addView(detailHeader(title, backLabel));
        final String[] query = {""};
        final boolean[] reordering = {false};
        Supplier<List<PlayerEngine.Track>> filtered =
                () -> filterTracks(source.get(), query[0]);
        rootView.addView(playShuffleRow(filtered));

        // Search field (hidden while reordering).
        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.VERTICAL);
        searchWrap.setPadding(dp(20), 0, dp(20), dp(10));
        rootView.addView(searchWrap);

        // Reorder banner (shown while reordering).
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(glassAccentBg(16));
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        IconView grip = new IconView(G_GRIP, C_ACCENT, true);
        banner.addView(grip, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView bannerText = text("Your order. Tap the arrows to move "
                + "songs — every move is saved automatically.",
                13, C_SECONDARY, false);
        bannerText.setPadding(dp(10), 0, 0, 0);
        bannerText.setLineSpacing(dp(2), 1f);
        banner.addView(bannerText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams bannerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bannerParams.leftMargin = dp(20);
        bannerParams.rightMargin = dp(20);
        bannerParams.bottomMargin = dp(10);
        banner.setVisibility(View.GONE);
        rootView.addView(banner, bannerParams);

        if (extraBelowHeader != null) {
            rootView.addView(extraBelowHeader);
        }

        TrackAdapter adapter = new TrackAdapter(filtered, true,
                playlistName, false);
        adapter.mover = (track, delta) -> {
            mover.accept(track, delta);
            adapter.refresh();
        };

        // Reorder / Done toggle row.
        LinearLayout toggleRow = new LinearLayout(this);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleRow.setGravity(Gravity.CENTER_VERTICAL);
        toggleRow.setPadding(dp(20), 0, dp(20), dp(10));
        TextView countLabel = text("", 13, C_SECONDARY, false);
        toggleRow.addView(countLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout toggle = iconTextButton(G_GRIP, "Reorder",
                C_SURFACE, C_ACCENT);
        toggleRow.addView(toggle, new LinearLayout.LayoutParams(
                dp(150), dp(44)));
        rootView.addView(toggleRow);

        FrameLayout listWrap = new FrameLayout(this);
        ListView list = trackListView(adapter, playlistName);
        listWrap.addView(list, matchParent());
        TextView empty = emptyState(emptyMessage);
        listWrap.addView(empty, matchParent());
        list.setEmptyView(empty);
        rootView.addView(listWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Runnable updateChrome = () -> {
            int total = source.get().size();
            int shown = adapter.getCount();
            String label = query[0].trim().isEmpty()
                    ? total + (total == 1 ? " song" : " songs")
                    : shown + " / " + total
                            + (total == 1 ? " song" : " songs");
            countLabel.setText(L10n.tr(label));
            toggle.setVisibility(total > 1 ? View.VISIBLE : View.GONE);
            empty.setText(L10n.tr(query[0].trim().isEmpty()
                    ? emptyMessage : "No songs match your search."));
        };
        searchWrap.addView(searchField(searchHint, onQueryChanged(() -> {
            EditText input = (EditText) searchWrap.getChildAt(0).getTag();
            query[0] = input.getText().toString();
            adapter.refresh();
            updateChrome.run();
        })));
        toggle.setOnClickListener(v -> {
            haptic(v);
            reordering[0] = !reordering[0];
            adapter.reorderMode = reordering[0];
            if (reordering[0]) {
                query[0] = "";
                EditText input =
                        (EditText) searchWrap.getChildAt(0).getTag();
                input.setText("");
            }
            searchWrap.setVisibility(reordering[0]
                    ? View.GONE : View.VISIBLE);
            banner.setVisibility(reordering[0]
                    ? View.VISIBLE : View.GONE);
            // Rebuild the toggle label/icon state.
            toggle.removeAllViews();
            IconView icon = new IconView(reordering[0] ? G_CHECK : G_GRIP,
                    reordering[0] ? C_ON_ACCENT : C_ACCENT, false);
            toggle.addView(icon, new LinearLayout.LayoutParams(
                    dp(20), dp(20)));
            TextView label = text(reordering[0] ? "Done" : "Reorder",
                    15, reordering[0] ? C_ON_ACCENT : C_ACCENT, true);
            label.setPadding(dp(8), 0, 0, 0);
            toggle.addView(label);
            toggle.setBackground(reordering[0]
                    ? roundedBg(C_ACCENT, 16) : glassBg(16));
            adapter.refresh();
            updateChrome.run();
        });
        updateChrome.run();
        return rootView;
    }

    // ==================================================== Pinned (v0.20.0)
    // Songs, playlists, albums and artists pinned together at the
    // top of the Library, each with its own typed card. One unified
    // order (engine.pinnedOrderKeys) drives the Library row, this
    // screen and its Reorder mode.

    /** One pinned item of any kind, resolved against the library. */
    private static final class PinnedItem {
        String key;
        int kind; // 1 song, 2 playlist, 3 album, 4 artist, 5 folder
        int playlistCount; // folders only
        String name;
        PlayerEngine.Track track;
        List<PlayerEngine.Track> tracks = new ArrayList<>();
    }

    private List<PinnedItem> pinnedItems() {
        List<PinnedItem> items = new ArrayList<>();
        Map<String, PlayerEngine.Track> songsById = new LinkedHashMap<>();
        for (PlayerEngine.Track track : engine.pinnedTracks()) {
            if (track.id != null) {
                songsById.put(track.id, track);
            }
        }
        for (String key : engine.pinnedOrderKeys()) {
            int kind = PlayerEngine.pinnedKeyKind(key);
            if (kind < 1) {
                continue;
            }
            String name = key.substring(key.indexOf(':') + 1);
            PinnedItem item = new PinnedItem();
            item.key = key;
            item.kind = kind;
            item.name = name;
            if (kind == 1) {
                item.track = songsById.get(name);
                if (item.track == null) {
                    continue; // song temporarily out of the library
                }
                item.name = item.track.title;
                item.tracks.add(item.track);
            } else if (kind == 2) {
                if (!engine.playlistNames().contains(name)) {
                    continue; // playlist was deleted
                }
                item.tracks = engine.playlistTracks(name);
            } else if (kind == 5) {
                if (!engine.folderExists(name)) {
                    continue; // folder was deleted
                }
                item.playlistCount = engine.folderPlaylists(name).size();
                item.tracks = engine.folderTracks(name);
            } else {
                List<PlayerEngine.Track> group =
                        groupBy(kind == 4).get(name);
                if (group == null || group.isEmpty()) {
                    continue; // album/artist no longer in the library
                }
                item.tracks = group;
            }
            items.add(item);
        }
        return items;
    }

    private int pinnedKindGlyph(int kind) {
        switch (kind) {
            case 2:
                return G_PLAYLIST;
            case 3:
                return G_DISC;
            case 4:
                return G_MIC;
            case 5:
                return G_FOLDER;
            default:
                return G_NOTE;
        }
    }

    private String pinnedKindLabel(int kind) {
        switch (kind) {
            case 2:
                return "Playlist";
            case 3:
                return "Album";
            case 4:
                return "Artist";
            case 5:
                return "Folder";
            default:
                return "Song";
        }
    }

    /** Small type badge: kind icon + label on a glass pill. */
    private LinearLayout pinnedTypeBadge(int kind) {
        LinearLayout badge = new LinearLayout(this);
        badge.setOrientation(LinearLayout.HORIZONTAL);
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setBackground(glassAccentBg(999));
        badge.setPadding(dp(8), dp(4), dp(10), dp(4));
        IconView icon = new IconView(pinnedKindGlyph(kind), C_ACCENT, true);
        badge.addView(icon, new LinearLayout.LayoutParams(dp(14), dp(14)));
        TextView label = text(pinnedKindLabel(kind), 11, C_TEXT, true);
        label.setPadding(dp(5), 0, 0, 0);
        badge.addView(label);
        return badge;
    }

    private String pinnedItemSubtitle(PinnedItem item) {
        if (item.kind == 1) {
            return item.track.artist == null ? "" : item.track.artist;
        }
        if (item.kind == 5) {
            int songs = item.tracks == null ? 0 : item.tracks.size();
            return item.playlistCount
                    + (item.playlistCount == 1 ? " playlist" : " playlists")
                    + " · " + songs + (songs == 1 ? " song" : " songs");
        }
        int count = item.tracks == null ? 0 : item.tracks.size();
        return count + (count == 1 ? " song" : " songs");
    }

    /** Opens a pinned item: song plays, collections open their screen. */
    private void openPinnedItem(PinnedItem item) {
        if (item.kind == 1) {
            List<PlayerEngine.Track> songs = new ArrayList<>();
            int index = -1;
            for (PinnedItem other : pinnedItems()) {
                if (other.kind == 1) {
                    if (other.key.equals(item.key)) {
                        index = songs.size();
                    }
                    songs.add(other.track);
                }
            }
            if (isCurrent(item.track)) {
                engine.toggle();
            } else if (index >= 0) {
                engine.playQueue(songs, index);
            }
        } else if (item.kind == 2) {
            pushScreen(new Screen("playlist:" + item.name,
                    () -> buildPlaylistDetail(item.name), false));
        } else if (item.kind == 5) {
            openFolder(item.name);
        } else if (item.kind == 3) {
            openAlbum(item.name);
        } else {
            openArtist(item.name);
        }
    }

    /** Typed pinned card: badge over art, title, kind-aware subtitle. */
    private View pinnedCard(PinnedItem item, int cardWidthDp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        FrameLayout artWrap = new FrameLayout(this);
        View art;
        if (item.kind == 5) {
            art = folderTile(cardWidthDp, 12);
        } else {
            SquareImageView image = new SquareImageView();
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (item.kind == 4) {
                circleClip(image);
            } else {
                roundCorners(image, 12);
            }
            if (item.tracks != null && !item.tracks.isEmpty()) {
                bindArt(image, item.tracks.get(0));
            } else {
                image.setImageBitmap(placeholderArt());
            }
            art = image;
        }
        art.setElevation(dp(4));
        artWrap.addView(art, new FrameLayout.LayoutParams(
                dp(cardWidthDp), dp(cardWidthDp)));
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        badgeParams.leftMargin = dp(8);
        badgeParams.bottomMargin = dp(8);
        artWrap.addView(pinnedTypeBadge(item.kind), badgeParams);
        card.addView(artWrap, new LinearLayout.LayoutParams(
                dp(cardWidthDp), dp(cardWidthDp)));
        TextView title = singleLine(item.name, 15, C_TEXT, true);
        title.setPadding(0, dp(8), 0, 0);
        card.addView(title);
        TextView sub = singleLine(pinnedItemSubtitle(item), 13,
                C_SECONDARY, false);
        sub.setPadding(0, dp(2), 0, 0);
        card.addView(sub);
        card.setOnClickListener(v -> {
            haptic(v);
            openPinnedItem(item);
        });
        card.setOnLongClickListener(v -> {
            haptic(v);
            if (item.kind == 1) {
                showTrackOptions(item.track, null);
            } else {
                showCollectionOptions(item.kind, item.name);
            }
            return true;
        });
        labelA11y(card, item.kind == 1 && item.track != null
                ? trackA11y(item.track)
                : collectionA11y(pinnedKindLabel(item.kind), item.name,
                        pinnedItemSubtitle(item), true));
        hideFromA11y(artWrap);
        hideFromA11y(title);
        hideFromA11y(sub);
        return card;
    }

    /** Horizontal row of typed pinned cards for the Library. */
    private View pinnedCardRow(List<PinnedItem> items, int cardWidthDp) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(20), 0, dp(4), 0);
        for (PinnedItem item : items) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    dp(cardWidthDp), ViewGroup.LayoutParams.WRAP_CONTENT);
            params.rightMargin = dp(16);
            row.addView(pinnedCard(item, cardWidthDp), params);
        }
        scroll.addView(row);
        return scroll;
    }

    private String pinActionLabel(int kind, boolean pinned) {
        switch (kind) {
            case 2:
                return pinned ? "Unpin Playlist" : "Pin Playlist";
            case 3:
                return pinned ? "Unpin Album" : "Pin Album";
            case 4:
                return pinned ? "Unpin Artist" : "Pin Artist";
            case 5:
                return pinned ? "Unpin Folder" : "Pin Folder";
            default:
                return pinned ? "Unpin from Library" : "Pin to Library";
        }
    }

    private String collectionType(int kind) {
        switch (kind) {
            case 2:
                return "playlist";
            case 3:
                return "album";
            case 5:
                return "folder";
            default:
                return "artist";
        }
    }

    /** Accent diagonal gradient for folder tiles/heroes (all themes). */
    private GradientDrawable folderBg(float radiusDp) {
        int top = blend(C_ACCENT, C_SURFACE, C_LIGHT_THEME ? 0.3f : 0.18f);
        int bottom = blend(C_ACCENT, C_SURFACE,
                C_LIGHT_THEME ? 0.72f : 0.58f);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{withAlpha(top, 238), withAlpha(bottom, 238)});
        bg.setCornerRadius(dp(radiusDp));
        bg.setStroke(Math.max(1, dp(0.75f)), withAlpha(C_ACCENT, 130));
        return bg;
    }

    /** Square gradient tile with the folder glyph, for rows/cards. */
    private FrameLayout folderTile(int sizeDp, float radiusDp) {
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(folderBg(radiusDp));
        IconView icon = new IconView(G_FOLDER, C_ON_ACCENT, true);
        int iconSize = Math.max(dp(18), dp(sizeDp * 0.52f));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                iconSize, iconSize, Gravity.CENTER);
        tile.addView(icon, params);
        return tile;
    }

    /** "3 playlists · 24 songs" for a folder, de-duplicated songs. */
    private String folderSubtitle(String name) {
        int playlists = engine.folderPlaylists(name).size();
        int songs = engine.folderTracks(name).size();
        return playlists + (playlists == 1 ? " playlist" : " playlists")
                + " · " + songs + (songs == 1 ? " song" : " songs");
    }

    private void openFolder(String name) {
        pushScreen(new Screen("folder:" + name,
                () -> buildFolderDetail(name), true));
    }

    /**
     * Pin/Unpin button for a collection detail screen; updates its
     * own label in place so the screen never goes stale.
     */
    private LinearLayout pinToggleButton(int kind, String name) {
        LinearLayout button = new LinearLayout(this);
        button.setOrientation(LinearLayout.HORIZONTAL);
        button.setGravity(Gravity.CENTER);
        button.setBackground(glassBg(16));
        Runnable render = () -> {
            button.removeAllViews();
            boolean pinned = engine.isCollectionPinned(
                    collectionType(kind), name);
            IconView icon = new IconView(G_PIN, C_ACCENT, pinned);
            button.addView(icon, new LinearLayout.LayoutParams(
                    dp(22), dp(22)));
            TextView label = singleLine(pinActionLabel(kind, pinned),
                    15, C_TEXT, true);
            label.setPadding(dp(8), 0, 0, 0);
            button.addView(label);
        };
        render.run();
        button.setOnClickListener(v -> {
            haptic(v);
            engine.toggleCollectionPin(collectionType(kind), name);
            render.run();
        });
        return button;
    }

    private LinearLayout pinToggleRow(int kind, String name) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(20), 0, dp(20), dp(12));
        row.addView(pinToggleButton(kind, name),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        return row;
    }

    /**
     * Options sheet for a playlist / album / artist / folder: play,
     * shuffle, pin/unpin (plus move/mixed/delete where they apply).
     */
    private void showCollectionOptions(int kind, String name) {
        List<PlayerEngine.Track> tracks = kind == 2
                ? engine.playlistTracks(name)
                : kind == 5 ? engine.folderTracks(name)
                : groupBy(kind == 4).get(name);
        if (tracks == null) {
            tracks = new ArrayList<>();
        }
        final List<PlayerEngine.Track> playable = tracks;
        LinearLayout sheet = sheetContainer();
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(10));
        if (kind == 5) {
            header.addView(folderTile(48, 8),
                    new LinearLayout.LayoutParams(dp(48), dp(48)));
        } else if (!playable.isEmpty()) {
            ImageView art = artView(playable.get(0), 8);
            if (kind == 4) {
                circleClip(art);
            }
            header.addView(art, new LinearLayout.LayoutParams(
                    dp(48), dp(48)));
        }
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, 0, 0);
        titles.addView(singleLine(name, 17, C_TEXT, true));
        TextView sub = text(kind == 5
                ? pinnedKindLabel(kind) + " · " + folderSubtitle(name)
                : pinnedKindLabel(kind) + " · " + playable.size()
                        + (playable.size() == 1 ? " song" : " songs"),
                13, C_SECONDARY, false);
        sub.setPadding(0, dp(3), 0, 0);
        titles.addView(sub);
        header.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(pinnedTypeBadge(kind));
        sheet.addView(header);
        sheet.addView(hairline(0));
        sheet.addView(sheetOption(G_PLAY, "Play", C_TEXT, () -> {
            dismissSheet();
            if (!playable.isEmpty()) {
                engine.playQueue(new ArrayList<>(playable), 0);
            } else {
                toast(kind == 2 ? "This playlist is empty"
                        : kind == 5 ? "This folder is empty"
                        : "No songs here yet");
            }
        }));
        sheet.addView(hairline(44));
        sheet.addView(sheetOption(G_SHUFFLE, "Shuffle", C_TEXT, () -> {
            dismissSheet();
            if (!playable.isEmpty()) {
                if (!RustCore.shuffleOn()) {
                    RustCore.toggleShuffle();
                    engine.onShuffleToggled();
                }
                engine.playQueue(new ArrayList<>(playable),
                        new Random().nextInt(playable.size()));
            } else {
                toast(kind == 2 ? "This playlist is empty"
                        : kind == 5 ? "This folder is empty"
                        : "No songs here yet");
            }
        }));
        sheet.addView(hairline(44));
        boolean pinned = engine.isCollectionPinned(
                collectionType(kind), name);
        sheet.addView(sheetOption(G_PIN, pinActionLabel(kind, pinned),
                C_TEXT, () -> {
                    engine.toggleCollectionPin(collectionType(kind), name);
                    dismissSheet();
                    refreshTopScreen();
                }));
        if (kind == 2) {
            sheet.addView(hairline(44));
            sheet.addView(sheetOption(G_SETTINGS, "Rename Playlist",
                    C_TEXT, () -> renamePlaylistFlow(name)));
            sheet.addView(hairline(44));
            sheet.addView(sheetOption(G_FOLDER, "Move to Folder…",
                    C_TEXT, () -> showMoveToFolder(name)));
            sheet.addView(hairline(44));
            sheet.addView(sheetOption(G_MIX, "Mixed Playlist", C_TEXT,
                    () -> {
                        dismissSheet();
                        openMixedPlaylist(name);
                    }));
            sheet.addView(hairline(44));
            sheet.addView(sheetOption(G_TRASH, "Delete Playlist",
                    C_ACCENT, () -> showConfirm("Delete Playlist",
                            "“" + name + "” will be removed. "
                                    + "The songs stay in your library.",
                            "Delete", () -> {
                                engine.deletePlaylist(name);
                                refreshTopScreen();
                            })));
        }
        if (kind == 5) {
            sheet.addView(hairline(44));
            sheet.addView(sheetOption(G_PLUS, "Add Playlists…",
                    C_TEXT, () -> showAddPlaylistsToFolder(name)));
            sheet.addView(hairline(44));
            sheet.addView(sheetOption(G_SETTINGS, "Rename Folder",
                    C_TEXT, () -> renameFolderFlow(name)));
            sheet.addView(hairline(44));
            sheet.addView(sheetOption(G_TRASH, "Delete Folder",
                    C_ACCENT, () -> deleteFolderFlow(name)));
        }
        sheet.addView(hairline(0));
        TextView cancel = text("Cancel", 17, C_ACCENT, true);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(15), 0, dp(2));
        cancel.setOnClickListener(v -> dismissSheet());
        sheet.addView(cancel);
        showSheet(sheet);
    }

    private void openArtist(String name) {
        pushScreen(new Screen("artist:" + name, () -> buildTrackCollection(
                name, "Artists", () -> {
                    List<PlayerEngine.Track> tracks =
                            groupBy(true).get(name);
                    return tracks == null ? new ArrayList<>() : tracks;
                }, true, null, "No songs by this artist.",
                pinToggleRow(4, name)), false));
    }

    private void openAlbum(String name) {
        pushScreen(new Screen("album:" + name, () -> buildTrackCollection(
                name, "Albums", () -> {
                    List<PlayerEngine.Track> tracks =
                            groupBy(false).get(name);
                    return tracks == null ? new ArrayList<>() : tracks;
                }, false, null, "No songs on this album.",
                pinToggleRow(3, name)), false));
    }

    /**
     * Pinned screen (v0.20.0): every pinned kind together with type
     * badges, search across kinds, and a Reorder mode (grip, arrows,
     * Done; search hides while reordering) over the unified order.
     */
    private View buildPinned() {
        LinearLayout rootView = screenRoot();
        rootView.addView(detailHeader("Pinned", "Library"));
        final String[] query = {""};
        final boolean[] reordering = {false};

        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.VERTICAL);
        searchWrap.setPadding(dp(20), dp(4), dp(20), dp(10));
        rootView.addView(searchWrap);

        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(glassAccentBg(16));
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        IconView grip = new IconView(G_GRIP, C_ACCENT, true);
        banner.addView(grip, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView bannerText = text("Your order. Tap the arrows to move "
                + "pinned items — every move is saved automatically.",
                13, C_SECONDARY, false);
        bannerText.setPadding(dp(10), 0, 0, 0);
        bannerText.setLineSpacing(dp(2), 1f);
        banner.addView(bannerText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams bannerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bannerParams.leftMargin = dp(20);
        bannerParams.rightMargin = dp(20);
        bannerParams.bottomMargin = dp(10);
        banner.setVisibility(View.GONE);
        rootView.addView(banner, bannerParams);

        LinearLayout toggleRow = new LinearLayout(this);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleRow.setGravity(Gravity.CENTER_VERTICAL);
        toggleRow.setPadding(dp(20), 0, dp(20), dp(10));
        TextView countLabel = text("", 13, C_SECONDARY, false);
        toggleRow.addView(countLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout toggle = iconTextButton(G_GRIP, "Reorder",
                C_SURFACE, C_ACCENT);
        toggleRow.addView(toggle, new LinearLayout.LayoutParams(
                dp(150), dp(44)));
        rootView.addView(toggleRow);

        final List<PinnedItem> shown = new ArrayList<>();
        FrameLayout listWrap = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setBackgroundColor(Color.TRANSPARENT);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        final BaseAdapter[] adapterRef = new BaseAdapter[1];
        BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return shown.size();
            }

            @Override
            public Object getItem(int position) {
                return shown.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView,
                                ViewGroup parent) {
                PinnedItem item = shown.get(position);
                LinearLayout container = new LinearLayout(
                        MainActivity.this);
                container.setOrientation(LinearLayout.VERTICAL);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(20), dp(8), dp(8), dp(8));
                row.setMinimumHeight(dp(68));
                if (reordering[0]) {
                    TextView pos = text(String.valueOf(position + 1),
                            15, C_ACCENT, true);
                    pos.setGravity(Gravity.CENTER);
                    row.addView(pos, new LinearLayout.LayoutParams(
                            dp(30), ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                if (item.kind == 5) {
                    row.addView(folderTile(52, 10),
                            new LinearLayout.LayoutParams(dp(52), dp(52)));
                } else if (item.tracks != null && !item.tracks.isEmpty()) {
                    ImageView art = artView(item.tracks.get(0), 10);
                    if (item.kind == 4) {
                        circleClip(art);
                    }
                    row.addView(art, new LinearLayout.LayoutParams(
                            dp(52), dp(52)));
                } else {
                    IconView icon = new IconView(
                            pinnedKindGlyph(item.kind), C_ACCENT, false);
                    icon.setBackground(glassBg(10));
                    icon.setPadding(dp(13), dp(13), dp(13), dp(13));
                    row.addView(icon, new LinearLayout.LayoutParams(
                            dp(52), dp(52)));
                }
                LinearLayout titles = new LinearLayout(MainActivity.this);
                titles.setOrientation(LinearLayout.VERTICAL);
                titles.setPadding(dp(12), 0, dp(8), 0);
                titles.addView(singleLine(item.name, 17, C_TEXT, false));
                LinearLayout meta = new LinearLayout(MainActivity.this);
                meta.setOrientation(LinearLayout.HORIZONTAL);
                meta.setGravity(Gravity.CENTER_VERTICAL);
                meta.setPadding(0, dp(5), 0, 0);
                meta.addView(pinnedTypeBadge(item.kind));
                TextView sub = singleLine(pinnedItemSubtitle(item), 13,
                        C_SECONDARY, false);
                sub.setPadding(dp(8), 0, 0, 0);
                meta.addView(sub, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                titles.addView(meta);
                row.addView(titles, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (reordering[0]) {
                    IconView up = new IconView(G_CHEVRON_U, C_ACCENT, false);
                    up.setBackground(glassBg(12));
                    up.setPadding(dp(10), dp(12), dp(10), dp(12));
                    up.setContentDescription(L10n.tr("Move up"));
                    up.setAlpha(position == 0 ? 0.25f : 1f);
                    up.setOnClickListener(v -> {
                        if (position > 0) {
                            haptic(v);
                            List<String> keys = new ArrayList<>();
                            for (PinnedItem other : shown) {
                                keys.add(other.key);
                            }
                            engine.movePinnedKey(item.key, -1, keys);
                            refreshPinnedList(shown, query[0], adapterRef[0],
                                    countLabel, toggle);
                        }
                    });
                    LinearLayout.LayoutParams upParams =
                            new LinearLayout.LayoutParams(dp(44), dp(48));
                    upParams.leftMargin = dp(4);
                    row.addView(up, upParams);
                    IconView down = new IconView(G_CHEVRON_D, C_ACCENT,
                            false);
                    down.setBackground(glassBg(12));
                    down.setPadding(dp(10), dp(12), dp(10), dp(12));
                    down.setContentDescription(L10n.tr("Move down"));
                    down.setAlpha(position == shown.size() - 1
                            ? 0.25f : 1f);
                    down.setOnClickListener(v -> {
                        if (position < shown.size() - 1) {
                            haptic(v);
                            List<String> keys = new ArrayList<>();
                            for (PinnedItem other : shown) {
                                keys.add(other.key);
                            }
                            engine.movePinnedKey(item.key, 1, keys);
                            refreshPinnedList(shown, query[0], adapterRef[0],
                                    countLabel, toggle);
                        }
                    });
                    LinearLayout.LayoutParams downParams =
                            new LinearLayout.LayoutParams(dp(44), dp(48));
                    downParams.leftMargin = dp(8);
                    downParams.rightMargin = dp(8);
                    row.addView(down, downParams);
                } else {
                    IconView pin = new IconView(G_PIN, C_ACCENT, true);
                    row.addView(pin, new LinearLayout.LayoutParams(
                            dp(18), dp(18)));
                    IconView chevron = new IconView(L10n.isArabic()
                            ? G_CHEVRON_L : G_CHEVRON_R, C_TERTIARY, false);
                    LinearLayout.LayoutParams chevronParams =
                            new LinearLayout.LayoutParams(dp(18), dp(18));
                    chevronParams.leftMargin = dp(8);
                    chevronParams.rightMargin = dp(12);
                    row.addView(chevron, chevronParams);
                }
                labelA11y(container, item.kind == 1 && item.track != null
                        ? trackA11y(item.track)
                        : collectionA11y(pinnedKindLabel(item.kind),
                                item.name, pinnedItemSubtitle(item), true));
                hideFromA11y(titles);
                makeRowTappable(container, () -> {
                    if (!reordering[0]) {
                        openPinnedItem(item);
                    }
                });
                container.setOnLongClickListener(v -> {
                    if (reordering[0]) {
                        return true;
                    }
                    haptic(v);
                    if (item.kind == 1) {
                        showTrackOptions(item.track, null);
                    } else {
                        showCollectionOptions(item.kind, item.name);
                    }
                    return true;
                });
                container.addView(row);
                container.addView(hairline(84));
                return container;
            }
        };
        adapterRef[0] = adapter;
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (reordering[0]) {
                return;
            }
            haptic(view);
            openPinnedItem(shown.get(position));
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (reordering[0]) {
                return true;
            }
            haptic(view);
            PinnedItem item = shown.get(position);
            if (item.kind == 1) {
                showTrackOptions(item.track, null);
            } else {
                showCollectionOptions(item.kind, item.name);
            }
            return true;
        });
        listWrap.addView(list, matchParent());
        TextView empty = emptyState("Nothing pinned yet.\n"
                + "Pin songs, playlists, folders, albums and artists and "
                + "they will live here.");
        listWrap.addView(empty, matchParent());
        list.setEmptyView(empty);
        rootView.addView(listWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        searchWrap.addView(searchField("Search pinned", onQueryChanged(() -> {
            EditText input = (EditText) searchWrap.getChildAt(0).getTag();
            query[0] = input.getText().toString();
            refreshPinnedList(shown, query[0], adapter, countLabel,
                    toggle);
            empty.setText(L10n.tr(query[0].trim().isEmpty()
                    ? "Nothing pinned yet.\n"
                            + "Pin songs, playlists, folders, albums and artists "
                            + "and they will live here."
                    : "No pinned items match your search."));
        })));
        toggle.setOnClickListener(v -> {
            haptic(v);
            reordering[0] = !reordering[0];
            if (reordering[0]) {
                query[0] = "";
                EditText input =
                        (EditText) searchWrap.getChildAt(0).getTag();
                input.setText("");
            }
            searchWrap.setVisibility(reordering[0]
                    ? View.GONE : View.VISIBLE);
            banner.setVisibility(reordering[0]
                    ? View.VISIBLE : View.GONE);
            toggle.removeAllViews();
            IconView icon = new IconView(reordering[0] ? G_CHECK : G_GRIP,
                    reordering[0] ? C_ON_ACCENT : C_ACCENT, false);
            toggle.addView(icon, new LinearLayout.LayoutParams(
                    dp(20), dp(20)));
            TextView label = text(reordering[0] ? "Done" : "Reorder",
                    15, reordering[0] ? C_ON_ACCENT : C_ACCENT, true);
            label.setPadding(dp(8), 0, 0, 0);
            toggle.addView(label);
            toggle.setBackground(reordering[0]
                    ? roundedBg(C_ACCENT, 16) : glassBg(16));
            refreshPinnedList(shown, query[0], adapter, countLabel,
                    toggle);
        });
        refreshPinnedList(shown, query[0], adapter, countLabel, toggle);
        return rootView;
    }

    /** Refills the Pinned list for a query and updates its chrome. */
    private void refreshPinnedList(List<PinnedItem> shown, String query,
                                   BaseAdapter adapter,
                                   TextView countLabel, View toggle) {
        List<PinnedItem> all = pinnedItems();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (PinnedItem item : all) {
            if (q.isEmpty() || item.name.toLowerCase(Locale.ROOT)
                    .contains(q)
                    || pinnedItemSubtitle(item)
                            .toLowerCase(Locale.ROOT).contains(q)) {
                shown.add(item);
            }
        }
        adapter.notifyDataSetChanged();
        String label = q.isEmpty()
                ? all.size() + (all.size() == 1 ? " pinned item"
                        : " pinned items")
                : shown.size() + " / " + all.size() + " pinned items";
        countLabel.setText(L10n.tr(label));
        toggle.setVisibility(all.size() > 1 ? View.VISIBLE : View.GONE);
    }

    // ================================================================ Library tab

    private View buildLibrary() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(40));
        content.addView(largeHeader("Library", null));
        if (engine.isScanningLibrary()) {
            content.addView(scanSkeletonCard());
        }

        List<PinnedItem> pinnedItems = pinnedItems();
        if (!pinnedItems.isEmpty()) {
            content.addView(sectionHeader("Pinned", "See All", () ->
                    pushScreen(new Screen("pinned", this::buildPinned,
                            true))));
            content.addView(pinnedCardRow(pinnedItems, 136));
        }

        List<String> folderNames = engine.folderNames();
        if (!folderNames.isEmpty()) {
            content.addView(sectionHeader("Folders", "See All", () ->
                    pushScreen(new Screen("playlists",
                            this::buildPlaylists, true))));
            HorizontalScrollView folderScroll =
                    new HorizontalScrollView(this);
            folderScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout folderRow = new LinearLayout(this);
            folderRow.setOrientation(LinearLayout.HORIZONTAL);
            folderRow.setPadding(dp(20), 0, dp(4), 0);
            for (String folder : folderNames) {
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                FrameLayout tileWrap = new FrameLayout(this);
                tileWrap.addView(folderTile(136, 12),
                        new FrameLayout.LayoutParams(dp(136), dp(136)));
                FrameLayout.LayoutParams badgeParams =
                        new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                Gravity.BOTTOM | Gravity.START);
                badgeParams.leftMargin = dp(8);
                badgeParams.bottomMargin = dp(8);
                tileWrap.addView(pinnedTypeBadge(5), badgeParams);
                card.addView(tileWrap, new LinearLayout.LayoutParams(
                        dp(136), dp(136)));
                TextView title = singleLine(folder, 15, C_TEXT, true);
                title.setPadding(0, dp(8), 0, 0);
                card.addView(title);
                TextView sub = singleLine(folderSubtitle(folder), 13,
                        C_SECONDARY, false);
                sub.setPadding(0, dp(2), 0, 0);
                card.addView(sub);
                card.setOnClickListener(v -> {
                    haptic(v);
                    openFolder(folder);
                });
                card.setOnLongClickListener(v -> {
                    haptic(v);
                    showCollectionOptions(5, folder);
                    return true;
                });
                labelA11y(card, collectionA11y("Folder", folder,
                        folderSubtitle(folder),
                        engine.isCollectionPinned("folder", folder)));
                hideFromA11y(tileWrap);
                hideFromA11y(title);
                hideFromA11y(sub);
                LinearLayout.LayoutParams cardParams =
                        new LinearLayout.LayoutParams(dp(136),
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                cardParams.rightMargin = dp(16);
                folderRow.addView(card, cardParams);
            }
            folderScroll.addView(folderRow);
            content.addView(folderScroll);
        }

        content.addView(libraryMenuRow(G_PLAYLIST, "Playlists", () ->
                pushScreen(new Screen("playlists", this::buildPlaylists, true))));
        content.addView(libraryMenuRow(G_MIC, "Artists", () ->
                pushScreen(new Screen("artists", this::buildArtists, true))));
        content.addView(libraryMenuRow(G_DISC, "Albums", () ->
                pushScreen(new Screen("albums", this::buildAlbums, true))));
        content.addView(libraryMenuRow(G_NOTE, "Songs", () ->
                pushScreen(new Screen("songs", this::buildSongs, false))));
        content.addView(libraryMenuRow(G_HEART, "Favorites", () ->
                pushScreen(new Screen("favorites", () -> buildTrackCollection(
                        "Favorites", "Library", () -> engine.favoriteTracks(),
                        true, null,
                        "No favorites yet.\nTap the heart on any song and it will live here."),
                        true))));
        content.addView(libraryMenuRow(G_PIN, "Pinned", () ->
                pushScreen(new Screen("pinned", this::buildPinned,
                        true))));
        content.addView(libraryMenuRow(G_STATS, "Replay", () ->
                openReplay("Library")));

        // Add / scan actions.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(dp(20), dp(16), dp(20), dp(4));
        LinearLayout add = iconTextButton(G_PLUS, "Add music", C_SURFACE, C_ACCENT);
        add.setOnClickListener(v -> {
            haptic(v);
            pickAudio();
        });
        actions.addView(add, new LinearLayout.LayoutParams(0, dp(48), 1f));
        View gap = new View(this);
        actions.addView(gap, new LinearLayout.LayoutParams(dp(12), 1));
        boolean permitted = hasAudioPermission();
        LinearLayout scan = iconTextButton(G_SEARCH,
                permitted ? "Rescan library" : "Scan my music",
                permitted ? C_SURFACE : C_ACCENT,
                permitted ? C_ACCENT : Color.WHITE);
        scan.setOnClickListener(v -> {
            haptic(v);
            if (hasAudioPermission()) {
                lastScanMs = 0;
                scanLibrary(true);
            } else {
                requestAudioPermission();
            }
        });
        actions.addView(scan, new LinearLayout.LayoutParams(0, dp(48), 1f));
        content.addView(actions);

        TextView scanNote = text(permitted
                ? "Songs on this phone appear here automatically."
                : "Allow access and RuvaMusic will find the songs on this phone.",
                13, C_TERTIARY, false);
        scanNote.setPadding(dp(20), dp(8), dp(20), 0);
        content.addView(scanNote);

        List<PlayerEngine.Track> recent = engine.recentlyAdded(8);
        if (recent != null && !recent.isEmpty()) {
            content.addView(sectionHeader("Recently Added", "See All", () ->
                    pushScreen(new Screen("songs", this::buildSongs, false))));
            content.addView(trackGrid(recent));
        }
        return scrollOf(content);
    }

    private View libraryMenuRow(int glyph, String label, Runnable action) {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(16), dp(20), dp(16));
        row.setMinimumHeight(dp(56));
        IconView icon = new IconView(glyph, C_ACCENT, glyph == G_HEART);
        row.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView text = text(label, 17, C_TEXT, false);
        text.setPadding(dp(16), 0, 0, 0);
        row.addView(text, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        IconView chevron = new IconView(L10n.isArabic() ? G_CHEVRON_L : G_CHEVRON_R, C_TERTIARY, false);
        row.addView(chevron, new LinearLayout.LayoutParams(dp(20), dp(20)));
        row.setOnClickListener(v -> {
            haptic(v);
            action.run();
        });
        labelA11y(row, L10n.tr(label));
        hideFromA11y(icon);
        hideFromA11y(text);
        hideFromA11y(chevron);
        container.addView(row);
        container.addView(hairline(60));
        return container;
    }

    /** Two-column artwork grid; tapping plays the grid as a queue. */
    private View trackGrid(List<PlayerEngine.Track> tracks) {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(20), 0, dp(20), 0);
        for (int i = 0; i < tracks.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = 0; j < 2; j++) {
                int index = i + j;
                if (index < tracks.size()) {
                    PlayerEngine.Track track = tracks.get(index);
                    View card = trackCard(track, 0, true);
                    card.setOnClickListener(v -> {
                        haptic(v);
                        if (isCurrent(track)) {
                            engine.toggle();
                        } else {
                            engine.playQueue(new ArrayList<>(tracks), index);
                        }
                    });
                    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    if (j == 0) {
                        params.rightMargin = dp(16);
                    }
                    row.addView(card, params);
                } else {
                    row.addView(new View(this), new LinearLayout.LayoutParams(
                            0, 1, 1f));
                }
            }
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.bottomMargin = dp(16);
            grid.addView(row, rowParams);
        }
        return grid;
    }

    /** Artwork card; fixedWidthDp 0 = fill parent (grid), else horizontal card. */
    private View trackCard(PlayerEngine.Track track, int fixedWidthDp, boolean square) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        SquareImageView art = new SquareImageView();
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        roundCorners(art, 12);
        bindArt(art, track);
        art.setElevation(dp(4));
        if (fixedWidthDp > 0) {
            card.addView(art, new LinearLayout.LayoutParams(dp(fixedWidthDp), dp(fixedWidthDp)));
        } else {
            card.addView(art, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        TextView title = singleLine(track.title, 15, C_TEXT, true);
        title.setPadding(0, dp(8), 0, 0);
        card.addView(title);
        TextView artist = singleLine(track.artist, 13, C_SECONDARY, false);
        artist.setPadding(0, dp(2), 0, 0);
        card.addView(artist);
        labelA11y(card, trackA11y(track));
        hideFromA11y(art);
        hideFromA11y(title);
        hideFromA11y(artist);
        return card;
    }

    /** Horizontal scrolling row of artwork cards. */
    private View cardRow(List<PlayerEngine.Track> tracks, int cardWidthDp) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(20), 0, dp(4), 0);
        for (int i = 0; i < tracks.size(); i++) {
            final int index = i;
            PlayerEngine.Track track = tracks.get(i);
            View card = trackCard(track, cardWidthDp, true);
            card.setOnClickListener(v -> {
                haptic(v);
                if (isCurrent(track)) {
                    engine.toggle();
                } else {
                    engine.playQueue(new ArrayList<>(tracks), index);
                }
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    dp(cardWidthDp), ViewGroup.LayoutParams.WRAP_CONTENT);
            params.rightMargin = dp(16);
            row.addView(card, params);
        }
        scroll.addView(row);
        return scroll;
    }

    // ================================================================ Songs

    private View buildSongs() {
        LinearLayout rootView = screenRoot();
        rootView.addView(detailHeader("Songs", "Library"));
        final String[] query = {""};
        Supplier<List<PlayerEngine.Track>> source =
                () -> filterTracks(engine.tracks(), query[0]);
        rootView.addView(playShuffleRow(source));

        TrackAdapter adapter = new TrackAdapter(source, true, null, false);
        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.VERTICAL);
        searchWrap.setPadding(dp(20), 0, dp(20), dp(10));
        searchWrap.addView(searchField("Search songs", onQueryChanged(() -> {
            EditText input = (EditText) searchWrap.getChildAt(0).getTag();
            query[0] = input.getText().toString();
            adapter.refresh();
        })));
        rootView.addView(searchWrap);
        if (engine.isScanningLibrary()) {
            rootView.addView(scanSkeletonCard());
        }

        FrameLayout listWrap = new FrameLayout(this);
        ListView list = trackListView(adapter, null);
        listWrap.addView(list, matchParent());
        TextView empty = emptyState("No songs match your search.");
        listWrap.addView(empty, matchParent());
        list.setEmptyView(empty);
        rootView.addView(listWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return rootView;
    }

    // ================================================================ Artists / Albums

    private Map<String, List<PlayerEngine.Track>> groupBy(boolean byArtist) {
        Map<String, List<PlayerEngine.Track>> groups = new LinkedHashMap<>();
        for (PlayerEngine.Track track : engine.tracks()) {
            String key = byArtist ? track.artist : track.album;
            if (key == null || key.isEmpty()) {
                key = byArtist ? "Unknown artist" : "Unknown album";
            }
            List<PlayerEngine.Track> list = groups.get(key);
            if (list == null) {
                list = new ArrayList<>();
                groups.put(key, list);
            }
            list.add(track);
        }
        return groups;
    }

    private View buildArtists() {
        LinearLayout rootView = screenRoot();
        rootView.addView(detailHeader("Artists", "Library"));
        Map<String, List<PlayerEngine.Track>> groups = groupBy(true);
        List<String> names = new ArrayList<>(groups.keySet());
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);

        ListView list = new ListView(this);
        list.setBackgroundColor(Color.TRANSPARENT);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() {
                return names.size();
            }

            @Override
            public Object getItem(int position) {
                return names.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                String name = names.get(position);
                List<PlayerEngine.Track> tracks = groups.get(name);
                LinearLayout container = new LinearLayout(MainActivity.this);
                container.setOrientation(LinearLayout.VERTICAL);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(20), dp(8), dp(20), dp(8));
                row.setMinimumHeight(dp(64));
                ImageView art = artView(tracks.get(0), 0);
                circleClip(art);
                row.addView(art, new LinearLayout.LayoutParams(dp(48), dp(48)));
                LinearLayout titles = new LinearLayout(MainActivity.this);
                titles.setOrientation(LinearLayout.VERTICAL);
                titles.setPadding(dp(12), 0, 0, 0);
                titles.addView(singleLine(name, 17, C_TEXT, false));
                TextView count = text(tracks.size()
                        + (tracks.size() == 1 ? " song" : " songs"),
                        13, C_SECONDARY, false);
                count.setPadding(0, dp(3), 0, 0);
                titles.addView(count);
                row.addView(titles, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (engine.isCollectionPinned("artist", name)) {
                    IconView pin = new IconView(G_PIN, C_ACCENT, true);
                    row.addView(pin, new LinearLayout.LayoutParams(
                            dp(18), dp(18)));
                }
                IconView chevron = new IconView(L10n.isArabic() ? G_CHEVRON_L : G_CHEVRON_R, C_TERTIARY, false);
                LinearLayout.LayoutParams chevronParams =
                        new LinearLayout.LayoutParams(dp(18), dp(18));
                chevronParams.leftMargin = dp(8);
                row.addView(chevron, chevronParams);
                labelA11y(container, collectionA11y("Artist", name,
                        tracks.size() + (tracks.size() == 1
                                ? " song" : " songs"),
                        engine.isCollectionPinned("artist", name)));
                hideFromA11y(row);
                makeRowTappable(container, () -> openArtist(name));
                container.setOnLongClickListener(v -> {
                    haptic(v);
                    showCollectionOptions(4, name);
                    return true;
                });
                container.addView(row);
                container.addView(hairline(80));
                return container;
            }
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            openArtist(names.get(position));
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            haptic(view);
            showCollectionOptions(4, names.get(position));
            return true;
        });
        rootView.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return rootView;
    }

    private View buildAlbums() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(40));
        content.addView(detailHeader("Albums", "Library"));
        Map<String, List<PlayerEngine.Track>> groups = groupBy(false);
        List<String> names = new ArrayList<>(groups.keySet());
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(20), dp(4), dp(20), 0);
        for (int i = 0; i < names.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = 0; j < 2; j++) {
                int index = i + j;
                if (index < names.size()) {
                    String name = names.get(index);
                    List<PlayerEngine.Track> tracks = groups.get(name);
                    LinearLayout card = new LinearLayout(this);
                    card.setOrientation(LinearLayout.VERTICAL);
                    SquareImageView art = new SquareImageView();
                    art.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    roundCorners(art, 12);
                    bindArt(art, tracks.get(0));
                    card.addView(art, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                    LinearLayout titleRow = new LinearLayout(this);
                    titleRow.setOrientation(LinearLayout.HORIZONTAL);
                    titleRow.setGravity(Gravity.CENTER_VERTICAL);
                    titleRow.setPadding(0, dp(8), 0, 0);
                    titleRow.addView(singleLine(name, 15, C_TEXT, true),
                            new LinearLayout.LayoutParams(0,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    1f));
                    if (engine.isCollectionPinned("album", name)) {
                        IconView pin = new IconView(G_PIN, C_ACCENT, true);
                        titleRow.addView(pin, new LinearLayout.LayoutParams(
                                dp(16), dp(16)));
                    }
                    card.addView(titleRow);
                    String artist = tracks.get(0).artist;
                    TextView sub = singleLine((artist == null ? "" : artist + " · ")
                            + tracks.size() + (tracks.size() == 1 ? " song" : " songs"),
                            13, C_SECONDARY, false);
                    sub.setPadding(0, dp(2), 0, 0);
                    card.addView(sub);
                    card.setOnClickListener(v -> {
                        haptic(v);
                        openAlbum(name);
                    });
                    card.setOnLongClickListener(v -> {
                        haptic(v);
                        showCollectionOptions(3, name);
                        return true;
                    });
                    labelA11y(card, collectionA11y("Album", name,
                            (artist == null ? "" : artist + " · ")
                                    + tracks.size()
                                    + (tracks.size() == 1
                                            ? " song" : " songs"),
                            engine.isCollectionPinned("album", name)));
                    hideFromA11y(art);
                    hideFromA11y(titleRow);
                    hideFromA11y(sub);
                    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    if (j == 0) {
                        params.rightMargin = dp(16);
                    }
                    row.addView(card, params);
                } else {
                    row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
                }
            }
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.bottomMargin = dp(16);
            grid.addView(row, rowParams);
        }
        content.addView(grid);
        return scrollOf(content);
    }

    // ================================================================ Playlists

    private View buildPlaylists() {
        LinearLayout rootView = screenRoot();
        rootView.addView(detailHeader("Playlists", "Library"));
        final String[] query = {""};
        final boolean[] reordering = {false};

        LinearLayout addRow = new LinearLayout(this);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        addRow.setPadding(dp(20), dp(8), dp(20), dp(8));
        addRow.setMinimumHeight(dp(56));
        IconView plus = new IconView(G_PLUS, C_ACCENT, false);
        addRow.addView(plus, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView addLabel = text("New Playlist", 17, C_ACCENT, false);
        addLabel.setPadding(dp(16), 0, 0, 0);
        addRow.addView(addLabel);
        addRow.setOnClickListener(v -> {
            haptic(v);
            showNameInput("New Playlist", "Playlist name", name -> {
                if (engine.createPlaylist(name)) {
                    dismissSheet();
                    refreshTopScreen();
                } else {
                    toast("A playlist with that name already exists");
                }
            });
        });
        rootView.addView(addRow);
        View addHairline = hairline(60);
        rootView.addView(addHairline);

        LinearLayout addFolderRow = new LinearLayout(this);
        addFolderRow.setOrientation(LinearLayout.HORIZONTAL);
        addFolderRow.setGravity(Gravity.CENTER_VERTICAL);
        addFolderRow.setPadding(dp(20), dp(8), dp(20), dp(8));
        addFolderRow.setMinimumHeight(dp(56));
        IconView folderPlus = new IconView(G_FOLDER, C_ACCENT, false);
        addFolderRow.addView(folderPlus,
                new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView addFolderLabel = text("New Folder", 17, C_ACCENT, false);
        addFolderLabel.setPadding(dp(16), 0, 0, 0);
        addFolderRow.addView(addFolderLabel);
        addFolderRow.setOnClickListener(v -> {
            haptic(v);
            showNameInput("New Folder", "Folder name", name -> {
                if (engine.createFolder(name)) {
                    dismissSheet();
                    refreshTopScreen();
                } else {
                    toast("A folder with that name already exists");
                }
            });
        });
        rootView.addView(addFolderRow);
        View addFolderHairline = hairline(60);
        rootView.addView(addFolderHairline);

        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.VERTICAL);
        searchWrap.setPadding(dp(20), dp(10), dp(20), dp(10));
        rootView.addView(searchWrap);

        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(glassAccentBg(16));
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        IconView grip = new IconView(G_GRIP, C_ACCENT, true);
        banner.addView(grip, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView bannerText = text("Your order. Tap the arrows to move "
                + "folders and playlists — every move is saved "
                + "automatically.",
                13, C_SECONDARY, false);
        bannerText.setPadding(dp(10), 0, 0, 0);
        bannerText.setLineSpacing(dp(2), 1f);
        banner.addView(bannerText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams bannerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bannerParams.leftMargin = dp(20);
        bannerParams.rightMargin = dp(20);
        bannerParams.bottomMargin = dp(10);
        banner.setVisibility(View.GONE);
        rootView.addView(banner, bannerParams);

        LinearLayout toggleRow = new LinearLayout(this);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleRow.setGravity(Gravity.CENTER_VERTICAL);
        toggleRow.setPadding(dp(20), 0, dp(20), dp(10));
        TextView countLabel = text("", 13, C_SECONDARY, false);
        toggleRow.addView(countLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout toggle = iconTextButton(G_GRIP, "Reorder",
                C_SURFACE, C_ACCENT);
        toggleRow.addView(toggle, new LinearLayout.LayoutParams(
                dp(150), dp(44)));
        rootView.addView(toggleRow);

        // Shown entries are "F:<folder>" / "P:<playlist>".
        final List<String> shown = new ArrayList<>();
        FrameLayout listWrap = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setBackgroundColor(Color.TRANSPARENT);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        final BaseAdapter[] adapterRef = new BaseAdapter[1];
        BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return shown.size();
            }

            @Override
            public Object getItem(int position) {
                return shown.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView,
                                ViewGroup parent) {
                String entry = shown.get(position);
                boolean isFolder = entry.startsWith("F:");
                String name = entry.substring(2);
                LinearLayout container = new LinearLayout(
                        MainActivity.this);
                container.setOrientation(LinearLayout.VERTICAL);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(20), dp(8), dp(8), dp(8));
                row.setMinimumHeight(dp(64));
                if (reordering[0]) {
                    TextView pos = text(String.valueOf(position + 1),
                            15, C_ACCENT, true);
                    pos.setGravity(Gravity.CENTER);
                    row.addView(pos, new LinearLayout.LayoutParams(
                            dp(30), ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                if (isFolder) {
                    row.addView(folderTile(48, 10),
                            new LinearLayout.LayoutParams(dp(48), dp(48)));
                } else {
                    List<PlayerEngine.Track> tracks =
                            engine.playlistTracks(name);
                    if (tracks != null && !tracks.isEmpty()) {
                        row.addView(artView(tracks.get(0), 8),
                                new LinearLayout.LayoutParams(
                                        dp(48), dp(48)));
                    } else {
                        IconView icon = new IconView(G_PLAYLIST, C_ACCENT,
                                false);
                        icon.setBackground(glassBg(8));
                        icon.setPadding(dp(12), dp(12), dp(12), dp(12));
                        row.addView(icon, new LinearLayout.LayoutParams(
                                dp(48), dp(48)));
                    }
                }
                LinearLayout titles = new LinearLayout(MainActivity.this);
                titles.setOrientation(LinearLayout.VERTICAL);
                titles.setPadding(dp(12), 0, 0, 0);
                titles.addView(singleLine(name, 17, C_TEXT, false));
                String subtitle;
                if (isFolder) {
                    subtitle = folderSubtitle(name);
                } else {
                    int count = engine.playlistTracks(name).size();
                    subtitle = count + (count == 1 ? " song" : " songs");
                    String inFolder = engine.folderOfPlaylist(name);
                    if (inFolder != null) {
                        // Only reachable from search: say where it lives.
                        subtitle += " · " + inFolder;
                    }
                }
                TextView countText = text(subtitle, 13, C_SECONDARY, false);
                countText.setPadding(0, dp(3), 0, 0);
                titles.addView(countText);
                row.addView(titles, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (reordering[0]) {
                    int folderCount = engine.folderNames().size();
                    boolean canUp = isFolder ? position > 0
                            : position > folderCount;
                    boolean canDown = isFolder
                            ? position < folderCount - 1
                            : position < shown.size() - 1;
                    IconView up = new IconView(G_CHEVRON_U, C_ACCENT, false);
                    up.setBackground(glassBg(12));
                    up.setPadding(dp(10), dp(12), dp(10), dp(12));
                    up.setContentDescription(L10n.tr("Move up"));
                    up.setAlpha(canUp ? 1f : 0.25f);
                    up.setOnClickListener(v -> {
                        if (canUp) {
                            haptic(v);
                            if (isFolder) {
                                engine.moveFolder(name, -1);
                            } else {
                                engine.movePlaylistAmong(name, -1,
                                        loosePlaylistNames());
                            }
                            refreshPlaylistsList(shown, query[0],
                                    reordering[0], adapterRef[0],
                                    countLabel, toggle);
                        }
                    });
                    LinearLayout.LayoutParams upParams =
                            new LinearLayout.LayoutParams(dp(44), dp(48));
                    upParams.leftMargin = dp(4);
                    row.addView(up, upParams);
                    IconView down = new IconView(G_CHEVRON_D, C_ACCENT,
                            false);
                    down.setBackground(glassBg(12));
                    down.setPadding(dp(10), dp(12), dp(10), dp(12));
                    down.setContentDescription(L10n.tr("Move down"));
                    down.setAlpha(canDown ? 1f : 0.25f);
                    down.setOnClickListener(v -> {
                        if (canDown) {
                            haptic(v);
                            if (isFolder) {
                                engine.moveFolder(name, 1);
                            } else {
                                engine.movePlaylistAmong(name, 1,
                                        loosePlaylistNames());
                            }
                            refreshPlaylistsList(shown, query[0],
                                    reordering[0], adapterRef[0],
                                    countLabel, toggle);
                        }
                    });
                    LinearLayout.LayoutParams downParams =
                            new LinearLayout.LayoutParams(dp(44), dp(48));
                    downParams.leftMargin = dp(8);
                    downParams.rightMargin = dp(8);
                    row.addView(down, downParams);
                } else {
                    if (engine.isCollectionPinned(
                            isFolder ? "folder" : "playlist", name)) {
                        IconView pin = new IconView(G_PIN, C_ACCENT, true);
                        row.addView(pin, new LinearLayout.LayoutParams(
                                dp(18), dp(18)));
                    }
                    IconView dots = new IconView(G_DOTS, C_SECONDARY, true);
                    dots.setPadding(dp(12), dp(12), dp(12), dp(12));
                    dots.setContentDescription(L10n.tr("More options")
                            + ": " + name);
                    dots.setOnClickListener(v -> {
                        if (isFolder) {
                            showCollectionOptions(5, name);
                        } else {
                            showPlaylistOptions(name);
                        }
                    });
                    row.addView(dots, new LinearLayout.LayoutParams(
                            dp(48), dp(48)));
                }
                labelA11y(container, collectionA11y(
                        isFolder ? "Folder" : "Playlist", name, subtitle,
                        engine.isCollectionPinned(
                                isFolder ? "folder" : "playlist", name)));
                hideFromA11y(titles);
                makeRowTappable(container, () -> {
                    if (reordering[0]) {
                        return;
                    }
                    if (isFolder) {
                        openFolder(name);
                    } else {
                        pushScreen(new Screen("playlist:" + name,
                                () -> buildPlaylistDetail(name), false));
                    }
                });
                container.setOnLongClickListener(v -> {
                    if (reordering[0]) {
                        return true;
                    }
                    haptic(v);
                    if (isFolder) {
                        showCollectionOptions(5, name);
                    } else {
                        showPlaylistOptions(name);
                    }
                    return true;
                });
                container.addView(row);
                container.addView(hairline(80));
                return container;
            }
        };
        adapterRef[0] = adapter;
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (reordering[0]) {
                return;
            }
            String entry = shown.get(position);
            String name = entry.substring(2);
            if (entry.startsWith("F:")) {
                openFolder(name);
            } else {
                pushScreen(new Screen("playlist:" + name,
                        () -> buildPlaylistDetail(name), false));
            }
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (reordering[0]) {
                return true;
            }
            haptic(view);
            String entry = shown.get(position);
            if (entry.startsWith("F:")) {
                showCollectionOptions(5, entry.substring(2));
            } else {
                showPlaylistOptions(entry.substring(2));
            }
            return true;
        });
        listWrap.addView(list, matchParent());
        TextView empty = emptyState(
                "No playlists yet.\nCreate one and add songs with the … button.");
        listWrap.addView(empty, matchParent());
        list.setEmptyView(empty);
        rootView.addView(listWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        searchWrap.addView(searchField("Search folders and playlists",
                onQueryChanged(() -> {
                    EditText input =
                            (EditText) searchWrap.getChildAt(0).getTag();
                    query[0] = input.getText().toString();
                    refreshPlaylistsList(shown, query[0], reordering[0],
                            adapter, countLabel, toggle);
                    empty.setText(L10n.tr(query[0].trim().isEmpty()
                            ? "No playlists yet.\n"
                                    + "Create one and add songs with "
                                    + "the … button."
                            : "No folders or playlists match your search."));
                })));
        toggle.setOnClickListener(v -> {
            haptic(v);
            reordering[0] = !reordering[0];
            if (reordering[0]) {
                query[0] = "";
                EditText input =
                        (EditText) searchWrap.getChildAt(0).getTag();
                input.setText("");
            }
            searchWrap.setVisibility(reordering[0]
                    ? View.GONE : View.VISIBLE);
            addRow.setVisibility(reordering[0]
                    ? View.GONE : View.VISIBLE);
            addHairline.setVisibility(reordering[0]
                    ? View.GONE : View.VISIBLE);
            addFolderRow.setVisibility(reordering[0]
                    ? View.GONE : View.VISIBLE);
            addFolderHairline.setVisibility(reordering[0]
                    ? View.GONE : View.VISIBLE);
            banner.setVisibility(reordering[0]
                    ? View.VISIBLE : View.GONE);
            toggle.removeAllViews();
            IconView icon = new IconView(reordering[0] ? G_CHECK : G_GRIP,
                    reordering[0] ? C_ON_ACCENT : C_ACCENT, false);
            toggle.addView(icon, new LinearLayout.LayoutParams(
                    dp(20), dp(20)));
            TextView label = text(reordering[0] ? "Done" : "Reorder",
                    15, reordering[0] ? C_ON_ACCENT : C_ACCENT, true);
            label.setPadding(dp(8), 0, 0, 0);
            toggle.addView(label);
            toggle.setBackground(reordering[0]
                    ? roundedBg(C_ACCENT, 16) : glassBg(16));
            refreshPlaylistsList(shown, query[0], reordering[0], adapter,
                    countLabel, toggle);
        });
        refreshPlaylistsList(shown, query[0], reordering[0], adapter,
                countLabel, toggle);
        return rootView;
    }

    /** Playlists that are not inside any folder, in list order. */
    private List<String> loosePlaylistNames() {
        List<String> loose = new ArrayList<>();
        for (String name : engine.playlistNames()) {
            if (engine.folderOfPlaylist(name) == null) {
                loose.add(name);
            }
        }
        return loose;
    }

    /**
     * Refills the playlists list: folders first, then loose
     * playlists (playlists inside a folder stay hidden here;
     * search still finds them and names their folder).
     * Reorder mode shows folders first, then loose playlists
     * (v0.22.0); each block reorders within itself.
     */
    private void refreshPlaylistsList(List<String> shown, String query,
                                      boolean reordering,
                                      BaseAdapter adapter,
                                      TextView countLabel, View toggle) {
        List<String> folders = engine.folderNames();
        List<String> loose = loosePlaylistNames();
        String q = query == null ? ""
                : query.trim().toLowerCase(Locale.ROOT);
        shown.clear();
        if (reordering) {
            for (String name : folders) {
                shown.add("F:" + name);
            }
            for (String name : loose) {
                shown.add("P:" + name);
            }
        } else if (q.isEmpty()) {
            for (String name : folders) {
                shown.add("F:" + name);
            }
            for (String name : loose) {
                shown.add("P:" + name);
            }
        } else {
            for (String name : folders) {
                if (name.toLowerCase(Locale.ROOT).contains(q)) {
                    shown.add("F:" + name);
                }
            }
            for (String name : engine.playlistNames()) {
                if (name.toLowerCase(Locale.ROOT).contains(q)) {
                    shown.add("P:" + name);
                }
            }
        }
        adapter.notifyDataSetChanged();
        int totalPlaylists = engine.playlistNames().size();
        String label;
        if (!q.isEmpty()) {
            label = shown.size() + " / "
                    + (folders.size() + totalPlaylists) + " items";
        } else if (!folders.isEmpty()) {
            label = folders.size()
                    + (folders.size() == 1 ? " folder" : " folders")
                    + " · " + totalPlaylists
                    + (totalPlaylists == 1 ? " playlist" : " playlists");
        } else {
            label = totalPlaylists
                    + (totalPlaylists == 1 ? " playlist" : " playlists");
        }
        countLabel.setText(L10n.tr(label));
        toggle.setVisibility(loose.size() > 1 || folders.size() > 1
                ? View.VISIBLE : View.GONE);
    }

    private void showPlaylistOptions(String name) {
        showCollectionOptions(2, name);
    }

    private View buildPlaylistDetail(String name) {
        LinearLayout extra = new LinearLayout(this);
        extra.setOrientation(LinearLayout.VERTICAL);
        LinearLayout mixButton = iconTextButton(G_MIX, "Mixed Playlist",
                C_ACCENT, Color.WHITE);
        mixButton.setOnClickListener(v -> {
            haptic(v);
            openMixedPlaylist(name);
        });
        LinearLayout.LayoutParams mixParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        mixParams.leftMargin = dp(20);
        mixParams.rightMargin = dp(20);
        mixParams.bottomMargin = dp(12);
        extra.addView(mixButton, mixParams);
        LinearLayout.LayoutParams pinParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        pinParams.leftMargin = dp(20);
        pinParams.rightMargin = dp(20);
        pinParams.bottomMargin = dp(12);
        extra.addView(pinToggleButton(2, name), pinParams);
        String inFolder = engine.folderOfPlaylist(name);
        LinearLayout moveButton = iconTextButton(G_FOLDER,
                inFolder == null ? "Move to Folder…"
                        : "In Folder: " + inFolder,
                C_SURFACE, C_ACCENT);
        moveButton.setOnClickListener(v -> {
            haptic(v);
            showMoveToFolder(name);
        });
        LinearLayout.LayoutParams moveParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        moveParams.leftMargin = dp(20);
        moveParams.rightMargin = dp(20);
        moveParams.bottomMargin = dp(12);
        extra.addView(moveButton, moveParams);
        LinearLayout renameButton = iconTextButton(G_SETTINGS,
                "Rename Playlist", C_SURFACE, C_ACCENT);
        renameButton.setOnClickListener(v -> {
            haptic(v);
            renamePlaylistFlow(name);
        });
        LinearLayout.LayoutParams renameParams =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        renameParams.leftMargin = dp(20);
        renameParams.rightMargin = dp(20);
        renameParams.bottomMargin = dp(12);
        extra.addView(renameButton, renameParams);
        TextView delete = text("Delete Playlist", 16, C_ACCENT, false);
        delete.setGravity(Gravity.CENTER);
        delete.setPadding(0, dp(4), 0, dp(12));
        delete.setOnClickListener(v -> showConfirm("Delete Playlist",
                "“" + name + "” will be removed. The songs stay in your library.",
                "Delete", () -> {
                    engine.deletePlaylist(name);
                    popScreen();
                }));
        extra.addView(delete);
        return buildOrderedCollection(name, "Playlists",
                () -> {
                    List<PlayerEngine.Track> tracks =
                            engine.playlistTracks(name);
                    return tracks == null ? new ArrayList<>() : tracks;
                }, name, "Search in playlist",
                "This playlist is empty.\n"
                        + "Add songs with the … button on any song.",
                (track, delta) -> engine.moveInPlaylist(name, track, delta),
                extra);
    }


    // ==================================================== Playlist Folders
    // v0.21.0: folders group playlists (original local
    // implementation). Playlists inside a folder hide from
    // the general list; the folder plays/shuffles as one queue
    // with duplicate songs removed, and pins like any collection.

    /** Move-to-folder sheet for one playlist. */
    private void showMoveToFolder(String playlist) {
        String current = engine.folderOfPlaylist(playlist);
        LinearLayout sheet = sheetContainer();
        TextView title = text("Move to Folder", 20, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(4));
        sheet.addView(title);
        TextView sub = text(playlist, 13, C_SECONDARY, false);
        sub.setPadding(0, 0, 0, dp(8));
        sheet.addView(sub);
        List<String> folders = engine.folderNames();
        if (folders.isEmpty()) {
            TextView note = text(
                    "No folders yet. Create one to group playlists together.",
                    14, C_SECONDARY, false);
            note.setPadding(0, dp(4), 0, dp(10));
            note.setLineSpacing(dp(3), 1f);
            sheet.addView(note);
        }
        for (String folder : folders) {
            final String target = folder;
            boolean isCurrent = target.equals(current);
            sheet.addView(sheetOption(isCurrent ? G_CHECK : G_FOLDER,
                    target, isCurrent ? C_ACCENT : C_TEXT, () -> {
                        engine.movePlaylistToFolder(playlist, target);
                        dismissSheet();
                        toast("Moved to " + target);
                        rebuildTopScreen();
                    }));
            sheet.addView(hairline(44));
        }
        if (current != null) {
            sheet.addView(sheetOption(G_X, "Remove from Folder",
                    C_ACCENT, () -> {
                        engine.movePlaylistToFolder(playlist, null);
                        dismissSheet();
                        toast("Removed from folder");
                        rebuildTopScreen();
                    }));
            sheet.addView(hairline(44));
        }
        sheet.addView(sheetOption(G_PLUS, "New Folder…", C_ACCENT, () ->
                showNameInput("New Folder", "Folder name", name -> {
                    if (engine.createFolder(name)) {
                        engine.movePlaylistToFolder(playlist, name);
                        dismissSheet();
                        toast("Moved to " + name);
                        rebuildTopScreen();
                    } else {
                        toast("A folder with that name already exists");
                    }
                })));
        sheet.addView(hairline(0));
        TextView cancel = text("Cancel", 17, C_ACCENT, true);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(15), 0, dp(2));
        cancel.setOnClickListener(v -> dismissSheet());
        sheet.addView(cancel);
        showSheet(sheet);
    }

    /** Add-playlists sheet for a folder (moves playlists into it). */
    private void showAddPlaylistsToFolder(String folder) {
        LinearLayout sheet = sheetContainer();
        TextView title = text("Add Playlists", 20, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(4));
        sheet.addView(title);
        TextView sub = text(folder, 13, C_SECONDARY, false);
        sub.setPadding(0, 0, 0, dp(8));
        sheet.addView(sub);
        int offered = 0;
        for (String playlist : engine.playlistNames()) {
            if (folder.equals(engine.folderOfPlaylist(playlist))) {
                continue;
            }
            offered++;
            final String target = playlist;
            String inFolder = engine.folderOfPlaylist(playlist);
            String label = inFolder == null ? playlist
                    : playlist + " · " + inFolder;
            sheet.addView(sheetOption(G_PLAYLIST, label, C_TEXT, () -> {
                engine.movePlaylistToFolder(target, folder);
                dismissSheet();
                toast("Moved to " + folder);
                rebuildTopScreen();
            }));
            sheet.addView(hairline(44));
        }
        if (offered == 0) {
            TextView note = text(
                    "Every playlist is already in this folder.",
                    14, C_SECONDARY, false);
            note.setPadding(0, dp(4), 0, dp(10));
            sheet.addView(note);
        }
        sheet.addView(sheetOption(G_PLUS, "New Playlist…", C_ACCENT, () ->
                showNameInput("New Playlist", "Playlist name", name -> {
                    if (engine.createPlaylist(name)) {
                        engine.movePlaylistToFolder(name, folder);
                        dismissSheet();
                        toast("Moved to " + folder);
                        rebuildTopScreen();
                    } else {
                        toast("A playlist with that name already exists");
                    }
                })));
        sheet.addView(hairline(0));
        TextView cancel = text("Cancel", 17, C_ACCENT, true);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(15), 0, dp(2));
        cancel.setOnClickListener(v -> dismissSheet());
        sheet.addView(cancel);
        showSheet(sheet);
    }

    private void renamePlaylistFlow(String name) {
        showNameInput("Rename Playlist", "Playlist name", name,
                "Rename", newName -> {
                    if (engine.renamePlaylist(name, newName)) {
                        dismissSheet();
                        toast("Playlist renamed");
                        String trimmed = newName.trim();
                        String topId = stack.isEmpty() ? null
                                : stack.get(stack.size() - 1).id;
                        if (("playlist:" + name).equals(topId)
                                || ("mixed:" + name).equals(topId)) {
                            popScreen();
                            pushScreen(new Screen(
                                    "playlist:" + trimmed,
                                    () -> buildPlaylistDetail(trimmed),
                                    false));
                        } else {
                            rebuildTopScreen();
                        }
                    } else {
                        toast("A playlist with that name already exists");
                    }
                });
    }

    private void renameFolderFlow(String name) {
        showNameInput("Rename Folder", "Folder name", name, "Rename",
                newName -> {
                    if (engine.renameFolder(name, newName)) {
                        dismissSheet();
                        toast("Folder renamed");
                        if (!stack.isEmpty() && ("folder:" + name).equals(
                                stack.get(stack.size() - 1).id)) {
                            popScreen();
                            openFolder(newName.trim());
                        } else {
                            rebuildTopScreen();
                        }
                    } else {
                        toast("A folder with that name already exists");
                    }
                });
    }

    private void deleteFolderFlow(String name) {
        showConfirm("Delete Folder",
                "“" + name + "” will be removed. "
                        + "The playlists inside stay in your library.",
                "Delete", () -> {
                    boolean onFolderScreen = !stack.isEmpty()
                            && ("folder:" + name).equals(
                                    stack.get(stack.size() - 1).id);
                    engine.deleteFolder(name);
                    toast("Folder deleted");
                    if (onFolderScreen) {
                        popScreen();
                    } else {
                        rebuildTopScreen();
                    }
                });
    }

    /** One folder: hero, Play/Shuffle all, pin, its playlists. */
    private View buildFolderDetail(String name) {
        LinearLayout rootView = screenRoot();
        rootView.addView(detailHeader(name, "Playlists"));
        if (!engine.folderExists(name)) {
            rootView.addView(emptyState("This folder is gone.\n"
                    + "It may have been renamed or deleted."));
            return rootView;
        }
        final String[] query = {""};

        // Gradient hero: folder tile, type badge, counts.
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setBackground(folderBg(20));
        hero.setPadding(dp(18), dp(18), dp(18), dp(18));
        FrameLayout heroTile = new FrameLayout(this);
        heroTile.setBackground(glassBg(16));
        IconView heroIcon = new IconView(G_FOLDER, C_ON_ACCENT, true);
        heroTile.addView(heroIcon, new FrameLayout.LayoutParams(
                dp(40), dp(40), Gravity.CENTER));
        hero.addView(heroTile, new LinearLayout.LayoutParams(
                dp(72), dp(72)));
        LinearLayout heroTitles = new LinearLayout(this);
        heroTitles.setOrientation(LinearLayout.VERTICAL);
        heroTitles.setPadding(dp(16), 0, 0, 0);
        heroTitles.addView(pinnedTypeBadge(5));
        TextView heroName = singleLine(name, 22, C_TEXT, true);
        heroName.setPadding(0, dp(8), 0, 0);
        heroTitles.addView(heroName);
        TextView heroSub = text(folderSubtitle(name), 14,
                C_SECONDARY, false);
        heroSub.setPadding(0, dp(4), 0, 0);
        heroTitles.addView(heroSub);
        hero.addView(heroTitles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams heroParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        heroParams.leftMargin = dp(20);
        heroParams.rightMargin = dp(20);
        heroParams.bottomMargin = dp(6);
        rootView.addView(hero, heroParams);

        rootView.addView(playShuffleRow(() -> engine.folderTracks(name)));
        rootView.addView(pinToggleRow(5, name));

        LinearLayout addButton = iconTextButton(G_PLUS, "Add Playlists",
                C_SURFACE, C_ACCENT);
        addButton.setOnClickListener(v -> {
            haptic(v);
            showAddPlaylistsToFolder(name);
        });
        LinearLayout.LayoutParams addParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        addParams.leftMargin = dp(20);
        addParams.rightMargin = dp(20);
        addParams.bottomMargin = dp(12);
        rootView.addView(addButton, addParams);

        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.VERTICAL);
        searchWrap.setPadding(dp(20), 0, dp(20), dp(10));
        rootView.addView(searchWrap);

        LinearLayout countRow = new LinearLayout(this);
        countRow.setOrientation(LinearLayout.HORIZONTAL);
        countRow.setPadding(dp(20), 0, dp(20), dp(10));
        TextView countLabel = text("", 13, C_SECONDARY, false);
        countRow.addView(countLabel);
        rootView.addView(countRow);

        final List<String> shown = new ArrayList<>();
        FrameLayout listWrap = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setBackgroundColor(Color.TRANSPARENT);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return shown.size();
            }

            @Override
            public Object getItem(int position) {
                return shown.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView,
                                ViewGroup parent) {
                String playlist = shown.get(position);
                LinearLayout container = new LinearLayout(
                        MainActivity.this);
                container.setOrientation(LinearLayout.VERTICAL);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(20), dp(8), dp(8), dp(8));
                row.setMinimumHeight(dp(64));
                List<PlayerEngine.Track> tracks =
                        engine.playlistTracks(playlist);
                if (tracks != null && !tracks.isEmpty()) {
                    row.addView(artView(tracks.get(0), 8),
                            new LinearLayout.LayoutParams(dp(48), dp(48)));
                } else {
                    IconView icon = new IconView(G_PLAYLIST, C_ACCENT,
                            false);
                    icon.setBackground(glassBg(8));
                    icon.setPadding(dp(12), dp(12), dp(12), dp(12));
                    row.addView(icon, new LinearLayout.LayoutParams(
                            dp(48), dp(48)));
                }
                LinearLayout titles = new LinearLayout(MainActivity.this);
                titles.setOrientation(LinearLayout.VERTICAL);
                titles.setPadding(dp(12), 0, 0, 0);
                titles.addView(singleLine(playlist, 17, C_TEXT, false));
                int count = tracks == null ? 0 : tracks.size();
                TextView countText = text(count
                        + (count == 1 ? " song" : " songs"),
                        13, C_SECONDARY, false);
                countText.setPadding(0, dp(3), 0, 0);
                titles.addView(countText);
                row.addView(titles, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (engine.isCollectionPinned("playlist", playlist)) {
                    IconView pin = new IconView(G_PIN, C_ACCENT, true);
                    row.addView(pin, new LinearLayout.LayoutParams(
                            dp(18), dp(18)));
                }
                IconView dots = new IconView(G_DOTS, C_SECONDARY, true);
                dots.setPadding(dp(12), dp(12), dp(12), dp(12));
                dots.setContentDescription(L10n.tr("More options")
                        + ": " + playlist);
                dots.setOnClickListener(v -> showPlaylistOptions(playlist));
                row.addView(dots, new LinearLayout.LayoutParams(
                        dp(48), dp(48)));
                labelA11y(container, collectionA11y("Playlist", playlist,
                        count + (count == 1 ? " song" : " songs"),
                        engine.isCollectionPinned("playlist", playlist)));
                hideFromA11y(titles);
                makeRowTappable(container, () ->
                        pushScreen(new Screen("playlist:" + playlist,
                                () -> buildPlaylistDetail(playlist),
                                false)));
                container.setOnLongClickListener(v -> {
                    haptic(v);
                    showPlaylistOptions(playlist);
                    return true;
                });
                container.addView(row);
                container.addView(hairline(80));
                return container;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            String playlist = shown.get(position);
            pushScreen(new Screen("playlist:" + playlist,
                    () -> buildPlaylistDetail(playlist), false));
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            haptic(view);
            showPlaylistOptions(shown.get(position));
            return true;
        });
        listWrap.addView(list, matchParent());
        TextView empty = emptyState("This folder is empty.\n"
                + "Tap Add Playlists, or long-press a playlist and "
                + "choose Move to Folder.");
        listWrap.addView(empty, matchParent());
        list.setEmptyView(empty);
        rootView.addView(listWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Runnable refresh = () -> {
            List<String> all = engine.folderPlaylists(name);
            String q = query[0].trim().toLowerCase(Locale.ROOT);
            shown.clear();
            for (String playlist : all) {
                if (q.isEmpty() || playlist.toLowerCase(Locale.ROOT)
                        .contains(q)) {
                    shown.add(playlist);
                }
            }
            adapter.notifyDataSetChanged();
            String label = q.isEmpty()
                    ? all.size()
                            + (all.size() == 1 ? " playlist" : " playlists")
                    : shown.size() + " / " + all.size() + " playlists";
            countLabel.setText(L10n.tr(label));
        };
        searchWrap.addView(searchField("Search in folder",
                onQueryChanged(() -> {
                    EditText input =
                            (EditText) searchWrap.getChildAt(0).getTag();
                    query[0] = input.getText().toString();
                    refresh.run();
                    empty.setText(L10n.tr(query[0].trim().isEmpty()
                            ? "This folder is empty.\n"
                                    + "Tap Add Playlists, or long-press "
                                    + "a playlist and choose Move to Folder."
                            : "No playlists in this folder match your search."));
                })));
        refresh.run();

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(20), dp(10), dp(20), dp(14));
        LinearLayout rename = iconTextButton(G_SETTINGS, "Rename Folder",
                C_SURFACE, C_ACCENT);
        rename.setOnClickListener(v -> {
            haptic(v);
            renameFolderFlow(name);
        });
        footer.addView(rename, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        View gap = new View(this);
        footer.addView(gap, new LinearLayout.LayoutParams(dp(12), 1));
        LinearLayout delete = iconTextButton(G_TRASH, "Delete Folder",
                C_SURFACE, C_ACCENT);
        delete.setOnClickListener(v -> {
            haptic(v);
            deleteFolderFlow(name);
        });
        footer.addView(delete, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        rootView.addView(footer);
        return rootView;
    }

    // ==================================================== Mixed Playlist
    // v0.15.0: one playlist as a DJ set — BPM/Camelot chip and analysis
    // state per track, a graded transition pill between every two
    // tracks (tap opens the black transition editor for that exact
    // pair; long-press previews or removes a saved edit), Smart
    // Reorder with before/after average, confirm and undo, and
    // background analysis for the tracks still missing it. Playback
    // never waits for analysis.

    private void openMixedPlaylist(String name) {
        pushScreen(new Screen("mixed:" + name,
                () -> buildMixedPlaylist(name), true));
    }

    /** Rebuilds the Mixed Playlist screen when it is on top. */
    private void refreshMixedScreenIfTop() {
        if (!stack.isEmpty()) {
            Screen top = stack.get(stack.size() - 1);
            if (top.id != null && top.id.startsWith("mixed:")) {
                rebuildTopScreen();
            }
        }
    }

    private int mixedGradeColor(float compat) {
        if (compat >= 80f) {
            return Color.rgb(48, 209, 88);
        }
        if (compat >= 60f) {
            return Color.rgb(255, 159, 10);
        }
        if (compat >= 0f) {
            return Color.rgb(255, 69, 58);
        }
        return C_TERTIARY;
    }

    private View buildMixedPlaylist(String name) {
        List<PlayerEngine.Track> tracks = engine.playlistTracks(name);
        if (tracks == null) {
            tracks = new ArrayList<>();
        }
        final List<PlayerEngine.Track> list = tracks;
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(44));
        content.addView(detailHeader("Mixed Playlist", name));

        int analyzed = 0;
        float bpmSum = 0f;
        List<PlayerEngine.Track> missing = new ArrayList<>();
        boolean analyzing = false;
        for (PlayerEngine.Track t : list) {
            AnalysisStore.Analysis a = engine.analysisFor(t);
            if (a != null && a.bpm > 0f) {
                analyzed++;
                bpmSum += a.bpm;
            } else {
                missing.add(t);
                if (engine.analysisState(t) == 1) {
                    analyzing = true;
                }
            }
        }
        float avgMatch = engine.mixedAverage(list);

        // ---- Hero: playlist, what this screen does, live stats.
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(glassAccentBg(22));
        hero.setPadding(dp(20), dp(18), dp(20), dp(18));
        hero.setElevation(dp(4));
        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        IconView heroIcon = new IconView(G_MIX, C_TEXT, true);
        heroIcon.setBackground(glassBg(14));
        heroIcon.setPadding(dp(9), dp(9), dp(9), dp(9));
        heroTop.addView(heroIcon,
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout heroTitles = new LinearLayout(this);
        heroTitles.setOrientation(LinearLayout.VERTICAL);
        heroTitles.setPadding(dp(14), 0, 0, 0);
        heroTitles.addView(singleLine(name, 20, C_TEXT, true));
        TextView heroSub = singleLine(
                list.size() + (list.size() == 1 ? " song" : " songs")
                        + " · Mixed Playlist", 13, C_SECONDARY, false);
        heroSub.setPadding(0, dp(3), 0, 0);
        heroTitles.addView(heroSub);
        heroTop.addView(heroTitles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hero.addView(heroTop);
        TextView desc = text("BPM, key and a transition between every "
                + "two songs. Tap a transition to design it.",
                14, C_SECONDARY, false);
        desc.setPadding(0, dp(12), 0, 0);
        desc.setLineSpacing(dp(3), 1f);
        hero.addView(desc);
        LinearLayout stats = new LinearLayout(this);
        stats.setOrientation(LinearLayout.HORIZONTAL);
        stats.setPadding(0, dp(16), 0, 0);
        stats.addView(mixedStat(analyzed > 0
                        ? String.valueOf(Math.round(bpmSum / analyzed))
                        : "—", "Avg BPM"),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stats.addView(mixedStat(avgMatch >= 0f
                        ? Math.round(avgMatch) + "%" : "—", "Avg match"),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stats.addView(mixedStat(analyzed + "/" + list.size(), "Analyzed"),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hero.addView(stats);
        LinearLayout heroWrap = new LinearLayout(this);
        heroWrap.setOrientation(LinearLayout.VERTICAL);
        heroWrap.setPadding(dp(20), dp(4), dp(20), dp(4));
        heroWrap.addView(hero);
        content.addView(heroWrap);

        if (list.isEmpty()) {
            content.addView(emptyState("This playlist is empty.\n"
                    + "Add songs with the … button on any song, then "
                    + "mix them here."));
            return scrollOf(content);
        }
        if (list.size() == 1) {
            content.addView(emptyState("Add at least one more song.\n"
                    + "A mixed playlist needs two songs for its first "
                    + "transition."));
            return scrollOf(content);
        }

        // ---- Play / Smart Reorder / Undo.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(dp(20), dp(12), dp(20), dp(4));
        LinearLayout playButton = iconTextButton(G_PLAY, "Play",
                C_ACCENT, Color.WHITE);
        playButton.setOnClickListener(v -> {
            haptic(v);
            playMixedPlaylist(list);
        });
        actions.addView(playButton, new LinearLayout.LayoutParams(
                0, dp(52), 1f));
        View gap1 = new View(this);
        actions.addView(gap1, new LinearLayout.LayoutParams(dp(10), 1));
        LinearLayout reorderButton = iconTextButton(G_LAYERS,
                "Smart Reorder", C_SURFACE, C_ACCENT);
        reorderButton.setOnClickListener(v -> {
            haptic(v);
            confirmSmartReorder(name, list);
        });
        actions.addView(reorderButton, new LinearLayout.LayoutParams(
                0, dp(52), 1.5f));
        View gap2 = new View(this);
        actions.addView(gap2, new LinearLayout.LayoutParams(dp(10), 1));
        LinearLayout undoButton = iconTextButton(G_REFRESH, "Undo",
                C_SURFACE, C_ACCENT);
        boolean canUndo = engine.canUndoPlaylistOrder(name);
        undoButton.setAlpha(canUndo ? 1f : 0.35f);
        undoButton.setEnabled(canUndo);
        undoButton.setOnClickListener(v -> {
            haptic(v);
            if (engine.undoPlaylistOrder(name)) {
                toast("Playlist order restored");
                rebuildTopScreen();
            }
        });
        actions.addView(undoButton, new LinearLayout.LayoutParams(
                0, dp(52), 1f));
        content.addView(actions);

        // ---- Missing analysis: analyze in background, play now.
        if (!missing.isEmpty()) {
            LinearLayout card = glassCard();
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(text(analyzing
                    ? "Analyzing in background…"
                    : missing.size() + (missing.size() == 1
                            ? " song not analyzed yet"
                            : " songs not analyzed yet"),
                    15, C_TEXT, true));
            TextView note = text("Analysis runs in the background. "
                    + "You can play now.", 13, C_SECONDARY, false);
            note.setPadding(0, dp(3), 0, 0);
            texts.addView(note);
            row.addView(texts, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView analyze = text("Analyze", 15, C_ON_ACCENT, true);
            analyze.setGravity(Gravity.CENTER);
            analyze.setBackground(roundedBg(C_ACCENT, 14));
            analyze.setPadding(dp(18), dp(10), dp(18), dp(10));
            analyze.setMinimumHeight(dp(48));
            final List<PlayerEngine.Track> toAnalyze =
                    new ArrayList<>(missing);
            analyze.setOnClickListener(v -> {
                haptic(v);
                int queued = engine.analyzeTracks(toAnalyze);
                toast(queued > 0
                        ? "Analyzing in background · you can play now"
                        : "All songs analyzed");
                rebuildTopScreen();
            });
            row.addView(analyze);
            card.addView(row);
            if (analyzing) {
                card.addView(new SkeletonView(2),
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            LinearLayout.LayoutParams cardParams =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            cardParams.leftMargin = dp(20);
            cardParams.rightMargin = dp(20);
            cardParams.topMargin = dp(10);
            content.addView(card, cardParams);
        }

        // ---- Tracks with a transition pill between every pair.
        LinearLayout listCard = new LinearLayout(this);
        listCard.setOrientation(LinearLayout.VERTICAL);
        listCard.setBackground(glassBg(18));
        listCard.setPadding(dp(8), dp(8), dp(8), dp(8));
        for (int i = 0; i < list.size(); i++) {
            listCard.addView(mixedTrackRow(name, list, i));
            if (i < list.size() - 1) {
                listCard.addView(mixedTransitionRow(
                        list.get(i), list.get(i + 1)));
            }
        }
        LinearLayout.LayoutParams listParams =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        listParams.leftMargin = dp(20);
        listParams.rightMargin = dp(20);
        listParams.topMargin = dp(12);
        content.addView(listCard, listParams);

        TextView hint = text("Tap a transition to edit it. Long-press "
                + "it to preview or remove a saved edit.",
                12, C_TERTIARY, false);
        hint.setPadding(dp(20), dp(14), dp(20), 0);
        hint.setLineSpacing(dp(3), 1f);
        content.addView(hint);
        return scrollOf(content);
    }

    private LinearLayout mixedStat(String value, String label) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.addView(singleLine(value, 20, C_TEXT, true));
        TextView caption = singleLine(label, 11, C_SECONDARY, false);
        caption.setPadding(0, dp(3), 0, 0);
        column.addView(caption);
        return column;
    }

    /** Mixed playback: sequential queue, Automix on, analysis behind. */
    private void playMixedPlaylist(List<PlayerEngine.Track> list) {
        if (list.isEmpty()) {
            return;
        }
        if (!engine.automixEnabled()) {
            engine.setAutomixEnabled(true);
        }
        if (RustCore.shuffleOn()) {
            RustCore.toggleShuffle();
            engine.onShuffleToggled();
        }
        engine.analyzeTracks(new ArrayList<>(list));
        engine.playQueue(new ArrayList<>(list), 0);
    }

    private void confirmSmartReorder(String name,
                                     List<PlayerEngine.Track> list) {
        if (list.size() < 3) {
            toast("Add at least 3 songs to reorder");
            return;
        }
        List<PlayerEngine.Track> preview = engine.mixedOrderPreview(list);
        if (preview == null) {
            toast("Smart Reorder is unavailable right now");
            return;
        }
        float before = engine.mixedAverage(list);
        float after = engine.mixedAverage(preview);
        boolean same = true;
        for (int i = 0; i < list.size(); i++) {
            if (preview.get(i) != list.get(i)) {
                same = false;
                break;
            }
        }
        if (same || after <= before + 0.5f) {
            toast("This order already mixes best");
            return;
        }
        showConfirm("Smart Reorder",
                "Average match " + Math.round(before) + "% → "
                        + Math.round(after) + "%. The first song stays "
                        + "first, and unanalyzed songs stay in the "
                        + "playlist.",
                "Apply order", () -> {
                    if (engine.applyPlaylistOrder(name, preview)) {
                        toast("Playlist reordered · Undo is available");
                        rebuildTopScreen();
                    }
                });
    }

    private View mixedTrackRow(String playlistName,
                               List<PlayerEngine.Track> list, int index) {
        PlayerEngine.Track track = list.get(index);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        row.setMinimumHeight(dp(64));
        if (isCurrent(track)) {
            row.setBackground(glassAccentBg(14));
        }
        row.addView(artView(track, 8),
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, dp(8), 0);
        titles.addView(singleLine(track.title, 15,
                isCurrent(track) ? C_ACCENT : C_TEXT, true));
        TextView artist = singleLine(
                track.artist == null ? "" : track.artist,
                13, C_SECONDARY, false);
        artist.setPadding(0, dp(3), 0, 0);
        titles.addView(artist);
        row.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.setGravity(Gravity.END);
        AnalysisStore.Analysis a = engine.analysisFor(track);
        if (a != null && a.bpm > 0f) {
            TextView chip = text(a.bpmLabel() + " · " + a.camelotLabel(),
                    11, C_TEXT, true);
            chip.setBackground(glassBg(10));
            chip.setPadding(dp(8), dp(4), dp(8), dp(4));
            meta.addView(chip);
        } else {
            meta.addView(singleLine("Not analyzed", 11, C_TERTIARY, true));
        }
        TextView state = singleLine(isCurrent(track) ? "Now playing"
                : analysisStateLabel(track), 11,
                isCurrent(track) ? C_ACCENT : C_TERTIARY, false);
        state.setGravity(Gravity.END);
        state.setPadding(0, dp(4), 0, 0);
        meta.addView(state);
        row.addView(meta);
        row.setOnClickListener(v -> {
            haptic(v);
            if (isCurrent(track)) {
                engine.toggle();
            } else {
                if (!engine.automixEnabled()) {
                    engine.setAutomixEnabled(true);
                }
                if (RustCore.shuffleOn()) {
                    RustCore.toggleShuffle();
                    engine.onShuffleToggled();
                }
                engine.playQueue(new ArrayList<>(list), index);
            }
        });
        row.setOnLongClickListener(v -> {
            haptic(v);
            showTrackOptions(track, playlistName);
            return true;
        });
        labelA11y(row, trackA11y(track));
        hideFromA11y(titles);
        hideFromA11y(meta);
        return row;
    }

    /** Graded transition pill between two Mixed Playlist tracks. */
    private View mixedTransitionRow(PlayerEngine.Track from,
                                    PlayerEngine.Track to) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        wrap.setPadding(dp(32), dp(2), dp(8), dp(2));
        // Connector down the artwork column.
        View connector = new View(this);
        connector.setBackgroundColor(C_HAIRLINE);
        LinearLayout.LayoutParams connectorParams =
                new LinearLayout.LayoutParams(dp(2), dp(36));
        connectorParams.leftMargin = dp(23);
        connectorParams.rightMargin = dp(14);
        wrap.addView(connector, connectorParams);

        boolean bothAnalyzed = engine.analysisFor(from) != null
                && engine.analysisFor(to) != null;
        PlayerEngine.TransitionPlan plan = engine.planForPair(from, to);
        float compat = bothAnalyzed ? engine.compatForPair(from, to) : -1f;
        boolean edited = engine.transitionEditFor(from, to) != null;
        String label;
        if (plan != null) {
            label = (compat >= 0f ? Math.round(compat) + "% · " : "")
                    + PlayerEngine.presetName(plan.presetUsed)
                    + " · " + plan.bars + " bars"
                    + " · " + Math.max(1, Math.round(plan.durationSec))
                    + " sec" + (edited ? " · Edited" : "");
        } else if (engine.analysisState(from) == 1
                || engine.analysisState(to) == 1) {
            label = "Design transition · analyzing in background";
        } else {
            label = "Design transition · not analyzed yet";
        }
        int grade = mixedGradeColor(compat);
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setMinimumHeight(dp(40));
        pill.setPadding(dp(12), dp(8), dp(14), dp(8));
        GradientDrawable pillBg = roundedBg(withAlpha(grade, 34), 16);
        pillBg.setStroke(Math.max(1, dp(0.75f)), withAlpha(grade, 130));
        pill.setBackground(pillBg);
        View dot = new View(this);
        dot.setBackground(circleBg(grade));
        LinearLayout.LayoutParams dotParams =
                new LinearLayout.LayoutParams(dp(8), dp(8));
        dotParams.rightMargin = dp(8);
        pill.addView(dot, dotParams);
        pill.addView(singleLine(label, 13, C_TEXT, plan != null));
        pill.setOnClickListener(v -> {
            haptic(v);
            // Straight into the editor for this pair; never waits.
            openTransitionEditor(from, to);
        });
        pill.setOnLongClickListener(v -> {
            haptic(v);
            showMixedTransitionOptions(from, to, edited);
            return true;
        });
        wrap.addView(pill);
        return wrap;
    }

    private void showMixedTransitionOptions(PlayerEngine.Track from,
                                            PlayerEngine.Track to,
                                            boolean edited) {
        LinearLayout sheet = sheetContainer();
        TextView title = singleLine(from.title + " → " + to.title,
                17, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(8));
        sheet.addView(title);
        sheet.addView(sheetOption(G_MIX, "Edit transition", C_TEXT, () -> {
            dismissSheet();
            openTransitionEditor(from, to);
        }));
        sheet.addView(hairline(44));
        sheet.addView(sheetOption(G_PLAY, "Preview transition", C_TEXT,
                () -> {
                    dismissSheet();
                    if (!engine.automixEnabled()) {
                        engine.setAutomixEnabled(true);
                    }
                    engine.previewTransition(from, to,
                            engine.transitionEditFor(from, to));
                }));
        if (edited) {
            sheet.addView(hairline(44));
            sheet.addView(sheetOption(G_TRASH, "Remove saved transition",
                    C_ACCENT, () -> {
                        dismissSheet();
                        engine.saveTransitionEdit(from, to, null);
                        toast("Saved transition removed");
                        rebuildTopScreen();
                    }));
        }
        showSheet(sheet);
    }

    // ================================================================ Listen Now

    private View buildListenNow() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(44));

        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String greeting = hour < 5 ? "Up late"
                : hour < 12 ? "Good morning"
                : hour < 18 ? "Good afternoon" : "Good evening";
        String userName = userName();
        TextView hello = text(userName.isEmpty() ? greeting
                : greeting + ", " + userName, 15, C_SECONDARY, false);
        hello.setPadding(dp(20), dp(8), dp(20), 0);
        content.addView(hello);
        content.addView(largeHeader("Listen Now", null));
        if (engine.isScanningLibrary()) {
            content.addView(scanSkeletonCard());
        }
        content.addView(alarmBanner());

        // Quick tiles (merged in from the old Browse tab).
        LinearLayout tiles = new LinearLayout(this);
        tiles.setOrientation(LinearLayout.VERTICAL);
        tiles.setPadding(dp(20), 0, dp(20), 0);
        tiles.addView(tileRow(
                browseTile(G_SHUFFLE, "Shuffle All", true, () -> {
                    List<PlayerEngine.Track> all = engine.tracks();
                    if (!all.isEmpty()) {
                        if (!RustCore.shuffleOn()) {
                            RustCore.toggleShuffle();
                            engine.onShuffleToggled();
                        }
                        engine.playQueue(new ArrayList<>(all),
                                new Random().nextInt(all.size()));
                    }
                }),
                browseTile(G_HEART, "Favorites", false, () ->
                        pushScreen(new Screen("favorites", () -> buildTrackCollection(
                                "Favorites", "Listen Now", () -> engine.favoriteTracks(),
                                true, null, "No favorites yet."), true)))));
        tiles.addView(tileRow(
                browseTile(G_NOTE, "Songs", false, () ->
                        pushScreen(new Screen("songs", this::buildSongs, false))),
                browseTile(G_MIC, "Artists", false, () ->
                        pushScreen(new Screen("artists", this::buildArtists, true)))));
        tiles.addView(tileRow(
                browseTile(G_DISC, "Albums", false, () ->
                        pushScreen(new Screen("albums", this::buildAlbums, true))),
                browseTile(G_PLAYLIST, "Playlists", false, () ->
                        pushScreen(new Screen("playlists", this::buildPlaylists, true)))));
        content.addView(tiles);
        content.addView(madeForYouSection());
        content.addView(replayBanner());

        List<PlayerEngine.Track> recent = engine.recentlyPlayed(12);
        if (recent == null || recent.isEmpty()) {
            recent = engine.recentlyAdded(12);
            if (recent != null && !recent.isEmpty()) {
                content.addView(sectionHeader("Recently Added", null, null));
                content.addView(cardRow(recent, 160));
            }
        } else {
            content.addView(sectionHeader("Recently Played", null, null));
            content.addView(cardRow(recent, 160));
        }

        List<PlayerEngine.Track> heavy = engine.mostPlayed(12);
        if (heavy != null && !heavy.isEmpty()) {
            content.addView(sectionHeader("Heavy Rotation", null, null));
            content.addView(cardRow(heavy, 136));
        }

        List<PlayerEngine.Track> most = engine.mostPlayed(10);
        if (most != null && !most.isEmpty()) {
            content.addView(sectionHeader("Most Played", null, null));
            for (int i = 0; i < most.size(); i++) {
                content.addView(rankRow(most, i));
            }
        }

        List<PlayerEngine.Track> favorites = engine.favoriteTracks();
        if (favorites != null && !favorites.isEmpty()) {
            content.addView(sectionHeader("Favorites", null, null));
            content.addView(cardRow(favorites, 136));
        }

        List<PlayerEngine.Track> all = new ArrayList<>(engine.tracks());
        if (!all.isEmpty()) {
            // Stable within the day so the section does not reshuffle on
            // every rebuild.
            Collections.shuffle(all, new Random(
                    System.currentTimeMillis() / 86400000L));
            List<PlayerEngine.Track> picks =
                    all.subList(0, Math.min(12, all.size()));
            content.addView(sectionHeader("Picked for You", null, null));
            content.addView(cardRow(new ArrayList<>(picks), 136));
        }

        if (engine.tracks().isEmpty()) {
            content.addView(emptyState(
                    "Your library is empty.\nAdd music from the Library tab."));
        }
        return scrollOf(content);
    }

    private LinearLayout tileRow(View left, View right) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams leftParams = new LinearLayout.LayoutParams(
                0, dp(64), 1f);
        leftParams.rightMargin = dp(16);
        leftParams.bottomMargin = dp(16);
        row.addView(left, leftParams);
        LinearLayout.LayoutParams rightParams = new LinearLayout.LayoutParams(
                0, dp(64), 1f);
        rightParams.bottomMargin = dp(16);
        row.addView(right, rightParams);
        return row;
    }

    private View browseTile(int glyph, String label, boolean accent, Runnable action) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setBackground(accent ? roundedBg(C_ACCENT, 18) : glassBg(18));
        tile.setPadding(dp(16), 0, dp(12), 0);
        IconView icon = new IconView(glyph,
                accent ? C_ON_ACCENT : C_ACCENT, glyph == G_HEART);
        tile.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView text = singleLine(label, 15, accent ? C_ON_ACCENT : C_TEXT, true);
        text.setPadding(dp(12), 0, dp(4), 0);
        tile.addView(text, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tile.setOnClickListener(v -> {
            haptic(v);
            action.run();
        });
        labelA11y(tile, L10n.tr(label));
        hideFromA11y(icon);
        hideFromA11y(text);
        return tile;
    }

    private View rankRow(List<PlayerEngine.Track> tracks, int index) {
        PlayerEngine.Track track = tracks.get(index);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(8), dp(20), dp(8));
        row.setMinimumHeight(dp(64));
        TextView rank = text(String.valueOf(index + 1), 17, C_TERTIARY, true);
        rank.setGravity(Gravity.CENTER);
        row.addView(rank, new LinearLayout.LayoutParams(dp(32),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(artView(track, 8), new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, dp(6), 0);
        titles.addView(singleLine(track.title, 17,
                isCurrent(track) ? C_ACCENT : C_TEXT, false));
        TextView artist = singleLine(track.artist, 13, C_SECONDARY, false);
        artist.setPadding(0, dp(3), 0, 0);
        titles.addView(artist);
        row.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        int plays = engine.playCount(track);
        if (plays > 0) {
            row.addView(text(plays + (plays == 1 ? " play" : " plays"),
                    13, C_SECONDARY, false));
        }
        row.setOnClickListener(v -> {
            haptic(v);
            if (isCurrent(track)) {
                engine.toggle();
            } else {
                engine.playQueue(new ArrayList<>(tracks), index);
            }
        });
        labelA11y(container, (index + 1) + ", " + trackA11y(track));
        hideFromA11y(row);
        container.addView(row);
        container.addView(hairline(112));
        return container;
    }



    // ================================================================ Made for You

    private String currentTabLabel() {
        switch (currentTab) {
            case TAB_LIBRARY:
                return "Library";
            case TAB_MIX:
                return "Mix";
            case TAB_SEARCH:
                return "Search";
            case TAB_SETTINGS:
                return "Settings";
            default:
                return "Listen Now";
        }
    }

    private String smartMixTitle(int mode) {
        switch (mode) {
            case PlayerEngine.MIX_LIKE_THIS:
                return "More Like This";
            case PlayerEngine.MIX_REDISCOVER:
                return "Rediscover";
            case PlayerEngine.MIX_ENERGY:
                return "High Energy";
            case PlayerEngine.MIX_CHILL:
                return "Chill Mix";
            default:
                return "Your Daily Mix";
        }
    }

    private String smartMixDescription(int mode) {
        switch (mode) {
            case PlayerEngine.MIX_LIKE_THIS:
                return "Based on this song: same key, tempo and energy first.";
            case PlayerEngine.MIX_REDISCOVER:
                return "Songs you loved and have not played in a while.";
            case PlayerEngine.MIX_ENERGY:
                return "Your fastest, most energetic tracks.";
            case PlayerEngine.MIX_CHILL:
                return "Slow tempos and low energy, for winding down.";
            default:
                return "Your favorites and heavy rotation, blended to mix smoothly. Refreshes daily.";
        }
    }

    private int smartMixGlyph(int mode) {
        switch (mode) {
            case PlayerEngine.MIX_REDISCOVER:
                return G_REFRESH;
            case PlayerEngine.MIX_ENERGY:
                return G_WAVE;
            case PlayerEngine.MIX_CHILL:
                return G_MOON;
            default:
                return G_SPARKLE;
        }
    }

    /** Accent-tinted diagonal gradient for a smart-mix card/hero. */
    private GradientDrawable smartMixBg(int mode, float radiusDp) {
        int hue;
        switch (mode) {
            case PlayerEngine.MIX_REDISCOVER:
                hue = rgb(64, 156, 255);
                break;
            case PlayerEngine.MIX_ENERGY:
                hue = rgb(255, 159, 10);
                break;
            case PlayerEngine.MIX_CHILL:
                hue = rgb(94, 92, 230);
                break;
            default:
                hue = C_ACCENT;
                break;
        }
        int top = blend(hue, C_SURFACE, C_LIGHT_THEME ? 0.55f : 0.35f);
        int bottom = blend(hue, C_SURFACE, C_LIGHT_THEME ? 0.82f : 0.68f);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{withAlpha(top, 235), withAlpha(bottom, 235)});
        bg.setCornerRadius(dp(radiusDp));
        bg.setStroke(Math.max(1, dp(0.75f)), withAlpha(hue, 120));
        return bg;
    }

    /**
     * "Made for You" on Listen Now: smart mixes built on-device from
     * plays, favorites and Automix analysis (Daily Mix, Rediscover,
     * High Energy, Chill). Cards only appear when the mix has enough
     * songs to be a mix.
     */
    private View madeForYouSection() {
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);
        if (engine.tracks().size() < 4) {
            return section;
        }
        int[] modes = {PlayerEngine.MIX_DAILY, PlayerEngine.MIX_REDISCOVER,
                PlayerEngine.MIX_ENERGY, PlayerEngine.MIX_CHILL};
        List<View> cards = new ArrayList<>();
        for (int mode : modes) {
            List<PlayerEngine.Track> mix = engine.smartMix(mode, null, 25);
            if (mix.size() >= 3) {
                cards.add(smartMixCard(mode, mix));
            }
        }
        if (cards.isEmpty()) {
            return section;
        }
        section.addView(sectionHeader("Made for You", null, null));
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(20), 0, dp(20), 0);
        for (int i = 0; i < cards.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = 0; j < 2; j++) {
                int index = i + j;
                if (index < cards.size()) {
                    LinearLayout.LayoutParams params =
                            new LinearLayout.LayoutParams(0, dp(128), 1f);
                    if (j == 0) {
                        params.rightMargin = dp(16);
                    }
                    row.addView(cards.get(index), params);
                } else {
                    row.addView(new View(this),
                            new LinearLayout.LayoutParams(0, 1, 1f));
                }
            }
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.bottomMargin = dp(16);
            grid.addView(row, rowParams);
        }
        section.addView(grid);
        return section;
    }

    private View smartMixCard(int mode, List<PlayerEngine.Track> mix) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(smartMixBg(mode, 20));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setElevation(dp(4));
        IconView icon = new IconView(smartMixGlyph(mode), C_TEXT, true);
        icon.setBackground(glassBg(12));
        icon.setPadding(dp(7), dp(7), dp(7), dp(7));
        card.addView(icon, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView title = singleLine(smartMixTitle(mode), 17, C_TEXT, true);
        title.setPadding(0, dp(10), 0, 0);
        card.addView(title);
        TextView meta = singleLine(mix.size()
                + (mix.size() == 1 ? " song" : " songs"), 13, C_SECONDARY, false);
        meta.setPadding(0, dp(3), 0, 0);
        card.addView(meta);
        card.setOnClickListener(v -> {
            haptic(v);
            openSmartMix(mode, null, "Listen Now");
        });
        labelA11y(card, L10n.tr(smartMixTitle(mode)) + ", "
                + L10n.tr(mix.size() + (mix.size() == 1
                        ? " song" : " songs")));
        hideFromA11y(icon);
        hideFromA11y(title);
        hideFromA11y(meta);
        return card;
    }

    private void openSmartMix(int mode, PlayerEngine.Track seedTrack,
                              String backLabel) {
        // Refine future mixes in the background; this one plays now.
        engine.startAutoAnalysis(false);
        pushScreen(new Screen("smartmix:" + mode,
                () -> buildSmartMix(mode, seedTrack, backLabel), true));
    }

    private View buildSmartMix(int mode, PlayerEngine.Track seedTrack,
                               String backLabel) {
        List<PlayerEngine.Track> mix = engine.smartMix(mode, seedTrack, 25);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(44));
        content.addView(detailHeader(smartMixTitle(mode), backLabel));

        // Hero card: what this mix is and why these songs.
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(smartMixBg(mode, 22));
        hero.setPadding(dp(20), dp(18), dp(20), dp(18));
        hero.setElevation(dp(4));
        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        if (seedTrack != null) {
            heroTop.addView(artView(seedTrack, 12),
                    new LinearLayout.LayoutParams(dp(56), dp(56)));
            LinearLayout seedTitles = new LinearLayout(this);
            seedTitles.setOrientation(LinearLayout.VERTICAL);
            seedTitles.setPadding(dp(14), 0, 0, 0);
            seedTitles.addView(singleLine(seedTrack.title, 17, C_TEXT, true));
            TextView seedArtist = singleLine(seedTrack.artist, 13,
                    C_SECONDARY, false);
            seedArtist.setPadding(0, dp(3), 0, 0);
            seedTitles.addView(seedArtist);
            heroTop.addView(seedTitles, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        } else {
            IconView icon = new IconView(smartMixGlyph(mode), C_TEXT, true);
            icon.setBackground(glassBg(14));
            icon.setPadding(dp(9), dp(9), dp(9), dp(9));
            heroTop.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
            TextView heroTitle = singleLine(smartMixTitle(mode), 20, C_TEXT, true);
            heroTitle.setPadding(dp(14), 0, 0, 0);
            heroTop.addView(heroTitle, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        hero.addView(heroTop);
        TextView desc = text(smartMixDescription(mode), 14, C_SECONDARY, false);
        desc.setPadding(0, dp(12), 0, 0);
        desc.setLineSpacing(dp(3), 1f);
        hero.addView(desc);
        long totalMs = 0;
        float bpmSum = 0f;
        int bpmCount = 0;
        for (PlayerEngine.Track t : mix) {
            totalMs += Math.max(0, t.durationMs);
            AnalysisStore.Analysis a = engine.analysisFor(t);
            if (a != null && a.bpm > 0) {
                bpmSum += a.bpm;
                bpmCount++;
            }
        }
        String metaText = mix.size() + (mix.size() == 1 ? " song" : " songs");
        if (totalMs > 0) {
            metaText += " · " + RustCore.formatTime(totalMs);
        }
        if (bpmCount > 0) {
            metaText += " · ~" + Math.round(bpmSum / bpmCount) + " BPM";
        }
        TextView meta = text(metaText, 13, C_TEXT, true);
        meta.setPadding(0, dp(10), 0, 0);
        hero.addView(meta);
        LinearLayout heroWrap = new LinearLayout(this);
        heroWrap.setOrientation(LinearLayout.VERTICAL);
        heroWrap.setPadding(dp(20), dp(4), dp(20), dp(4));
        heroWrap.addView(hero);
        content.addView(heroWrap);

        if (mix.isEmpty()) {
            content.addView(emptyState(
                    "Not enough songs yet.\nAdd more music and your mixes appear here."));
            return scrollOf(content);
        }
        content.addView(playShuffleRow(() -> mix));
        for (int i = 0; i < mix.size(); i++) {
            content.addView(smartMixRow(mix, i));
        }
        TextView note = text("Built from your plays, favorites and Automix analysis. Everything stays on this phone.",
                12, C_TERTIARY, false);
        note.setPadding(dp(20), dp(18), dp(20), 0);
        note.setLineSpacing(dp(3), 1f);
        content.addView(note);
        return scrollOf(content);
    }

    private View smartMixRow(List<PlayerEngine.Track> mix, int index) {
        PlayerEngine.Track track = mix.get(index);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(7), dp(20), dp(7));
        row.setMinimumHeight(dp(64));
        row.addView(artView(track, 8), new LinearLayout.LayoutParams(dp(50), dp(50)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, dp(8), 0);
        titles.addView(singleLine(track.title, 16,
                isCurrent(track) ? C_ACCENT : C_TEXT, false));
        TextView artist = singleLine(track.artist, 13, C_SECONDARY, false);
        artist.setPadding(0, dp(3), 0, 0);
        titles.addView(artist);
        row.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        AnalysisStore.Analysis a = engine.analysisFor(track);
        if (a != null && a.bpm > 0) {
            TextView chip = text(a.bpmLabel() + " · " + a.camelotLabel(),
                    11, C_SECONDARY, true);
            chip.setBackground(glassBg(10));
            chip.setPadding(dp(8), dp(4), dp(8), dp(4));
            row.addView(chip);
        } else if (track.durationMs > 0) {
            row.addView(text(RustCore.formatTime(track.durationMs),
                    13, C_TERTIARY, false));
        }
        row.setOnClickListener(v -> {
            haptic(v);
            if (isCurrent(track)) {
                engine.toggle();
            } else {
                engine.playQueue(new ArrayList<>(mix), index);
            }
        });
        labelA11y(row, trackA11y(track));
        hideFromA11y(titles);
        row.setOnLongClickListener(v -> {
            haptic(v);
            showTrackOptions(track, null);
            return true;
        });
        container.addView(row);
        container.addView(hairline(82));
        return container;
    }

    // ================================================================ Replay

    private int replayPeriod = 2; // 0 month, 1 year, 2 all time
    private String replayBackLabel = "Library";

    private void openReplay(String backLabel) {
        replayBackLabel = backLabel;
        pushScreen(new Screen("replay", this::buildReplay, true));
    }

    private long replaySinceMs() {
        if (replayPeriod == 2) {
            return 0;
        }
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (replayPeriod == 0) {
            cal.set(Calendar.DAY_OF_MONTH, 1);
        } else {
            cal.set(Calendar.DAY_OF_YEAR, 1);
        }
        return cal.getTimeInMillis();
    }

    /** "2 hr 14 min" / "14 min" / "0 min" — L10n renders the Arabic. */
    private String formatListened(long ms) {
        long minutes = Math.max(0, ms / 60000L);
        if (minutes >= 60) {
            return (minutes / 60) + " hr " + (minutes % 60) + " min";
        }
        return minutes + " min";
    }

    private View buildReplay() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(44));
        content.addView(detailHeader("Replay", replayBackLabel));

        LinearLayout segWrap = new LinearLayout(this);
        segWrap.setOrientation(LinearLayout.VERTICAL);
        segWrap.setPadding(dp(20), dp(4), dp(20), dp(16));
        segWrap.addView(segmentedControl(
                new String[]{"This Month", "This Year", "All Time"},
                replayPeriod, index -> {
                    replayPeriod = index;
                    rebuildTopScreen();
                }));
        content.addView(segWrap);

        long since = replaySinceMs();
        int plays = engine.playsSince(since);
        long listened = engine.listenedMsSince(since);

        if (plays <= 0 && listened <= 0) {
            content.addView(emptyState(
                    "No listening yet in this period.\n"
                            + "Play a song and your Replay starts here."));
            content.addView(replayNote());
            return scrollOf(content);
        }

        // Hero: the headline numbers for the period.
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(glassAccentBg(24));
        hero.setPadding(dp(20), dp(18), dp(20), dp(18));
        LinearLayout.LayoutParams heroParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        heroParams.leftMargin = dp(20);
        heroParams.rightMargin = dp(20);
        hero.setLayoutParams(heroParams);
        TextView heroLabel = text("Listening time", 13, C_SECONDARY, true);
        hero.addView(heroLabel);
        TextView heroValue = text(formatListened(listened), 36, C_TEXT, true);
        heroValue.setPadding(0, dp(4), 0, dp(14));
        hero.addView(heroValue);
        LinearLayout heroRow = new LinearLayout(this);
        heroRow.setOrientation(LinearLayout.HORIZONTAL);
        heroRow.addView(replayStat(String.valueOf(plays), "Plays"));
        heroRow.addView(replayStat(
                String.valueOf(engine.uniqueTracksSince(since)), "Songs"));
        heroRow.addView(replayStat(
                String.valueOf(engine.uniqueArtistsSince(since)),
                "Artists"));
        int streak = RustCore.nativeListeningStreak(dayMinutes(60));
        heroRow.addView(replayStat(streak + (streak == 1 ? " day" : " days"),
                "Streak"));
        hero.addView(heroRow);
        content.addView(hero);

        // Last 7 days chart (bar heights computed in Rust).
        content.addView(sectionHeader("Last 7 Days", null, null));
        content.addView(replayWeekChart());

        List<PlayerEngine.TrackStat> topTracks =
                engine.topTrackStats(since, 10);
        if (!topTracks.isEmpty()) {
            content.addView(sectionHeader("Top Songs", null, null));
            List<PlayerEngine.Track> queue = new ArrayList<>();
            for (PlayerEngine.TrackStat stat : topTracks) {
                queue.add(stat.track);
            }
            for (int i = 0; i < topTracks.size(); i++) {
                content.addView(replayTrackRow(topTracks.get(i), i, queue));
            }
        }

        List<PlayerEngine.NameStat> topArtists =
                engine.topArtistStats(since, 5);
        if (!topArtists.isEmpty()) {
            content.addView(sectionHeader("Top Artists", null, null));
            for (int i = 0; i < topArtists.size(); i++) {
                content.addView(replayNameRow(topArtists.get(i), i,
                        topArtists.get(0).plays, G_MIC));
            }
        }

        List<PlayerEngine.NameStat> topAlbums =
                engine.topAlbumStats(since, 5);
        if (!topAlbums.isEmpty()) {
            content.addView(sectionHeader("Top Albums", null, null));
            for (int i = 0; i < topAlbums.size(); i++) {
                content.addView(replayNameRow(topAlbums.get(i), i,
                        topAlbums.get(0).plays, G_DISC));
            }
        }

        content.addView(replayNote());

        LinearLayout reset = iconTextButton(G_TRASH,
                "Reset listening stats", C_SURFACE, C_ACCENT);
        LinearLayout.LayoutParams resetParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        resetParams.leftMargin = dp(20);
        resetParams.rightMargin = dp(20);
        resetParams.topMargin = dp(20);
        reset.setLayoutParams(resetParams);
        reset.setOnClickListener(v -> {
            haptic(v);
            showResetStatsSheet();
        });
        content.addView(reset);
        return scrollOf(content);
    }

    private LinearLayout replayStat(String value, String label) {
        LinearLayout stat = new LinearLayout(this);
        stat.setOrientation(LinearLayout.VERTICAL);
        stat.addView(singleLine(value, 20, C_TEXT, true));
        TextView caption = singleLine(label, 12, C_SECONDARY, false);
        caption.setPadding(0, dp(3), 0, 0);
        stat.addView(caption);
        stat.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return stat;
    }

    private TextView replayNote() {
        TextView note = text(
                "Listening time starts counting from v0.9.0. "
                        + "Play counts include your earlier listening. "
                        + "Everything stays on this phone.",
                13, C_TERTIARY, false);
        note.setPadding(dp(20), dp(24), dp(20), 0);
        note.setLineSpacing(dp(4), 1f);
        return note;
    }

    private int[] dayMinutes(int days) {
        long[] byDay = engine.listenedMsByDay(days);
        int[] minutes = new int[byDay.length];
        for (int i = 0; i < byDay.length; i++) {
            minutes[i] = (int) Math.min(Integer.MAX_VALUE,
                    byDay[i] / 60000L);
        }
        return minutes;
    }

    private View replayWeekChart() {
        int[] minutes = dayMinutes(7);
        int[] bars = RustCore.nativeReplayBars(minutes);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setBackground(glassBg(20));
        card.setPadding(dp(16), dp(16), dp(16), dp(12));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.leftMargin = dp(20);
        cardParams.rightMargin = dp(20);
        card.setLayoutParams(cardParams);
        Calendar day = Calendar.getInstance();
        day.add(Calendar.DAY_OF_YEAR, -6);
        String[] dayNames = L10n.isArabic()
                ? new String[]{"الأحد", "الاثنين", "الثلاثاء", "الأربعاء",
                        "الخميس", "الجمعة", "السبت"}
                : new String[]{"Sun", "Mon", "Tue", "Wed", "Thu", "Fri",
                        "Sat"};
        for (int i = 0; i < 7; i++) {
            LinearLayout column = new LinearLayout(this);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView value = text(minutes[i] > 0
                    ? String.valueOf(minutes[i]) : "·",
                    11, i == 6 ? C_ACCENT : C_SECONDARY, i == 6);
            value.setGravity(Gravity.CENTER);
            column.addView(value);
            FrameLayout barWrap = new FrameLayout(this);
            int barHeight = Math.max(dp(4),
                    Math.round(dp(84) * bars[i] / 1000f));
            View bar = new View(this);
            bar.setBackground(roundedBg(
                    i == 6 ? C_ACCENT
                            : withAlpha(C_ACCENT, minutes[i] > 0 ? 150 : 45),
                    6));
            FrameLayout.LayoutParams barParams = new FrameLayout.LayoutParams(
                    dp(22), barHeight);
            barParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            barWrap.addView(bar, barParams);
            LinearLayout.LayoutParams wrapParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(92));
            wrapParams.topMargin = dp(6);
            column.addView(barWrap, wrapParams);
            String name = dayNames[day.get(Calendar.DAY_OF_WEEK) - 1];
            TextView label = text(name, 11,
                    i == 6 ? C_TEXT : C_TERTIARY, i == 6);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, dp(6), 0, 0);
            column.addView(label);
            column.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(column);
            day.add(Calendar.DAY_OF_YEAR, 1);
        }
        return card;
    }

    private View replayTrackRow(PlayerEngine.TrackStat stat, int index,
                                List<PlayerEngine.Track> queue) {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(8), dp(20), dp(8));
        row.setMinimumHeight(dp(64));
        TextView rank = text(String.valueOf(index + 1), 17,
                index == 0 ? C_ACCENT : C_TERTIARY, true);
        rank.setGravity(Gravity.CENTER);
        row.addView(rank, new LinearLayout.LayoutParams(dp(32),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(artView(stat.track, 8),
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, dp(6), 0);
        titles.addView(singleLine(stat.track.title, 17,
                isCurrent(stat.track) ? C_ACCENT : C_TEXT, false));
        TextView artist = singleLine(stat.track.artist, 13,
                C_SECONDARY, false);
        artist.setPadding(0, dp(3), 0, 0);
        titles.addView(artist);
        row.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.setGravity(Gravity.END);
        TextView plays = text(stat.plays
                + (stat.plays == 1 ? " play" : " plays"),
                13, C_TEXT, true);
        plays.setGravity(Gravity.END);
        meta.addView(plays);
        if (stat.listenedMs >= 60000L) {
            TextView time = text(formatListened(stat.listenedMs),
                    12, C_SECONDARY, false);
            time.setGravity(Gravity.END);
            time.setPadding(0, dp(3), 0, 0);
            meta.addView(time);
        }
        row.addView(meta);
        row.setOnClickListener(v -> {
            haptic(v);
            if (isCurrent(stat.track)) {
                engine.toggle();
            } else {
                engine.playQueue(new ArrayList<>(queue), index);
            }
        });
        labelA11y(container, (index + 1) + ", " + trackA11y(stat.track));
        hideFromA11y(row);
        container.addView(row);
        container.addView(hairline(112));
        return container;
    }

    private View replayNameRow(PlayerEngine.NameStat stat, int index,
                               int topPlays, int glyph) {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(20), dp(8), dp(20), dp(8));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(40));
        TextView rank = text(String.valueOf(index + 1), 17,
                index == 0 ? C_ACCENT : C_TERTIARY, true);
        rank.setGravity(Gravity.CENTER);
        row.addView(rank, new LinearLayout.LayoutParams(dp(32),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        IconView icon = new IconView(glyph, C_ACCENT, false);
        icon.setBackground(glassBg(12));
        icon.setPadding(dp(8), dp(8), dp(8), dp(8));
        row.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView name = singleLine(stat.name, 17, C_TEXT, false);
        name.setPadding(dp(12), 0, dp(6), 0);
        row.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String metaText = stat.plays
                + (stat.plays == 1 ? " play" : " plays");
        if (stat.listenedMs >= 60000L) {
            metaText += " · " + formatListened(stat.listenedMs);
        }
        row.addView(text(metaText, 13, C_SECONDARY, false));
        container.addView(row);
        // Proportional bar under the row, relative to the leader.
        FrameLayout track = new FrameLayout(this);
        track.setBackground(roundedBg(withAlpha(C_TEXT, 28), 3));
        View fill = new View(this);
        fill.setBackground(roundedBg(C_ACCENT, 3));
        float fraction = topPlays > 0
                ? Math.max(0.04f, (float) stat.plays / topPlays) : 0f;
        track.addView(fill, new FrameLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT));
        track.post(() -> {
            ViewGroup.LayoutParams params = fill.getLayoutParams();
            params.width = Math.round(track.getWidth() * fraction);
            fill.setLayoutParams(params);
        });
        LinearLayout.LayoutParams trackParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
        trackParams.leftMargin = dp(84);
        trackParams.topMargin = dp(6);
        trackParams.bottomMargin = dp(4);
        container.addView(track, trackParams);
        return container;
    }

    private void showResetStatsSheet() {
        LinearLayout sheet = sheetContainer();
        TextView title = text("Reset listening stats", 20, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(8));
        sheet.addView(title);
        TextView body = text(
                "Play counts, listening time and Recently Played "
                        + "will be cleared. Your songs, favorites and "
                        + "playlists stay.",
                15, C_SECONDARY, false);
        body.setLineSpacing(dp(4), 1f);
        sheet.addView(body);
        sheet.addView(sheetOption(G_TRASH, "Reset stats", C_ACCENT, () -> {
            engine.clearListeningStats();
            dismissSheet();
            toast("Listening stats reset");
            rebuildTopScreen();
        }));
        sheet.addView(sheetOption(G_X, "Cancel", C_TEXT,
                this::dismissSheet));
        showSheet(sheet);
    }

    /** Replay banner on Listen Now: this month at a glance. */
    private View replayBanner() {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.DAY_OF_MONTH, 1);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long monthSince = cal.getTimeInMillis();
        int plays = engine.playsSince(monthSince);
        long listened = engine.listenedMsSince(monthSince);
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(glassAccentBg(20));
        banner.setPadding(dp(16), dp(14), dp(12), dp(14));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(20);
        params.rightMargin = dp(20);
        params.bottomMargin = dp(8);
        banner.setLayoutParams(params);
        IconView icon = new IconView(G_STATS, C_ACCENT, true);
        banner.addView(icon, new LinearLayout.LayoutParams(dp(28), dp(28)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, dp(6), 0);
        titles.addView(singleLine("Your Replay", 17, C_TEXT, true));
        String subtitle = plays > 0
                ? formatListened(listened) + " · " + plays
                        + (plays == 1 ? " play" : " plays") + " this month"
                : "Your top songs, artists and listening time";
        TextView sub = singleLine(subtitle, 13, C_SECONDARY, false);
        sub.setPadding(0, dp(3), 0, 0);
        titles.addView(sub);
        banner.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        banner.addView(new IconView(
                L10n.isArabic() ? G_CHEVRON_L : G_CHEVRON_R,
                C_TERTIARY, false),
                new LinearLayout.LayoutParams(dp(20), dp(20)));
        banner.setOnClickListener(v -> {
            haptic(v);
            openReplay("Listen Now");
        });
        return banner;
    }

    // ================================================================ Search

    /**
     * Advanced search (v0.13.0): text scope (all/songs/artists/albums/
     * favorites/pinned) + BPM band + Camelot key + sort, ranked and
     * filtered in Rust. Filtered results are mix-ready by construction
     * (an active BPM/key filter only matches analyzed songs).
     * scope: 0 all, 1 songs, 2 artists, 3 albums, 4 favorites, 5 pinned.
     * bpmBand: 0 any, 1 under 100, 2 100-119, 3 120-139, 4 140+.
     * key: "" any, "A" minor, "B" major, or a Camelot code like "8A".
     * sort: 0 best match, 1 BPM, 2 energy, 3 newest, 4 most played.
     */
    private List<PlayerEngine.Track> advancedSearch(String query, int scope,
            int bpmBand, String key, int sort) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty() && scope == 0 && bpmBand == 0
                && (key == null || key.isEmpty()) && sort == 0) {
            return engine.recentlyAdded(30);
        }
        float bpmMin = bpmBand == 2 ? 100f : bpmBand == 3 ? 120f
                : bpmBand == 4 ? 140f : 0f;
        float bpmMax = bpmBand == 1 ? 99.999f : bpmBand == 2 ? 119.999f
                : bpmBand == 3 ? 139.999f : 0f;
        int keyNumber = 0;
        int keyLetter = -1;
        if (key != null && !key.isEmpty()) {
            if (key.equals("A")) {
                keyLetter = 0;
            } else if (key.equals("B")) {
                keyLetter = 1;
            } else {
                keyNumber = Integer.parseInt(
                        key.substring(0, key.length() - 1));
                keyLetter = key.endsWith("B") ? 1 : 0;
            }
        }
        List<PlayerEngine.Track> result = new ArrayList<>();
        for (PlayerEngine.Track track : engine.tracks()) {
            boolean inScope;
            switch (scope) {
                case 1:
                    inScope = q.isEmpty() || contains(track.title, q);
                    break;
                case 2:
                    inScope = q.isEmpty() || contains(track.artist, q);
                    break;
                case 3:
                    inScope = q.isEmpty() || contains(track.album, q);
                    break;
                case 4:
                    inScope = engine.isFavorite(track) && matches(track, q);
                    break;
                case 5:
                    inScope = engine.isPinned(track) && matches(track, q);
                    break;
                default:
                    inScope = matches(track, q);
                    break;
            }
            if (!inScope) {
                continue;
            }
            AnalysisStore.Analysis a = engine.analysisFor(track);
            float bpm = a != null && a.usable() ? a.bpm : 0f;
            int camNum = a != null ? a.camelotNumber : 0;
            int camLetter = a != null ? a.camelotLetter : 0;
            if (!RustCore.nativeFilterMatch(bpm, camNum, camLetter,
                    bpmMin, bpmMax, keyNumber, keyLetter)) {
                continue;
            }
            result.add(track);
        }
        Collections.sort(result, (x, y) -> {
            int cmp;
            switch (sort) {
                case 1: {
                    float bx = bpmOf(x);
                    float by = bpmOf(y);
                    cmp = bx <= 0f && by <= 0f ? 0
                            : bx <= 0f ? 1 : by <= 0f ? -1
                            : Float.compare(bx, by);
                    break;
                }
                case 2:
                    cmp = Float.compare(energyOf(y), energyOf(x));
                    break;
                case 3:
                    cmp = Long.compare(y.dateAdded, x.dateAdded);
                    break;
                case 4:
                    cmp = Integer.compare(engine.playCount(y),
                            engine.playCount(x));
                    break;
                default:
                    cmp = Integer.compare(searchScoreOf(y, q),
                            searchScoreOf(x, q));
                    break;
            }
            return cmp != 0 ? cmp
                    : String.valueOf(x.title)
                            .compareToIgnoreCase(String.valueOf(y.title));
        });
        return result;
    }

    private float bpmOf(PlayerEngine.Track track) {
        AnalysisStore.Analysis a = engine.analysisFor(track);
        return a != null && a.usable() ? a.bpm : 0f;
    }

    private float energyOf(PlayerEngine.Track track) {
        AnalysisStore.Analysis a = engine.analysisFor(track);
        return a != null && a.usable() ? a.energy : -1f;
    }

    private int searchScoreOf(PlayerEngine.Track track, String q) {
        int match = 0;
        int prefix = 0;
        if (!q.isEmpty()) {
            if (contains(track.title, q)) {
                match |= 1;
            }
            if (contains(track.artist, q)) {
                match |= 2;
            }
            if (contains(track.album, q)) {
                match |= 4;
            }
            if (startsWith(track.title, q)) {
                prefix |= 1;
            }
            if (startsWith(track.artist, q)) {
                prefix |= 2;
            }
            if (startsWith(track.album, q)) {
                prefix |= 4;
            }
        }
        return RustCore.nativeSearchScore(match, prefix,
                engine.playCount(track), engine.isFavorite(track),
                engine.isPinned(track));
    }

    private boolean startsWith(String value, String queryLower) {
        return value != null
                && value.toLowerCase(Locale.ROOT).startsWith(queryLower);
    }

    /** Camelot keys present in the library, "8A" style, wheel order. */
    private List<String> libraryKeys() {
        List<String> keys = new ArrayList<>();
        for (PlayerEngine.Track track : engine.tracks()) {
            AnalysisStore.Analysis a = engine.analysisFor(track);
            if (a != null && a.camelotNumber >= 1 && a.camelotNumber <= 12) {
                String label = a.camelotLabel();
                if (!keys.contains(label)) {
                    keys.add(label);
                }
            }
        }
        Collections.sort(keys, (x, y) -> {
            int nx = Integer.parseInt(x.substring(0, x.length() - 1));
            int ny = Integer.parseInt(y.substring(0, y.length() - 1));
            return nx != ny ? Integer.compare(nx, ny)
                    : x.compareTo(y);
        });
        return keys;
    }

    private View buildSearch() {
        LinearLayout rootView = screenRoot();
        rootView.addView(largeHeader("Search", null));
        final String[] query = {""};
        final int[] scope = {0};
        final int[] bpmBand = {0};
        final String[] key = {""};
        final int[] sort = {0};
        Supplier<List<PlayerEngine.Track>> source = () -> advancedSearch(
                query[0], scope[0], bpmBand[0], key[0], sort[0]);
        TrackAdapter adapter = new TrackAdapter(source, true, null, false);

        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.VERTICAL);
        searchWrap.setPadding(dp(20), 0, dp(20), dp(4));
        rootView.addView(searchWrap);

        // Filter chips: scope, then BPM + key, then sort.
        LinearLayout scopeWrap = new LinearLayout(this);
        scopeWrap.setOrientation(LinearLayout.VERTICAL);
        scopeWrap.setPadding(dp(18), dp(2), dp(0), 0);
        LinearLayout mixWrap = new LinearLayout(this);
        mixWrap.setOrientation(LinearLayout.VERTICAL);
        mixWrap.setPadding(dp(18), 0, dp(0), 0);
        LinearLayout sortWrap = new LinearLayout(this);
        sortWrap.setOrientation(LinearLayout.VERTICAL);
        sortWrap.setPadding(dp(18), 0, dp(0), dp(2));
        rootView.addView(scopeWrap);
        rootView.addView(mixWrap);
        rootView.addView(sortWrap);

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(dp(20), dp(8), dp(20), dp(8));
        TextView sectionLabel = text("Recently Added", 13, C_SECONDARY, true);
        headerRow.addView(sectionLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView countLabel = text("", 13, C_TERTIARY, false);
        headerRow.addView(countLabel);
        TextView clearLabel = text("Clear filters", 13, C_ACCENT, true);
        clearLabel.setPadding(dp(14), dp(6), 0, dp(6));
        clearLabel.setVisibility(View.GONE);
        headerRow.addView(clearLabel);
        rootView.addView(headerRow);

        FrameLayout listWrap = new FrameLayout(this);
        ListView list = trackListView(adapter, null);
        listWrap.addView(list, matchParent());
        TextView empty = emptyState(
                "Nothing found.\nTry a song, artist or album name.");
        listWrap.addView(empty, matchParent());
        list.setEmptyView(empty);
        rootView.addView(listWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> {
            boolean filtered = !query[0].trim().isEmpty() || scope[0] != 0
                    || bpmBand[0] != 0 || !key[0].isEmpty() || sort[0] != 0;
            sectionLabel.setText(L10n.tr(filtered ? "Songs"
                    : "Recently Added"));
            clearLabel.setVisibility(filtered ? View.VISIBLE : View.GONE);
            empty.setText(L10n.tr(filtered
                    ? "No songs match these filters.\n"
                            + "Try widening the BPM or key filter."
                    : "Nothing found.\nTry a song, artist or album name."));
            adapter.refresh();
            countLabel.setText(filtered
                    ? L10n.tr(adapter.getCount() + " songs") : "");
        };
        clearLabel.setOnClickListener(v -> {
            haptic(v);
            query[0] = "";
            scope[0] = 0;
            bpmBand[0] = 0;
            key[0] = "";
            sort[0] = 0;
            EditText input = (EditText) searchWrap.getChildAt(0).getTag();
            input.setText("");
            buildSearchChips(scopeWrap, mixWrap, sortWrap, scope, bpmBand,
                    key, sort, refresh[0]);
            refresh[0].run();
        });

        searchWrap.addView(searchField("Songs, artists, albums",
                onQueryChanged(() -> {
                    EditText input =
                            (EditText) searchWrap.getChildAt(0).getTag();
                    query[0] = input.getText().toString();
                    refresh[0].run();
                })));
        buildSearchChips(scopeWrap, mixWrap, sortWrap, scope, bpmBand,
                key, sort, refresh[0]);
        refresh[0].run();
        return rootView;
    }

    /** (Re)builds the three filter chip rows for the search screen. */
    private void buildSearchChips(LinearLayout scopeWrap,
            LinearLayout mixWrap, LinearLayout sortWrap,
            int[] scope, int[] bpmBand, String[] key, int[] sort,
            Runnable refresh) {
        String[] scopes = {"All", "Songs", "Artists", "Albums",
                "Favorites", "Pinned"};
        scopeWrap.removeAllViews();
        scopeWrap.addView(chipRow(java.util.Arrays.asList(scopes),
                scopes[scope[0]], label -> {
                    for (int i = 0; i < scopes.length; i++) {
                        if (scopes[i].equals(label)) {
                            scope[0] = i;
                        }
                    }
                    buildSearchChips(scopeWrap, mixWrap, sortWrap, scope,
                            bpmBand, key, sort, refresh);
                    refresh.run();
                }));

        List<String> mixLabels = new ArrayList<>();
        mixLabels.add("Any BPM");
        mixLabels.add("<100 BPM");
        mixLabels.add("100–119 BPM");
        mixLabels.add("120–139 BPM");
        mixLabels.add("140+ BPM");
        mixLabels.add("Any key");
        mixLabels.add("Minor keys");
        mixLabels.add("Major keys");
        if (!key[0].isEmpty() && !key[0].equals("A")
                && !key[0].equals("B")) {
            mixLabels.add(key[0]);
        }
        mixLabels.add("Pick a key…");
        String mixSelected = !key[0].isEmpty()
                ? key[0].equals("A") ? "Minor keys"
                        : key[0].equals("B") ? "Major keys" : key[0]
                : bpmBand[0] == 0 ? "Any BPM"
                        : mixLabels.get(bpmBand[0]);
        mixWrap.removeAllViews();
        mixWrap.addView(chipRow(mixLabels, mixSelected, label -> {
            if (label.equals("Pick a key…")) {
                showKeyPicker(picked -> {
                    key[0] = picked;
                    buildSearchChips(scopeWrap, mixWrap, sortWrap, scope,
                            bpmBand, key, sort, refresh);
                    refresh.run();
                });
                return;
            }
            if (label.equals("Any BPM")) {
                bpmBand[0] = 0;
            } else if (label.equals("<100 BPM")) {
                bpmBand[0] = 1;
            } else if (label.equals("100–119 BPM")) {
                bpmBand[0] = 2;
            } else if (label.equals("120–139 BPM")) {
                bpmBand[0] = 3;
            } else if (label.equals("140+ BPM")) {
                bpmBand[0] = 4;
            } else if (label.equals("Any key")) {
                key[0] = "";
            } else if (label.equals("Minor keys")) {
                key[0] = "A";
            } else if (label.equals("Major keys")) {
                key[0] = "B";
            } else {
                key[0] = label;
            }
            buildSearchChips(scopeWrap, mixWrap, sortWrap, scope,
                    bpmBand, key, sort, refresh);
            refresh.run();
        }));

        String[] sorts = {"Best match", "BPM ↑", "Energy ↓",
                "Newest", "Most played"};
        sortWrap.removeAllViews();
        sortWrap.addView(chipRow(java.util.Arrays.asList(sorts),
                sorts[sort[0]], label -> {
                    for (int i = 0; i < sorts.length; i++) {
                        if (sorts[i].equals(label)) {
                            sort[0] = i;
                        }
                    }
                    buildSearchChips(scopeWrap, mixWrap, sortWrap, scope,
                            bpmBand, key, sort, refresh);
                    refresh.run();
                }));
    }

    /** Sheet listing the Camelot keys actually present in the library. */
    private void showKeyPicker(java.util.function.Consumer<String> onPick) {
        LinearLayout sheet = sheetContainer();
        TextView title = text("Pick a key", 20, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(8));
        sheet.addView(title);
        List<String> keys = libraryKeys();
        if (keys.isEmpty()) {
            TextView note = text("No analyzed songs yet.\n"
                    + "Open Mix and tap Auto to analyze BPM and key.",
                    15, C_SECONDARY, false);
            note.setLineSpacing(dp(3), 1f);
            note.setPadding(0, dp(4), 0, dp(10));
            sheet.addView(note);
        } else {
            ScrollView scroll = new ScrollView(this);
            LinearLayout options = new LinearLayout(this);
            options.setOrientation(LinearLayout.VERTICAL);
            for (String label : keys) {
                options.addView(sheetOption(G_MIX, label, C_TEXT, () -> {
                    dismissSheet();
                    onPick.accept(label);
                }));
                options.addView(hairline(44));
            }
            scroll.addView(options);
            sheet.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(320)));
        }
        TextView cancel = text("Cancel", 17, C_ACCENT, true);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(15), 0, dp(2));
        cancel.setOnClickListener(v -> dismissSheet());
        sheet.addView(cancel);
        showSheet(sheet);
    }

    // ================================================================ Mix tab

    // Live refs so analysis/track changes update the Mix tab in place.
    private TextView mixStatus;
    private CurveView mixCurve;
    private ToggleView mixToggle;
    private LinearLayout mixSegmented;
    private LinearLayout mixUpNextContainer;
    private TextView mixAnalysisText;
    private ProgressView mixAnalysisBar;
    private TextView mixAnalysisStop;
    private View mixAnalysisSkeleton;
    private LinearLayout mixUndoButton;
    private String lastAnalysisTitle;
    private int lastAnalysisPercent;
    private LinearLayout mixSavedContainer;

    private String mixStyleName(int style) {
        return style == 1 ? "Linear" : style == 2 ? "Sharp" : "Smooth";
    }

    /** "128 BPM · 8A" for an analyzed track, "—" otherwise. */
    private String analysisMetaShort(PlayerEngine.Track track) {
        AnalysisStore.Analysis a = engine.analysisFor(track);
        if (a == null) {
            return "—";
        }
        return a.bpmLabel() + " · " + a.camelotLabel();
    }

    private String analysisStateLabel(PlayerEngine.Track track) {
        AnalysisStore.Analysis a = engine.analysisFor(track);
        if (a != null && !a.complete) {
            return engine.analysisRefining(track)
                    ? "Quick analysis · refining"
                    : "Quick analysis";
        }
        switch (engine.analysisState(track)) {
            case 2:
                return "Analyzed";
            case 1:
                return "Analyzing…";
            case 3:
                return "Could not analyze";
            default:
                return "Not analyzed";
        }
    }

    private View buildMix() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(44));
        content.addView(largeHeader("Mix", null));
        TextView sub = text("Automix analyzes BPM and key on this phone, "
                + "then mixes each song into the next like a DJ set.",
                15, C_SECONDARY, false);
        sub.setPadding(dp(20), 0, dp(20), dp(16));
        sub.setLineSpacing(dp(3), 1f);
        content.addView(sub);

        // ---- Automix controls card
        LinearLayout card = glassCard();
        LinearLayout toggleRow = new LinearLayout(this);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleRow.setGravity(Gravity.CENTER_VERTICAL);
        toggleRow.setMinimumHeight(dp(56));
        toggleRow.addView(settingsIconChip(G_MIX));
        LinearLayout toggleTexts = new LinearLayout(this);
        toggleTexts.setOrientation(LinearLayout.VERTICAL);
        toggleTexts.setPadding(dp(12), 0, dp(8), 0);
        toggleTexts.addView(text("Automix", 17, C_TEXT, true));
        TextView toggleNote = text("DJ transitions between analyzed songs",
                13, C_SECONDARY, false);
        toggleNote.setPadding(0, dp(2), 0, 0);
        toggleTexts.addView(toggleNote);
        toggleRow.addView(toggleTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mixToggle = new ToggleView(engine.automixEnabled());
        mixToggle.setOnToggle(on -> {
            engine.setAutomixEnabled(on);
            if (on) {
                engine.startAutoAnalysis(false);
            }
            updateAnalysisProgress();
            updateMixStatus();
            updateNowPlaying();
        });
        toggleRow.addView(mixToggle, new LinearLayout.LayoutParams(dp(52), dp(32)));
        card.addView(toggleRow);
        card.addView(hairline(48));

        // Auto / Smart order / Undo
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(14), 0, dp(4));
        LinearLayout autoButton = iconTextButton(G_MIX, "Auto",
                C_ACCENT, Color.WHITE);
        autoButton.setOnClickListener(v -> {
            haptic(v);
            if (!engine.automixEnabled()) {
                engine.setAutomixEnabled(true);
                if (mixToggle != null) {
                    mixToggle.setOn(true);
                }
            }
            int queued = engine.startAutoAnalysis(true);
            toast(queued > 0
                    ? "بيتحلل " + queued + " تراك في الخلفية…"
                    : "كل التراكات محللة وجاهزة");
            updateAnalysisProgress();
            refreshMixUpNext();
            updateMixStatus();
            updateNowPlaying();
        });
        actions.addView(autoButton, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        View gap1 = new View(this);
        actions.addView(gap1, new LinearLayout.LayoutParams(dp(10), 1));
        LinearLayout smartButton = iconTextButton(G_LAYERS, "Smart order",
                C_SURFACE, C_ACCENT);
        smartButton.setOnClickListener(v -> {
            haptic(v);
            int result = engine.smartReorder();
            if (result >= 0) {
                toast(result == 0
                        ? "الترتيب الحالي هو الأفضل أصلًا"
                        : "اترتّب Up Next · " + result + " تراك اتحرك");
            } else if (result == -1) {
                toast("اقفل Shuffle الأول عشان الترتيب يثبت");
            } else if (result == -4) {
                toast("حلّل تراكين على الأقل الأول بـ Auto");
                engine.startAutoAnalysis(true);
            } else if (result == -2) {
                toast("مفيش تراكات جاية كفاية للترتيب");
            } else {
                toast("مش قادر أرتّب دلوقتي");
            }
            updateAnalysisProgress();
            refreshMixUpNext();
            updateMixStatus();
        });
        actions.addView(smartButton, new LinearLayout.LayoutParams(
                0, dp(48), 1.35f));
        View gap2 = new View(this);
        actions.addView(gap2, new LinearLayout.LayoutParams(dp(10), 1));
        mixUndoButton = iconTextButton(G_REFRESH, "Undo",
                C_SURFACE, C_ACCENT);
        mixUndoButton.setOnClickListener(v -> {
            haptic(v);
            if (engine.undoSmartOrder()) {
                toast("رجع الترتيب اللي قبله");
            }
            refreshMixUpNext();
            updateMixStatus();
        });
        actions.addView(mixUndoButton, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        card.addView(actions);

        // Analysis progress: "بيتحلل 3/20" + bar + stop.
        mixAnalysisText = text("", 13, C_SECONDARY, false);
        mixAnalysisText.setPadding(0, dp(10), 0, dp(2));
        card.addView(mixAnalysisText);
        LinearLayout progressRow = new LinearLayout(this);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        mixAnalysisBar = new ProgressView();
        mixAnalysisBar.setFillColor(C_ACCENT);
        progressRow.addView(mixAnalysisBar, new LinearLayout.LayoutParams(
                0, dp(12), 1f));
        mixAnalysisStop = text("إيقاف", 13, C_ACCENT, true);
        mixAnalysisStop.setPadding(dp(14), dp(8), dp(2), dp(8));
        mixAnalysisStop.setMinimumHeight(dp(40));
        mixAnalysisStop.setGravity(Gravity.CENTER);
        mixAnalysisStop.setOnClickListener(v -> {
            haptic(v);
            engine.stopAnalysis();
            updateAnalysisProgress();
        });
        progressRow.addView(mixAnalysisStop);
        card.addView(progressRow);
        mixAnalysisSkeleton = new SkeletonView(2);
        mixAnalysisSkeleton.setVisibility(View.GONE);
        card.addView(mixAnalysisSkeleton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(card, cardParams());

        // ---- Pick any two songs and design their transition
        TextView pickButton = accentButton("Pick two songs");
        pickButton.setOnClickListener(v -> {
            haptic(v);
            openPairPicker();
        });
        LinearLayout.LayoutParams pickParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        pickParams.leftMargin = dp(20);
        pickParams.rightMargin = dp(20);
        pickParams.topMargin = dp(4);
        pickParams.bottomMargin = dp(8);
        content.addView(pickButton, pickParams);

        // ---- Fallback crossfade card (unanalyzed pairs)
        LinearLayout fallbackCard = glassCard();
        fallbackCard.addView(text("Fallback crossfade", 17, C_TEXT, true));
        TextView fallbackNote = text("Used when a song is not analyzed yet, "
                + "or Automix is off.", 13, C_SECONDARY, false);
        fallbackNote.setPadding(0, dp(3), 0, dp(6));
        fallbackCard.addView(fallbackNote);
        fallbackCard.addView(sliderBlock("Mix duration", 12,
                engine.crossfadeSeconds(),
                p -> p == 0 ? "Off" : p + " sec",
                p -> {
                    engine.setCrossfadeSeconds(p);
                    updateMixStatus();
                    updateNowPlaying();
                }));
        TextView styleLabel = text("Blend style", 15, C_TEXT, false);
        styleLabel.setPadding(0, dp(8), 0, dp(8));
        fallbackCard.addView(styleLabel);
        mixSegmented = segmentedControl(
                new String[]{"Smooth", "Linear", "Sharp"}, engine.mixStyle(),
                index -> {
                    engine.setMixStyle(index);
                    if (mixCurve != null) {
                        mixCurve.setStyle(index);
                    }
                    updateMixStatus();
                    updateNowPlaying();
                });
        fallbackCard.addView(mixSegmented);
        mixCurve = new CurveView();
        mixCurve.setStyle(engine.mixStyle());
        LinearLayout.LayoutParams curveParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(96));
        curveParams.topMargin = dp(14);
        fallbackCard.addView(mixCurve, curveParams);
        LinearLayout legend = new LinearLayout(this);
        legend.setOrientation(LinearLayout.HORIZONTAL);
        legend.setPadding(0, dp(8), 0, 0);
        legend.addView(legendDot(C_SECONDARY, "Current fades out"));
        legend.addView(legendDot(C_ACCENT, "Next fades in"));
        fallbackCard.addView(legend);
        content.addView(fallbackCard, cardParams());

        // ---- Up Next with transition badges
        content.addView(sectionHeader("Up Next", null, null));
        mixUpNextContainer = new LinearLayout(this);
        mixUpNextContainer.setOrientation(LinearLayout.VERTICAL);
        mixUpNextContainer.setBackground(glassBg(18));
        mixUpNextContainer.setPadding(dp(8), dp(8), dp(8), dp(8));
        content.addView(mixUpNextContainer, cardParams());

        mixStatus = text("", 13, C_TEXT, false);
        mixStatus.setLineSpacing(dp(4), 1f);
        mixStatus.setBackground(glassAccentBg(18));
        mixStatus.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams mixStatusParams =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        mixStatusParams.leftMargin = dp(20);
        mixStatusParams.rightMargin = dp(20);
        mixStatusParams.topMargin = dp(12);
        mixStatusParams.bottomMargin = dp(4);
        content.addView(mixStatus, mixStatusParams);

        // ---- Saved custom mixes
        content.addView(sectionHeader("My mixes", null, null));
        mixSavedContainer = new LinearLayout(this);
        mixSavedContainer.setOrientation(LinearLayout.VERTICAL);
        mixSavedContainer.setBackground(glassBg(18));
        mixSavedContainer.setPadding(dp(8), dp(8), dp(8), dp(8));
        content.addView(mixSavedContainer, cardParams());
        refreshSavedMixes();

        // ---- Try it now
        TextView tryButton = accentButton("جرّب الدخلة دلوقتي");
        tryButton.setOnClickListener(v -> {
            haptic(v);
            PlayerEngine.Track next = engine.nextTrackPreview();
            if (next == null) {
                toast("مفيش أغنية جاية في القائمة");
                return;
            }
            PlayerEngine.Track current = engine.currentTrack();
            if (current == null) {
                return;
            }
            boolean analyzing = engine.analysisFor(current) == null
                    || engine.analysisFor(next) == null;
            if (!engine.automixEnabled()) {
                engine.setAutomixEnabled(true);
                if (mixToggle != null) {
                    mixToggle.setOn(true);
                }
            }
            engine.previewTransition(current, next,
                    engine.transitionEditFor(current, next));
            toast(analyzing
                    ? "Playing now · analysis continues in background"
                    : "Preview transition");
            updateAnalysisProgress();
        });
        LinearLayout.LayoutParams tryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        tryParams.leftMargin = dp(20);
        tryParams.rightMargin = dp(20);
        content.addView(tryButton, tryParams);

        updateAnalysisProgress();
        refreshMixUpNext();
        updateMixStatus();
        return scrollOf(content);
    }

    /** Analysis progress line/bar/stop in the Mix controls card. */
    private void updateAnalysisProgress() {
        if (mixAnalysisText == null || currentTab != TAB_MIX) {
            return;
        }
        int totalTracks = engine.tracks().size();
        int analyzed = engine.analyzedCount();
        if (engine.analysisBusy()) {
            int done = engine.analysisDone();
            int total = Math.max(1, engine.analysisTotal());
            int current = Math.min(done + 1, total);
            String label = "Analyzing in background · "
                    + engine.analysisPercent() + "%";
            if (lastAnalysisTitle != null && !lastAnalysisTitle.isEmpty()) {
                label += " · " + lastAnalysisTitle;
            }
            mixAnalysisText.setText(L10n.tr(label));
            if (mixAnalysisBar != null) {
                mixAnalysisBar.setVisibility(View.VISIBLE);
                mixAnalysisBar.setFraction(
                        engine.analysisPercent() / 100f);
            }
            if (mixAnalysisStop != null) {
                mixAnalysisStop.setVisibility(View.VISIBLE);
            }
            if (mixAnalysisSkeleton != null
                    && mixAnalysisSkeleton.getVisibility() != View.VISIBLE) {
                mixAnalysisSkeleton.setAlpha(0f);
                mixAnalysisSkeleton.setVisibility(View.VISIBLE);
                mixAnalysisSkeleton.animate().alpha(1f)
                        .setDuration(300).start();
            }
        } else {
            mixAnalysisText.setText(L10n.tr(totalTracks == 0
                    ? "مفيش تراكات لسه"
                    : analyzed >= totalTracks
                            ? "كل التراكات محللة · " + analyzed + " تراك جاهز للميكس"
                            : "اتحلل " + analyzed + " من " + totalTracks
                                    + " تراك · دوس Auto للباقي"));
            if (mixAnalysisBar != null) {
                mixAnalysisBar.setVisibility(totalTracks == 0
                        ? View.GONE : View.VISIBLE);
                mixAnalysisBar.setFraction(totalTracks == 0
                        ? 0f : (float) analyzed / totalTracks);
            }
            if (mixAnalysisStop != null) {
                mixAnalysisStop.setVisibility(View.GONE);
            }
            if (mixAnalysisSkeleton != null
                    && mixAnalysisSkeleton.getVisibility() == View.VISIBLE) {
                View skeleton = mixAnalysisSkeleton;
                skeleton.animate().alpha(0f).setDuration(300)
                        .withEndAction(() -> skeleton.setVisibility(View.GONE))
                        .start();
            }
        }
        if (mixUndoButton != null) {
            boolean canUndo = engine.canUndoSmartOrder();
            mixUndoButton.setAlpha(canUndo ? 1f : 0.35f);
            mixUndoButton.setEnabled(canUndo);
        }
    }

    /** Rebuilds the Up Next rows + transition badges in place. */
    private void refreshMixUpNext() {
        if (mixUpNextContainer == null || currentTab != TAB_MIX) {
            return;
        }
        mixUpNextContainer.removeAllViews();
        List<PlayerEngine.Track> queue = engine.queueTracks();
        int pos = engine.queuePosition();
        if (queue.isEmpty() || pos < 0) {
            TextView empty = text("Queue is empty.", 15, C_SECONDARY, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(16), dp(24), dp(16), dp(24));
            mixUpNextContainer.addView(empty);
            return;
        }
        int end = Math.min(queue.size(), pos + 60);
        for (int i = pos; i < end; i++) {
            mixUpNextContainer.addView(upNextRow(queue, i, i == pos));
            if (i < end - 1) {
                mixUpNextContainer.addView(transitionBadge(
                        queue.get(i), queue.get(i + 1)));
            }
        }
        if (end < queue.size()) {
            TextView more = text("+" + (queue.size() - end)
                    + " more in queue", 13, C_TERTIARY, false);
            more.setGravity(Gravity.CENTER);
            more.setPadding(0, dp(10), 0, dp(6));
            mixUpNextContainer.addView(more);
        }
    }

    private View upNextRow(List<PlayerEngine.Track> queue, int index,
                           boolean current) {
        PlayerEngine.Track track = queue.get(index);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        row.setMinimumHeight(dp(64));
        if (current) {
            row.setBackground(glassAccentBg(14));
        }
        row.addView(artView(track, 8),
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, dp(8), 0);
        TextView title = singleLine(track.title, 15,
                current ? C_ACCENT : C_TEXT, true);
        titles.addView(title);
        TextView artist = singleLine(track.artist == null ? "" : track.artist,
                13, C_SECONDARY, false);
        artist.setPadding(0, dp(3), 0, 0);
        titles.addView(artist);
        row.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.setGravity(Gravity.END);
        TextView bpmKey = singleLine(analysisMetaShort(track), 13,
                engine.analysisFor(track) != null ? C_TEXT : C_TERTIARY, true);
        bpmKey.setGravity(Gravity.END);
        meta.addView(bpmKey);
        boolean manual = engine.isManualQueued(index);
        TextView state = singleLine(current ? "Now playing"
                : manual ? "Queued by you"
                : analysisStateLabel(track), 11,
                current || manual ? C_ACCENT : C_TERTIARY, false);
        state.setGravity(Gravity.END);
        state.setPadding(0, dp(3), 0, 0);
        meta.addView(state);
        row.addView(meta);
        row.setOnClickListener(v -> {
            haptic(v);
            if (isCurrent(track)) {
                engine.toggle();
            } else {
                engine.jumpToQueuePosition(index);
                refreshMixUpNext();
                updateNowPlaying();
            }
        });
        return row;
    }

    /** Pill between two Up Next rows: compatibility, preset, bars.
     *  Tapping opens the transition editor for that pair. */
    private View transitionBadge(PlayerEngine.Track from,
                                 PlayerEngine.Track to) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER);
        wrap.setPadding(dp(56), dp(2), dp(8), dp(2));
        boolean bothAnalyzed = engine.analysisFor(from) != null
                && engine.analysisFor(to) != null;
        PlayerEngine.TransitionPlan plan = bothAnalyzed
                ? engine.planForPair(from, to) : null;
        float compat = bothAnalyzed ? engine.compatForPair(from, to) : -1f;
        boolean edited = engine.transitionEditFor(from, to) != null;
        String label;
        if (plan != null) {
            label = (compat >= 0
                    ? Math.round(compat) + "% · " : "")
                    + PlayerEngine.presetName(plan.presetUsed)
                    + " · " + plan.bars + " bars"
                    + (edited ? " · Edited" : "");
        } else if (bothAnalyzed) {
            label = "Tap to design this transition";
        } else if (engine.analysisState(from) == 1
                || engine.analysisState(to) == 1) {
            label = "Design transition · analyzing in background";
        } else {
            label = "Design transition";
        }
        TextView pill = text(label, 13,
                plan != null ? C_TEXT : C_SECONDARY, plan != null);
        pill.setGravity(Gravity.CENTER);
        pill.setMinimumHeight(dp(40));
        pill.setPadding(dp(16), dp(8), dp(16), dp(8));
        pill.setBackground(plan != null && compat >= 80
                ? glassAccentBg(16) : glassBg(16));
        pill.setOnClickListener(v -> {
            haptic(v);
            // Opening/playing a mix never waits for analysis.
            openTransitionEditor(from, to);
        });
        wrap.addView(pill);
        return wrap;
    }

    private LinearLayout legendDot(int color, String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 0, dp(16), 0);
        View dot = new View(this);
        dot.setBackground(circleBg(color));
        row.addView(dot, new LinearLayout.LayoutParams(dp(8), dp(8)));
        TextView text = text(label, 13, C_SECONDARY, false);
        text.setPadding(dp(6), 0, 0, 0);
        row.addView(text);
        return row;
    }

    /** Segmented control: glass track, accent selected segment. */
    private LinearLayout segmentedControl(String[] labels, int selected,
                                          java.util.function.IntConsumer onPick) {
        return segmentedControl(labels, selected, onPick, false);
    }

    private LinearLayout segmentedControl(String[] labels, int selected,
                                          java.util.function.IntConsumer onPick,
                                          boolean dark) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackground(dark ? darkCardBg(12) : glassBg(12));
        row.setTag(dark ? "dark" : "theme");
        row.setPadding(dp(4), dp(4), dp(4), dp(4));
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView segment = text(labels[i], 15,
                    dark ? ED_SECONDARY : C_SECONDARY, true);
            segment.setGravity(Gravity.CENTER);
            segment.setMinimumHeight(dp(40));
            segment.setTag(index);
            segment.setOnClickListener(v -> {
                haptic(v);
                updateSegmented(row, index);
                onPick.accept(index);
            });
            row.addView(segment, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        updateSegmented(row, selected);
        return row;
    }

    private void updateSegmented(LinearLayout row, int selected) {
        boolean dark = "dark".equals(row.getTag());
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            boolean isSelected = child.getTag() instanceof Integer
                    && (Integer) child.getTag() == selected;
            child.setBackground(isSelected ? roundedBg(C_ACCENT, 9) : null);
            if (child instanceof TextView) {
                ((TextView) child).setTextColor(isSelected
                        ? C_ON_ACCENT
                        : (dark ? ED_SECONDARY : C_SECONDARY));
            }
        }
    }

    /** Refresh Mix dynamic parts in place (track/queue/analysis). */
    private void updateMixCard() {
        if (currentTab != TAB_MIX) {
            return;
        }
        refreshSavedMixes();
        if (mixToggle != null) {
            mixToggle.setOn(engine.automixEnabled());
        }
        refreshMixUpNext();
        updateAnalysisProgress();
        updateMixStatus();
    }

    private void updateMixStatus() {
        if (mixStatus == null || currentTab != TAB_MIX) {
            return;
        }
        PlayerEngine.Track next = engine.nextTrackPreview();
        String status;
        if (!engine.automixEnabled()) {
            status = "Automix is off. "
                    + (engine.mixEnabled() && engine.crossfadeSeconds() > 0
                            ? "Songs crossfade for "
                                    + engine.crossfadeSeconds()
                                    + " seconds instead."
                            : "Songs switch instantly at the end.");
        } else if (RustCore.shuffleOn() && next != null) {
            PlayerEngine.TransitionPlan plan = engine.currentAutomixPlan();
            AnalysisStore.Analysis nextAnalysis = engine.analysisFor(next);
            float compat = engine.compatForPair(
                    engine.currentTrack(), next);
            status = "Smart Shuffle is on: Automix planned “"
                    + next.title + "” next"
                    + (nextAnalysis != null
                            ? " · " + nextAnalysis.bpmLabel() + " · "
                                    + nextAnalysis.camelotLabel() : "")
                    + (compat >= 0
                            ? " · " + Math.round(compat) + "% match" : "")
                    + (plan != null
                            ? ", with a " + plan.bars + "-bar "
                                    + PlayerEngine.presetName(plan.presetUsed)
                                    + " transition."
                            : ". Analysis continues in the background.");
        } else if (next == null) {
            status = "Automix is on, but nothing is queued next.";
        } else {
            PlayerEngine.TransitionPlan plan = engine.currentAutomixPlan();
            if (plan != null) {
                float compat = engine.compatForPair(
                        engine.currentTrack(), next);
                status = "Next transition: "
                        + PlayerEngine.presetName(plan.presetUsed)
                        + " into “" + next.title + "”"
                        + (compat >= 0
                                ? " · " + Math.round(compat) + "% match" : "")
                        + " · " + plan.bars + " bars, starting at "
                        + RustCore.formatTime(
                                (long) (plan.exitSec * 1000f)) + ".";
            } else {
                status = "“" + next.title + "” is not analyzed yet, so "
                        + "this switch uses the fallback crossfade. "
                        + "Tap Auto to analyze your library.";
            }
        }
        mixStatus.setText(L10n.tr(status));
    }

    /** Crossfade gain curves, sampled from RustCore.crossfadeGainStyle. */
    final class CurveView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int style;

        CurveView() {
            super(MainActivity.this);
        }

        void setStyle(int style) {
            this.style = style;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float padX = dp(4);
            float padY = dp(8);
            // Hairline grid.
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, dp(0.75f)));
            paint.setColor(C_HAIRLINE);
            for (int i = 0; i <= 4; i++) {
                float x = padX + (w - padX * 2) * i / 4f;
                canvas.drawLine(x, padY, x, h - padY, paint);
                float y = padY + (h - padY * 2) * i / 4f;
                canvas.drawLine(padX, y, w - padX, y, paint);
            }
            drawCurve(canvas, false, C_SECONDARY, padX, padY);
            drawCurve(canvas, true, C_ACCENT, padX, padY);
        }

        private void drawCurve(Canvas canvas, boolean incoming, int color,
                               float padX, float padY) {
            float w = getWidth() - padX * 2;
            float h = getHeight() - padY * 2;
            Path path = new Path();
            int steps = 64;
            for (int i = 0; i <= steps; i++) {
                float t = i / (float) steps;
                float gain = RustCore.crossfadeGainStyle(t, incoming, style);
                float x = padX + w * t;
                float y = padY + h * (1f - Math.max(0f, Math.min(1f, gain)));
                if (i == 0) {
                    path.moveTo(x, y);
                } else {
                    path.lineTo(x, y);
                }
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2.5f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(color);
            canvas.drawPath(path, paint);
            // End dots.
            paint.setStyle(Paint.Style.FILL);
            float startGain = RustCore.crossfadeGainStyle(0f, incoming, style);
            float endGain = RustCore.crossfadeGainStyle(1f, incoming, style);
            canvas.drawCircle(padX, padY + h * (1f - startGain), dp(3.5f), paint);
            canvas.drawCircle(padX + w, padY + h * (1f - endGain), dp(3.5f), paint);
        }
    }

    // ================================================================ Transition editor
    // Pure-black editor (explicit user request): the colored waveform
    // board and curves must read clearly, so no glow/glass behind it.

    private PlayerEngine.Track editorFrom;
    private PlayerEngine.Track editorTo;
    private AnalysisStore.TransitionEdit editorEdit;
    private AnalysisStore.SavedMix editorSavedMix;
    private int editorCurveType; // 0 volume, 1 EQ, 2 effect
    private TransitionBoardView editorBoard;
    private SegmentStripView editorStripFrom;
    private SegmentStripView editorStripTo;
    private TextView editorSummary;
    private TextView editorBarsPill;
    private IconView editorPlayIcon;
    private LinearLayout editorPresetRow;
    private TextView editorPresetNote;
    private TextView editorSegmentFromLabel;
    private TextView editorSegmentToLabel;
    private TextView editorAnalysisText;
    private ProgressView editorAnalysisBar;
    private TextView editorAnalysisStop;
    private boolean editorHadAnalysis;

    private float trackDurationSec(PlayerEngine.Track track) {
        if (track == null) {
            return 0f;
        }
        if (track.durationMs > 0) {
            return track.durationMs / 1000f;
        }
        AnalysisStore.Analysis a = engine.analysisFor(track);
        return a == null ? 0f : a.durationSec;
    }

    private String formatSec(float sec) {
        long ms = Math.max(0L, (long) (sec * 1000f));
        return RustCore.formatTime(ms)
                + String.format(Locale.US, ".%d", (ms % 1000) / 100);
    }

    private float editorMixDurationSec() {
        PlayerEngine.TransitionPlan plan = engine.planForPair(
                editorFrom, editorTo, editorEdit, true);
        if (plan != null && plan.durationSec > 0f) {
            return plan.durationSec;
        }
        int bars = editorEdit.bars > 0 ? editorEdit.bars : 8;
        AnalysisStore.Analysis a = engine.analysisFor(editorFrom);
        float bpm = a != null && a.bpm > 0 ? a.bpm : 120f;
        return bars * 4f * 60f / bpm;
    }

    private void openTransitionEditor(PlayerEngine.Track from,
                                      PlayerEngine.Track to) {
        openEditor(from, to, null);
    }

    private void openEditor(PlayerEngine.Track from,
                            PlayerEngine.Track to,
                            AnalysisStore.SavedMix savedMix) {
        if (from == null || to == null) {
            return;
        }
        editorFrom = from;
        editorTo = to;
        editorSavedMix = savedMix;
        editorHadAnalysis = engine.analysisFor(from) != null
                || engine.analysisFor(to) != null;
        if (savedMix != null && savedMix.edit != null) {
            editorEdit = savedMix.edit.copy();
        } else {
            AnalysisStore.TransitionEdit saved =
                    engine.transitionEditFor(from, to);
            editorEdit = saved == null
                    ? new AnalysisStore.TransitionEdit() : saved.copy();
        }
        PlayerEngine.TransitionPlan plan =
                engine.planForPair(from, to, editorEdit, false);
        if (editorEdit.exitSec < 0f && editorEdit.fromEndSec < 0f) {
            editorEdit.exitSec = plan != null ? plan.exitSec
                    : Math.max(0f, trackDurationSec(from) - 10f);
        }
        if (editorEdit.entrySec < 0f) {
            editorEdit.entrySec = plan != null ? plan.entrySec : 0f;
        }
        float dur = editorMixDurationSec();
        if (editorEdit.fromEndSec < 0f) {
            editorEdit.fromEndSec = Math.min(trackDurationSec(from),
                    editorEdit.exitSec + dur);
        }
        editorEdit.exitSec = Math.max(0f, editorEdit.fromEndSec - dur);
        if (editorEdit.fromStartSec < 0f) {
            editorEdit.fromStartSec = Math.max(0f,
                    editorEdit.exitSec - 20f);
        }
        if (editorEdit.toEndSec < 0f) {
            editorEdit.toEndSec = Math.min(trackDurationSec(to),
                    editorEdit.entrySec + 30f);
        }
        // Analyze (or re-analyze for colored bands) in background.
        List<PlayerEngine.Track> pair = new ArrayList<>();
        pair.add(from);
        pair.add(to);
        engine.analyzeTracks(pair);
        buildTransitionEditor();
        showOverlay(editorHost);
    }

    private GradientDrawable darkCardBg(float radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(17, 17, 19));
        bg.setCornerRadius(dp(radiusDp));
        bg.setStroke(Math.max(1, dp(0.75f)), Color.rgb(38, 38, 42));
        return bg;
    }

    private LinearLayout darkCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(darkCardBg(18));
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        return card;
    }

    private int camelotColor(AnalysisStore.Analysis a) {
        if (a == null || a.camelotNumber < 1) {
            return C_SURFACE_2;
        }
        float hue = (a.camelotNumber - 1) * 30f
                + (a.camelotLetter == 1 ? 15f : 0f);
        return Color.HSVToColor(new float[]{hue, 0.72f, 0.92f});
    }

    /** Track row like the reference: cover, title/artist, BPM,
     *  colored Camelot chip and duration at the end side. */
    private View editorTrackRow(PlayerEngine.Track track, String role) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(10), dp(20), dp(10));
        row.addView(artView(track, 10),
                new LinearLayout.LayoutParams(dp(54), dp(54)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(14), 0, dp(10), 0);
        titles.addView(singleLine(role, 11, C_ACCENT, true));
        TextView title = singleLine(track.title, 17, ED_TEXT, true);
        title.setPadding(0, dp(2), 0, 0);
        titles.addView(title);
        TextView artist = singleLine(
                track.artist == null ? "" : track.artist,
                14, ED_SECONDARY, false);
        artist.setPadding(0, dp(2), 0, 0);
        titles.addView(artist);
        row.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        AnalysisStore.Analysis a = engine.analysisFor(track);
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        TextView bpm = singleLine(a == null ? "— BPM" : a.bpmLabel(),
                15, ED_TEXT, true);
        meta.addView(bpm);
        TextView chip = text(a == null ? "—" : a.camelotLabel(),
                13, onColorFor(camelotColor(a)), true);
        chip.setGravity(Gravity.CENTER);
        chip.setBackground(roundedBg(camelotColor(a), 8));
        chip.setPadding(dp(8), dp(4), dp(8), dp(4));
        LinearLayout.LayoutParams chipParams =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        chipParams.leftMargin = dp(8);
        chipParams.rightMargin = dp(8);
        meta.addView(chip, chipParams);
        meta.addView(singleLine(
                RustCore.formatTime(track.durationMs),
                14, ED_SECONDARY, false));
        row.addView(meta);
        return row;
    }

    private void seedCurvesFromPreset(int preset) {
        int base = preset == 0 || preset == 5 ? 1 : preset;
        for (int i = 0; i < 5; i++) {
            float t = i / 4f;
            editorEdit.volOutPts[i] = nativeCurve(base, t, 0);
            editorEdit.volInPts[i] = nativeCurve(base, t, 1);
            editorEdit.eqPts[i] = nativeCurve(base, t, 2);
            editorEdit.fxPts[i] = nativeCurve(base, t, 4);
        }
    }

    private float nativeCurve(int preset, float t, int channel) {
        try {
            float v = (float) RustCore.nativeMixCurve(
                    preset, t, channel, 1f);
            if (!Float.isNaN(v)) {
                return Math.max(0f, Math.min(1f, v));
            }
        } catch (Throwable ignored) {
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

    /** One-line guidance for the selected preset, shown under the
     * preset chips in the black editor. English source; L10n carries
     * the Arabic. Preset names stay in English in both languages. */
    private String presetNoteText(int preset) {
        switch (preset) {
            case 1:
                return "Fade: a clean equal-power crossfade. "
                        + "The safe choice for any pair.";
            case 2:
                return "Rise: the next song takes over early under a "
                        + "swelling effect. Best when the energy is building.";
            case 3:
                return "Bass Swap: the low end changes hands halfway, "
                        + "so the bass never doubles. Best for two "
                        + "confident, energetic songs.";
            case 4:
                return "Echo Out: the first song dissolves into an echo "
                        + "tail. Best when the pair clashes or the mood changes.";
            case 5:
                return "Custom: your own hand-drawn volume, EQ and "
                        + "effect curves.";
            case 6:
                return "Blend: a long, gentle harmonic blend with the "
                        + "bass trading places slowly. Best for calm "
                        + "songs that match well.";
            case 7:
                return "Filter Sweep: the first song thins out like a "
                        + "DJ filter while the next opens up late. Best "
                        + "for a smooth, club-style handover.";
            case 8:
                return "Drop Cut: the first song plays to the last "
                        + "moment, then the next drops in at full power. "
                        + "Best for a sudden energy jump.";
            default:
                return "Auto picks the transition for this pair: Blend "
                        + "for calm matches, Bass Swap for energetic "
                        + "ones, Echo Out when they clash.";
        }
    }

    private void refreshPresetChips() {
        if (editorPresetNote != null && editorEdit != null) {
            editorPresetNote.setText(
                    L10n.tr(presetNoteText(editorEdit.preset)));
        }
        if (editorPresetRow == null) {
            return;
        }
        String[] labels = {"Auto", "Custom", "Fade", "Rise",
                "Bass Swap", "Echo Out", "Blend", "Filter Sweep",
                "Drop Cut"};
        int[] values = {0, 5, 1, 2, 3, 4, 6, 7, 8};
        for (int i = 0; i < editorPresetRow.getChildCount(); i++) {
            View child = editorPresetRow.getChildAt(i);
            boolean selected = child.getTag() instanceof Integer
                    && (Integer) child.getTag() == editorEdit.preset;
            child.setBackground(selected
                    ? roundedBg(C_ACCENT, 18) : darkCardBg(18));
            if (child instanceof TextView) {
                ((TextView) child).setTextColor(
                        selected ? C_ON_ACCENT : ED_SECONDARY);
            }
        }
    }

    private void updateEditorSummary() {
        if (editorSummary == null || editorFrom == null) {
            return;
        }
        PlayerEngine.TransitionPlan plan = engine.planForPair(
                editorFrom, editorTo, editorEdit, true);
        float compat = engine.compatForPair(editorFrom, editorTo);
        if (plan == null) {
            editorSummary.setText(L10n.tr(
                    "Ready to play · analysis continues in background"));
        } else {
            editorSummary.setText(L10n.tr(
                    (compat >= 0 ? Math.round(compat) + "% match · " : "")
                            + PlayerEngine.presetName(plan.presetUsed)
                            + " · " + plan.bars + " bars ("
                            + String.format(Locale.US, "%.1f",
                                    plan.durationSec)
                            + " sec)\nExit "
                            + formatSec(editorEdit.exitSec)
                            + " → Entry "
                            + formatSec(editorEdit.entrySec)
                            + " · Tempo "
                            + Math.round(plan.tempoRatio * 100f) + "%"));
        }
        if (editorBarsPill != null) {
            int bars = plan != null ? plan.bars
                    : (editorEdit.bars > 0 ? editorEdit.bars : 8);
            editorBarsPill.setText(L10n.tr(bars + " bars"));
        }
        updateSegmentLabels();
    }

    private String segmentLabel(float start, float end,
                                PlayerEngine.Track track) {
        AnalysisStore.Analysis a = engine.analysisFor(track);
        String label = L10n.tr("From") + " " + formatSec(start)
                + " " + L10n.tr("To") + " " + formatSec(end);
        if (a != null && a.bpm > 0) {
            float bars = (end - start) * a.bpm / 240f;
            label += " · " + L10n.tr(
                    Math.round(bars) + " bars");
        }
        return label;
    }

    private void updateSegmentLabels() {
        if (editorSegmentFromLabel != null) {
            editorSegmentFromLabel.setText(segmentLabel(
                    editorEdit.fromStartSec, editorEdit.fromEndSec,
                    editorFrom));
        }
        if (editorSegmentToLabel != null) {
            editorSegmentToLabel.setText(segmentLabel(
                    editorEdit.entrySec, editorEdit.toEndSec,
                    editorTo));
        }
    }

    private void showBarsSheet() {
        LinearLayout sheet = sheetContainer();
        TextView title = text("Length", 20, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(8));
        sheet.addView(title);
        int[] values = {0, 2, 4, 8, 16, 32};
        for (int value : values) {
            boolean selected = editorEdit.bars == value;
            String label = value == 0 ? "Auto" : value + " bars";
            sheet.addView(sheetOption(selected ? G_CHECK : G_MIX,
                    label, selected ? C_ACCENT : C_TEXT, () -> {
                        editorEdit.bars = value;
                        float dur = editorMixDurationSec();
                        editorEdit.fromEndSec = Math.min(
                                trackDurationSec(editorFrom),
                                editorEdit.exitSec + dur);
                        editorEdit.exitSec = Math.max(0f,
                                editorEdit.fromEndSec - dur);
                        dismissSheet();
                        if (editorBoard != null) {
                            editorBoard.invalidate();
                        }
                        if (editorStripFrom != null) {
                            editorStripFrom.setSelection(
                                    editorEdit.fromStartSec,
                                    editorEdit.fromEndSec);
                        }
                        updateEditorSummary();
                    }));
            sheet.addView(hairline(44));
        }
        showSheet(sheet);
    }

    private void saveEditorMix(boolean close) {
        AnalysisStore.SavedMix mix = editorSavedMix != null
                ? editorSavedMix.copy() : new AnalysisStore.SavedMix();
        if (mix.id == null) {
            mix.id = "mix-" + System.currentTimeMillis() + "-"
                    + Math.abs((engine.keyForTrack(editorFrom) + "|"
                            + engine.keyForTrack(editorTo)).hashCode());
            mix.createdMs = System.currentTimeMillis();
        }
        mix.fromKey = engine.keyForTrack(editorFrom);
        mix.toKey = engine.keyForTrack(editorTo);
        mix.fromTitle = editorFrom.title;
        mix.fromArtist = editorFrom.artist;
        mix.toTitle = editorTo.title;
        mix.toArtist = editorTo.artist;
        mix.edit = editorEdit.copy();
        editorSavedMix = mix;
        engine.saveMix(mix);
        engine.saveTransitionEdit(editorFrom, editorTo, editorEdit);
        toast("Mix saved");
        refreshSavedMixes();
        refreshMixUpNext();
        updateMixStatus();
        refreshMixedScreenIfTop();
        if (close) {
            hideOverlay(editorHost);
        }
    }

    private void buildTransitionEditor() {
        editorHost.removeAllViews();
        LinearLayout rootView = new LinearLayout(this);
        rootView.setOrientation(LinearLayout.VERTICAL);
        rootView.setBackgroundColor(Color.BLACK);
        rootView.setPadding(0, dp(12), 0, 0);

        // Header: back, title, Save.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(4), dp(20), dp(4));
        IconView back = new IconView(L10n.isArabic()
                ? G_CHEVRON_R : G_CHEVRON_L, C_ACCENT, false);
        back.setPadding(dp(10), dp(10), dp(10), dp(10));
        back.setContentDescription(L10n.tr("Back"));
        back.setOnClickListener(v -> {
            haptic(v);
            hideOverlay(editorHost);
        });
        header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView heading = text("Transition", 24, ED_TEXT, true);
        header.addView(heading, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView saveTop = text("Save", 16, C_ACCENT, true);
        saveTop.setGravity(Gravity.CENTER);
        saveTop.setMinimumHeight(dp(48));
        saveTop.setPadding(dp(16), dp(10), dp(4), dp(10));
        saveTop.setOnClickListener(v -> {
            haptic(v);
            saveEditorMix(true);
        });
        header.addView(saveTop);
        rootView.addView(header);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(36));

        LinearLayout analysisRow = new LinearLayout(this);
        analysisRow.setOrientation(LinearLayout.VERTICAL);
        analysisRow.setPadding(dp(20), dp(2), dp(20), dp(6));
        editorAnalysisText = text("", 13, ED_SECONDARY, false);
        analysisRow.addView(editorAnalysisText);
        LinearLayout analysisProgress = new LinearLayout(this);
        analysisProgress.setOrientation(LinearLayout.HORIZONTAL);
        analysisProgress.setGravity(Gravity.CENTER_VERTICAL);
        editorAnalysisBar = new ProgressView();
        editorAnalysisBar.setFillColor(C_ACCENT);
        analysisProgress.addView(editorAnalysisBar,
                new LinearLayout.LayoutParams(0, dp(12), 1f));
        editorAnalysisStop = text("Stop", 13, C_ACCENT, true);
        editorAnalysisStop.setGravity(Gravity.CENTER);
        editorAnalysisStop.setMinimumHeight(dp(40));
        editorAnalysisStop.setPadding(dp(14), dp(8), dp(2), dp(8));
        editorAnalysisStop.setOnClickListener(v -> {
            haptic(v);
            engine.stopAnalysis();
            updateEditorAnalysisProgress();
            updateAnalysisProgress();
        });
        analysisProgress.addView(editorAnalysisStop);
        analysisRow.addView(analysisProgress);
        content.addView(analysisRow);

        // Outgoing row, board, incoming row — all on pure black.
        content.addView(editorTrackRow(editorFrom,
                "First song (outgoing)"));
        FrameLayout boardWrap = new FrameLayout(this);
        boardWrap.setBackgroundColor(Color.BLACK);
        editorBoard = new TransitionBoardView();
        boardWrap.addView(editorBoard, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));
        // Center play/stop.
        FrameLayout playCircle = new FrameLayout(this);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.rgb(28, 28, 30));
        circle.setStroke(Math.max(1, dp(1f)),
                Color.argb(90, 255, 255, 255));
        playCircle.setBackground(circle);
        editorPlayIcon = new IconView(engine.isPlaying()
                ? G_PAUSE : G_PLAY, Color.WHITE, true);
        playCircle.addView(editorPlayIcon, new FrameLayout.LayoutParams(
                dp(30), dp(30), Gravity.CENTER));
        playCircle.setOnClickListener(v -> {
            haptic(v);
            if (engine.isPlaying()) {
                engine.toggle();
            } else {
                boolean analyzing =
                        engine.analysisFor(editorFrom) == null
                                || engine.analysisFor(editorTo) == null;
                engine.previewTransition(editorFrom, editorTo, editorEdit);
                toast(analyzing
                        ? "Playing now · analysis continues in background"
                        : "Preview transition");
                updateEditorAnalysisProgress();
            }
        });
        FrameLayout.LayoutParams playParams = new FrameLayout.LayoutParams(
                dp(64), dp(64), Gravity.CENTER);
        boardWrap.addView(playCircle, playParams);
        // Bars pill at the bottom center of the board.
        editorBarsPill = text("8 bars", 15, Color.WHITE, true);
        editorBarsPill.setGravity(Gravity.CENTER);
        editorBarsPill.setBackground(roundedBg(
                Color.rgb(44, 44, 46), 18));
        editorBarsPill.setPadding(dp(20), dp(9), dp(20), dp(9));
        editorBarsPill.setOnClickListener(v -> {
            haptic(v);
            showBarsSheet();
        });
        FrameLayout.LayoutParams pillParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        pillParams.bottomMargin = dp(12);
        boardWrap.addView(editorBarsPill, pillParams);
        content.addView(boardWrap);
        content.addView(editorTrackRow(editorTo,
                "Second song (incoming)"));

        // Presets, horizontally scrollable.
        TextView presetsLabel = text("Presets", 17, ED_TEXT, true);
        presetsLabel.setPadding(dp(20), dp(16), dp(20), dp(10));
        content.addView(presetsLabel);
        HorizontalScrollView presetScroll = new HorizontalScrollView(this);
        presetScroll.setHorizontalScrollBarEnabled(false);
        editorPresetRow = new LinearLayout(this);
        editorPresetRow.setOrientation(LinearLayout.HORIZONTAL);
        editorPresetRow.setPadding(dp(20), 0, dp(20), dp(4));
        String[] presetLabels = {"Auto", "Custom", "Fade", "Rise",
                "Bass Swap", "Echo Out", "Blend", "Filter Sweep",
                "Drop Cut"};
        int[] presetValues = {0, 5, 1, 2, 3, 4, 6, 7, 8};
        for (int i = 0; i < presetLabels.length; i++) {
            final int value = presetValues[i];
            TextView chip = text(presetLabels[i], 15, ED_SECONDARY, true);
            chip.setGravity(Gravity.CENTER);
            chip.setMinimumHeight(dp(44));
            chip.setPadding(dp(20), dp(10), dp(20), dp(10));
            chip.setTag(value);
            chip.setOnClickListener(v -> {
                haptic(v);
                editorEdit.preset = value;
                if (value != 5) {
                    seedCurvesFromPreset(value);
                }
                refreshPresetChips();
                if (editorBoard != null) {
                    editorBoard.invalidate();
                }
                updateEditorSummary();
            });
            LinearLayout.LayoutParams chipParams =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            chipParams.rightMargin = dp(10);
            editorPresetRow.addView(chip, chipParams);
        }
        presetScroll.addView(editorPresetRow);
        content.addView(presetScroll);
        // Short guidance for the selected preset, quiet accent line
        // under the chips on the black editor surface.
        editorPresetNote = text(presetNoteText(editorEdit.preset),
                13, ED_SECONDARY, false);
        editorPresetNote.setLineSpacing(dp(3), 1f);
        editorPresetNote.setPadding(dp(20), dp(6), dp(20), dp(2));
        content.addView(editorPresetNote);
        refreshPresetChips();

        // Curve type + intensities.
        LinearLayout curveCard = darkCard();
        curveCard.addView(text("Volume", 17, ED_TEXT, true));
        TextView curveNote = text(
                "Drag the points on the board to shape the curve.",
                13, ED_SECONDARY, false);
        curveNote.setPadding(0, dp(3), 0, dp(10));
        curveCard.addView(curveNote);
        curveCard.addView(segmentedControl(
                new String[]{"Volume", "EQ", "Effect"}, editorCurveType,
                index -> {
                    editorCurveType = index;
                    if (editorBoard != null) {
                        editorBoard.invalidate();
                    }
                }, true));
        curveCard.addView(sliderBlock("Volume curve", 100,
                Math.round(editorEdit.volIntensity * 100f),
                p -> p + "%",
                p -> editorEdit.volIntensity = p / 100f, null, true));
        curveCard.addView(sliderBlock("EQ curve", 100,
                Math.round(editorEdit.eqIntensity * 100f),
                p -> p + "%",
                p -> editorEdit.eqIntensity = p / 100f, null, true));
        curveCard.addView(sliderBlock("Effect curve", 100,
                Math.round(editorEdit.fxIntensity * 100f),
                p -> p + "%",
                p -> editorEdit.fxIntensity = p / 100f, null, true));
        editorSummary = text("", 13, ED_SECONDARY, false);
        editorSummary.setLineSpacing(dp(3), 1f);
        editorSummary.setPadding(0, dp(12), 0, dp(2));
        curveCard.addView(editorSummary);
        content.addView(curveCard, cardParams());

        // Parts taken from each song.
        LinearLayout partsCard = darkCard();
        partsCard.addView(text("Part to take", 17, ED_TEXT, true));
        TextView fromLabel = singleLine(
                "First song (outgoing) · " + editorFrom.title,
                13, ED_SECONDARY, true);
        fromLabel.setPadding(0, dp(14), 0, dp(6));
        partsCard.addView(fromLabel);
        editorStripFrom = new SegmentStripView(editorFrom,
                editorEdit.fromStartSec, editorEdit.fromEndSec,
                Color.rgb(64, 156, 255));
        editorStripFrom.setOnSelection((start, end) -> {
            editorEdit.fromStartSec = start;
            editorEdit.fromEndSec = end;
            float dur = editorMixDurationSec();
            editorEdit.exitSec = Math.max(start, end - dur);
            editorEdit.fromEndSec = editorEdit.exitSec + dur;
            if (editorBoard != null) {
                editorBoard.invalidate();
            }
            updateEditorSummary();
        });
        partsCard.addView(editorStripFrom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72)));
        editorSegmentFromLabel = text("", 13, ED_SECONDARY, false);
        editorSegmentFromLabel.setPadding(0, dp(6), 0, 0);
        partsCard.addView(editorSegmentFromLabel);
        TextView previewFrom = text("Preview part", 15, C_ACCENT, true);
        previewFrom.setMinimumHeight(dp(44));
        previewFrom.setGravity(Gravity.CENTER_VERTICAL);
        previewFrom.setOnClickListener(v -> {
            haptic(v);
            engine.previewPart(editorFrom, editorEdit.fromStartSec,
                    editorEdit.fromEndSec);
        });
        partsCard.addView(previewFrom);

        TextView toLabel = singleLine(
                "Second song (incoming) · " + editorTo.title,
                13, ED_SECONDARY, true);
        toLabel.setPadding(0, dp(10), 0, dp(6));
        partsCard.addView(toLabel);
        editorStripTo = new SegmentStripView(editorTo,
                editorEdit.entrySec, editorEdit.toEndSec,
                Color.rgb(255, 55, 95));
        editorStripTo.setOnSelection((start, end) -> {
            editorEdit.entrySec = start;
            editorEdit.toEndSec = end;
            if (editorBoard != null) {
                editorBoard.invalidate();
            }
            updateEditorSummary();
        });
        partsCard.addView(editorStripTo, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72)));
        editorSegmentToLabel = text("", 13, ED_SECONDARY, false);
        editorSegmentToLabel.setPadding(0, dp(6), 0, 0);
        partsCard.addView(editorSegmentToLabel);
        TextView previewTo = text("Preview part", 15, C_ACCENT, true);
        previewTo.setMinimumHeight(dp(44));
        previewTo.setGravity(Gravity.CENTER_VERTICAL);
        previewTo.setOnClickListener(v -> {
            haptic(v);
            engine.previewPart(editorTo, editorEdit.entrySec,
                    editorEdit.toEndSec);
        });
        partsCard.addView(previewTo);
        content.addView(partsCard, cardParams());

        // Play mix / preview / save.
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(dp(20), dp(6), dp(20), dp(4));
        TextView playMix = accentButton("Play mix");
        playMix.setOnClickListener(v -> {
            haptic(v);
            boolean analyzing = engine.analysisFor(editorFrom) == null
                    || engine.analysisFor(editorTo) == null;
            engine.playCustomMix(editorFrom, editorTo, editorEdit);
            toast(analyzing
                    ? "Playing now · analysis continues in background"
                    : "Play mix");
            updateEditorAnalysisProgress();
        });
        buttons.addView(playMix, new LinearLayout.LayoutParams(
                0, dp(54), 1f));
        View gap = new View(this);
        buttons.addView(gap, new LinearLayout.LayoutParams(dp(12), 1));
        LinearLayout save = iconTextButton(G_CHECK, "Save mix",
                ED_SURFACE, C_ACCENT);
        save.setBackground(darkCardBg(16));
        if (save.getChildCount() > 1 && save.getChildAt(1) instanceof TextView) {
            ((TextView) save.getChildAt(1)).setTextColor(ED_TEXT);
        }
        save.setOnClickListener(v -> {
            haptic(v);
            saveEditorMix(false);
        });
        buttons.addView(save, new LinearLayout.LayoutParams(
                0, dp(54), 1f));
        content.addView(buttons);

        LinearLayout secondary = new LinearLayout(this);
        secondary.setOrientation(LinearLayout.HORIZONTAL);
        secondary.setGravity(Gravity.CENTER);
        secondary.setPadding(dp(20), dp(6), dp(20), 0);
        TextView preview = text("Preview transition", 15, C_ACCENT, false);
        preview.setMinimumHeight(dp(48));
        preview.setGravity(Gravity.CENTER);
        preview.setPadding(dp(16), dp(10), dp(16), dp(10));
        preview.setOnClickListener(v -> {
            haptic(v);
            boolean analyzing = engine.analysisFor(editorFrom) == null
                    || engine.analysisFor(editorTo) == null;
            engine.previewTransition(editorFrom, editorTo, editorEdit);
            toast(analyzing
                    ? "Playing now · analysis continues in background"
                    : "Preview transition");
            updateEditorAnalysisProgress();
        });
        secondary.addView(preview);
        TextView reset = text("Reset to Auto", 15, ED_SECONDARY, false);
        reset.setMinimumHeight(dp(48));
        reset.setGravity(Gravity.CENTER);
        reset.setPadding(dp(16), dp(10), dp(16), dp(10));
        reset.setOnClickListener(v -> {
            haptic(v);
            editorEdit = new AnalysisStore.TransitionEdit();
            PlayerEngine.TransitionPlan plan = engine.planForPair(
                    editorFrom, editorTo, editorEdit, false);
            if (plan != null) {
                editorEdit.exitSec = plan.exitSec;
                editorEdit.entrySec = plan.entrySec;
            }
            float dur = editorMixDurationSec();
            editorEdit.fromEndSec = Math.min(
                    trackDurationSec(editorFrom),
                    editorEdit.exitSec + dur);
            editorEdit.exitSec = Math.max(0f,
                    editorEdit.fromEndSec - dur);
            editorEdit.fromStartSec = Math.max(0f,
                    editorEdit.exitSec - 20f);
            editorEdit.toEndSec = Math.min(
                    trackDurationSec(editorTo),
                    editorEdit.entrySec + 30f);
            seedCurvesFromPreset(1);
            buildTransitionEditor();
            toast("Reset to Auto");
        });
        secondary.addView(reset);
        content.addView(secondary);

        rootView.addView(scrollOf(content), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        editorHost.addView(rootView, matchParent());
        updateEditorSummary();
        updateEditorAnalysisProgress();
    }

    /** Non-blocking analysis progress inside the black editor. */
    private void updateEditorAnalysisProgress() {
        if (editorAnalysisText == null || editorFrom == null
                || editorHost == null
                || editorHost.getVisibility() != View.VISIBLE) {
            return;
        }
        boolean busy = engine.analysisBusy()
                && (engine.analysisState(editorFrom) == 1
                || engine.analysisState(editorTo) == 1
                || engine.analysisRefining(editorFrom)
                || engine.analysisRefining(editorTo));
        if (busy) {
            int percent = engine.analysisPercent();
            editorAnalysisText.setText(L10n.tr(
                    "Analyzing in background · " + percent
                            + "% · you can play now"));
            editorAnalysisBar.setVisibility(View.VISIBLE);
            editorAnalysisBar.setFraction(percent / 100f);
            editorAnalysisStop.setVisibility(View.VISIBLE);
        } else {
            AnalysisStore.Analysis a = engine.analysisFor(editorFrom);
            AnalysisStore.Analysis b = engine.analysisFor(editorTo);
            editorAnalysisText.setText(L10n.tr(a != null && b != null
                    ? "Analysis ready"
                    : "Ready to play · analysis continues in background"));
            editorAnalysisBar.setVisibility(View.GONE);
            editorAnalysisStop.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------ pair picker

    private PlayerEngine.Track pickerFirst;
    private LinearLayout pickerList;
    private TextView pickerTitle;
    private String pickerQuery = "";

    private void openPairPicker() {
        pickerFirst = null;
        pickerQuery = "";
        buildPairPicker();
        showOverlay(pickerHost);
    }

    private void buildPairPicker() {
        pickerHost.removeAllViews();
        LinearLayout rootView = new LinearLayout(this);
        rootView.setOrientation(LinearLayout.VERTICAL);
        rootView.setBackgroundColor(C_BG);
        rootView.setPadding(0, dp(12), 0, 0);
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(4), dp(20), dp(4));
        IconView back = new IconView(L10n.isArabic()
                ? G_CHEVRON_R : G_CHEVRON_L, C_ACCENT, false);
        back.setPadding(dp(10), dp(10), dp(10), dp(10));
        back.setContentDescription(L10n.tr("Back"));
        back.setOnClickListener(v -> {
            haptic(v);
            if (pickerFirst != null) {
                pickerFirst = null;
                buildPairPicker();
            } else {
                hideOverlay(pickerHost);
            }
        });
        header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        pickerTitle = text(pickerFirst == null
                ? "Choose the first song" : "Choose the second song",
                22, C_TEXT, true);
        header.addView(pickerTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rootView.addView(header);
        if (pickerFirst != null) {
            TextView chosen = singleLine(
                    "First song (outgoing) · " + pickerFirst.title,
                    13, C_SECONDARY, false);
            chosen.setPadding(dp(20), dp(2), dp(20), dp(8));
            rootView.addView(chosen);
        }
        LinearLayout search = searchField("Songs, artists, albums",
                onQueryChanged(() -> {
                    EditText input = (EditText) searchFieldInput;
                    pickerQuery = input == null ? ""
                            : input.getText().toString();
                    refreshPickerList();
                }));
        searchFieldInput = (EditText) search.getTag();
        LinearLayout.LayoutParams searchParams =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        searchParams.leftMargin = dp(20);
        searchParams.rightMargin = dp(20);
        searchParams.bottomMargin = dp(10);
        rootView.addView(search, searchParams);
        pickerList = new LinearLayout(this);
        pickerList.setOrientation(LinearLayout.VERTICAL);
        pickerList.setPadding(dp(12), 0, dp(12), dp(32));
        rootView.addView(scrollOf(pickerList),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        pickerHost.addView(rootView, matchParent());
        refreshPickerList();
    }

    private EditText searchFieldInput;

    private void refreshPickerList() {
        if (pickerList == null) {
            return;
        }
        pickerList.removeAllViews();
        List<PlayerEngine.Track> tracks = filterTracks(
                engine.tracks(), pickerQuery);
        if (tracks.isEmpty()) {
            TextView empty = text("Nothing found.", 15,
                    C_SECONDARY, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(16), dp(32), dp(16), dp(32));
            pickerList.addView(empty);
            return;
        }
        for (PlayerEngine.Track track : tracks) {
            pickerList.addView(pickerRow(track));
        }
    }

    private View pickerRow(PlayerEngine.Track track) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        row.setMinimumHeight(dp(64));
        row.addView(artView(track, 8),
                new LinearLayout.LayoutParams(dp(50), dp(50)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, dp(8), 0);
        titles.addView(singleLine(track.title, 16, C_TEXT, true));
        TextView artist = singleLine(
                track.artist == null ? "" : track.artist,
                13, C_SECONDARY, false);
        artist.setPadding(0, dp(3), 0, 0);
        titles.addView(artist);
        row.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(singleLine(analysisMetaShort(track), 13,
                C_SECONDARY, true));
        row.setOnClickListener(v -> {
            haptic(v);
            if (pickerFirst == null) {
                pickerFirst = track;
                pickerQuery = "";
                buildPairPicker();
            } else if (pickerFirst.id != null
                    && pickerFirst.id.equals(track.id)) {
                toast("Choose the second song");
            } else {
                PlayerEngine.Track first = pickerFirst;
                pickerFirst = null;
                hideOverlay(pickerHost);
                openEditor(first, track, null);
            }
        });
        return row;
    }

    // ------------------------------------------------------------ saved mixes

    private void refreshSavedMixes() {
        if (mixSavedContainer == null || currentTab != TAB_MIX) {
            return;
        }
        mixSavedContainer.removeAllViews();
        List<AnalysisStore.SavedMix> mixes = engine.savedMixes();
        if (mixes.isEmpty()) {
            TextView empty = text(
                    "No saved mixes yet. Pick two songs and design "
                            + "your first transition.",
                    14, C_SECONDARY, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(16), dp(20), dp(16), dp(20));
            mixSavedContainer.addView(empty);
            return;
        }
        for (AnalysisStore.SavedMix mix : mixes) {
            mixSavedContainer.addView(savedMixRow(mix));
        }
    }

    private View savedMixRow(AnalysisStore.SavedMix mix) {
        PlayerEngine.Track from = engine.trackByKey(mix.fromKey);
        PlayerEngine.Track to = engine.trackByKey(mix.toKey);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(8), dp(4), dp(8));
        row.setMinimumHeight(dp(68));
        if (from != null) {
            row.addView(artView(from, 8),
                    new LinearLayout.LayoutParams(dp(48), dp(48)));
        }
        if (to != null) {
            LinearLayout.LayoutParams secondParams =
                    new LinearLayout.LayoutParams(dp(48), dp(48));
            secondParams.leftMargin = dp(-18);
            row.addView(artView(to, 8), secondParams);
        }
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, dp(6), 0);
        titles.addView(singleLine(
                (mix.fromTitle == null ? "" : mix.fromTitle)
                        + " → "
                        + (mix.toTitle == null ? "" : mix.toTitle),
                15, C_TEXT, true));
        String subtitle = from == null || to == null
                ? "This song is no longer in your library."
                : PlayerEngine.presetName(mix.edit.preset)
                        + " · " + (mix.edit.bars > 0
                                ? mix.edit.bars + " bars" : "Auto")
                        + " · " + formatSec(Math.max(0f,
                                mix.edit.fromStartSec))
                        + " → " + formatSec(Math.max(0f,
                                mix.edit.toEndSec));
        TextView sub = singleLine(subtitle, 12, C_SECONDARY, false);
        sub.setPadding(0, dp(3), 0, 0);
        titles.addView(sub);
        row.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        IconView play = new IconView(G_PLAY, C_ACCENT, true);
        play.setPadding(dp(10), dp(10), dp(10), dp(10));
        play.setAlpha(from != null && to != null ? 1f : 0.3f);
        play.setOnClickListener(v -> {
            haptic(v);
            if (from == null || to == null) {
                toast("This song is no longer in your library.");
                return;
            }
            boolean analyzing = engine.analysisFor(from) == null
                    || engine.analysisFor(to) == null;
            engine.playCustomMix(from, to, mix.edit);
            toast(analyzing
                    ? "Playing now · analysis continues in background"
                    : "Play mix");
            updateAnalysisProgress();
        });
        row.addView(play, new LinearLayout.LayoutParams(dp(48), dp(48)));
        IconView trash = new IconView(G_TRASH, C_TERTIARY, false);
        trash.setPadding(dp(10), dp(10), dp(10), dp(10));
        trash.setOnClickListener(v -> {
            haptic(v);
            engine.deleteMix(mix.id);
            toast("Mix deleted");
            refreshSavedMixes();
        });
        row.addView(trash, new LinearLayout.LayoutParams(dp(48), dp(48)));
        row.setOnClickListener(v -> {
            haptic(v);
            if (from != null && to != null) {
                openEditor(from, to, mix);
            } else {
                toast("This song is no longer in your library.");
            }
        });
        return row;
    }

    // ------------------------------------------------------------ board views

    interface OnSelection {
        void onSelection(float startSec, float endSec);
    }

    /** Full-track colored strip with two draggable selection handles.
     *  Timeline is always left-to-right, even in Arabic RTL. */
    final class SegmentStripView extends View {
        private final PlayerEngine.Track track;
        private float startSec;
        private float endSec;
        private final int accent;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private OnSelection listener;
        private int dragging = -1;

        SegmentStripView(PlayerEngine.Track track, float startSec,
                         float endSec, int accent) {
            super(MainActivity.this);
            this.track = track;
            this.startSec = startSec;
            this.endSec = endSec;
            this.accent = accent;
            setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        }

        void setOnSelection(OnSelection listener) {
            this.listener = listener;
            setClickable(true);
        }

        void setSelection(float start, float end) {
            startSec = start;
            endSec = end;
            invalidate();
        }

        private float duration() {
            return Math.max(1f, trackDurationSec(track));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float pad = dp(12);
            float innerW = Math.max(1f, w - pad * 2);
            float midY = h / 2f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(10, 10, 12));
            canvas.drawRoundRect(0, 0, w, h, dp(14), dp(14), paint);
            float startX = pad + innerW * startSec / duration();
            float endX = pad + innerW * endSec / duration();
            paint.setColor(Color.argb(46, 255, 255, 255));
            canvas.drawRect(startX, dp(4), endX, h - dp(4), paint);
            AnalysisStore.Analysis a = engine.analysisFor(track);
            int bars = Math.max(24, (int) (innerW / dp(3)));
            for (int i = 0; i < bars; i++) {
                float frac = i / (float) bars;
                float sec = frac * duration();
                float peak = samplePeak(a, sec, duration());
                boolean selected = sec >= startSec && sec <= endSec;
                float barH = Math.max(dp(3), peak * (h - dp(18)));
                float x = pad + frac * innerW;
                paint.setColor(selected ? accent
                        : Color.argb(110, 255, 255, 255));
                canvas.drawRoundRect(x, midY - barH / 2f,
                        x + Math.max(1f, dp(1.8f)), midY + barH / 2f,
                        dp(1), dp(1), paint);
            }
            for (float handleX : new float[]{startX, endX}) {
                paint.setColor(Color.WHITE);
                paint.setStrokeWidth(dp(2.5f));
                canvas.drawLine(handleX, dp(4), handleX, h - dp(4), paint);
                canvas.drawCircle(handleX, midY, dp(9), paint);
                paint.setColor(Color.BLACK);
                canvas.drawCircle(handleX, midY, dp(3.5f), paint);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (listener == null) {
                return super.onTouchEvent(event);
            }
            float pad = dp(12);
            float innerW = Math.max(1f, getWidth() - pad * 2);
            float sec = Math.max(0f, Math.min(duration(),
                    (event.getX() - pad) / innerW * duration()));
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dragging = Math.abs(sec - startSec)
                            <= Math.abs(sec - endSec) ? 0 : 1;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (dragging == 0) {
                        startSec = Math.min(sec, endSec - 1f);
                    } else if (dragging == 1) {
                        endSec = Math.max(sec, startSec + 1f);
                    }
                    startSec = Math.max(0f, startSec);
                    endSec = Math.min(duration(), endSec);
                    invalidate();
                    listener.onSelection(startSec, endSec);
                    return true;
                case MotionEvent.ACTION_UP:
                    dragging = -1;
                    haptic(this);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    dragging = -1;
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }
    }

    private float samplePeak(AnalysisStore.Analysis a, float sec,
                             float durationSec) {
        if (a == null || durationSec <= 0f) {
            return 0.25f;
        }
        float frac = Math.max(0f, Math.min(0.999f,
                sec / Math.max(1f, a.durationSec)));
        int index = (int) (frac * 200);
        return Math.max(0.04f, Math.min(1f, a.peaks[index]));
    }

    private float sampleBand(AnalysisStore.Analysis a, int band,
                             float sec) {
        if (a == null) {
            return 0.2f;
        }
        float frac = Math.max(0f, Math.min(0.999f,
                sec / Math.max(1f, a.durationSec)));
        int index = (int) (frac * 200);
        if (a.hasBands()) {
            return Math.max(0.03f, Math.min(1f,
                    a.bands[band * 200 + index]));
        }
        float peak = Math.max(0.04f, Math.min(1f, a.peaks[index]));
        return band == 0 ? peak * 0.85f
                : band == 1 ? peak * 0.6f : peak * 0.35f;
    }

    /**
     * The mix board: two colored frequency waveforms (blue low,
     * orange mid, white high) overlapping across a shaded transition
     * region, beat grid, draggable Volume/EQ/Effect curve points and
     * a green playhead. Pure black behind everything; the timeline
     * stays left-to-right in both languages.
     */
    final class TransitionBoardView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int dragSet = -1;   // 0 volOut 1 volIn 2 eq 3 fx
        private int dragPoint = -1;

        TransitionBoardView() {
            super(MainActivity.this);
            setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            setClickable(true);
        }

        private float regionLeft(float w) {
            return w * 0.18f;
        }

        private float regionRight(float w) {
            return w * 0.82f;
        }

        private float windowSec() {
            return Math.max(2f, editorMixDurationSec() / 0.64f);
        }

        private float outStartSec() {
            return editorEdit.exitSec - windowSec() * 0.18f;
        }

        private float inStartSec() {
            return editorEdit.entrySec - windowSec() * 0.18f;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            canvas.drawColor(Color.BLACK);
            float left = regionLeft(w);
            float right = regionRight(w);
            // Shaded transition region with clear boundaries.
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(26, 26, 30));
            canvas.drawRect(left, 0, right, h, paint);
            paint.setColor(Color.argb(120, 255, 255, 255));
            paint.setStrokeWidth(Math.max(1f, dp(1f)));
            canvas.drawLine(left, 0, left, h, paint);
            canvas.drawLine(right, 0, right, h, paint);
            drawBeatGrid(canvas, w, h);
            drawWave(canvas, w, h * 0.30f, h * 0.24f,
                    engine.analysisFor(editorFrom), outStartSec());
            drawWave(canvas, w, h * 0.70f, h * 0.24f,
                    engine.analysisFor(editorTo), inStartSec());
            drawCurves(canvas, w, h, left, right);
            drawPlayhead(canvas, w, h);
        }

        private void drawBeatGrid(Canvas canvas, float w, float h) {
            AnalysisStore.Analysis a = engine.analysisFor(editorFrom);
            if (a == null || a.bpm <= 0f) {
                return;
            }
            float beat = 60f / a.bpm;
            float start = outStartSec();
            float phase = a.beatPhaseSec % beat;
            if (phase < 0f) {
                phase += beat;
            }
            float first = phase + (float) Math.ceil(
                    (start - phase) / beat) * beat;
            paint.setStrokeWidth(Math.max(1f, dp(0.75f)));
            int guard = 0;
            for (float t = first; t <= start + windowSec()
                    && guard < 200; t += beat, guard++) {
                long index = Math.round((t - phase) / beat);
                boolean barLine = index % 4 == 0;
                paint.setColor(Color.argb(barLine ? 64 : 26,
                        255, 255, 255));
                float x = (t - start) / windowSec() * w;
                canvas.drawLine(x, dp(6), x, h - dp(6), paint);
            }
        }

        private void drawWave(Canvas canvas, float w, float centerY,
                              float maxHalf,
                              AnalysisStore.Analysis a,
                              float startSec) {
            int[] colors = {
                    Color.rgb(64, 156, 255),   // low: blue
                    Color.rgb(255, 159, 10),   // mid: orange/gold
                    Color.rgb(245, 245, 247)}; // high: white
            float step = dp(3);
            paint.setStyle(Paint.Style.FILL);
            for (float x = dp(6); x < w - dp(6); x += step) {
                float sec = startSec + x / w * windowSec();
                for (int band = 0; band < 3; band++) {
                    float value = sampleBand(a, band, sec);
                    float half = Math.max(dp(1.5f),
                            value * maxHalf * (band == 0 ? 1f
                                    : band == 1 ? 0.72f : 0.45f));
                    paint.setColor(colors[band]);
                    paint.setAlpha(band == 0 ? 235 : band == 1 ? 215 : 235);
                    canvas.drawRoundRect(x, centerY - half,
                            x + Math.max(1f, dp(1.9f)),
                            centerY + half, dp(1), dp(1), paint);
                }
            }
            paint.setAlpha(255);
        }

        private float curveY(float value, float h) {
            float top = h * 0.08f;
            float bottom = h * 0.92f;
            return bottom - Math.max(0f, Math.min(1f, value))
                    * (bottom - top);
        }

        private void drawCurveSet(Canvas canvas, float left,
                                  float right, float h, float[] points,
                                  int color, boolean editable) {
            if (points == null) {
                return;
            }
            Path path = new Path();
            int steps = 64;
            for (int i = 0; i <= steps; i++) {
                float t = i / (float) steps;
                float value = engine.customCurve(points, t);
                float x = left + (right - left) * t;
                float y = curveY(value, h);
                if (i == 0) {
                    path.moveTo(x, y);
                } else {
                    path.lineTo(x, y);
                }
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2.8f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(color);
            canvas.drawPath(path, paint);
            if (editable) {
                paint.setStyle(Paint.Style.FILL);
                for (int i = 0; i < points.length; i++) {
                    float x = left + (right - left)
                            * i / (points.length - 1f);
                    float y = curveY(points[i], h);
                    paint.setColor(Color.WHITE);
                    canvas.drawCircle(x, y, dp(9), paint);
                    paint.setColor(color);
                    canvas.drawCircle(x, y, dp(6), paint);
                }
            }
        }

        private void drawCurves(Canvas canvas, float w, float h,
                                float left, float right) {
            if (editorCurveType == 0) {
                drawCurveSet(canvas, left, right, h,
                        editorEdit.volOutPts,
                        Color.rgb(64, 156, 255), true);
                drawCurveSet(canvas, left, right, h,
                        editorEdit.volInPts,
                        Color.rgb(255, 55, 95), true);
            } else if (editorCurveType == 1) {
                drawCurveSet(canvas, left, right, h,
                        editorEdit.eqPts,
                        Color.rgb(48, 209, 88), true);
            } else {
                drawCurveSet(canvas, left, right, h,
                        editorEdit.fxPts,
                        Color.rgb(191, 90, 242), true);
            }
        }

        private void drawPlayhead(Canvas canvas, float w, float h) {
            if (!engine.isPlaying()) {
                return;
            }
            PlayerEngine.Track current = engine.currentTrack();
            float posSec = engine.positionMs() / 1000f;
            float frac = -1f;
            if (current != null && editorFrom != null
                    && current.id != null
                    && current.id.equals(editorFrom.id)) {
                frac = (posSec - outStartSec()) / windowSec();
            } else if (current != null && editorTo != null
                    && current.id != null
                    && current.id.equals(editorTo.id)) {
                frac = (posSec - inStartSec()) / windowSec();
            }
            if (frac < 0f || frac > 1f) {
                return;
            }
            float x = frac * w;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(48, 209, 88));
            paint.setStrokeWidth(dp(2.5f));
            canvas.drawLine(x, 0, x, h, paint);
            canvas.drawCircle(x, dp(10), dp(5), paint);
        }

        private float[][] editableSets() {
            if (editorCurveType == 0) {
                return new float[][]{editorEdit.volOutPts,
                        editorEdit.volInPts};
            }
            if (editorCurveType == 1) {
                return new float[][]{editorEdit.eqPts};
            }
            return new float[][]{editorEdit.fxPts};
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float w = getWidth();
            float h = getHeight();
            float left = regionLeft(w);
            float right = regionRight(w);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    float[][] sets = editableSets();
                    float best = dp(34);
                    dragSet = -1;
                    dragPoint = -1;
                    for (int s = 0; s < sets.length; s++) {
                        for (int i = 0; i < sets[s].length; i++) {
                            float x = left + (right - left)
                                    * i / (sets[s].length - 1f);
                            float y = curveY(sets[s][i], h);
                            float dist = (float) Math.hypot(
                                    event.getX() - x, event.getY() - y);
                            if (dist < best) {
                                best = dist;
                                dragSet = s;
                                dragPoint = i;
                            }
                        }
                    }
                    if (dragSet >= 0 && getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return dragSet >= 0;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (dragSet < 0) {
                        return false;
                    }
                    float top = h * 0.08f;
                    float bottom = h * 0.92f;
                    float value = (bottom - event.getY())
                            / (bottom - top);
                    value = Math.max(0f, Math.min(1f, value));
                    editableSets()[dragSet][dragPoint] = value;
                    if (editorEdit.preset != 5) {
                        editorEdit.preset = 5;
                        refreshPresetChips();
                    }
                    invalidate();
                    updateEditorSummary();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragSet >= 0) {
                        haptic(this);
                    }
                    dragSet = -1;
                    dragPoint = -1;
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }
    }

    // ================================================================ Settings tab

    private LinearLayout glassCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(glassBg(20));
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setElevation(dp(2));
        return card;
    }

    private View settingsIconChip(int glyph) {
        FrameLayout chip = new FrameLayout(this);
        chip.setBackground(glassAccentBg(12));
        IconView icon = new IconView(glyph, C_ACCENT, false);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(24), dp(24),
                Gravity.CENTER);
        chip.addView(icon, params);
        chip.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        return chip;
    }

    private TextView settingsSectionLabel(String title) {
        TextView label = text(L10n.isArabic() ? title
                : title.toUpperCase(Locale.ROOT), 13, C_SECONDARY, true);
        label.setLetterSpacing(0.1f);
        label.setPadding(dp(20), dp(28), dp(20), dp(10));
        return label;
    }

    /** One settings row: icon chip, title/subtitle, optional value, chevron. */
    private View settingsRow(int glyph, String title, String subtitle,
                             String value, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(60));
        row.setPadding(0, dp(8), 0, dp(8));
        row.addView(settingsIconChip(glyph));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, dp(8), 0);
        texts.addView(singleLine(title, 17, C_TEXT, false));
        if (subtitle != null) {
            TextView sub = text(subtitle, 13, C_SECONDARY, false);
            sub.setPadding(0, dp(2), 0, 0);
            texts.addView(sub);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (value != null) {
            TextView valueText = singleLine(value, 15, C_SECONDARY, false);
            valueText.setPadding(0, 0, dp(4), 0);
            row.addView(valueText);
        }
        if (action != null) {
            IconView chevron = new IconView(L10n.isArabic() ? G_CHEVRON_L : G_CHEVRON_R, C_TERTIARY, false);
            hideFromA11y(chevron);
            row.addView(chevron, new LinearLayout.LayoutParams(dp(20), dp(20)));
            row.setOnClickListener(v -> {
                haptic(v);
                action.run();
            });
            labelA11y(row, L10n.tr(title)
                    + (subtitle == null ? "" : ", " + L10n.tr(subtitle))
                    + (value == null ? "" : ", " + L10n.tr(value)));
            hideFromA11y(texts);
        }
        return row;
    }

    private View settingsToggleRow(int glyph, String title, String subtitle,
                                   boolean initial, OnToggle listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(60));
        row.setPadding(0, dp(8), 0, dp(8));
        row.addView(settingsIconChip(glyph));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, dp(8), 0);
        texts.addView(singleLine(title, 17, C_TEXT, false));
        if (subtitle != null) {
            TextView sub = text(subtitle, 13, C_SECONDARY, false);
            sub.setPadding(0, dp(2), 0, 0);
            texts.addView(sub);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ToggleView toggle = new ToggleView(initial);
        toggle.setA11yLabel(L10n.tr(title));
        toggle.setOnToggle(listener);
        // v0.27.0: standard switch size (was 52x48: a giant white
        // circle with no readable state). The whole row toggles too,
        // so the touch target stays comfortable.
        row.addView(toggle, new LinearLayout.LayoutParams(dp(52), dp(32)));
        row.setOnClickListener(v -> toggle.performClick());
        hideFromA11y(texts);
        return row;
    }


    // ------------------------------------------------- wake-up alarm UI

    private String alarmBackLabel = "Settings";
    private TextView alarmTimeText;
    private TextView alarmNextText;

    private void openAlarm(String backLabel) {
        alarmBackLabel = backLabel;
        pushScreen(new Screen("alarm", this::buildAlarmScreen, false));
    }

    /** "Next alarm · Tomorrow 7:00 AM · in 6 hr 12 min" pieces. */
    private String alarmNextLabel() {
        long trigger = WakeAlarm.nextTriggerMs(this);
        if (trigger <= 0) {
            return "Alarm is off";
        }
        Calendar when = Calendar.getInstance();
        when.setTimeInMillis(trigger);
        Calendar today = Calendar.getInstance();
        boolean sameDay = when.get(Calendar.YEAR)
                        == today.get(Calendar.YEAR)
                && when.get(Calendar.DAY_OF_YEAR)
                        == today.get(Calendar.DAY_OF_YEAR);
        long diffMin = Math.max(1,
                (trigger - System.currentTimeMillis() + 59_999) / 60_000);
        String in = diffMin >= 60
                ? (diffMin / 60) + " hr " + (diffMin % 60) + " min"
                : diffMin + " min";
        return L10n.tr("Next alarm") + " · "
                + L10n.tr(sameDay ? "Today" : "Tomorrow") + " "
                + WakeAlarm.formatTime(when.get(Calendar.HOUR_OF_DAY),
                        when.get(Calendar.MINUTE))
                + " · " + L10n.tr("in") + " " + L10n.tr(in);
    }

    private void saveAlarmFromUi(boolean enabled, int hour, int minute,
                                 boolean repeat, int source,
                                 boolean fade, boolean vibrate) {
        WakeAlarm.save(this, enabled, hour, minute, repeat, source,
                fade, vibrate);
        if (alarmTimeText != null) {
            alarmTimeText.setText(WakeAlarm.formatTime(this));
        }
        if (alarmNextText != null) {
            alarmNextText.setText(alarmNextLabel());
        }
    }

    private View alarmStepper(String label, Runnable minus,
                              Runnable plus) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView minusBtn = text("−", 24, C_ACCENT, true);
        minusBtn.setGravity(Gravity.CENTER);
        minusBtn.setBackground(glassBg(16));
        minusBtn.setMinimumHeight(dp(48));
        minusBtn.setOnClickListener(v -> {
            haptic(v);
            minus.run();
        });
        column.addView(minusBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        TextView caption = text(label, 13, C_SECONDARY, true);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(0, dp(8), 0, dp(8));
        column.addView(caption);
        TextView plusBtn = text("+", 24, C_ACCENT, true);
        plusBtn.setGravity(Gravity.CENTER);
        plusBtn.setBackground(glassBg(16));
        plusBtn.setMinimumHeight(dp(48));
        plusBtn.setOnClickListener(v -> {
            haptic(v);
            plus.run();
        });
        column.addView(plusBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        return column;
    }

    private View buildAlarmScreen() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(44));
        content.addView(detailHeader("Wake-up alarm", alarmBackLabel));

        // Ringing right now: snooze / keep playing / stop.
        if (engine.alarmActive()) {
            LinearLayout ringing = glassCard();
            ringing.setBackground(glassAccentBg(20));
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(new IconView(G_ALARM, C_ACCENT, true),
                    new LinearLayout.LayoutParams(dp(28), dp(28)));
            TextView wake = text("Wake up", 20, C_TEXT, true);
            wake.setPadding(dp(10), 0, 0, 0);
            head.addView(wake);
            ringing.addView(head);
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setPadding(0, dp(14), 0, 0);
            String[] labels = {"Snooze 5 min", "Snooze 10 min",
                    "Keep playing"};
            for (int i = 0; i < labels.length; i++) {
                final int index = i;
                TextView button = text(labels[i], 14,
                        index == 2 ? C_ON_ACCENT : C_TEXT, true);
                button.setGravity(Gravity.CENTER);
                button.setBackground(index == 2
                        ? roundedBg(C_ACCENT, 14) : glassBg(14));
                button.setMinimumHeight(dp(48));
                button.setPadding(dp(6), dp(10), dp(6), dp(10));
                LinearLayout.LayoutParams bp =
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i > 0) {
                    bp.leftMargin = dp(10);
                }
                button.setOnClickListener(v -> {
                    haptic(v);
                    WakeAlarmReceiver.cancelAlarmNotification(this);
                    if (index == 2) {
                        engine.dismissWakeAlarm();
                    } else {
                        int minutes = index == 0 ? 5 : 10;
                        engine.stopWakeAlarm(true);
                        WakeAlarm.snooze(this, minutes);
                        toast("Snoozed for " + minutes + " minutes");
                    }
                    rebuildTopScreen();
                });
                actions.addView(button, bp);
            }
            ringing.addView(actions);
            TextView stop = text("Stop alarm", 15, C_ACCENT, true);
            stop.setGravity(Gravity.CENTER);
            stop.setPadding(0, dp(14), 0, dp(2));
            stop.setOnClickListener(v -> {
                haptic(v);
                WakeAlarmReceiver.cancelAlarmNotification(this);
                engine.stopWakeAlarm(true);
                WakeAlarm.schedule(this);
                rebuildTopScreen();
            });
            ringing.addView(stop);
            content.addView(ringing, cardParams());
        }

        // Hero: big time, next-alarm line, hour/minute steppers.
        LinearLayout hero = glassCard();
        hero.setBackground(glassAccentBg(20));
        LinearLayout heroHead = new LinearLayout(this);
        heroHead.setOrientation(LinearLayout.HORIZONTAL);
        heroHead.setGravity(Gravity.CENTER_VERTICAL);
        heroHead.addView(settingsIconChip(G_ALARM));
        LinearLayout heroTexts = new LinearLayout(this);
        heroTexts.setOrientation(LinearLayout.VERTICAL);
        heroTexts.setPadding(dp(12), 0, 0, 0);
        alarmTimeText = text(WakeAlarm.formatTime(this), 44, C_TEXT,
                true);
        heroTexts.addView(alarmTimeText);
        alarmNextText = text(alarmNextLabel(), 14, C_SECONDARY, false);
        alarmNextText.setPadding(0, dp(4), 0, 0);
        heroTexts.addView(alarmNextText);
        heroHead.addView(heroTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hero.addView(heroHead);
        LinearLayout steppers = new LinearLayout(this);
        steppers.setOrientation(LinearLayout.HORIZONTAL);
        steppers.setPadding(0, dp(16), 0, 0);
        steppers.addView(alarmStepper("Hour",
                () -> saveAlarmFromUi(WakeAlarm.enabled(this),
                        (WakeAlarm.hour(this) + 23) % 24,
                        WakeAlarm.minute(this),
                        WakeAlarm.repeatDaily(this),
                        WakeAlarm.source(this), WakeAlarm.fadeIn(this),
                        WakeAlarm.vibrate(this)),
                () -> saveAlarmFromUi(WakeAlarm.enabled(this),
                        (WakeAlarm.hour(this) + 1) % 24,
                        WakeAlarm.minute(this),
                        WakeAlarm.repeatDaily(this),
                        WakeAlarm.source(this), WakeAlarm.fadeIn(this),
                        WakeAlarm.vibrate(this))),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View stepGap = new View(this);
        steppers.addView(stepGap, new LinearLayout.LayoutParams(
                dp(12), 1));
        steppers.addView(alarmStepper("Minute",
                () -> saveAlarmFromUi(WakeAlarm.enabled(this),
                        WakeAlarm.hour(this),
                        (WakeAlarm.minute(this) + 55) % 60,
                        WakeAlarm.repeatDaily(this),
                        WakeAlarm.source(this), WakeAlarm.fadeIn(this),
                        WakeAlarm.vibrate(this)),
                () -> saveAlarmFromUi(WakeAlarm.enabled(this),
                        WakeAlarm.hour(this),
                        (WakeAlarm.minute(this) + 5) % 60,
                        WakeAlarm.repeatDaily(this),
                        WakeAlarm.source(this), WakeAlarm.fadeIn(this),
                        WakeAlarm.vibrate(this))),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hero.addView(steppers);
        TextView minuteHint = text(
                "Minutes move in 5-minute steps", 12, C_TERTIARY,
                false);
        minuteHint.setGravity(Gravity.CENTER);
        minuteHint.setPadding(0, dp(10), 0, 0);
        hero.addView(minuteHint);
        content.addView(hero, cardParams());

        // On/off + repeat + fade + vibrate.
        LinearLayout options = glassCard();
        options.addView(settingsToggleRow(G_ALARM, "Alarm on",
                "Wake up to your music", WakeAlarm.enabled(this),
                on -> {
                    saveAlarmFromUi(on, WakeAlarm.hour(this),
                            WakeAlarm.minute(this),
                            WakeAlarm.repeatDaily(this),
                            WakeAlarm.source(this),
                            WakeAlarm.fadeIn(this),
                            WakeAlarm.vibrate(this));
                    if (on) {
                        toast("Alarm set for "
                                + WakeAlarm.formatTime(this));
                    }
                }));
        options.addView(hairline(48));
        options.addView(settingsToggleRow(G_REFRESH, "Repeat daily",
                "Same time every day", WakeAlarm.repeatDaily(this),
                on -> saveAlarmFromUi(WakeAlarm.enabled(this),
                        WakeAlarm.hour(this), WakeAlarm.minute(this),
                        on, WakeAlarm.source(this),
                        WakeAlarm.fadeIn(this),
                        WakeAlarm.vibrate(this))));
        options.addView(hairline(48));
        options.addView(settingsToggleRow(G_WAVE, "Gentle fade-in",
                "Volume rises slowly over 45 seconds",
                WakeAlarm.fadeIn(this),
                on -> saveAlarmFromUi(WakeAlarm.enabled(this),
                        WakeAlarm.hour(this), WakeAlarm.minute(this),
                        WakeAlarm.repeatDaily(this),
                        WakeAlarm.source(this), on,
                        WakeAlarm.vibrate(this))));
        options.addView(hairline(48));
        options.addView(settingsToggleRow(G_HEART, "Vibrate",
                "Buzz with the music", WakeAlarm.vibrate(this),
                on -> saveAlarmFromUi(WakeAlarm.enabled(this),
                        WakeAlarm.hour(this), WakeAlarm.minute(this),
                        WakeAlarm.repeatDaily(this),
                        WakeAlarm.source(this),
                        WakeAlarm.fadeIn(this), on)));
        content.addView(options, cardParams());

        // What plays.
        content.addView(settingsSectionLabel("Wake up to"));
        LinearLayout sourceCard = glassCard();
        String[] sourceLabels = {"A song", "Favorites",
                "Your Daily Mix", "Most Played"};
        int[] sourceValues = {WakeAlarm.SOURCE_SONG,
                WakeAlarm.SOURCE_FAVORITES, WakeAlarm.SOURCE_DAILY,
                WakeAlarm.SOURCE_MOST};
        sourceCard.addView(chipRow(
                java.util.Arrays.asList(sourceLabels),
                sourceLabels[WakeAlarm.source(this)], label -> {
                    for (int i = 0; i < sourceLabels.length; i++) {
                        if (sourceLabels[i].equals(label)) {
                            saveAlarmFromUi(WakeAlarm.enabled(this),
                                    WakeAlarm.hour(this),
                                    WakeAlarm.minute(this),
                                    WakeAlarm.repeatDaily(this),
                                    sourceValues[i],
                                    WakeAlarm.fadeIn(this),
                                    WakeAlarm.vibrate(this));
                            rebuildTopScreen();
                            break;
                        }
                    }
                }));
        if (WakeAlarm.source(this) == WakeAlarm.SOURCE_SONG) {
            sourceCard.addView(hairline(0));
            String title = WakeAlarm.trackTitle(this);
            String artist = WakeAlarm.trackArtist(this);
            sourceCard.addView(settingsRow(G_NOTE,
                    title == null || title.isEmpty()
                            ? "Choose a song" : title,
                    artist == null || artist.isEmpty()
                            ? "Tap to pick from your library" : artist,
                    "Change", this::showAlarmSongPicker));
            PlayerEngine.Track current = engine.currentTrack();
            if (current != null) {
                TextView useCurrent = text("Use current song", 15,
                        C_ACCENT, true);
                useCurrent.setGravity(Gravity.CENTER);
                useCurrent.setPadding(0, dp(12), 0, dp(4));
                useCurrent.setOnClickListener(v -> {
                    haptic(v);
                    WakeAlarm.saveTrack(this, current);
                    toast("Wake-up song set");
                    rebuildTopScreen();
                });
                sourceCard.addView(useCurrent);
            }
        } else {
            TextView note = text(
                    "Plays from your library on this phone. "
                            + "Automix blends the songs that follow.",
                    13, C_SECONDARY, false);
            note.setLineSpacing(dp(3), 1f);
            note.setPadding(0, dp(12), 0, 0);
            sourceCard.addView(note);
        }
        content.addView(sourceCard, cardParams());

        // Test + honest note.
        TextView test = accentButton("Test alarm now");
        LinearLayout.LayoutParams testParams =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        testParams.leftMargin = dp(20);
        testParams.rightMargin = dp(20);
        test.setOnClickListener(v -> {
            haptic(v);
            Intent service = new Intent(this, PlaybackService.class);
            service.setAction(PlaybackService.ACTION_ALARM_FIRE);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(service);
                } else {
                    startService(service);
                }
            } catch (Throwable ignored) {
                engine.startWakeAlarm();
            }
            toast("Alarm test started");
            content.postDelayed(this::rebuildTopScreen, 1200);
        });
        content.addView(test, testParams);
        TextView note = text(
                "The alarm uses Android's alarm-clock scheduling, so "
                        + "it rings on time even with the screen off "
                        + "and after a restart. If the music volume is "
                        + "very low, RuvaMusic raises it for the alarm "
                        + "and puts it back after.",
                13, C_TERTIARY, false);
        note.setLineSpacing(dp(4), 1f);
        note.setPadding(dp(20), dp(16), dp(20), 0);
        content.addView(note);
        return scrollOf(content);
    }

    /** Searchable song picker for the wake-up song. */
    private void showAlarmSongPicker() {
        LinearLayout sheet = sheetContainer();
        TextView title = text("Choose a song", 20, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(12));
        sheet.addView(title);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        Runnable[] fill = new Runnable[1];
        final String[] query = {""};
        fill[0] = () -> {
            list.removeAllViews();
            int shown = 0;
            for (PlayerEngine.Track track : engine.tracks()) {
                if (!matches(track, query[0])) {
                    continue;
                }
                final PlayerEngine.Track picked = track;
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(56));
                row.setPadding(0, dp(6), 0, dp(6));
                row.addView(artView(track, 8),
                        new LinearLayout.LayoutParams(dp(44), dp(44)));
                LinearLayout texts = new LinearLayout(this);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setPadding(dp(12), 0, dp(8), 0);
                texts.addView(singleLine(track.title, 16, C_TEXT,
                        false));
                texts.addView(singleLine(track.artist, 13,
                        C_SECONDARY, false));
                row.addView(texts, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (track.id != null && track.id.equals(
                        WakeAlarm.trackId(this))) {
                    row.addView(new IconView(G_CHECK, C_ACCENT, true),
                            new LinearLayout.LayoutParams(dp(24),
                                    dp(24)));
                }
                row.setOnClickListener(v -> {
                    haptic(v);
                    WakeAlarm.saveTrack(this, picked);
                    dismissSheet();
                    toast("Wake-up song set");
                    rebuildTopScreen();
                });
                list.addView(row);
                if (++shown >= 80) {
                    break;
                }
            }
            if (shown == 0) {
                list.addView(emptyState(
                        "No songs match.\nTry another name."));
            }
        };
        sheet.addView(searchField("Search songs", new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                query[0] = s == null ? ""
                        : s.toString().trim().toLowerCase(Locale.ROOT);
                fill[0].run();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        }));
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(list);
        LinearLayout.LayoutParams scrollParams =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(420));
        scrollParams.topMargin = dp(8);
        sheet.addView(scroll, scrollParams);
        fill[0].run();
        showSheet(sheet);
    }

    /** Listen Now pill shown only while the alarm is on. */
    private View alarmBanner() {
        if (!WakeAlarm.enabled(this)
                && WakeAlarm.snoozeUntil(this)
                        <= System.currentTimeMillis()) {
            View spacer = new View(this);
            spacer.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0));
            return spacer;
        }
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(glassAccentBg(20));
        banner.setPadding(dp(16), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(20);
        params.rightMargin = dp(20);
        params.bottomMargin = dp(16);
        banner.setLayoutParams(params);
        banner.addView(new IconView(G_ALARM, C_ACCENT, true),
                new LinearLayout.LayoutParams(dp(26), dp(26)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, dp(6), 0);
        texts.addView(singleLine(L10n.tr("Wake-up alarm") + " · "
                + WakeAlarm.formatTime(this), 16, C_TEXT, true));
        TextView sub = singleLine(WakeAlarm.sourceLabel(this)
                + " · " + alarmNextLabel(), 13, C_SECONDARY, false);
        sub.setPadding(0, dp(3), 0, 0);
        texts.addView(sub);
        banner.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        banner.addView(new IconView(
                L10n.isArabic() ? G_CHEVRON_L : G_CHEVRON_R,
                C_TERTIARY, false),
                new LinearLayout.LayoutParams(dp(20), dp(20)));
        banner.setOnClickListener(v -> {
            haptic(v);
            openAlarm("Listen Now");
        });
        return banner;
    }

    private String sleepLabel() {
        int minutes = engine.sleepTimerMinutes();
        if (minutes == 0) {
            return "Off";
        }
        if (minutes == -1) {
            return "End of track";
        }
        return minutes + " min";
    }

    private void showSleepSheet() {
        LinearLayout sheet = sheetContainer();
        TextView title = text("Sleep Timer", 20, C_TEXT, true);
        title.setPadding(0, 0, 0, dp(8));
        sheet.addView(title);
        String[] labels = {"Off", "5 min", "10 min", "15 min", "30 min",
                "60 min", "End of track"};
        int[] values = {0, 5, 10, 15, 30, 60, -1};
        for (int i = 0; i < labels.length; i++) {
            final int value = values[i];
            boolean selected = engine.sleepTimerMinutes() == value;
            sheet.addView(sheetOption(selected ? G_CHECK : G_MOON, labels[i],
                    selected ? C_ACCENT : C_TEXT, () -> {
                        engine.setSleepTimer(value);
                        dismissSheet();
                        if (value > 0) {
                            toast("Music will stop in " + value + " minutes");
                        } else if (value == -1) {
                            toast("Music will stop at the end of this track");
                        }
                        rebuildTopScreen();
                    }));
            if (i < labels.length - 1) {
                sheet.addView(hairline(44));
            }
        }
        showSheet(sheet);
    }

    private View themeSwatch(int color) {
        View dot = new View(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(color);
        bg.setStroke(Math.max(1, dp(0.75f)),
                withAlpha(C_TEXT, 55));
        dot.setBackground(bg);
        return dot;
    }

    private View themeCard(int index) {
        ThemeDef theme = THEMES[index];
        boolean selected = index == themeIndex;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.setMinimumHeight(dp(92));
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{theme.surface2, theme.surface});
        bg.setCornerRadius(dp(16));
        bg.setStroke(Math.max(1, dp(selected ? 2f : 0.75f)),
                selected ? C_ACCENT : withAlpha(C_TEXT, 34));
        card.setBackground(bg);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        int[] colors = {theme.bg, theme.accent, theme.text};
        for (int color : colors) {
            LinearLayout.LayoutParams dotParams =
                    new LinearLayout.LayoutParams(dp(18), dp(18));
            dotParams.rightMargin = dp(6);
            top.addView(themeSwatch(color), dotParams);
        }
        View spacer = new View(this);
        top.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        if (selected) {
            IconView check = new IconView(G_CHECK, C_ACCENT, true);
            top.addView(check, new LinearLayout.LayoutParams(
                    dp(22), dp(22)));
        }
        card.addView(top);

        TextView name = singleLine(theme.name, 15, theme.text, true);
        name.setPadding(0, dp(12), 0, 0);
        card.addView(name);
        TextView kind = singleLine(theme.light ? "Light theme"
                : "Dark theme", 12, theme.secondary, false);
        kind.setPadding(0, dp(3), 0, 0);
        card.addView(kind);
        card.setOnClickListener(v -> {
            if (themeIndex != index) {
                haptic(v);
                themeIndex = index;
                applyAppearanceChange();
            }
        });
        return card;
    }

    private View fontRow(int index) {
        boolean selected = index == fontIndex;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(58));
        row.setPadding(dp(4), dp(8), dp(4), dp(8));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView name = singleLine(FONT_NAMES[index], 16,
                selected ? C_ACCENT : C_TEXT, selected);
        texts.addView(name);
        TextView preview = text("RuvaMusic · أغنية · 128 BPM", 14,
                C_SECONDARY, false);
        preview.setTypeface(appTypeface(index, false));
        preview.setPadding(0, dp(3), 0, 0);
        texts.addView(preview);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (selected) {
            IconView check = new IconView(G_CHECK, C_ACCENT, true);
            row.addView(check, new LinearLayout.LayoutParams(
                    dp(24), dp(24)));
        }
        row.setOnClickListener(v -> {
            if (fontIndex != index) {
                haptic(v);
                fontIndex = index;
                applyAppearanceChange();
            }
        });
        return row;
    }

    private View buildSettings() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(44));
        content.addView(largeHeader("Settings", null));

        // ---- Library
        content.addView(settingsSectionLabel("Library"));
        LinearLayout libraryCard = glassCard();
        libraryCard.addView(settingsRow(G_REFRESH, "Rescan library",
                "Find songs added to this phone", null, () -> {
                    engine.rescanLibrary();
                    toast("Scanning your music…");
                }));
        libraryCard.addView(hairline(48));
        libraryCard.addView(settingsToggleRow(G_WAVE, "Show short tracks",
                "Include ringtones and clips under 20 seconds",
                engine.showShortTracks(), on -> {
                    engine.setShowShortTracks(on);
                    engine.rescanLibrary();
                }));
        libraryCard.addView(hairline(48));
        boolean permitted = hasAudioPermission();
        libraryCard.addView(settingsRow(G_SHIELD, "Audio permission",
                permitted ? "RuvaMusic can see songs on this phone"
                        : "Needed to find songs on this phone",
                permitted ? "Granted" : "Not granted",
                permitted ? () -> toast("Audio access is already granted")
                        : this::requestAudioPermission));
        content.addView(libraryCard, cardParams());

        // ---- Sound
        content.addView(settingsSectionLabel("Sound"));
        LinearLayout soundCard = glassCard();
        soundCard.addView(settingsRow(G_SLIDERS, "Audio Effects",
                "Equalizer, bass, reverb, speed & pitch", null, this::openEffects));
        content.addView(soundCard, cardParams());

        // ---- Mix
        content.addView(settingsSectionLabel("Mix"));
        LinearLayout mixCard = glassCard();
        String mixValue = engine.automixEnabled()
                ? engine.analyzedCount() + "/" + engine.tracks().size()
                        + " analyzed"
                : "Off";
        mixCard.addView(settingsRow(G_MIX, "Automix",
                "DJ transitions · BPM & key analysis", mixValue,
                () -> switchTab(TAB_MIX)));
        content.addView(mixCard, cardParams());

        // ---- Appearance: 10 themes, fonts, size, glass
        content.addView(settingsSectionLabel("Appearance"));
        LinearLayout appearanceCard = glassCard();
        TextView themeTitle = text("Theme", 17, C_TEXT, true);
        appearanceCard.addView(themeTitle);
        TextView themeNote = text(
                "Ten complete themes. The transition editor stays black.",
                13, C_SECONDARY, false);
        themeNote.setPadding(0, dp(3), 0, dp(12));
        appearanceCard.addView(themeNote);
        for (int rowIndex = 0; rowIndex < THEMES.length; rowIndex += 2) {
            LinearLayout themeRow = new LinearLayout(this);
            themeRow.setOrientation(LinearLayout.HORIZONTAL);
            themeRow.addView(themeCard(rowIndex),
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            View themeGap = new View(this);
            themeRow.addView(themeGap,
                    new LinearLayout.LayoutParams(dp(12), 1));
            themeRow.addView(themeCard(rowIndex + 1),
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams themeRowParams =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            themeRowParams.bottomMargin = dp(12);
            appearanceCard.addView(themeRow, themeRowParams);
        }
        appearanceCard.addView(hairline(0));
        TextView fontTitle = text("Font", 17, C_TEXT, true);
        fontTitle.setPadding(0, dp(16), 0, dp(4));
        appearanceCard.addView(fontTitle);
        TextView fontNote = text(
                "System fonts with live preview. Arabic stays readable.",
                13, C_SECONDARY, false);
        fontNote.setPadding(0, 0, 0, dp(8));
        appearanceCard.addView(fontNote);
        for (int i = 0; i < FONT_NAMES.length; i++) {
            appearanceCard.addView(fontRow(i));
            if (i < FONT_NAMES.length - 1) {
                appearanceCard.addView(hairline(4));
            }
        }
        TextView sizeTitle = text("Font size", 17, C_TEXT, true);
        sizeTitle.setPadding(0, dp(16), 0, dp(10));
        appearanceCard.addView(sizeTitle);
        appearanceCard.addView(segmentedControl(
                new String[]{"Small", "Medium", "Large"}, fontSizeIndex,
                index -> {
                    if (fontSizeIndex != index) {
                        fontSizeIndex = index;
                        applyAppearanceChange();
                    }
                }));
        appearanceCard.addView(hairline(0));
        LinearLayout glassRow = new LinearLayout(this);
        glassRow.setOrientation(LinearLayout.HORIZONTAL);
        glassRow.setGravity(Gravity.CENTER_VERTICAL);
        glassRow.addView(settingsIconChip(G_LAYERS));
        LinearLayout glassSlider = sliderBlock("Glass transparency", 60,
                Math.round((engine.glassAlpha() - 0.35f) * 100f),
                p -> (p + 35) + "%",
                p -> {
                    engine.setGlassAlpha(0.35f + p / 100f);
                    refreshChromeGlass();
                },
                this::rebuildTopScreen);
        glassSlider.setPadding(dp(12), dp(12), 0, 0);
        glassRow.addView(glassSlider, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        appearanceCard.addView(glassRow);
        content.addView(appearanceCard, cardParams());

        // ---- General
        content.addView(settingsSectionLabel("General"));
        LinearLayout generalCard = glassCard();
        generalCard.addView(settingsRow(G_INFO, "Display name",
                "Shown in your greeting",
                userName().isEmpty() ? "—" : userName(),
                this::showNameSheet));
        generalCard.addView(hairline(48));
        generalCard.addView(settingsRow(G_LAYERS, "Language",
                "العربية / English",
                L10n.mode() == L10n.MODE_ARABIC ? "العربية"
                        : L10n.mode() == L10n.MODE_ENGLISH ? "English"
                        : "System",
                this::showLanguageSheet));
        generalCard.addView(hairline(48));
        generalCard.addView(settingsRow(G_MOON, "Sleep Timer",
                "Stop playback automatically", sleepLabel(), this::showSleepSheet));
        generalCard.addView(hairline(48));
        generalCard.addView(settingsRow(G_ALARM, "Wake-up alarm",
                "Wake up to your music",
                WakeAlarm.enabled(this) ? WakeAlarm.formatTime(this)
                        : "Off",
                () -> openAlarm("Settings")));
        generalCard.addView(hairline(48));
        generalCard.addView(settingsRow(G_GRID, "Home screen widget",
                "Controls and Made for You mixes on Home", "Add",
                this::requestAddWidget));
        generalCard.addView(hairline(48));
        generalCard.addView(settingsRow(G_CAR, "Android Auto & Wear",
                "Your library on the car screen and watch", "Ready",
                () -> {
                    LinearLayout sheet = sheetContainer();
                    TextView title = text("Android Auto & Wear", 20,
                            C_TEXT, true);
                    sheet.addView(title);
                    TextView body = text("Connect your phone to the car "
                            + "(USB or wireless) and open Android Auto: "
                            + "RuvaMusic appears with Your Daily Mix, "
                            + "Favorites, Pinned, playlists and all your "
                            + "songs. Pick a song and it plays through the "
                            + "same Automix engine. Ask Google to play a "
                            + "song in RuvaMusic, or tap the heart on the "
                            + "car screen to favorite it. On a Wear OS "
                            + "watch, RuvaMusic shows up in the media "
                            + "controls while it plays.",
                            15, C_SECONDARY, false);
                    body.setLineSpacing(dp(3), 1f);
                    body.setPadding(0, dp(8), 0, dp(8));
                    sheet.addView(body);
                    showSheet(sheet);
                }));
        generalCard.addView(hairline(48));
        generalCard.addView(settingsRow(G_TRASH, "Clear artwork cache",
                "Covers reload as you browse", null, () -> {
                    engine.clearArtworkCache();
                    notifyLiveAdapters();
                    updateMiniPlayer();
                    updateNowPlaying();
                    toast("Artwork cache cleared");
                }));
        generalCard.addView(hairline(48));
        generalCard.addView(settingsRow(G_WAVE, "Diagnostics",
                "Last playback events (for bug reports)", null, () -> {
                    LinearLayout sheet = sheetContainer();
                    TextView title = text("Playback diagnostics", 20, C_TEXT, true);
                    sheet.addView(title);
                    TextView hint = text("If a song stops by itself, "
                            + "screenshot this and send it.", 13, C_SECONDARY, false);
                    hint.setPadding(0, dp(4), 0, dp(8));
                    sheet.addView(hint);
                    ScrollView scroll = new ScrollView(this);
                    TextView log = text(DiagLog.snapshot(), 12, C_TEXT, false);
                    log.setTypeface(android.graphics.Typeface.MONOSPACE);
                    log.setTextIsSelectable(true);
                    log.setLineSpacing(dp(2), 1f);
                    scroll.addView(log);
                    sheet.addView(scroll, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(420)));
                    showSheet(sheet);
                }));
        generalCard.addView(hairline(48));
        generalCard.addView(settingsRow(G_INFO, "About",
                "Rust core music player", "RuvaMusic v0.28.2", () -> {
                    LinearLayout sheet = sheetContainer();
                    TextView title = text("RuvaMusic v0.28.2", 20, C_TEXT, true);
                    sheet.addView(title);
                    TextView byLine = text("by Belal", 14, C_ACCENT, true);
                    byLine.setPadding(0, dp(4), 0, 0);
                    sheet.addView(byLine);
                    TextView body = text("A music player with glass surfaces "
                            + "and Automix DJ transitions. BPM, key and "
                            + "transition planning run in a Rust core, "
                            + "analyzed on this phone; your music never "
                            + "leaves the device.", 15, C_SECONDARY, false);
                    body.setLineSpacing(dp(3), 1f);
                    body.setPadding(0, dp(8), 0, dp(8));
                    sheet.addView(body);
                    showSheet(sheet);
                }));
        content.addView(generalCard, cardParams());

        return scrollOf(content);
    }

    // ================================================================ Now Playing

    private LinearLayout npRoot;
    private SquareImageView npArt;
    private TextView npTitle;
    private TextView npArtist;
    private TextView npAlbum;
    private TextView npAnalysis;
    private ProgressView npProgress;
    private TextView npElapsed;
    private TextView npRemaining;
    private IconView npPlayIcon;
    private IconView npHeart;
    private IconView npShuffle;
    private IconView npRepeat;
    private LinearLayout npMixChip;
    private IconView npMixIcon;
    private TextView npMixText;
    private LinearLayout npLyricsCard;
    private ScrollView npLyricsScroll;
    private LinearLayout npLyricsLines;
    private TextView npLyricsSource;
    private TextView npLyricsImport;
    private TextView npLyricsGet;
    private boolean lyricsFetching;
    private String lyricsFetchMessage;
    private IconView npLyricsToggle;
    private LyricsStore.Lyrics currentLyrics;
    private String currentLyricsTrackId;
    private boolean lyricsLoading;
    private boolean lyricsExpanded;
    private int activeLyricIndex = -2;
    private final List<TextView> lyricLineViews = new ArrayList<>();

    private void openNowPlaying() {
        if (npRoot == null) {
            buildNowPlaying();
        }
        updateNowPlaying();
        showOverlay(nowPlayingHost);
        updateProgressViews();
    }

    private void buildNowPlaying() {
        npRoot = new LinearLayout(this);
        npRoot.setOrientation(LinearLayout.VERTICAL);
        npRoot.setPadding(dp(22), dp(14), dp(22), dp(16));

        // Grabber + close; dragging this area (or the artwork) down closes.
        FrameLayout topBar = new FrameLayout(this);
        View grabber = new View(this);
        grabber.setBackground(roundedBg(withAlpha(C_TERTIARY, 150), 3));
        FrameLayout.LayoutParams grabberParams = new FrameLayout.LayoutParams(
                dp(40), dp(5), Gravity.CENTER);
        topBar.addView(grabber, grabberParams);
        IconView close = new IconView(G_CHEVRON_D, C_SECONDARY, false);
        close.setPadding(dp(10), dp(10), dp(10), dp(10));
        close.setContentDescription(L10n.tr("Close player"));
        close.setOnClickListener(v -> hideOverlay(nowPlayingHost));
        FrameLayout.LayoutParams closeParams = new FrameLayout.LayoutParams(
                dp(48), dp(48), Gravity.START | Gravity.CENTER_VERTICAL);
        closeParams.leftMargin = -dp(10);
        topBar.addView(close, closeParams);
        TextView label = text("NOW PLAYING", 12, C_SECONDARY, true);
        label.setLetterSpacing(0.22f);
        FrameLayout.LayoutParams labelParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        topBar.addView(label, labelParams);
        npRoot.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        // Artwork lives in a weighted frame: it takes the space the
        // lyrics card and controls leave, staying square and centered
        // on tall and short screens alike (v0.8.0 style pass).
        FrameLayout artFrame = new FrameLayout(this);
        npArt = new SquareImageView();
        npArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        roundCorners(npArt, 28);
        npArt.setElevation(dp(24));
        artFrame.addView(npArt, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        LinearLayout.LayoutParams artFrameParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        artFrameParams.topMargin = dp(8);
        artFrameParams.bottomMargin = dp(18);
        npRoot.addView(artFrame, artFrameParams);

        npTitle = singleLine("", 26, C_TEXT, true);
        npTitle.setGravity(Gravity.CENTER);
        npRoot.addView(npTitle, matchWidthWrap());
        npArtist = singleLine("", 17, C_SECONDARY, false);
        npArtist.setGravity(Gravity.CENTER);
        npArtist.setPadding(0, dp(5), 0, 0);
        npRoot.addView(npArtist, matchWidthWrap());
        npAlbum = singleLine("", 13, C_TERTIARY, false);
        npAlbum.setGravity(Gravity.CENTER);
        npAlbum.setPadding(0, dp(3), 0, 0);
        npRoot.addView(npAlbum, matchWidthWrap());
        npAnalysis = singleLine("", 13, C_SECONDARY, false);
        npAnalysis.setGravity(Gravity.CENTER);
        npAnalysis.setPadding(0, dp(3), 0, 0);
        npRoot.addView(npAnalysis, matchWidthWrap());

        // Synced local lyrics card, right under the track info.
        npLyricsCard = buildLyricsCard();
        LinearLayout.LayoutParams lyricsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lyricsParams.topMargin = dp(14);
        npRoot.addView(npLyricsCard, lyricsParams);

        npProgress = new ProgressView();
        npProgress.setFillColor(C_ACCENT);
        npProgress.setOnSeek(fraction -> {
            long duration = engine.durationMs();
            if (duration > 0) {
                engine.seekTo((long) (fraction * duration));
            }
        });
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(30));
        progressParams.topMargin = dp(12);
        npRoot.addView(npProgress, progressParams);

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        npElapsed = text("0:00", 13, C_SECONDARY, false);
        times.addView(npElapsed, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        npRemaining = text("-0:00", 13, C_SECONDARY, false);
        times.addView(npRemaining);
        npRoot.addView(times);

        // Transport.
        LinearLayout transport = new LinearLayout(this);
        transport.setOrientation(LinearLayout.HORIZONTAL);
        transport.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams transportParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        transportParams.topMargin = dp(8);
        IconView prev = new IconView(G_PREV, C_TEXT, true);
        prev.setBackground(glassBg(32));
        prev.setPadding(dp(17), dp(17), dp(17), dp(17));
        prev.setContentDescription(L10n.tr("Previous"));
        prev.setOnClickListener(v -> {
            haptic(v);
            engine.previous();
        });
        transport.addView(prev, new LinearLayout.LayoutParams(dp(64), dp(64)));
        npPlayIcon = new IconView(G_PLAY, C_ON_ACCENT, true);
        npPlayIcon.setBackground(circleBg(C_ACCENT));
        npPlayIcon.setElevation(dp(12));
        npPlayIcon.setPadding(dp(21), dp(21), dp(21), dp(21));
        npPlayIcon.setContentDescription(L10n.tr("Play"));
        npPlayIcon.setOnClickListener(v -> {
            haptic(v);
            engine.toggle();
        });
        LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(dp(84), dp(84));
        playParams.leftMargin = dp(18);
        playParams.rightMargin = dp(18);
        transport.addView(npPlayIcon, playParams);
        IconView next = new IconView(G_NEXT, C_TEXT, true);
        next.setBackground(glassBg(32));
        next.setPadding(dp(17), dp(17), dp(17), dp(17));
        next.setContentDescription(L10n.tr("Next"));
        next.setOnClickListener(v -> {
            haptic(v);
            engine.next(false);
        });
        transport.addView(next, new LinearLayout.LayoutParams(dp(64), dp(64)));
        npRoot.addView(transport, transportParams);

        // Secondary actions.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER);
        actions.setBackground(glassBg(28));
        actions.setPadding(dp(8), dp(4), dp(8), dp(4));
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsParams.gravity = Gravity.CENTER_HORIZONTAL;
        actionsParams.topMargin = dp(14);

        npHeart = new IconView(G_HEART, C_SECONDARY, false);
        npHeart.setPadding(dp(11), dp(11), dp(11), dp(11));
        npHeart.setContentDescription(L10n.tr("Add to Favorites"));
        npHeart.setOnClickListener(v -> {
            PlayerEngine.Track track = engine.currentTrack();
            if (track != null) {
                haptic(v);
                engine.toggleFavorite(track);
                updateNowPlaying();
                notifyLiveAdapters();
            }
        });
        actions.addView(npHeart, npActionParams());

        npShuffle = new IconView(G_SHUFFLE, C_SECONDARY, false);
        npShuffle.setPadding(dp(11), dp(11), dp(11), dp(11));
        npShuffle.setContentDescription(L10n.tr("Shuffle"));
        npShuffle.setOnClickListener(v -> {
            haptic(v);
            RustCore.toggleShuffle();
            engine.onShuffleToggled();
            updateNowPlaying();
        });
        actions.addView(npShuffle, npActionParams());

        npRepeat = new IconView(G_REPEAT, C_SECONDARY, false);
        npRepeat.setPadding(dp(11), dp(11), dp(11), dp(11));
        npRepeat.setContentDescription(L10n.tr("Repeat"));
        npRepeat.setOnClickListener(v -> {
            haptic(v);
            RustCore.cycleRepeat();
            updateNowPlaying();
        });
        actions.addView(npRepeat, npActionParams());

        IconView queue = new IconView(G_QUEUE, C_SECONDARY, false);
        queue.setPadding(dp(11), dp(11), dp(11), dp(11));
        queue.setContentDescription(L10n.tr("Up Next"));
        queue.setOnClickListener(v -> {
            haptic(v);
            buildQueue();
            showOverlay(queueHost);
        });
        actions.addView(queue, npActionParams());

        npLyricsToggle = new IconView(G_MIC, C_SECONDARY, false);
        npLyricsToggle.setPadding(dp(11), dp(11), dp(11), dp(11));
        npLyricsToggle.setContentDescription(L10n.tr("Lyrics"));
        npLyricsToggle.setOnClickListener(v -> {
            haptic(v);
            boolean show = npLyricsCard.getVisibility() != View.VISIBLE;
            npLyricsCard.setVisibility(show ? View.VISIBLE : View.GONE);
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(PREF_LYRICS_SHOW, show).apply();
            updateLyricsToggle();
            if (show) {
                refreshLyricsForCurrent();
            }
        });
        actions.addView(npLyricsToggle, npActionParams());

        IconView effects = new IconView(G_SLIDERS, C_SECONDARY, false);
        effects.setPadding(dp(11), dp(11), dp(11), dp(11));
        effects.setContentDescription(L10n.tr("Audio effects"));
        effects.setOnClickListener(v -> {
            haptic(v);
            openEffects();
        });
        actions.addView(effects, npActionParams());
        npRoot.addView(actions, actionsParams);

        // Automix status chip; tapping opens the Mix tab.
        npMixChip = new LinearLayout(this);
        npMixChip.setOrientation(LinearLayout.HORIZONTAL);
        npMixChip.setGravity(Gravity.CENTER);
        npMixChip.setBackground(glassBg(16));
        npMixChip.setPadding(dp(18), dp(10), dp(18), dp(10));
        npMixChip.setMinimumHeight(dp(48));
        npMixIcon = new IconView(G_MIX, C_SECONDARY, false);
        npMixChip.addView(npMixIcon, new LinearLayout.LayoutParams(dp(24), dp(24)));
        npMixText = text("Automix off", 13, C_SECONDARY, true);
        npMixText.setPadding(dp(8), 0, 0, 0);
        npMixChip.addView(npMixText);
        npMixChip.setOnClickListener(v -> {
            haptic(v);
            hideOverlay(nowPlayingHost);
            switchTab(TAB_MIX);
        });
        LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipParams.gravity = Gravity.CENTER_HORIZONTAL;
        chipParams.topMargin = dp(12);
        npRoot.addView(npMixChip, chipParams);

        // Swipe down on the top bar or artwork to dismiss.
        View.OnTouchListener swipeDown = new View.OnTouchListener() {
            private float startY;
            private boolean dragging;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startY = event.getRawY();
                        dragging = true;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (dragging) {
                            float dy = Math.max(0, event.getRawY() - startY);
                            nowPlayingHost.setTranslationY(dy);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        dragging = false;
                        if (nowPlayingHost.getTranslationY() > dp(130)) {
                            hideOverlay(nowPlayingHost);
                        } else {
                            nowPlayingHost.animate().translationY(0)
                                    .setDuration(200).start();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        };
        topBar.setOnTouchListener(swipeDown);
        npArt.setOnTouchListener(swipeDown);

        nowPlayingHost.addView(npRoot, matchParent());
    }

    private LinearLayout.LayoutParams npActionParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(48), dp(48));
        params.leftMargin = dp(3);
        params.rightMargin = dp(3);
        return params;
    }

    private LinearLayout.LayoutParams matchWidthWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void updateNowPlaying() {
        if (npRoot == null) {
            return;
        }
        PlayerEngine.Track track = engine.currentTrack();
        if (track == null) {
            return;
        }
        bindArt(npArt, track, this::updateNowPlayingBackdrop);
        npTitle.setText(track.title);
        npArtist.setText(track.album == null || track.album.isEmpty()
                ? track.artist : track.artist + " · " + track.album);
        npAlbum.setVisibility(View.GONE);
        AnalysisStore.Analysis analysis = engine.analysisFor(track);
        if (analysis != null) {
            String[] notes = {"C", "C#", "D", "D#", "E", "F",
                    "F#", "G", "G#", "A", "A#", "B"};
            String key = analysis.tonic >= 0 && analysis.tonic < 12
                    ? notes[analysis.tonic]
                            + (analysis.mode == 1 ? " major" : " minor")
                    : "";
            npAnalysis.setText(L10n.tr(analysis.bpmLabel() + " · "
                    + analysis.camelotLabel()
                    + (key.isEmpty() ? "" : " · " + key)));
            npAnalysis.setTextColor(C_SECONDARY);
        } else {
            npAnalysis.setText(L10n.tr(engine.analysisState(track) == 1
                    ? "Analyzing BPM & key…"
                    : "BPM & key not analyzed yet · open Mix"));
            npAnalysis.setTextColor(C_TERTIARY);
        }
        npPlayIcon.setKind(engine.isPlaying() ? G_PAUSE : G_PLAY);
        npPlayIcon.setContentDescription(
                L10n.tr(engine.isPlaying() ? "Pause" : "Play"));
        boolean favorite = engine.isFavorite(track);
        npHeart.setFilled(favorite);
        npHeart.setColor(favorite ? C_ACCENT : C_SECONDARY);
        npHeart.setContentDescription(L10n.tr(favorite
                ? "Remove from Favorites" : "Add to Favorites"));
        boolean shuffle = RustCore.shuffleOn();
        npShuffle.setColor(shuffle ? C_ACCENT : C_SECONDARY);
        npShuffle.setDot(shuffle);
        npShuffle.setContentDescription(
                L10n.tr(shuffle ? "Shuffle on" : "Shuffle off"));
        int repeat = RustCore.repeatMode();
        npRepeat.setKind(repeat == 2 ? G_REPEAT_ONE : G_REPEAT);
        npRepeat.setColor(repeat > 0 ? C_ACCENT : C_SECONDARY);
        npRepeat.setDot(repeat > 0);
        npRepeat.setContentDescription(L10n.tr(repeat == 2
                ? "Repeat one" : repeat == 1 ? "Repeat" : "Repeat off"));

        updateNowPlayingBackdrop();
        updateNpMixChip();
        updateLyricsToggle();
        refreshLyricsForCurrent();

        // Artwork breathes with playback, like the real thing.
        float scale = engine.isPlaying() ? 1f : 0.93f;
        npArt.animate().scaleX(scale).scaleY(scale).setDuration(380).start();
        updateProgressViews();
    }

    // ================================================================ lyrics

    /**
     * Synced-lyrics card for Now Playing (v0.8.0): glass surface in
     * the active theme, header with source + import, a scrolling
     * line list whose active line is highlighted and auto-centered.
     * Tapping the header expands the card (artwork shrinks to fit);
     * tapping a synced line seeks to it. Sources: imported .lrc,
     * "Get lyrics" online fetch (cached), sidecar .lrc, embedded
     * tags, or demo lyrics.
     */
    private LinearLayout buildLyricsCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(glassBg(20));
        card.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        IconView mic = new IconView(G_MIC, C_ACCENT, false);
        mic.setPadding(dp(4), dp(4), dp(4), dp(4));
        header.addView(mic, new LinearLayout.LayoutParams(dp(28), dp(28)));
        TextView title = text("Lyrics", 15, C_TEXT, true);
        title.setPadding(dp(6), 0, 0, 0);
        header.addView(title);
        npLyricsSource = singleLine("", 12, C_TERTIARY, false);
        npLyricsSource.setPadding(dp(8), 0, dp(8), 0);
        header.addView(npLyricsSource, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        npLyricsGet = text("Get lyrics", 13, C_ACCENT, true);
        npLyricsGet.setGravity(Gravity.CENTER);
        npLyricsGet.setBackground(glassAccentBg(14));
        npLyricsGet.setPadding(dp(10), dp(7), dp(10), dp(7));
        npLyricsGet.setMinimumHeight(dp(36));
        npLyricsGet.setOnClickListener(v -> {
            haptic(v);
            getLyricsOnline();
        });
        LinearLayout.LayoutParams getParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        getParams.setMarginEnd(dp(6));
        header.addView(npLyricsGet, getParams);
        npLyricsImport = text("Add .lrc", 13, C_ACCENT, true);
        npLyricsImport.setGravity(Gravity.CENTER);
        npLyricsImport.setBackground(glassAccentBg(14));
        npLyricsImport.setPadding(dp(10), dp(7), dp(10), dp(7));
        npLyricsImport.setMinimumHeight(dp(36));
        npLyricsImport.setOnClickListener(v -> {
            haptic(v);
            pickLyricsFile();
        });
        header.addView(npLyricsImport);
        header.setOnClickListener(v -> {
            haptic(v);
            lyricsExpanded = !lyricsExpanded;
            LinearLayout.LayoutParams scrollParams =
                    (LinearLayout.LayoutParams) npLyricsScroll.getLayoutParams();
            scrollParams.height = dp(lyricsExpanded ? 208 : 104);
            npLyricsScroll.setLayoutParams(scrollParams);
            activeLyricIndex = -2; // re-center on the active line
            updateLyricsActive();
        });
        card.addView(header, matchWidthWrap());

        npLyricsLines = new LinearLayout(this);
        npLyricsLines.setOrientation(LinearLayout.VERTICAL);
        npLyricsLines.setPadding(0, dp(8), 0, dp(4));
        npLyricsScroll = new ScrollView(this);
        npLyricsScroll.setVerticalScrollBarEnabled(false);
        npLyricsScroll.addView(npLyricsLines, matchWidthWrap());
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(104));
        card.addView(npLyricsScroll, scrollParams);

        boolean show = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean(PREF_LYRICS_SHOW, true);
        card.setVisibility(show ? View.VISIBLE : View.GONE);
        return card;
    }

    private void updateLyricsToggle() {
        if (npLyricsToggle == null || npLyricsCard == null) {
            return;
        }
        boolean show = npLyricsCard.getVisibility() == View.VISIBLE;
        npLyricsToggle.setColor(show ? C_ACCENT : C_SECONDARY);
        npLyricsToggle.setDot(show);
    }

    /** Load (async, cached) and render lyrics for the current track. */
    private void refreshLyricsForCurrent() {
        if (npLyricsCard == null || lyricsStore == null) {
            return;
        }
        PlayerEngine.Track track = engine.currentTrack();
        if (track == null || track.id == null) {
            return;
        }
        if (track.id.equals(currentLyricsTrackId)
                && (currentLyrics != null || lyricsLoading)) {
            updateLyricsActive();
            return;
        }
        currentLyricsTrackId = track.id;
        currentLyrics = null;
        lyricsLoading = true;
        lyricsFetchMessage = null;
        activeLyricIndex = -2;
        renderLyricsLoading();
        final String trackId = track.id;
        lyricsStore.load(track, (id, lyrics) -> runOnUiThread(() -> {
            if (!trackId.equals(currentLyricsTrackId)) {
                return; // user already moved to another track
            }
            lyricsLoading = false;
            currentLyrics = lyrics;
            renderLyrics(lyrics);
            updateLyricsActive();
        }));
    }

    private void renderLyricsLoading() {
        if (npLyricsLines == null) {
            return;
        }
        npLyricsSource.setText(L10n.tr("Loading…"));
        npLyricsImport.setText(L10n.tr("Add .lrc"));
        updateGetLyricsButton();
        npLyricsLines.removeAllViews();
        lyricLineViews.clear();
        TextView loading = text("Loading lyrics…", 14, C_TERTIARY, false);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(0, dp(18), 0, dp(18));
        npLyricsLines.addView(loading, matchWidthWrap());
    }

    private void renderLyrics(LyricsStore.Lyrics lyrics) {
        if (npLyricsLines == null) {
            return;
        }
        npLyricsLines.removeAllViews();
        lyricLineViews.clear();
        activeLyricIndex = -2;
        npLyricsScroll.scrollTo(0, 0);
        if (lyrics == null || lyrics.isEmpty()) {
            npLyricsSource.setText(L10n.tr("No lyrics yet"));
            npLyricsImport.setText(L10n.tr("Add .lrc"));
            updateGetLyricsButton();
            TextView emptyTitle = text("No lyrics yet", 16, C_TEXT, true);
            emptyTitle.setGravity(Gravity.CENTER);
            emptyTitle.setPadding(0, dp(10), 0, 0);
            npLyricsLines.addView(emptyTitle, matchWidthWrap());
            TextView emptyBody = text(
                    "Tap Get lyrics to fetch them online, or import "
                            + "a .lrc file and the words will light up "
                            + "in time with the music.",
                    13, C_SECONDARY, false);
            emptyBody.setGravity(Gravity.CENTER);
            emptyBody.setLineSpacing(dp(3), 1.05f);
            emptyBody.setPadding(dp(8), dp(6), dp(8), dp(10));
            npLyricsLines.addView(emptyBody, matchWidthWrap());
            if (lyricsFetchMessage != null) {
                TextView status = text(lyricsFetchMessage, 13, C_ACCENT,
                        true);
                status.setGravity(Gravity.CENTER);
                status.setBackground(glassAccentBg(14));
                status.setPadding(dp(12), dp(8), dp(12), dp(8));
                LinearLayout.LayoutParams statusParams =
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                statusParams.gravity = Gravity.CENTER_HORIZONTAL;
                statusParams.bottomMargin = dp(10);
                npLyricsLines.addView(status, statusParams);
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            TextView getButton = accentButton(
                    lyricsFetching ? "Searching…" : "Get lyrics");
            getButton.setOnClickListener(v -> {
                haptic(v);
                getLyricsOnline();
            });
            row.addView(getButton, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            View gap = new View(this);
            row.addView(gap, new LinearLayout.LayoutParams(dp(10), 1));
            TextView importButton = text("Import .lrc file", 15,
                    C_ACCENT, true);
            importButton.setGravity(Gravity.CENTER);
            importButton.setBackground(glassAccentBg(16));
            importButton.setMinimumHeight(dp(52));
            importButton.setPadding(dp(18), dp(13), dp(18), dp(13));
            importButton.setOnClickListener(v -> {
                haptic(v);
                pickLyricsFile();
            });
            row.addView(importButton, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            npLyricsLines.addView(row, matchWidthWrap());
            TextView webSearch = text("Search lyrics on web", 13, C_TERTIARY,
                    true);
            webSearch.setGravity(Gravity.CENTER);
            webSearch.setPadding(dp(12), dp(12), dp(12), dp(4));
            webSearch.setOnClickListener(v -> {
                haptic(v);
                openLyricsWebSearch();
            });
            npLyricsLines.addView(webSearch, matchWidthWrap());
            return;
        }
        npLyricsSource.setText(L10n.tr(lyricsSourceLabel(lyrics)));
        npLyricsImport.setText(L10n.tr(
                lyrics.source == LyricsStore.SOURCE_IMPORTED
                        ? "Replace" : "Add .lrc"));
        updateGetLyricsButton();
        for (LyricsStore.Line line : lyrics.lines) {
            TextView view = text("", 15, C_SECONDARY, false);
            // Raw lyric text: never routed through UI translation.
            view.setText(line.text.isEmpty() ? "• • •" : line.text);
            view.setPadding(dp(12), dp(7), dp(12), dp(7));
            view.setLineSpacing(dp(2), 1.05f);
            if (lyrics.synced && line.timeMs >= 0) {
                final long seekMs = line.timeMs;
                view.setOnClickListener(v -> {
                    haptic(v);
                    engine.seekTo(seekMs);
                    activeLyricIndex = -2;
                    updateLyricsActive();
                });
            }
            lyricLineViews.add(view);
            npLyricsLines.addView(view, matchWidthWrap());
        }
    }

    private String lyricsSourceLabel(LyricsStore.Lyrics lyrics) {
        String source;
        switch (lyrics.source) {
            case LyricsStore.SOURCE_IMPORTED:
                source = "Imported .lrc";
                break;
            case LyricsStore.SOURCE_SIDECAR:
                source = "Sidecar .lrc";
                break;
            case LyricsStore.SOURCE_EMBEDDED:
                source = "From file tags";
                break;
            case LyricsStore.SOURCE_DEMO:
                source = "Demo lyrics";
                break;
            case LyricsStore.SOURCE_ONLINE:
                source = "From LRCLIB";
                break;
            default:
                source = "Lyrics";
                break;
        }
        return source + (lyrics.synced ? " · Synced" : " · Not synced");
    }

    /**
     * Highlight the line for the current position (Rust lookup) and
     * keep it centered in the card. Cheap: runs on the 400ms tick
     * and only touches views when the active line actually changes.
     */
    private void updateLyricsActive() {
        if (npLyricsCard == null
                || npLyricsCard.getVisibility() != View.VISIBLE
                || currentLyrics == null || !currentLyrics.synced
                || lyricLineViews.isEmpty()) {
            return;
        }
        int index = RustCore.nativeActiveLyric(
                currentLyrics.timesMs, engine.positionMs());
        if (index == activeLyricIndex) {
            return;
        }
        int previous = activeLyricIndex;
        activeLyricIndex = index;
        if (previous >= 0 && previous < lyricLineViews.size()) {
            styleLyricLine(lyricLineViews.get(previous), false);
        }
        if (index >= 0 && index < lyricLineViews.size()) {
            TextView active = lyricLineViews.get(index);
            styleLyricLine(active, true);
            active.animate().alpha(0.35f).setDuration(60)
                    .withEndAction(() -> active.animate().alpha(1f)
                            .setDuration(220).start())
                    .start();
            npLyricsScroll.post(() -> {
                int target = active.getTop()
                        - (npLyricsScroll.getHeight() - active.getHeight()) / 2;
                npLyricsScroll.smoothScrollTo(0, Math.max(0, target));
            });
        }
    }

    private void styleLyricLine(TextView view, boolean active) {
        view.setTextColor(active ? C_TEXT : C_SECONDARY);
        view.setTypeface(appTypeface(active));
        view.setTextSize(scaledTextSize(active ? 18f : 15f));
        view.setBackground(active ? glassAccentBg(14) : null);
    }


    private void updateGetLyricsButton() {
        if (npLyricsGet == null) {
            return;
        }
        npLyricsGet.setText(L10n.tr(
                lyricsFetching ? "Searching…" : "Get lyrics"));
        npLyricsGet.setAlpha(lyricsFetching ? 0.55f : 1f);
    }

    /**
     * "Get lyrics" (v0.10.0, Belal's request): fetch this song's
     * lyrics online by title/artist and save them on the track.
     * LRCLIB serves the text (synced when available). No lyrics
     * site is scraped; a plain web search link is offered as the
     * fallback instead. Playback keeps going.
     */
    private void getLyricsOnline() {
        if (lyricsFetching) {
            return;
        }
        PlayerEngine.Track track = engine.currentTrack();
        if (track == null || track.id == null) {
            toast("Play a song first, then add its lyrics");
            return;
        }
        lyricsFetching = true;
        lyricsFetchMessage = null;
        updateGetLyricsButton();
        if (npLyricsSource != null) {
            npLyricsSource.setText(L10n.tr("Searching lyrics…"));
        }
        if (currentLyrics == null || currentLyrics.isEmpty()) {
            renderLyrics(currentLyrics);
        }
        final String trackId = track.id;
        lyricsStore.fetchOnline(track, (status, lyrics) ->
                runOnUiThread(() -> {
                    lyricsFetching = false;
                    updateGetLyricsButton();
                    if (!trackId.equals(currentLyricsTrackId)) {
                        return; // user moved on; result is cached
                    }
                    switch (status) {
                        case LyricsStore.FETCH_FOUND:
                            lyricsFetchMessage = null;
                            currentLyrics = lyrics;
                            renderLyrics(lyrics);
                            updateLyricsActive();
                            toast("Lyrics found and saved");
                            break;
                        case LyricsStore.FETCH_INSTRUMENTAL:
                            lyricsFetchMessage =
                                    "This track looks instrumental.";
                            renderLyrics(currentLyrics);
                            toast("This track looks instrumental.");
                            break;
                        case LyricsStore.FETCH_NO_NETWORK:
                            lyricsFetchMessage = "No internet connection. "
                                    + "Check your connection and try again.";
                            renderLyrics(currentLyrics);
                            toast("No internet connection");
                            break;
                        case LyricsStore.FETCH_NOT_FOUND:
                            lyricsFetchMessage = "No lyrics found online. "
                                    + "Try a web search or import a .lrc.";
                            renderLyrics(currentLyrics);
                            toast("No lyrics found online");
                            break;
                        default:
                            lyricsFetchMessage =
                                    "Couldn't fetch lyrics right now. "
                                            + "Try again later.";
                            renderLyrics(currentLyrics);
                            toast("Couldn't fetch lyrics right now");
                            break;
                    }
                }));
    }

    /** Open a web search for this song's lyrics in the browser. */
    private void openLyricsWebSearch() {
        PlayerEngine.Track track = engine.currentTrack();
        if (track == null || track.title == null) {
            toast("Play a song first, then add its lyrics");
            return;
        }
        String query = ((track.artist == null ? "" : track.artist)
                + " " + track.title).trim();
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://duckduckgo.com/?q="
                            + Uri.encode(query + " lyrics"))));
        } catch (Exception ignored) {
            toast("Couldn't open the browser");
        }
    }

    /** Pick a .lrc (or plain lyrics text) for the current track. */
    private void pickLyricsFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "text/plain", "application/octet-stream", "*/*"});
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_PICK_LRC);
    }

    private void importLyricsFile(Uri uri) {
        PlayerEngine.Track track = engine.currentTrack();
        if (track == null || track.id == null) {
            toast("Play a song first, then add its lyrics");
            return;
        }
        final String trackId = track.id;
        toast("Adding lyrics…");
        new Thread(() -> {
            boolean ok = false;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in != null) {
                    String text = LyricsStore.decodeText(
                            LyricsStore.readCapped(in, 512 * 1024));
                    ok = lyricsStore.importLyrics(trackId, text);
                }
            } catch (Exception ignored) {
                ok = false;
            }
            final boolean imported = ok;
            runOnUiThread(() -> {
                if (imported) {
                    toast("Lyrics added");
                    if (trackId.equals(currentLyricsTrackId)) {
                        currentLyrics = null;
                        currentLyricsTrackId = null;
                        refreshLyricsForCurrent();
                    }
                } else {
                    toast("Couldn't read lyrics from that file");
                }
            });
        }, "rustmusic-lyrics-import").start();
    }

    /** Glass backdrop: translucent accent wash over the glow behind. */
    private void updateNowPlayingBackdrop() {
        if (npRoot == null) {
            return;
        }
        int accent = cachedAccent(engine.currentTrack());
        float alpha = Math.max(0.35f, Math.min(0.95f, engine.glassAlpha()));
        int a = Math.round((0.55f + 0.45f * alpha) * 255f);
        int top = darken(accent, 0.42f);
        int mid = darken(accent, 0.16f);
        GradientDrawable backdrop = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.argb(a, Color.red(top), Color.green(top), Color.blue(top)),
                        Color.argb(a, Color.red(mid), Color.green(mid), Color.blue(mid)),
                        withAlpha(C_BG, a)});
        npRoot.setBackground(backdrop);
        if (glow != null) {
            glow.setAccent(accent);
        }
    }

    private void updateNpMixChip() {
        if (npMixChip == null) {
            return;
        }
        boolean automix = engine.automixEnabled();
        npMixChip.setBackground(automix ? glassAccentBg(16) : glassBg(16));
        npMixIcon.setColor(automix ? C_ACCENT : C_SECONDARY);
        String chipText;
        if (!automix) {
            chipText = "Automix off";
        } else if (engine.automixTransitionActive()) {
            chipText = "Automix mixing…";
        } else {
            PlayerEngine.TransitionPlan plan = engine.currentAutomixPlan();
            PlayerEngine.Track next = engine.nextTrackPreview();
            if (plan != null && next != null) {
                float compat = engine.compatForPair(
                        engine.currentTrack(), next);
                chipText = (RustCore.shuffleOn()
                                ? "Smart Shuffle · Automix · "
                                : "Automix · ")
                        + PlayerEngine.presetName(plan.presetUsed)
                        + (compat >= 0
                                ? " · " + Math.round(compat) + "%" : "")
                        + " · " + plan.bars + " bars";
            } else if (RustCore.shuffleOn() && next != null) {
                chipText = "Smart Shuffle · next “" + next.title + "”";
            } else {
                chipText = "Automix on · crossfade "
                        + engine.crossfadeSeconds() + "s";
            }
        }
        npMixText.setText(L10n.tr(chipText));
        npMixText.setTextColor(automix ? C_TEXT : C_SECONDARY);
    }

    // ================================================================ Queue

    private void buildQueue() {
        queueHost.removeAllViews();
        LinearLayout rootView = screenRoot();
        rootView.setPadding(0, dp(16), 0, 0);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(10), dp(12), dp(6));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text("Up Next", 28, C_TEXT, true));
        List<PlayerEngine.Track> queue = engine.queueTracks();
        int count = queue == null ? 0 : queue.size();
        TextView sub = text(count + (count == 1 ? " song" : " songs")
                + (RustCore.shuffleOn() ? " · Smart Shuffle on" : ""),
                13, C_SECONDARY, false);
        sub.setPadding(0, dp(2), 0, 0);
        titles.addView(sub);
        header.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (engine.manualQueuedCount() > 0) {
            TextView clear = text("Clear", 15, C_ACCENT, true);
            clear.setGravity(Gravity.CENTER);
            clear.setMinimumHeight(dp(48));
            clear.setPadding(dp(14), dp(8), dp(14), dp(8));
            clear.setBackground(glassAccentBg(24));
            clear.setContentDescription(
                    L10n.tr("Clear queued songs"));
            clear.setOnClickListener(v -> {
                haptic(v);
                showConfirm("Clear queued songs",
                        "Songs you queued will be removed. "
                                + "The rest of Up Next stays.",
                        "Clear", () -> {
                            engine.clearManualQueued();
                            buildQueue();
                            toast("Queued songs cleared");
                        });
            });
            LinearLayout.LayoutParams clearParams =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
            clearParams.rightMargin = dp(8);
            header.addView(clear, clearParams);
        }
        IconView close = new IconView(G_X, C_SECONDARY, false);
        close.setPadding(dp(11), dp(11), dp(11), dp(11));
        close.setContentDescription(L10n.tr("Close"));
        close.setBackground(glassBg(24));
        close.setOnClickListener(v -> hideOverlay(queueHost));
        header.addView(close, new LinearLayout.LayoutParams(dp(48), dp(48)));
        rootView.addView(header);

        if (queueAdapter != null) {
            liveAdapters.remove(queueAdapter);
        }
        TrackAdapter adapter = new TrackAdapter(
                () -> engine.queueTracks(), true, null, true);
        queueAdapter = adapter;
        ListView list = trackListView(adapter, null);
        // Jump straight to the playing track.
        int position = engine.queuePosition();
        if (position > 2) {
            list.setSelection(position - 1);
        }
        rootView.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        queueHost.addView(rootView, matchParent());
    }

    // ================================================================ Audio Effects

    private void openEffects() {
        buildEffects();
        showOverlay(effectsHost);
    }

    private void closeEffects() {
        hideOverlay(effectsHost);
        // Show-short-tracks may have changed the library underneath.
        refreshTopScreen();
    }

    private LinearLayout effectsCard(String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(glassBg(18));
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView heading = text(title, 17, C_TEXT, true);
        heading.setPadding(0, 0, 0, dp(6));
        card.addView(heading);
        return card;
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(20);
        params.rightMargin = dp(20);
        params.bottomMargin = dp(16);
        return params;
    }

    private void markUnavailable(LinearLayout card) {
        TextView note = text("Not available on this device", 13, C_TERTIARY, false);
        note.setPadding(0, dp(2), 0, dp(6));
        card.addView(note, 1);
        setEnabledRecursive(card, false);
        card.setAlpha(0.45f);
    }

    private void setEnabledRecursive(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setEnabledRecursive(group.getChildAt(i), enabled);
            }
        }
    }

    private void buildEffects() {
        effectsHost.removeAllViews();
        boolean[] available = engine.effectsAvailable();
        boolean eqOk = available != null && available.length > 0 && available[0];
        boolean bassOk = available != null && available.length > 1 && available[1];
        boolean virtOk = available != null && available.length > 2 && available[2];
        boolean loudOk = available != null && available.length > 3 && available[3];
        boolean reverbOk = available != null && available.length > 4 && available[4];

        LinearLayout rootView = screenRoot();
        rootView.setPadding(0, dp(16), 0, 0);
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(10), dp(12), dp(12));
        TextView title = text("Audio Effects", 28, C_TEXT, true);
        header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView done = text("Done", 17, C_ACCENT, true);
        done.setPadding(dp(12), dp(8), dp(8), dp(8));
        done.setOnClickListener(v -> closeEffects());
        header.addView(done);
        rootView.addView(header);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(30));

        // ---- Equalizer
        LinearLayout eqCard = effectsCard("Equalizer");
        String[] bandLabels = {"60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz"};
        int[] levels = engine.eqBandLevels();
        final LinearLayout[] presetChipsHolder = new LinearLayout[1];
        for (int band = 0; band < 5; band++) {
            final int bandIndex = band;
            int level = levels != null && levels.length > band ? levels[band] : 0;
            int progress = Math.max(0, Math.min(3000, level + 1500));
            eqCard.addView(sliderBlock(bandLabels[band], 3000, progress,
                    p -> String.format(Locale.US, "%+.1f dB", (p - 1500) / 100f),
                    p -> {
                        engine.setEqBand(bandIndex, p - 1500);
                        if (presetChipsHolder[0] != null) {
                            updateChipSelection(
                                    (LinearLayout) presetChipsHolder[0].getTag(),
                                    engine.eqPreset());
                        }
                    }));
        }
        List<String> presets = new ArrayList<>();
        if (PlayerEngine.EQ_PRESETS != null) {
            Collections.addAll(presets, PlayerEngine.EQ_PRESETS);
        }
        LinearLayout presetChips = chipRow(presets, engine.eqPreset(), preset -> {
            engine.applyEqPreset(preset);
            buildEffects(); // refresh band sliders to the preset
        });
        presetChipsHolder[0] = presetChips;
        LinearLayout.LayoutParams chipsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipsParams.topMargin = dp(10);
        eqCard.addView(presetChips, chipsParams);
        if (!eqOk) {
            markUnavailable(eqCard);
        }
        content.addView(eqCard, cardParams());

        // ---- Bass / Virtualizer / Loudness
        LinearLayout boostCard = effectsCard("Enhance");
        boostCard.addView(sliderBlock("Bass Boost", 1000, engine.bassStrength(),
                p -> p / 10 + "%", p -> engine.setBassStrength(p)));
        if (!bassOk) {
            markUnavailable(boostCard);
        }
        content.addView(boostCard, cardParams());

        LinearLayout virtCard = effectsCard("Spatial");
        virtCard.addView(sliderBlock("Virtualizer", 1000, engine.virtualizerStrength(),
                p -> p / 10 + "%", p -> engine.setVirtualizerStrength(p)));
        if (!virtOk) {
            markUnavailable(virtCard);
        }
        content.addView(virtCard, cardParams());

        LinearLayout loudCard = effectsCard("Loudness");
        loudCard.addView(sliderBlock("Loudness Gain", 1000, engine.loudnessGain(),
                p -> String.format(Locale.US, "+%.1f dB", p / 100f),
                p -> engine.setLoudnessGain(p)));
        if (!loudOk) {
            markUnavailable(loudCard);
        }
        content.addView(loudCard, cardParams());

        // ---- Reverb
        LinearLayout reverbCard = effectsCard("Reverb");
        List<String> reverbLabels = new ArrayList<>();
        reverbLabels.add("Off");
        Collections.addAll(reverbLabels, "Small Room", "Medium Room", "Large Room",
                "Medium Hall", "Large Hall", "Plate", "Cathedral");
        int reverb = engine.reverbPreset();
        String reverbSelected = reverb < 0 || reverb + 1 >= reverbLabels.size()
                ? "Off" : reverbLabels.get(reverb + 1);
        final LinearLayout[] reverbChipsHolder = new LinearLayout[1];
        LinearLayout reverbChips = chipRow(reverbLabels, reverbSelected, label -> {
            int index = reverbLabels.indexOf(label);
            engine.setReverbPreset(index - 1);
            updateChipSelection((LinearLayout) reverbChipsHolder[0].getTag(), label);
        });
        reverbChipsHolder[0] = reverbChips;
        reverbCard.addView(reverbChips);
        if (!reverbOk) {
            markUnavailable(reverbCard);
        }
        content.addView(reverbCard, cardParams());

        // ---- Crossfade
        LinearLayout fadeCard = effectsCard("Crossfade");
        fadeCard.addView(sliderBlock("Crossfade", 12, engine.crossfadeSeconds(),
                p -> p == 0 ? "Off" : p + " sec",
                p -> {
                    engine.setCrossfadeSeconds(p);
                    updateNowPlaying();
                }));
        TextView fadeNote = text("Songs blend into each other for this long. "
                + "Blend style lives in the Mix tab.",
                13, C_TERTIARY, false);
        fadeCard.addView(fadeNote);
        content.addView(fadeCard, cardParams());

        // ---- Speed & pitch
        LinearLayout speedCard = effectsCard("Speed & Pitch");
        LinearLayout speedBlock = sliderBlock("Speed",
                150, Math.round((engine.speed() - 0.5f) * 100),
                p -> String.format(Locale.US, "%.2f×", (p + 50) / 100f),
                p -> engine.setSpeed((p + 50) / 100f));
        speedCard.addView(speedBlock);
        LinearLayout pitchBlock = sliderBlock("Pitch",
                150, Math.round((engine.pitch() - 0.5f) * 100),
                p -> String.format(Locale.US, "%.2f×", (p + 50) / 100f),
                p -> engine.setPitch((p + 50) / 100f));
        speedCard.addView(pitchBlock);
        TextView reset = text("Reset speed & pitch", 15, C_ACCENT, false);
        reset.setMinimumHeight(dp(48));
        reset.setGravity(Gravity.CENTER_VERTICAL);
        reset.setPadding(0, dp(10), 0, dp(4));
        reset.setOnClickListener(v -> {
            haptic(v);
            engine.setSpeed(1f);
            engine.setPitch(1f);
            buildEffects();
        });
        speedCard.addView(reset);
        content.addView(speedCard, cardParams());

        // ---- Sleep timer
        LinearLayout sleepCard = effectsCard("Sleep Timer");
        List<String> sleepLabels = new ArrayList<>();
        Collections.addAll(sleepLabels,
                "Off", "5 min", "10 min", "15 min", "30 min", "60 min", "End of track");
        int[] sleepValues = {0, 5, 10, 15, 30, 60, -1};
        int currentSleep = engine.sleepTimerMinutes();
        String sleepSelected = "Off";
        for (int i = 0; i < sleepValues.length; i++) {
            if (sleepValues[i] == currentSleep) {
                sleepSelected = sleepLabels.get(i);
            }
        }
        final LinearLayout[] sleepChipsHolder = new LinearLayout[1];
        LinearLayout sleepChips = chipRow(sleepLabels, sleepSelected, label -> {
            int index = sleepLabels.indexOf(label);
            engine.setSleepTimer(sleepValues[index]);
            updateChipSelection((LinearLayout) sleepChipsHolder[0].getTag(), label);
            if (sleepValues[index] > 0) {
                toast("Music will stop in " + sleepValues[index] + " minutes");
            } else if (sleepValues[index] == -1) {
                toast("Music will stop at the end of this track");
            }
        });
        sleepChipsHolder[0] = sleepChips;
        sleepCard.addView(sleepChips);
        content.addView(sleepCard, cardParams());

        // ---- Library options
        LinearLayout optionsCard = effectsCard("Library");
        LinearLayout shortRow = new LinearLayout(this);
        shortRow.setOrientation(LinearLayout.HORIZONTAL);
        shortRow.setGravity(Gravity.CENTER_VERTICAL);
        shortRow.setPadding(0, dp(6), 0, dp(6));
        LinearLayout shortTexts = new LinearLayout(this);
        shortTexts.setOrientation(LinearLayout.VERTICAL);
        shortTexts.addView(text("Show short tracks", 15, C_TEXT, false));
        TextView shortNote = text("Include ringtones and clips under 20 seconds",
                13, C_SECONDARY, false);
        shortNote.setPadding(0, dp(3), 0, dp(2));
        shortTexts.addView(shortNote);
        shortRow.addView(shortTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ToggleView toggle = new ToggleView(engine.showShortTracks());
        toggle.setA11yLabel(L10n.tr("Show short tracks"));
        toggle.setOnToggle(on -> {
            engine.setShowShortTracks(on);
            if (hasAudioPermission()) {
                lastScanMs = 0;
                scanLibrary(false);
            }
        });
        shortRow.addView(toggle, new LinearLayout.LayoutParams(dp(52), dp(32)));
        shortRow.setOnClickListener(v -> toggle.performClick());
        optionsCard.addView(shortRow);
        content.addView(optionsCard, cardParams());

        rootView.addView(scrollOf(content), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        effectsHost.addView(rootView, matchParent());
    }

    // ================================================================ mini wave

    /** Tiny animated equalizer shown on the playing row. */
    final class MiniWaveView extends View {
        private int seed;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        MiniWaveView(int seed) {
            super(MainActivity.this);
            this.seed = seed;
            paint.setColor(C_ACCENT);
        }

        void setSeed(int seed) {
            this.seed = seed;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int bars = 4;
            float barW = dp(3);
            float gap = (getWidth() - bars * barW) / (bars - 1);
            long now = SystemClock.uptimeMillis();
            for (int i = 0; i < bars; i++) {
                float h = Math.max(dp(4),
                        RustCore.barHeight(i, now, engine.isPlaying(), seed) * getHeight());
                float x = i * (barW + gap);
                float y = (getHeight() - h) / 2f;
                canvas.drawRoundRect(x, y, x + barW, y + h, barW / 2, barW / 2, paint);
            }
            if (engine.isPlaying() && getVisibility() == View.VISIBLE) {
                postInvalidateDelayed(50);
            }
        }
    }

}
