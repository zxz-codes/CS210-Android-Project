package edu.campus.kexi.data;

import android.content.Context;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.function.IntSupplier;
import edu.campus.kexi.core.Models.Place;
import edu.campus.kexi.core.Models.Session;
import edu.campus.kexi.core.Models.Task;
import edu.campus.kexi.core.RecommendationEngine;
import edu.campus.kexi.core.TimeSource;

/** Reads persisted focus state and applies each transition in a single database transaction. */
public final class FocusController {
    private final Context context;
    private final AppPrefs prefs;
    private final TimeSource clock;
    private final IntSupplier bootCount;
    private final FocusReminders reminders;

    public FocusController(Context context, AppPrefs prefs) {
        this(context, prefs, prefs, () -> AppPrefs.bootCount(context));
    }

    FocusController(Context context, AppPrefs prefs, TimeSource clock, IntSupplier bootCount) {
        this.context = context.getApplicationContext();
        this.prefs = prefs;
        this.clock = clock;
        this.bootCount = bootCount;
        reminders = new FocusReminders(this.context, prefs, clock);
    }

    public static final class Check {
        public final Task task;
        public final Place place;
        public final boolean requiresArrival;
        /** Null when the task still fits. */
        public final String reason;

        private Check(Task task, Place place, boolean requiresArrival, String reason) {
            this.task = task;
            this.place = place;
            this.requiresArrival = requiresArrival;
            this.reason = reason;
        }
    }

    public Check check(long taskId) {
        try (Repository repo = open()) {
            return repo.inTransaction(() -> check(repo, taskId, false));
        }
    }

    private Check check(Repository repo, long taskId, boolean arrived) {
        Task task = repo.getTask(taskId);
        if (task == null) return new Check(null, null, false, "该任务已不存在");
        Place from = prefs.currentPlace();
        Place destination = task.place == Place.ANY ? from : task.place;
        if (restore(repo, bootCount.getAsInt(), clock.elapsedMillis()) != null)
            return new Check(task, destination, false, "请先结束当前专注会话");
        if (task.completed) return new Check(task, destination, false, "任务已完成");
        if (arrived && from != destination) {
            prefs.setCurrentPlace(destination);
            from = destination;
        }
        RecommendationEngine.Result result = RecommendationEngine.evaluate(clock.nowMillis(),
                ZoneId.systemDefault(), from, repo.getCourses(), Collections.singletonList(task),
                prefs.travelMinutes());
        return new Check(task, destination, from != destination, result.rejections.get(task.id));
    }

    public Session start(long taskId, boolean arrived) {
        Session session;
        try (Repository repo = open()) {
            session = repo.inTransaction(() -> {
                Check check = check(repo, taskId, arrived);
                if (check.reason != null) throw new IllegalStateException(check.reason);
                if (check.requiresArrival)
                    throw new IllegalStateException("请到达" + check.place.label() + "后再开始");
                Session started = new Session();
                started.taskId = check.task.id;
                started.taskTitle = check.task.title;
                started.estimateMinutes = check.task.estimateMinutes;
                started.place = check.place;
                started.startedAt = clock.nowMillis();
                begin(started);
                repo.saveSession(started);
                return started;
            });
        }
        refreshReminders();
        return session;
    }

    public Session active() {
        try (Repository repo = open()) {
            return restore(repo, bootCount.getAsInt(), clock.elapsedMillis());
        }
    }

    public Session pause() {
        Session session;
        try (Repository repo = open()) {
            session = repo.inTransaction(() -> {
                Session current = requireActive(repo);
                if (!Session.RUNNING.equals(current.state))
                    throw new IllegalStateException("当前会话已暂停");
                freeze(current);
                current.state = Session.PAUSED;
                repo.saveSession(current);
                return current;
            });
        }
        refreshReminders();
        return session;
    }

    public Session resume() {
        Session session;
        try (Repository repo = open()) {
            session = repo.inTransaction(() -> {
                Session current = requireActive(repo);
                if (!Session.PAUSED.equals(current.state))
                    throw new IllegalStateException("当前会话正在计时");
                begin(current);
                repo.saveSession(current);
                repo.removeMetadata(rebootKey(current));
                return current;
            });
        }
        refreshReminders();
        return session;
    }

