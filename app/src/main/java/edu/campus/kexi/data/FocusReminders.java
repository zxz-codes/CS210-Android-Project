package edu.campus.kexi.data;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import edu.campus.kexi.R;
import edu.campus.kexi.core.Models.Session;
import edu.campus.kexi.core.RecommendationEngine;
import edu.campus.kexi.core.TimeSource;
import edu.campus.kexi.ui.MainActivity;

/** Shares reminder calculation between the simulated clock and native alarms. */
final class FocusReminders {
    static final String ACTION = "edu.campus.kexi.FOCUS_REMINDER";
    static final String SESSION = "focus_session";
    static final String KIND = "focus_kind";
    static final String OCCURRENCE = "focus_occurrence";
    private static final String CHANNEL = "focus";

    private enum Kind {
        ESTIMATE(101, AlarmManager.ELAPSED_REALTIME_WAKEUP, "已到预计耗时"),
        CLASS(102, AlarmManager.RTC_WAKEUP, "该准备去上课了");

        final int id;
        final int alarmType;
        final String title;

        Kind(int id, int alarmType, String title) {
            this.id = id;
            this.alarmType = alarmType;
            this.title = title;
        }
    }

    private static final class Event {
        final Kind kind;
        final long sessionId;
        final long triggerAt;
        final long occurrence;
        final String message;

        Event(Kind kind, long sessionId, long triggerAt, long occurrence, String message) {
            this.kind = kind;
            this.sessionId = sessionId;
            this.triggerAt = triggerAt;
            this.occurrence = occurrence;
            this.message = message;
        }

        String sentKey() {
            String base = "focus." + sessionId + "." + kind.name();
            return kind == Kind.CLASS ? base + "." + occurrence : base;
        }
    }

    private final Context context;
    private final AppPrefs prefs;
    private final TimeSource clock;

    FocusReminders(Context context, AppPrefs prefs, TimeSource clock) {
        this.context = context;
        this.prefs = prefs;
        this.clock = clock;
    }

    void adjust(Repository repo, Session session) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        boolean enabled = running(session) && mayNotify(notifications);
        if (!enabled) {
            for (Kind kind : Kind.values()) {
                cancelAlarm(alarms, kind);
                if (notifications != null) notifications.cancel(kind.id);
            }
            return;
        }
        if (alarms == null) return;

        for (Kind kind : Kind.values()) {
            Event event = plan(repo, session, kind);
            if (event == null || repo.hasMetadata(event.sentKey())) {
                cancelAlarm(alarms, kind);
                continue;
            }
            Intent intent = reminderIntent()
                    .putExtra(KIND, kind.name())
                    .putExtra(SESSION, event.sessionId)
                    .putExtra(OCCURRENCE, event.occurrence);
            PendingIntent pending = PendingIntent.getBroadcast(context, kind.id, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            alarms.setAndAllowWhileIdle(kind.alarmType, event.triggerAt, pending);
        }
    }

    List<String> pollDemo(Repository repo, Session session) {
        if (!running(session)) return Collections.emptyList();
        List<String> messages = new ArrayList<>(Kind.values().length);
        for (Kind kind : Kind.values()) {
            Event event = plan(repo, session, kind);
            if (markWhenDue(repo, event)) messages.add(kind.title + " · " + event.message);
        }
        return messages;
    }

    void deliver(Repository repo, Session session, String name, long sessionId, long occurrence) {
        if (!running(session) || session.id != sessionId || name == null) return;
        Kind kind;
        try {
            kind = Kind.valueOf(name);
        } catch (IllegalArgumentException ignored) {
            return;
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!mayNotify(manager)) return;
        Event event = plan(repo, session, kind);
        if (event == null || event.occurrence != occurrence || !markWhenDue(repo, event)) return;

        Intent launch = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(context, 0, launch,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(kind.title)
                .setContentText(event.message)
                .setStyle(new Notification.BigTextStyle().bigText(event.message))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(tap)
                .build();
        try {
            manager.notify(kind.id, notification);
        } catch (SecurityException ignored) {
            // The system permission may change between the check and posting.
        }
    }

    private Event plan(Repository repo, Session session, Kind kind) {
        if (kind == Kind.ESTIMATE) {
            long estimate = session.estimateMinutes * RecommendationEngine.MINUTE_MS;
            long target = session.runningSinceElapsed + Math.max(0L, estimate - session.accumulatedMs);
            return new Event(kind, session.id, target, target, session.taskTitle + "已计满 "
                    + session.estimateMinutes + " 分钟。可以继续计时或结束专注。");
        }

        long now = clock.nowMillis();
        int travel = prefs.travelMinutes();
        RecommendationEngine.Result result = RecommendationEngine.evaluate(now, ZoneId.systemDefault(),
                session.place, repo.getCourses(), Collections.emptyList(), travel);
        if (result.nextCourse == null || result.nextCourseStartMillis <= now) return null;
        int toClass = RecommendationEngine.travelBetween(session.place, result.nextCourse.place, travel);
        int leaveMinutes = toClass + RecommendationEngine.SAFETY_MINUTES;
        long start = result.nextCourseStartMillis;
        return new Event(kind, session.id, start - leaveMinutes * RecommendationEngine.MINUTE_MS,
                start, "「" + result.nextCourse.title + "」即将开始，请预留 " + leaveMinutes
                        + " 分钟赶课。");
    }

    private boolean markWhenDue(Repository repo, Event event) {
        if (event == null) return false;
        long now = event.kind == Kind.ESTIMATE ? clock.elapsedMillis() : clock.nowMillis();
        if (now < event.triggerAt || (event.kind == Kind.CLASS && now >= event.occurrence)
                || repo.hasMetadata(event.sentKey())) return false;
        repo.putMetadata(event.sentKey());
        return true;
    }

    private static boolean running(Session session) {
        return session != null && Session.RUNNING.equals(session.state);
    }

    private boolean mayNotify(NotificationManager manager) {
        if (manager == null || !prefs.notificationsEnabled()
                || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED)
                || !manager.areNotificationsEnabled()) return false;
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "专注与赶课提醒",
                NotificationManager.IMPORTANCE_DEFAULT));
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        return channel != null && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    private Intent reminderIntent() {
        return new Intent(context, ReminderReceiver.class).setAction(ACTION);
    }

    private void cancelAlarm(AlarmManager alarms, Kind kind) {
        PendingIntent pending = PendingIntent.getBroadcast(context, kind.id, reminderIntent(),
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pending == null) return;
        if (alarms != null) alarms.cancel(pending);
        pending.cancel();
    }
}
