package com.belal.rustmusic;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Wake-up alarm receiver (v0.16.0). Fires playback through the
 * foreground PlaybackService (so it starts from a cold process and
 * keeps playing with the screen off), handles snooze/dismiss/stop
 * from the alarm notification, and reschedules after boot or a
 * clock/timezone change.
 */
public class WakeAlarmReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if (action == null) {
            action = "";
        }
        DiagLog.log("wake alarm receiver " + action);
        switch (action) {
            case Intent.ACTION_BOOT_COMPLETED:
            case Intent.ACTION_TIME_CHANGED:
            case Intent.ACTION_TIMEZONE_CHANGED:
                WakeAlarm.schedule(context);
                break;
            case WakeAlarm.ACTION_FIRE: {
                WakeAlarm.clearSnooze(context);
                if (!WakeAlarm.repeatDaily(context)) {
                    // One-shot alarm: turn itself off after firing.
                    WakeAlarm.setEnabled(context, false);
                } else {
                    WakeAlarm.schedule(context);
                }
                Intent service = new Intent(context,
                        PlaybackService.class);
                service.setAction(PlaybackService.ACTION_ALARM_FIRE);
                try {
                    if (Build.VERSION.SDK_INT
                            >= Build.VERSION_CODES.O) {
                        context.startForegroundService(service);
                    } else {
                        context.startService(service);
                    }
                } catch (Throwable e) {
                    // Background-start refusal: play in-process anyway;
                    // the engine raises its own foreground service.
                    PlayerEngine.get(context).startWakeAlarm();
                }
                break;
            }
            case WakeAlarm.ACTION_SNOOZE: {
                int minutes = intent.getIntExtra(
                        WakeAlarm.EXTRA_SNOOZE_MINUTES, 5);
                PlayerEngine.get(context).stopWakeAlarm(true);
                cancelAlarmNotification(context);
                WakeAlarm.snooze(context, minutes);
                break;
            }
            case WakeAlarm.ACTION_DISMISS:
                // Keep the music playing at full volume.
                PlayerEngine.get(context).dismissWakeAlarm();
                cancelAlarmNotification(context);
                break;
            case WakeAlarm.ACTION_STOP:
                PlayerEngine.get(context).stopWakeAlarm(true);
                cancelAlarmNotification(context);
                WakeAlarm.schedule(context);
                break;
            default:
                break;
        }
    }

    static void cancelAlarmNotification(Context context) {
        try {
            NotificationManager manager = (NotificationManager)
                    context.getSystemService(
                            Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.cancel(PlaybackService.ALARM_NOTIFICATION_ID);
            }
        } catch (Throwable ignored) {
        }
    }
}
