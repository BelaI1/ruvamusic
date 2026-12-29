package com.belal.rustmusic;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.Calendar;
import java.util.Locale;

/**
 * Wake-up alarm (v0.16.0): wake to a chosen song, Favorites, Your
 * Daily Mix or Most Played, with a gentle fade-in and snooze.
 * Original implementation over the user's local library only.
 *
 * Scheduling uses AlarmManager.setAlarmClock, the exact-alarm path
 * Android reserves for alarm clocks: it fires on time through Doze,
 * needs no exact-alarm permission, and shows as the next alarm in the
 * system clock. Settings live in the shared "rustmusic" preferences
 * so they survive updates and reboots (the receiver reschedules on
 * boot / time / timezone changes).
 */
final class WakeAlarm {
    static final int SOURCE_SONG = 0;
    static final int SOURCE_FAVORITES = 1;
    static final int SOURCE_DAILY = 2;
    static final int SOURCE_MOST = 3;

    static final String ACTION_FIRE = "com.belal.rustmusic.ALARM_FIRE";
    static final String ACTION_SNOOZE = "com.belal.rustmusic.ALARM_SNOOZE";
    static final String ACTION_DISMISS = "com.belal.rustmusic.ALARM_DISMISS";
    static final String ACTION_STOP = "com.belal.rustmusic.ALARM_STOP";
    static final String EXTRA_SNOOZE_MINUTES = "snooze_minutes";
    static final String EXTRA_OPEN_ALARM = "open_alarm";

    private static final String PREFS = "rustmusic";
    private static final int REQUEST_FIRE = 1601;