    public Session finish(boolean completed) {
        Session session;
        try (Repository repo = open()) {
            session = repo.inTransaction(() -> {
                Session current = requireActive(repo);
                freeze(current);
                repo.finishSession(current, completed, clock.nowMillis());
                return current;
            });
        }
        refreshReminders();
        return session;
    }

    public long elapsedMs(Session session) {
        if (session == null) return 0;
        if (!Session.RUNNING.equals(session.state)) return session.accumulatedMs;
        long elapsed = clock.elapsedMillis();
        if (needsRecovery(session, bootCount.getAsInt(), elapsed)) return session.checkpointMs;
        return session.accumulatedMs + (elapsed - session.runningSinceElapsed);
    }

    public void checkpoint() {
        try (Repository repo = open()) {
            repo.inTransaction(() -> {
                Session session = restore(repo, bootCount.getAsInt(), clock.elapsedMillis());
                if (session != null && Session.RUNNING.equals(session.state)) {
                    long elapsed = elapsedMs(session);
                    if (elapsed != session.checkpointMs) {
                        session.checkpointMs = elapsed;
                        repo.saveSession(session);
                    }
                }
                return null;
            });
        }
        prefs.checkpointClock();
    }

    public boolean recoveredAfterReboot(Session session) {
        if (session == null || !Session.PAUSED.equals(session.state)) return false;
        try (Repository repo = open()) {
            return repo.hasMetadata(rebootKey(session));
        }
    }

    public void refreshReminders() {
        if (prefs.isDemo()) return;
        try (Repository repo = open()) {
            reminders.adjust(repo, restore(repo, bootCount.getAsInt(), clock.elapsedMillis()));
        }
    }

    public List<String> pollDemoReminders() {
        if (!prefs.isDemo() || !prefs.notificationsEnabled()) return Collections.emptyList();
        try (Repository repo = open()) {
            return repo.inTransaction(() -> reminders.pollDemo(repo,
                    restore(repo, bootCount.getAsInt(), clock.elapsedMillis())));
        }
    }

    void onReminder(String kind, long sessionId, long event) {
        if (prefs.isDemo()) return;
        try (Repository repo = open()) {
            repo.inTransaction(() -> {
                reminders.deliver(repo, restore(repo, bootCount.getAsInt(), clock.elapsedMillis()),
                        kind, sessionId, event);
                return null;
            });
        }
    }

    private Repository open() {
        return new Repository(context, prefs.isDemo());
    }

    private Session requireActive(Repository repo) {
        Session session = restore(repo, bootCount.getAsInt(), clock.elapsedMillis());
        if (session == null) throw new IllegalStateException("没有未结束的专注会话");
        return session;
    }

    private void begin(Session session) {
        session.state = Session.RUNNING;
        session.runningSinceElapsed = clock.elapsedMillis();
        session.bootCount = bootCount.getAsInt();
    }

    private void freeze(Session session) {
        session.accumulatedMs = elapsedMs(session);
        session.checkpointMs = session.accumulatedMs;
        session.runningSinceElapsed = 0L;
    }

    static Session restore(Repository repo, int bootCount, long elapsed) {
        Session session = repo.getActiveSession();
        if (!needsRecovery(session, bootCount, elapsed)) return session;
        return repo.inTransaction(() -> {
            Session latest = repo.getActiveSession();
            if (!needsRecovery(latest, bootCount, elapsed)) return latest;
            latest.accumulatedMs = latest.checkpointMs;
            latest.runningSinceElapsed = 0L;
            latest.bootCount = bootCount;
            latest.state = Session.PAUSED;
            repo.saveSession(latest);
            repo.putMetadata(rebootKey(latest));
            return latest;
        });
    }

    private static boolean needsRecovery(Session session, int bootCount, long elapsed) {
        return session != null && Session.RUNNING.equals(session.state)
                && (session.bootCount != bootCount || elapsed < session.runningSinceElapsed);
    }

    private static String rebootKey(Session session) { return "focus." + session.id + ".reboot"; }
}
