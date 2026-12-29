package com.belal.rustmusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.media.MediaDescription;
import android.media.browse.MediaBrowser;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.service.media.MediaBrowserService;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Foreground service that keeps playback alive in the background and shows
 * a media notification (play/pause/next/previous) wired to a MediaSession,
 * so lock-screen and headset controls work too.
 *
 * Since v0.14.0 it is also the Android Auto / Wear media browser service
 * (framework MediaBrowserService, no libraries): the car/watch host browses
 * Daily Mix, favorites, pinned, most/recently played, playlists and all
 * songs, plays through the same engine (Automix included), searches by
 * voice, and can heart the current song from the car screen. Browsing is
 * restricted to known car/watch host packages and system clients, so other
 * apps cannot enumerate the library through this service.
 */
public class PlaybackService extends MediaBrowserService {
    static final String ACTION_REFRESH = "com.belal.rustmusic.REFRESH";
    static final String ACTION_TOGGLE = "com.belal.rustmusic.TOGGLE";
    static final String ACTION_NEXT = "com.belal.rustmusic.NEXT";
    static final String ACTION_PREV = "com.belal.rustmusic.PREV";
    static final String ACTION_STOP = "com.belal.rustmusic.STOP";
    static final String ACTION_ALARM_FIRE =
            "com.belal.rustmusic.ALARM_FIRE_SERVICE";
    static final int ALARM_NOTIFICATION_ID = 42;
    private static final String ALARM_CHANNEL_ID = "rustmusic_alarm";

    private static final String CHANNEL_ID = "rustmusic_playback";
    private static final int NOTIFICATION_ID = 41;

    private MediaSession session;

    @Override
    public void onCreate() {
        super.onCreate();
        L10n.init(this);
        createChannel();
        createAlarmChannel();
        session = new MediaSession(this, "RuvaMusic");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                DiagLog.log("MediaSession onPlay");
                PlayerEngine.get(PlaybackService.this).resume();
            }

            @Override
            public void onPause() {
                DiagLog.log("MediaSession onPause");
                PlayerEngine engine = PlayerEngine.get(PlaybackService.this);
                if (engine.isPlaying()) {
                    engine.pause();
                }
            }

            @Override
            public void onSkipToNext() {
                PlayerEngine.get(PlaybackService.this).next(false);
            }

            @Override
            public void onSkipToPrevious() {
                PlayerEngine.get(PlaybackService.this).previous();
            }

            @Override
            public void onSeekTo(long pos) {
                PlayerEngine.get(PlaybackService.this).seekTo(pos);
            }

            @Override
            public void onStop() {
                PlayerEngine.get(PlaybackService.this).stopAndReleaseService();
            }

            @Override
            public void onPlayFromMediaId(String mediaId, Bundle extras) {
                playFromMediaId(mediaId);
            }

            @Override
            public void onPlayFromSearch(String query, Bundle extras) {
                PlayerEngine engine = PlayerEngine.get(PlaybackService.this);
                if (query == null || query.trim().isEmpty()) {
                    engine.resume();
                    return;
                }
                List<PlayerEngine.Track> matches = searchTracks(engine, query);
                if (!matches.isEmpty()) {
                    engine.playQueue(matches, 0);
                }
            }

            @Override
            public void onSkipToQueueItem(long id) {
                PlayerEngine engine = PlayerEngine.get(PlaybackService.this);
                List<PlayerEngine.Track> queue = engine.queueTracks();
                if (id >= 0 && id < queue.size()) {
                    // Jump inside the queue so manually queued songs
                    // after it stay queued (v0.26.0).
                    engine.jumpToQueuePosition((int) id);
                }
            }