    private WakeAlarm() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context ctx) {
        return prefs(ctx).getBoolean("v16_alarm_enabled", false);
    }

    static int hour(Context ctx) {
        return clamp(prefs(ctx).getInt("v16_alarm_hour", 7), 0, 23);
    }

    static int minute(Context ctx) {
        return clamp(prefs(ctx).getInt("v16_alarm_minute", 0), 0, 59);
    }

    static boolean repeatDaily(Context ctx) {
        return prefs(ctx).getBoolean("v16_alarm_repeat", true);
    }

    static int source(Context ctx) {
        return clamp(prefs(ctx).getInt("v16_alarm_source", SOURCE_DAILY),
                SOURCE_SONG, SOURCE_MOST);
    }

    static String trackId(Context ctx) {
        return prefs(ctx).getString("v16_alarm_track_id", "");
    }

    static String trackTitle(Context ctx) {
        return prefs(ctx).getString("v16_alarm_track_title", "");
    }

    static String trackArtist(Context ctx) {
        return prefs(ctx).getString("v16_alarm_track_artist", "");
    }

    static boolean fadeIn(Context ctx) {
        return prefs(ctx).getBoolean("v16_alarm_fade", true);
    }

    static boolean vibrate(Context ctx) {
        return prefs(ctx).getBoolean("v16_alarm_vibrate", true);
    }

    static long snoozeUntil(Context ctx) {
        return prefs(ctx).getLong("v16_alarm_snooze_until", 0L);
    }

    static void save(Context ctx, boolean enabled, int hour, int minute,
                     boolean repeatDaily, int source, boolean fadeIn,
                     boolean vibrate) {
        prefs(ctx).edit()
                .putBoolean("v16_alarm_enabled", enabled)
                .putInt("v16_alarm_hour", clamp(hour, 0, 23))
                .putInt("v16_alarm_minute", clamp(minute, 0, 59))
                .putBoolean("v16_alarm_repeat", repeatDaily)
                .putInt("v16_alarm_source", clamp(source, SOURCE_SONG,
                        SOURCE_MOST))
                .putBoolean("v16_alarm_fade", fadeIn)
                .putBoolean("v16_alarm_vibrate", vibrate)
                .apply();
        schedule(ctx);
    }

    static void saveTrack(Context ctx, PlayerEngine.Track track) {
        if (track == null) {
            return;
        }
        prefs(ctx).edit()
                .putString("v16_alarm_track_id",
                        track.id == null ? "" : track.id)
                .putString("v16_alarm_track_title",
                        track.title == null ? "" : track.title)
                .putString("v16_alarm_track_artist",
                        track.artist == null ? "" : track.artist)
                .apply();
    }

    static void setEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit()
                .putBoolean("v16_alarm_enabled", enabled)
                .apply();
        schedule(ctx);
    }

    static void snooze(Context ctx, int minutes) {
        long until = System.currentTimeMillis()
                + Math.max(1, minutes) * 60_000L;
        prefs(ctx).edit().putLong("v16_alarm_snooze_until", until).apply();
        schedule(ctx);
    }

    static void clearSnooze(Context ctx) {
        prefs(ctx).edit().putLong("v16_alarm_snooze_until", 0L).apply();
    }

    /** Next fire time in epoch ms, or 0 when the alarm is off. */
    static long nextTriggerMs(Context ctx) {
        long snooze = snoozeUntil(ctx);
        if (snooze > System.currentTimeMillis()) {
            return snooze;
        }
        if (!enabled(ctx)) {
            return 0L;
        }
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour(ctx));
        cal.set(Calendar.MINUTE, minute(ctx));
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        return cal.getTimeInMillis();
    }

    /** (Re)schedule or cancel the system alarm to match settings. */
    static void schedule(Context ctx) {
        Context app = ctx.getApplicationContext();
        AlarmManager manager = (AlarmManager) app.getSystemService(
                Context.ALARM_SERVICE);
        if (manager == null) {
            return;
        }
        PendingIntent operation = fireIntent(app);
        long trigger = nextTriggerMs(app);
        if (trigger <= 0L) {
            manager.cancel(operation);
            DiagLog.log("wake alarm cancelled");
            return;
        }
        Intent show = new Intent(app, MainActivity.class);
        show.putExtra(EXTRA_OPEN_ALARM, true);
        show.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent showIntent = PendingIntent.getActivity(app, 1602,
                show, PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        try {
            manager.setAlarmClock(new AlarmManager.AlarmClockInfo(
                    trigger, showIntent), operation);
            DiagLog.log("wake alarm scheduled " + trigger);
        } catch (Throwable e) {
            // Fallback: exact-and-idle where permitted, else inexact.
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    manager.setExactAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, trigger, operation);
                } else {
                    manager.setExact(AlarmManager.RTC_WAKEUP, trigger,
                            operation);
                }
            } catch (Throwable ignored) {
                try {
                    manager.setAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, trigger, operation);
                } catch (Throwable ignoredAgain) {
                }
            }
        }
    }

    private static PendingIntent fireIntent(Context app) {
        Intent intent = new Intent(app, WakeAlarmReceiver.class);
        intent.setAction(ACTION_FIRE);
        return PendingIntent.getBroadcast(app, REQUEST_FIRE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    /** "7:00 AM" / Arabic "7:00 ص" for the saved time. */
    static String formatTime(Context ctx) {
        return formatTime(hour(ctx), minute(ctx));
    }

    static String formatTime(int hour24, int minute) {
        int h12 = hour24 % 12;
        if (h12 == 0) {
            h12 = 12;
        }
        return String.format(Locale.US, "%d:%02d %s", h12, minute,
                L10n.tr(hour24 < 12 ? "AM" : "PM"));
    }

    static String sourceLabel(Context ctx) {
        switch (source(ctx)) {
            case SOURCE_SONG: {
                String title = trackTitle(ctx);
                return title == null || title.isEmpty()
                        ? L10n.tr("A song") : title;
            }
            case SOURCE_FAVORITES:
                return L10n.tr("Favorites");
            case SOURCE_MOST:
                return L10n.tr("Most Played");
            case SOURCE_DAILY:
            default:
                return L10n.tr("Your Daily Mix");
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
