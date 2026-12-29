package com.belal.rustmusic;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.widget.RemoteViews;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/**
 * Home-screen widget (v0.12.0): the black Dynamic-Island capsule on the
 * launcher — cover, title, artist, previous / play-pause / next and a
 * favorite heart, in the RuvaMusic brand gradient. Original layout,
 * inspired by the playback widgets of the big music apps.
 *
 * The widget never creates the player just to draw itself: the engine
 * publishes a tiny snapshot (title, artist, playing, favorite, accent,
 * cover file) whenever the track or play state changes, and the widget
 * renders that snapshot even after a reboot. Buttons broadcast back
 * here; the engine resolves the snapshot track (scanning the library
 * first on a cold start) so pressing play on the widget resumes the
 * song the widget shows, never a random demo track.
 */
public class MusicWidgetProvider extends AppWidgetProvider {
    static final String ACTION_TOGGLE =
            "com.belal.rustmusic.WIDGET_TOGGLE";
    static final String ACTION_NEXT = "com.belal.rustmusic.WIDGET_NEXT";
    static final String ACTION_PREV = "com.belal.rustmusic.WIDGET_PREV";
    static final String ACTION_FAVORITE =
            "com.belal.rustmusic.WIDGET_FAVORITE";
    static final String ACTION_MIX = "com.belal.rustmusic.WIDGET_MIX";
    static final String EXTRA_MIX_MODE = "mix_mode";
    /** Made for You modes shown on the large widget, in card order. */
    private static final int[] MIX_MODES = {
            PlayerEngine.MIX_DAILY, PlayerEngine.MIX_REDISCOVER,
            PlayerEngine.MIX_ENERGY, PlayerEngine.MIX_CHILL};
    private static final String[] MIX_TITLES = {
            "Your Daily Mix", "Rediscover", "High Energy", "Chill Mix"};
    // Mix snapshot throttle: recomputing four smart mixes on every
    // play-state publish would waste battery for a mirror surface.
    private static long lastMixSnapshotAt;
    private static int lastMixLibrarySize = -1;
    private static long lastMixDay = -1;