            @Override
            public void onCustomAction(String action, Bundle extras) {
                if (!ACTION_FAVORITE.equals(action)) {
                    return;
                }
                PlayerEngine engine = PlayerEngine.get(PlaybackService.this);
                PlayerEngine.Track track = engine.currentTrack();
                if (track != null) {
                    engine.toggleFavorite(track);
                    updateSession(engine);
                    startForegroundWith(buildNotification(engine));
                    MusicWidgetProvider.publish(PlaybackService.this, engine);
                }
            }
        });
        session.setActive(true);
        setSessionToken(session.getSessionToken());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_REFRESH : intent.getAction();
        if (!ACTION_REFRESH.equals(action)) {
            DiagLog.log("service action " + action);
        }
        PlayerEngine engine = PlayerEngine.get(this);
        if (ACTION_STOP.equals(action)) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        // Must call startForeground promptly after startForegroundService.
        startForegroundWith(buildNotification(engine));
        if (ACTION_ALARM_FIRE.equals(action)) {
            engine.startWakeAlarm();
            postAlarmNotification(engine);
            // Refresh the title once the library scan lands and the
            // real first track is playing.
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            PlayerEngine e =
                                    PlayerEngine.get(PlaybackService.this);
                            if (e.alarmActive()) {
                                postAlarmNotification(e);
                                updateSession(e);
                                startForegroundWith(
                                        buildNotification(e));
                            }
                        }
                    }, 7000);
        } else if (ACTION_TOGGLE.equals(action)) {
            engine.toggle();
        } else if (ACTION_NEXT.equals(action)) {
            engine.next(false);
        } else if (ACTION_PREV.equals(action)) {
            engine.previous();
        }
        updateSession(engine);
        startForegroundWith(buildNotification(engine));
        MusicWidgetProvider.publish(this, engine);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (session != null) {
            session.setActive(false);
            session.release();
        }
        super.onDestroy();
    }

    // ------------------------------------------------- wake-up alarm

    private void createAlarmChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        // Two channels so the vibrate toggle is real on Android 8+,
        // where vibration belongs to the channel, not the post.
        for (int i = 0; i < 2; i++) {
            NotificationChannel channel = new NotificationChannel(
                    i == 0 ? ALARM_CHANNEL_ID : ALARM_CHANNEL_ID + "_quiet",
                    L10n.tr("Wake-up alarm"),
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription(L10n.tr("Wake up to your music"));
            channel.enableVibration(i == 0);
            if (i == 0) {
                channel.setVibrationPattern(
                        new long[]{0, 400, 200, 400, 200, 600});
            }
            channel.setLockscreenVisibility(
                    Notification.VISIBILITY_PUBLIC);
            manager.createNotificationChannel(channel);
        }
    }

    private PendingIntent alarmAction(String action, int request,
                                      int snoozeMinutes) {
        Intent intent = new Intent(this, WakeAlarmReceiver.class);
        intent.setAction(action);
        if (snoozeMinutes > 0) {
            intent.putExtra(WakeAlarm.EXTRA_SNOOZE_MINUTES,
                    snoozeMinutes);
        }
        return PendingIntent.getBroadcast(this, request, intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Full-screen alarm notification with snooze/stop actions. */
    private void postAlarmNotification(PlayerEngine engine) {
        PlayerEngine.Track track = engine.currentTrack();
        String text = track != null && engine.alarmActive()
                ? track.title + (track.artist == null
                        || track.artist.isEmpty()
                        ? "" : " — " + track.artist)
                : WakeAlarm.sourceLabel(this);
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra(WakeAlarm.EXTRA_OPEN_ALARM, true);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openIntent = PendingIntent.getActivity(this, 1610,
                open, PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT
                >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, WakeAlarm.vibrate(this)
                        ? ALARM_CHANNEL_ID : ALARM_CHANNEL_ID + "_quiet")
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(L10n.tr("Wake up"))
                .setContentText(text)
                .setCategory(Notification.CATEGORY_ALARM)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setContentIntent(openIntent)
                .setFullScreenIntent(openIntent, true)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(
                                this, R.drawable.ic_stat_pause),
                        L10n.tr("Snooze 5 min"),
                        alarmAction(WakeAlarm.ACTION_SNOOZE, 1611, 5))
                        .build())
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(
                                this, R.drawable.ic_stat_pause),
                        L10n.tr("Snooze 10 min"),
                        alarmAction(WakeAlarm.ACTION_SNOOZE, 1612, 10))
                        .build())
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(
                                this, R.drawable.ic_stat_pause),
                        L10n.tr("Stop"),
                        alarmAction(WakeAlarm.ACTION_STOP, 1613, 0))
                        .build());
        if (WakeAlarm.vibrate(this)) {
            builder.setVibrate(new long[]{0, 400, 200, 400, 200, 600});
        }
        NotificationManager manager = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) {
            try {
                manager.notify(ALARM_NOTIFICATION_ID, builder.build());
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------ Android Auto / Wear

    private static final String ACTION_FAVORITE = "com.belal.rustmusic.FAVORITE";
    private static final String ROOT_ID = "root";
    private static final int BROWSE_LIMIT = 200;

    /** Hosts allowed to browse: Android Auto, car assistant, Wear hosts. */
    private boolean isTrustedBrowser(String packageName, int uid) {
        if (uid < 10000 || getPackageName().equals(packageName)) {
            return true;
        }
        if (packageName == null) {
            return false;
        }
        return packageName.equals("com.google.android.projection.gearhead")
                || packageName.equals("com.google.android.carassistant")
                || packageName.equals("com.google.android.apps.auto")
                || packageName.startsWith("com.google.android.wearable")
                || packageName.startsWith("com.google.android.apps.wearable")
                || packageName.equals("com.android.car.media")
                || packageName.equals("com.google.android.car.media");
    }

    @Override
    public BrowserRoot onGetRoot(String clientPackageName, int clientUid,
                                 Bundle rootHints) {
        if (!isTrustedBrowser(clientPackageName, clientUid)) {
            DiagLog.log("browse refused for " + clientPackageName);
            return null;
        }
        Bundle extras = new Bundle();
        // Content-style hints understood by Android Auto: categories as a
        // grid, songs as a list (androidx MediaConstants string keys).
        extras.putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 2);
        extras.putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1);
        extras.putBoolean("android.media.browse.SEARCH_SUPPORTED", true);
        return new BrowserRoot(ROOT_ID, extras);
    }

    @Override
    public void onLoadChildren(final String parentId,
                               final Result<List<MediaBrowser.MediaItem>> result) {
        result.detach();
        new Thread(new Runnable() {
            @Override
            public void run() {
                PlayerEngine engine = PlayerEngine.get(PlaybackService.this);
                // Cold start from the car: scan the library first so the
                // browse tree is the real library, not just demo tracks.
                engine.scanMediaStoreAsync();
                long deadline = System.currentTimeMillis() + 6000;
                while (engine.isScanningLibrary()
                        && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(150);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                try {
                    result.sendResult(childrenFor(engine, parentId));
                } catch (Throwable ignored) {
                }
            }
        }, "rustmusic-browse").start();
    }

    // Framework MediaBrowserService has no onSearch (Compat API);
    // voice search arrives via the session onPlayFromSearch.
    public void onSearch(final String query, Bundle extras,
                         final Result<List<MediaBrowser.MediaItem>> result) {
        result.detach();
        new Thread(new Runnable() {
            @Override
            public void run() {
                PlayerEngine engine = PlayerEngine.get(PlaybackService.this);
                engine.scanMediaStoreAsync();
                long deadline = System.currentTimeMillis() + 6000;
                while (engine.isScanningLibrary()
                        && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(150);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                List<MediaBrowser.MediaItem> items = new ArrayList<>();
                String cat = "q." + encode(query == null ? "" : query);
                for (PlayerEngine.Track t : searchTracks(engine, query)) {
                    items.add(trackItem(cat, t));
                    if (items.size() >= BROWSE_LIMIT) {
                        break;
                    }
                }
                try {
                    result.sendResult(items);
                } catch (Throwable ignored) {
                }
            }
        }, "rustmusic-search").start();
    }

    private static String encode(String value) {
        return Base64.encodeToString(value.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static String decode(String value) {
        try {
            return new String(Base64.decode(value,
                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING),
                    StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "";
        }
    }

    /** The track list behind a browse category id. */
    private List<PlayerEngine.Track> listFor(PlayerEngine engine, String cat) {
        if (cat == null) {
            return new ArrayList<>();
        }
        if (cat.equals("daily")) {
            return engine.smartMix(PlayerEngine.MIX_DAILY, null, 30);
        }
        if (cat.equals("favorites")) {
            return engine.favoriteTracks();
        }
        if (cat.equals("pinned")) {
            return engine.pinnedTracks();
        }
        if (cat.equals("most")) {
            return engine.mostPlayed(50);
        }
        if (cat.equals("recent")) {
            return engine.recentlyPlayed(50);
        }
        if (cat.equals("all")) {
            return engine.tracks();
        }
        if (cat.startsWith("pl.")) {
            return engine.playlistTracks(decode(cat.substring(3)));
        }
        if (cat.startsWith("al.")) {
            // Pinned album from the Pinned node (v0.22.0).
            return engine.albumTracks(decode(cat.substring(3)));
        }
        if (cat.startsWith("ar.")) {
            // Pinned artist from the Pinned node (v0.22.0).
            return engine.artistTracks(decode(cat.substring(3)));
        }
        if (cat.startsWith("fd.")) {
            // Whole folder as one queue (v0.21.0).
            return engine.folderTracks(decode(cat.substring(3)));
        }
        if (cat.startsWith("q.")) {
            return searchTracks(engine, decode(cat.substring(2)));
        }
        return new ArrayList<>();
    }

    private List<PlayerEngine.Track> searchTracks(PlayerEngine engine,
                                                  String query) {
        List<PlayerEngine.Track> titleHits = new ArrayList<>();
        List<PlayerEngine.Track> otherHits = new ArrayList<>();
        if (query == null || query.trim().isEmpty()) {
            return titleHits;
        }
        String q = query.trim().toLowerCase(Locale.ROOT);
        for (PlayerEngine.Track t : engine.tracks()) {
            if (t.title != null
                    && t.title.toLowerCase(Locale.ROOT).contains(q)) {
                titleHits.add(t);
            } else if ((t.artist != null
                    && t.artist.toLowerCase(Locale.ROOT).contains(q))
                    || (t.album != null
                    && t.album.toLowerCase(Locale.ROOT).contains(q))) {
                otherHits.add(t);
            }
        }
        titleHits.addAll(otherHits);
        return titleHits;
    }

    private MediaBrowser.MediaItem browsableItem(String id, String title,
                                                 int count) {
        return browsableItem(id, title,
                getString(R.string.auto_songs_count, count));
    }

    private MediaBrowser.MediaItem browsableItem(String id, String title,
                                                 String subtitle) {
        MediaDescription description = new MediaDescription.Builder()
                .setMediaId(id)
                .setTitle(title)
                .setSubtitle(subtitle)
                .build();
        return new MediaBrowser.MediaItem(description,
                MediaBrowser.MediaItem.FLAG_BROWSABLE);
    }

    private MediaBrowser.MediaItem trackItem(String cat,
                                             PlayerEngine.Track track) {
        return trackItem(cat, track, null);
    }

    private MediaBrowser.MediaItem trackItem(String cat,
                                             PlayerEngine.Track track,
                                             String titleOverride) {
        String subtitle = track.artist == null ? "" : track.artist;
        if (track.album != null && !track.album.isEmpty()) {
            subtitle = subtitle.isEmpty() ? track.album
                    : subtitle + " \u00b7 " + track.album;
        }
        MediaDescription.Builder builder = new MediaDescription.Builder()
                .setMediaId("t\n" + cat + "\n" + track.id)
                .setTitle(titleOverride != null ? titleOverride
                        : track.title)
                .setSubtitle(subtitle)
                .setDescription(subtitle);
        if (track.albumId > 0) {
            // Album-art content URI: the car host loads it itself, so no
            // bitmaps ride the binder transaction.
            builder.setIconUri(Uri.parse(
                    "content://media/external/audio/albumart/"
                            + track.albumId));
        }
        return new MediaBrowser.MediaItem(builder.build(),
                MediaBrowser.MediaItem.FLAG_PLAYABLE);
    }

    /**
     * The Pinned node (v0.22.0): every pinned kind in the user's own
     * pinned order. Songs play directly (queue = the pinned songs);
     * playlists, albums, artists and folders open as browsable
     * collections labelled with their type and size. Pins whose
     * target left the library are skipped, never shown broken.
     */
    private List<MediaBrowser.MediaItem> pinnedChildren(
            PlayerEngine engine) {
        List<MediaBrowser.MediaItem> items = new ArrayList<>();
        List<PlayerEngine.Track> songs = engine.pinnedTracks();
        for (String key : engine.pinnedOrderKeys()) {
            int colon = key.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = key.substring(colon + 1);
            int kind = PlayerEngine.pinnedKeyKind(key);
            if (kind == 1) {
                for (PlayerEngine.Track t : songs) {
                    if (name.equals(t.id)) {
                        items.add(trackItem("pinned", t));
                        break;
                    }
                }
            } else if (kind == 2
                    && engine.playlistNames().contains(name)) {
                items.add(browsableItem("pl." + encode(name), name,
                        getString(R.string.auto_kind_playlist)
                                + " \u00b7 " + getString(
                                        R.string.auto_songs_count,
                                        engine.playlistTracks(name)
                                                .size())));
            } else if (kind == 3
                    && !engine.albumTracks(name).isEmpty()) {
                items.add(browsableItem("al." + encode(name), name,
                        getString(R.string.auto_kind_album)
                                + " \u00b7 " + getString(
                                        R.string.auto_songs_count,
                                        engine.albumTracks(name)
                                                .size())));
            } else if (kind == 4
                    && !engine.artistTracks(name).isEmpty()) {
                items.add(browsableItem("ar." + encode(name), name,
                        getString(R.string.auto_kind_artist)
                                + " \u00b7 " + getString(
                                        R.string.auto_songs_count,
                                        engine.artistTracks(name)
                                                .size())));
            } else if (kind == 5 && engine.folderExists(name)) {
                items.add(browsableItem("fo." + encode(name), name,
                        getString(R.string.auto_kind_folder)
                                + " \u00b7 " + getString(
                                        R.string.auto_playlists_count,
                                        engine.folderPlaylists(name)
                                                .size())));
            }
            if (items.size() >= BROWSE_LIMIT) {
                break;
            }
        }
        return items;
    }

    private List<MediaBrowser.MediaItem> childrenFor(PlayerEngine engine,
                                                     String parentId) {
        List<MediaBrowser.MediaItem> items = new ArrayList<>();
        if (ROOT_ID.equals(parentId)) {
            String[][] categories = {
                    {"daily", getString(R.string.auto_daily_mix)},
                    {"favorites", getString(R.string.auto_favorites)},
                    {"pinned", getString(R.string.auto_pinned)},
                    {"most", getString(R.string.auto_most_played)},
                    {"recent", getString(R.string.auto_recent)},
                    {"all", getString(R.string.auto_all_songs)},
            };
            for (String[] category : categories) {
                if (category[0].equals("pinned")) {
                    // Mixed kinds (v0.22.0): count pinned items, and
                    // show the node even if only collections are pinned.
                    int count = pinnedChildren(engine).size();
                    if (count > 0) {
                        items.add(browsableItem(category[0], category[1],
                                getString(R.string.auto_pinned_count,
                                        count)));
                    }
                    continue;
                }
                int count = listFor(engine, category[0]).size();
                if (count > 0) {
                    items.add(browsableItem(category[0], category[1], count));
                }
            }
            if (!engine.playlistNames().isEmpty()) {
                items.add(browsableItem("playlists",
                        getString(R.string.auto_playlists),
                        engine.playlistNames().size()));
            }
            if (!engine.folderNames().isEmpty()) {
                items.add(browsableItem("folders",
                        getString(R.string.auto_folders),
                        getString(R.string.auto_folders_count,
                                engine.folderNames().size())));
            }
            return items;
        }
        if ("pinned".equals(parentId)) {
            return pinnedChildren(engine);
        }
        if ("playlists".equals(parentId)) {
            for (String name : engine.playlistNames()) {
                items.add(browsableItem("pl." + encode(name), name,
                        engine.playlistTracks(name).size()));
            }
            return items;
        }
        if ("folders".equals(parentId)) {
            for (String name : engine.folderNames()) {
                items.add(browsableItem("fo." + encode(name), name,
                        getString(R.string.auto_playlists_count,
                                engine.folderPlaylists(name).size())));
            }
            return items;
        }
        if (parentId != null && parentId.startsWith("fo.")) {
            String folder = decode(parentId.substring(3));
            List<PlayerEngine.Track> folderTracks =
                    engine.folderTracks(folder);
            if (!folderTracks.isEmpty()) {
                items.add(trackItem("fd." + encode(folder),
                        folderTracks.get(0),
                        getString(R.string.auto_play_folder)));
            }
            for (String name : engine.folderPlaylists(folder)) {
                items.add(browsableItem("pl." + encode(name), name,
                        engine.playlistTracks(name).size()));
            }
            return items;
        }
        for (PlayerEngine.Track t : listFor(engine, parentId)) {
            items.add(trackItem(parentId, t));
            if (items.size() >= BROWSE_LIMIT) {
                break;
            }
        }
        return items;
    }

    private void playFromMediaId(String mediaId) {
        if (mediaId == null || !mediaId.startsWith("t\n")) {
            return;
        }
        int split = mediaId.indexOf('\n', 2);
        if (split < 0) {
            return;
        }
        String cat = mediaId.substring(2, split);
        String trackId = mediaId.substring(split + 1);
        PlayerEngine engine = PlayerEngine.get(this);
        List<PlayerEngine.Track> list = listFor(engine, cat);
        for (int i = 0; i < list.size(); i++) {
            if (trackId.equals(list.get(i).id)) {
                // Queue = the browsed list, so next/previous and Automix
                // transitions follow what the driver picked.
                engine.playQueue(list, i);
                return;
            }
        }
    }

    private void startForegroundWith(Notification notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception ignored) {
            // Notification permission or FGS restrictions: playback itself
            // is unaffected while the process lives.
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW);
                channel.setDescription("RuvaMusic playback controls");
                channel.setShowBadge(false);
                manager.createNotificationChannel(channel);
            }
        }
    }

    private PendingIntent actionIntent(String action, int requestCode) {
        Intent intent = new Intent(this, PlaybackService.class);
        intent.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getService(this, requestCode, intent, flags);
    }

    private Notification buildNotification(PlayerEngine engine) {
        PlayerEngine.Track track = engine.currentTrack();
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, open, flags);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        builder.setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(track == null ? "RuvaMusic" : track.title)
                .setContentText(track == null ? "" : track.artist)
                .setContentIntent(contentIntent)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setOngoing(engine.isPlaying())
                .addAction(new Notification.Action.Builder(
                        R.drawable.ic_stat_prev, "Previous",
                        actionIntent(ACTION_PREV, 1)).build())
                .addAction(new Notification.Action.Builder(
                        engine.isPlaying() ? R.drawable.ic_stat_pause : R.drawable.ic_stat_play,
                        engine.isPlaying() ? "Pause" : "Play",
                        actionIntent(ACTION_TOGGLE, 2)).build())
                .addAction(new Notification.Action.Builder(
                        R.drawable.ic_stat_next, "Next",
                        actionIntent(ACTION_NEXT, 3)).build());
        if (track != null) {
            builder.setLargeIcon(engine.artwork(track));
        }
        Notification.MediaStyle style = new Notification.MediaStyle()
                .setShowActionsInCompactView(0, 1, 2);
        if (session != null) {
            style.setMediaSession(session.getSessionToken());
        }
        builder.setStyle(style);
        return builder.build();
    }

    private void updateSession(PlayerEngine engine) {
        if (session == null) {
            return;
        }
        PlayerEngine.Track track = engine.currentTrack();
        if (track != null) {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artist)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, engine.durationMs())
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, engine.artwork(track))
                    .build());
        }
        // Publish the queue so Android Auto / Wear show Up Next.
        List<PlayerEngine.Track> queue = engine.queueTracks();
        List<MediaSession.QueueItem> queueItems = new ArrayList<>();
        for (int i = 0; i < queue.size() && i < BROWSE_LIMIT; i++) {
            PlayerEngine.Track t = queue.get(i);
            queueItems.add(new MediaSession.QueueItem(
                    new MediaDescription.Builder()
                            .setMediaId("t\nall\n" + t.id)
                            .setTitle(t.title)
                            .setSubtitle(t.artist)
                            .build(), i));
        }
        session.setQueue(queueItems);
        session.setQueueTitle(getString(R.string.auto_up_next));
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO
                | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_PLAY_FROM_MEDIA_ID
                | PlaybackState.ACTION_PLAY_FROM_SEARCH
                | PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM;
        boolean favorite = track != null && engine.isFavorite(track);
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .addCustomAction(new PlaybackState.CustomAction.Builder(
                        ACTION_FAVORITE,
                        getString(favorite ? R.string.auto_unfavorite
                                : R.string.auto_favorite),
                        favorite ? R.drawable.ic_widget_heart_filled
                                : R.drawable.ic_widget_heart)
                        .build())
                .setState(engine.isPlaying()
                                ? PlaybackState.STATE_PLAYING
                                : PlaybackState.STATE_PAUSED,
                        engine.positionMs(), engine.isPlaying() ? 1.0f : 0.0f)
                .build());
    }
}