    private static final String PREFS = "rustmusic";
    private static final String KEY_TRACK_ID = "widget_track_id";
    private static final String KEY_TITLE = "widget_title";
    private static final String KEY_ARTIST = "widget_artist";
    private static final String KEY_PLAYING = "widget_playing";
    private static final String KEY_FAVORITE = "widget_favorite";
    private static final String KEY_ACCENT = "widget_accent";
    private static final String KEY_ART_ID = "widget_art_id";
    private static final String ART_FILE = "widget_art.png";
    private static final int DEFAULT_ACCENT = 0xFFFA2D48;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager,
                         int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            updateWidget(context, manager, id);
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context,
                                          AppWidgetManager manager,
                                          int appWidgetId,
                                          Bundle newOptions) {
        updateWidget(context, manager, appWidgetId);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent == null ? null : intent.getAction();
        if (!ACTION_TOGGLE.equals(action) && !ACTION_NEXT.equals(action)
                && !ACTION_PREV.equals(action)
                && !ACTION_FAVORITE.equals(action)
                && !ACTION_MIX.equals(action)) {
            return;
        }
        DiagLog.log("widget action " + action);
        SharedPreferences prefs =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String lastTrackId = prefs.getString(KEY_TRACK_ID, null);
        PlayerEngine engine = PlayerEngine.get(context);
        if (ACTION_MIX.equals(action)) {
            engine.widgetMixAction(intent.getIntExtra(EXTRA_MIX_MODE,
                    PlayerEngine.MIX_DAILY));
        } else {
            engine.widgetAction(action, lastTrackId);
        }
        publish(context, engine);
    }

    /**
     * Stores the current playback snapshot and redraws every widget.
     * Called by the engine on track / play-state / favorite changes and
     * by the playback service after notification or headset actions.
     */
    static void publish(final Context context, final PlayerEngine engine) {
        try {
            PlayerEngine.Track track = engine.currentTrack();
            SharedPreferences prefs = context.getSharedPreferences(
                    PREFS, Context.MODE_PRIVATE);
            SharedPreferences.Editor editor = prefs.edit();
            if (track == null) {
                editor.remove(KEY_TRACK_ID).remove(KEY_TITLE)
                        .remove(KEY_ARTIST)
                        .putBoolean(KEY_PLAYING, false)
                        .putBoolean(KEY_FAVORITE, false);
            } else {
                int accent = engine.accent(track);
                editor.putString(KEY_TRACK_ID, track.id)
                        .putString(KEY_TITLE, track.title)
                        .putString(KEY_ARTIST, track.artist)
                        .putBoolean(KEY_PLAYING, engine.isPlaying())
                        .putBoolean(KEY_FAVORITE,
                                engine.isFavorite(track))
                        .putInt(KEY_ACCENT,
                                accent == 0 ? DEFAULT_ACCENT : accent);
            }
            publishMixSnapshot(engine, editor);
            editor.apply();
            final String artId = track == null ? null : track.id;
            if (artId != null
                    && !artId.equals(prefs.getString(KEY_ART_ID, null))) {
                final Bitmap cover = engine.artwork(track);
                Thread writer = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Bitmap scaled = Bitmap.createScaledBitmap(
                                    cover, 288, 288, true);
                            File out = new File(context.getFilesDir(),
                                    ART_FILE);
                            FileOutputStream stream =
                                    new FileOutputStream(out);
                            scaled.compress(Bitmap.CompressFormat.PNG,
                                    100, stream);
                            stream.close();
                            context.getSharedPreferences(PREFS,
                                    Context.MODE_PRIVATE).edit()
                                    .putString(KEY_ART_ID, artId).apply();
                        } catch (Throwable ignored) {
                        }
                        updateAll(context);
                    }
                }, "rustmusic-widget-art");
                writer.setDaemon(true);
                writer.start();
            }
            updateAll(context);
        } catch (Throwable ignored) {
            // The widget is a mirror; it must never disturb playback.
        }
    }

    /**
     * Stores each Made for You mix's song count and first song for
     * the large widget cards, throttled to once per five minutes
     * unless the library size or the day changed.
     */
    private static void publishMixSnapshot(PlayerEngine engine,
                                           SharedPreferences.Editor editor) {
        try {
            int librarySize = engine.tracks().size();
            long day = System.currentTimeMillis() / 86400000L;
            long now = System.currentTimeMillis();
            if (librarySize == lastMixLibrarySize && day == lastMixDay
                    && now - lastMixSnapshotAt < 5 * 60 * 1000L) {
                return;
            }
            lastMixSnapshotAt = now;
            lastMixLibrarySize = librarySize;
            lastMixDay = day;
            for (int mode : MIX_MODES) {
                List<PlayerEngine.Track> mix = librarySize >= 4
                        ? engine.smartMix(mode, null, 25)
                        : java.util.Collections.emptyList();
                editor.putInt("widget_mix_" + mode + "_count", mix.size());
                editor.putString("widget_mix_" + mode + "_first",
                        mix.isEmpty() ? "" : mix.get(0).title);
            }
        } catch (Throwable ignored) {
        }
    }

    static void updateAll(Context context) {
        try {
            AppWidgetManager manager =
                    AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(
                    context, MusicWidgetProvider.class));
            for (int id : ids) {
                updateWidget(context, manager, id);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void updateWidget(Context context,
                                     AppWidgetManager manager, int id) {
        try {
            L10n.init(context);
            Bundle options = manager.getAppWidgetOptions(id);
            int minWidth = options == null ? 0
                    : options.getInt(
                            AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,
                            0);
            int minHeight = options == null ? 0
                    : options.getInt(
                            AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,
                            0);
            int tier;
            try {
                tier = RustCore.nativeWidgetLayoutTier(minWidth, minHeight);
            } catch (Throwable ignored) {
                tier = minWidth > 0 && minWidth < 250 ? 0
                        : minHeight >= 170 ? 2 : 1;
            }
            boolean compact = tier == 0;
            boolean large = tier == 2;
            RemoteViews views = new RemoteViews(
                    context.getPackageName(),
                    compact ? R.layout.widget_rustmusic_compact
                            : large ? R.layout.widget_rustmusic_large
                            : R.layout.widget_rustmusic);
            SharedPreferences prefs = context.getSharedPreferences(
                    PREFS, Context.MODE_PRIVATE);
            String title = prefs.getString(KEY_TITLE, null);
            String artist = prefs.getString(KEY_ARTIST, null);
            boolean playing = prefs.getBoolean(KEY_PLAYING, false);
            boolean favorite = prefs.getBoolean(KEY_FAVORITE, false);
            int accent = prefs.getInt(KEY_ACCENT, DEFAULT_ACCENT);

            views.setTextViewText(R.id.widget_title,
                    title == null || title.isEmpty()
                            ? "RuvaMusic" : title);
            views.setTextViewText(R.id.widget_artist,
                    artist == null || artist.isEmpty()
                            ? L10n.tr("Tap play to start") : artist);
            if (!compact) {
                views.setTextViewText(R.id.widget_status,
                        L10n.tr(playing ? "NOW PLAYING" : "Paused"));
                views.setTextColor(R.id.widget_status, accent);
                views.setImageViewResource(R.id.widget_favorite,
                        favorite ? R.drawable.ic_widget_heart_filled
                                : R.drawable.ic_widget_heart);
                views.setContentDescription(R.id.widget_favorite,
                        L10n.tr("Favorites"));
                views.setContentDescription(R.id.widget_prev,
                        L10n.tr("Previous"));
                views.setContentDescription(R.id.widget_next,
                        L10n.tr("Next"));
                views.setOnClickPendingIntent(R.id.widget_prev,
                        actionIntent(context, ACTION_PREV, 11));
                views.setOnClickPendingIntent(R.id.widget_next,
                        actionIntent(context, ACTION_NEXT, 12));
                views.setOnClickPendingIntent(R.id.widget_favorite,
                        actionIntent(context, ACTION_FAVORITE, 13));
            }
            views.setImageViewResource(R.id.widget_play,
                    playing ? R.drawable.ic_stat_pause
                            : R.drawable.ic_stat_play);
            views.setContentDescription(R.id.widget_play,
                    L10n.tr(playing ? "Pause" : "Play"));

            File art = new File(context.getFilesDir(), ART_FILE);
            Bitmap cover = art.exists()
                    ? BitmapFactory.decodeFile(art.getAbsolutePath())
                    : null;
            if (cover != null) {
                views.setImageViewBitmap(R.id.widget_art, cover);
            } else {
                views.setImageViewResource(R.id.widget_art,
                        R.mipmap.ic_launcher);
            }

            Intent open = new Intent(context, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent openIntent = PendingIntent.getActivity(
                    context, 10, open,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.widget_root, openIntent);
            views.setOnClickPendingIntent(R.id.widget_play,
                    actionIntent(context, ACTION_TOGGLE, 14));
            if (large) {
                fillMixCards(context, views, prefs);
            }
            manager.updateAppWidget(id, views);
        } catch (Throwable ignored) {
        }
    }

    /** Fills the four Made for You cards on the large widget. */
    private static void fillMixCards(Context context, RemoteViews views,
                                     SharedPreferences prefs) {
        views.setTextViewText(R.id.widget_made_title,
                L10n.tr("Made for You"));
        views.setTextViewText(R.id.widget_made_hint,
                L10n.tr("Tap a mix to play it"));
        int[] cardIds = {R.id.widget_mix_daily, R.id.widget_mix_rediscover,
                R.id.widget_mix_energy, R.id.widget_mix_chill};
        int[] titleIds = {R.id.widget_mix_daily_title,
                R.id.widget_mix_rediscover_title,
                R.id.widget_mix_energy_title, R.id.widget_mix_chill_title};
        int[] subIds = {R.id.widget_mix_daily_sub,
                R.id.widget_mix_rediscover_sub,
                R.id.widget_mix_energy_sub, R.id.widget_mix_chill_sub};
        for (int i = 0; i < MIX_MODES.length; i++) {
            int mode = MIX_MODES[i];
            int count = prefs.getInt("widget_mix_" + mode + "_count", 0);
            String first = prefs.getString(
                    "widget_mix_" + mode + "_first", "");
            views.setTextViewText(titleIds[i], L10n.tr(MIX_TITLES[i]));
            views.setTextViewText(subIds[i], count >= 3
                    ? L10n.tr(count + (count == 1 ? " song" : " songs")
                            + " · starts with " + first)
                    : L10n.tr("Add more songs to unlock"));
            views.setContentDescription(cardIds[i],
                    L10n.tr(MIX_TITLES[i]));
            Intent mixIntent = new Intent(context,
                    MusicWidgetProvider.class);
            mixIntent.setAction(ACTION_MIX);
            mixIntent.setData(Uri.parse(
                    "rustmusic://widget/mix/" + mode));
            mixIntent.putExtra(EXTRA_MIX_MODE, mode);
            views.setOnClickPendingIntent(cardIds[i],
                    PendingIntent.getBroadcast(context, 20 + mode,
                            mixIntent, PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE));
        }
    }

    private static PendingIntent actionIntent(Context context,
                                              String action,
                                              int requestCode) {
        Intent intent = new Intent(context, MusicWidgetProvider.class);
        intent.setAction(action);
        return PendingIntent.getBroadcast(context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }
}
