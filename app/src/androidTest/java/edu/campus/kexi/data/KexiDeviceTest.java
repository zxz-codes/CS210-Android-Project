package edu.campus.kexi.data;

import android.Manifest;
import android.app.PendingIntent;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.os.Build;
import android.os.SystemClock;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import edu.campus.kexi.core.Models.Course;
import edu.campus.kexi.core.Models.Place;
import edu.campus.kexi.core.Models.Session;
import edu.campus.kexi.core.Models.Task;
import edu.campus.kexi.core.TimeSource;

import static edu.campus.kexi.core.RecommendationEngine.MINUTE_MS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public class KexiDeviceTest {
    private TestContext context;
    private AppPrefs prefs;
    private TestClock clock;

    @Before public void setUp() {
        context = new TestContext(InstrumentationRegistry.getInstrumentation().getTargetContext());
        prefs = new AppPrefs(context);
        clock = new TestClock(context);
    }

    @After public void cleanUp() {
        context.clearTestStorage();
    }

    @Test public void validatesAndPersistsCourseAndTaskChangesAcrossRepositoryReopen() {
        Course course = course("移动应用", 600, 660);
        Course adjacent = course("数据库", 660, 720);
        Task task = task("  复习讲义  ", 15, Place.ANY);
        try (Repository repository = new Repository(context, false)) {
            repository.saveCourse(course);
            repository.saveCourse(adjacent);
            assertThrows(IllegalArgumentException.class,
                    () -> repository.saveCourse(course("重叠课程", 659, 700)));
            assertThrows(IllegalArgumentException.class,
                    () -> repository.saveCourse(course("起止颠倒", 700, 699)));
            assertThrows(IllegalArgumentException.class, () -> repository.saveCourse(course("  ", 1, 2)));
            assertThrows(IllegalArgumentException.class, () -> repository.saveTask(task("  ", 10, Place.ANY)));
            assertThrows(IllegalArgumentException.class, () -> repository.saveTask(task("太短", 0, Place.ANY)));
            assertThrows(IllegalArgumentException.class, () -> repository.saveTask(task("太长", 721, Place.ANY)));
            repository.saveTask(task);
            Task removed = task("删除此任务", 1, Place.OTHER);
            repository.saveTask(removed);
            repository.deleteTask(removed.id);
        }

        try (Repository reopened = new Repository(context, false)) {
            List<Course> courses = reopened.getCourses();
            assertEquals(2, courses.size());
            assertEquals(course.id, courses.get(0).id);
            assertEquals(adjacent.id, courses.get(1).id);
            course.room = "A302";
            assertEquals(course.id, reopened.saveCourse(course));
            reopened.deleteCourse(adjacent.id);
            assertEquals(1, reopened.getTasks().size());
            Task original = reopened.getTask(task.id);
            assertEquals("复习讲义", original.title);
            original.title = "复习 Java 讲义";
            original.deadlineMillis = clock.nowMillis() + 60 * MINUTE_MS;
            assertEquals(task.id, reopened.saveTask(original));
        }

        try (Repository reopened = new Repository(context, false)) {
            assertEquals(1, reopened.getCourses().size());
            assertEquals("A302", reopened.getCourses().get(0).room);
            assertEquals("复习 Java 讲义", reopened.getTask(task.id).title);
            assertEquals(Long.valueOf(clock.nowMillis() + 60 * MINUTE_MS), reopened.getTask(task.id).deadlineMillis);
        }
    }

    @Test public void demoResetRetainsRealDataAndPreferences() {
        prefs.setTravelMinutes(37);
        prefs.setCurrentPlace(Place.DORM);
        prefs.setNotificationsEnabled(false);
        Task personal = task("真实待办", 7, Place.DORM);
        try (Repository real = new Repository(context, false)) {
            real.saveTask(personal);
            real.seedDemoIfEmpty(clock.nowMillis());
            assertEquals(1, real.getTasks().size());
        }

        prefs.setDemo(true);
        assertEquals(10, prefs.travelMinutes());
        assertEquals(Place.TEACHING, prefs.currentPlace());
        assertTrue(prefs.notificationsEnabled());
        prefs.setTravelMinutes(15);
        prefs.setCurrentPlace(Place.LIBRARY);
        long setBefore = SystemClock.elapsedRealtime();
        prefs.setDemoTime(clock.nowMillis());
        long setAfter = SystemClock.elapsedRealtime();
        long readBefore = SystemClock.elapsedRealtime();
        long simulated = prefs.nowMillis();
        long readAfter = SystemClock.elapsedRealtime();
        assertTrue(simulated >= clock.nowMillis() + readBefore - setAfter);
        assertTrue(simulated <= clock.nowMillis() + readAfter - setBefore);

        try (Repository demo = new Repository(context, true)) {
            demo.seedDemoIfEmpty(clock.nowMillis());
            int seededCount = demo.getTasks().size();
            assertTrue(seededCount > 1);
            assertEquals(3, demo.getSessions().size());
            demo.seedDemoIfEmpty(clock.nowMillis());
            assertEquals(seededCount, demo.getTasks().size());
            demo.saveTask(task("仅在演示模式", 3, Place.ANY));
            demo.resetDemo(clock.nowMillis());
            assertEquals(seededCount, demo.getTasks().size());
            assertFalse(demo.getTasks().stream().anyMatch(item -> item.title.equals("仅在演示模式")));
        }
        prefs.resetDemoPreferences();
        assertEquals(10, prefs.travelMinutes());
        assertEquals(Place.TEACHING, prefs.currentPlace());
        prefs.setDemo(false);
        assertEquals(37, prefs.travelMinutes());
        assertEquals(Place.DORM, prefs.currentPlace());
        assertFalse(prefs.notificationsEnabled());
        try (Repository reopened = new Repository(context, false)) {
            assertEquals(1, reopened.getTasks().size());
            assertEquals("真实待办", reopened.getTask(personal.id).title);
        }
    }

    @Test public void rechecksStaleRecommendationsAndConfirmsCrossAreaArrival() {
        prefs.setDemo(true);
        Task strict = task("跨区刚好够时", 20, Place.LIBRARY);
        Task quick = task("归还借书", 10, Place.LIBRARY);
        try (Repository demo = new Repository(context, true)) {
            demo.saveCourse(course("下一节课", 650, 740));
            demo.saveTask(strict);
            demo.saveTask(quick);
        }
        FocusController focus = controller();
        assertTrue(focus.check(strict.id).requiresArrival);
        assertNull(focus.check(strict.id).reason);
        clock.advance(1_000);
        assertNotNull(focus.check(strict.id).reason);
        assertThrows(IllegalStateException.class, () -> focus.start(strict.id, false));
        assertThrows(IllegalStateException.class, () -> focus.start(quick.id, false));
        assertEquals(Place.TEACHING, prefs.currentPlace());
        assertNull(focus.active());

        clock.advance(10 * MINUTE_MS);
        Session session = focus.start(quick.id, true);
        assertEquals(Place.LIBRARY, prefs.currentPlace());
        assertEquals(Place.LIBRARY, session.place);
        assertEquals(quick.id, session.taskId);
        focus.finish(false);
    }

    @Test public void pausesResumesReopensAndCompletesWithAStoredSnapshot() {
        prefs.setDemo(true);
        Task task = saveTask("完成课堂笔记", 3);
        Task another = saveTask("另一个任务", 3);
        FocusController focus = controller();
        Session started = focus.start(task.id, false);
        assertThrows(IllegalStateException.class, () -> focus.start(another.id, false));
        assertThrows(IllegalStateException.class, () -> prefs.setDemo(false));
        assertThrows(IllegalStateException.class, () -> prefs.setDemoTime(clock.nowMillis() + MINUTE_MS));

        clock.advance(20_000);
        assertEquals(Session.PAUSED, focus.pause().state);
        clock.advance(2 * MINUTE_MS);
        assertEquals(20_000, focus.elapsedMs(focus.active()));
        assertEquals(Session.RUNNING, focus.resume().state);

        clock.advance(50_000);
        FocusController reopened = new FocusController(context, new AppPrefs(context), clock, () -> clock.boot);
        assertEquals(started.id, reopened.active().id);
        assertEquals(Session.RUNNING, reopened.active().state);
        assertEquals(70_000, reopened.elapsedMs(reopened.active()));
        Session done = reopened.finish(true);
        assertEquals(Session.COMPLETED, done.state);
        assertEquals(70_000, done.accumulatedMs);
        assertNull(reopened.active());
        try (Repository repository = new Repository(context, true)) {
            assertTrue(repository.getTask(task.id).completed);
            assertEquals(clock.nowMillis(), repository.getTask(task.id).completedAt);
            assertFalse(repository.getTask(another.id).completed);
            repository.deleteTask(task.id);
            assertNull(repository.getTask(task.id));
            assertEquals("完成课堂笔记", repository.getSessions().get(0).taskTitle);
            assertEquals(3, repository.getSessions().get(0).estimateMinutes);
        }
    }

    @Test public void bootCountChangeRestoresLastCheckpointAsPaused() {
        prefs.setDemo(true);
        Task task = saveTask("重启恢复", 2);
        FocusController focus = controller();
        Session session = focus.start(task.id, false);
        clock.advance(17_000);
        focus.checkpoint();
        clock.now += 3 * MINUTE_MS;
        clock.elapsed = 1_000;
        clock.boot++;

        FocusController reopened = controller();
        Session recovered = reopened.active();
        assertEquals(session.id, recovered.id);
        assertEquals(Session.PAUSED, recovered.state);
        assertEquals(17_000, reopened.elapsedMs(recovered));
        assertTrue(reopened.recoveredAfterReboot(recovered));
        clock.advance(9_000);
        assertEquals(17_000, reopened.elapsedMs(reopened.active()));
        reopened.resume();
        clock.advance(2_000);
        assertEquals(19_000, reopened.elapsedMs(reopened.active()));
        reopened.finish(false);
    }

    @Test public void demoOverrunRemindsOnceAndStoppingKeepsTaskOpen() {
        prefs.setDemo(true);
        Task task = saveTask("预计一分钟", 1);
        FocusController focus = controller();
        focus.start(task.id, false);
        clock.advance(59_000);
        assertTrue(focus.pollDemoReminders().isEmpty());
        clock.advance(1_000);
        assertEquals(1, focus.pollDemoReminders().size());
        assertTrue(controller().pollDemoReminders().isEmpty());
        clock.advance(10_000);
        assertEquals(Session.RUNNING, focus.active().state);
        assertEquals(70_000, focus.elapsedMs(focus.active()));
        try (Repository repository = new Repository(context, true)) {
            assertFalse(repository.getTask(task.id).completed);
        }
        assertEquals(Session.STOPPED, focus.finish(false).state);
        assertTrue(focus.pollDemoReminders().isEmpty());
        try (Repository repository = new Repository(context, true)) {
            assertFalse(repository.getTask(task.id).completed);
            assertEquals(70_000, repository.getSessions().get(0).accumulatedMs);
        }
    }

    @Test public void demoClassReminderIncludesTravelAndSafetyAndDoesNotRepeat() {
        prefs.setDemo(true);
        Task task = task("图书馆复习", 10, Place.LIBRARY);
        try (Repository demo = new Repository(context, true)) {
            demo.saveCourse(course("下一节课", 650, 740));
            demo.saveTask(task);
        }
        FocusController focus = controller();
        focus.start(task.id, true);
        clock.advance(10 * MINUTE_MS);
        assertEquals(1, focus.pollDemoReminders().size());
        clock.advance(20 * MINUTE_MS - 1);
        assertTrue(focus.pollDemoReminders().isEmpty());
        clock.advance(1);
        List<String> classReminder = focus.pollDemoReminders();
        assertEquals(1, classReminder.size());
        assertTrue(classReminder.get(0).contains("15 分钟赶课"));
        assertTrue(controller().pollDemoReminders().isEmpty());
        focus.finish(false);
    }

    @Test public void deniedNotificationPermissionLeavesRealModeFocusAvailable() {
        assumeTrue(Build.VERSION.SDK_INT >= 33);
        context.denyNotifications = true;
        assertEquals(PackageManager.PERMISSION_DENIED,
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS));
        assertTrue(prefs.notificationsEnabled());
        Task task = saveTask("关闭系统通知后仍可计时", 1);
        FocusController focus = controller();
        assertNull(focus.check(task.id).reason);
        int permissionsBefore = context.notificationChecks;
        assertEquals(Session.RUNNING, focus.start(task.id, false).state);
        focus.refreshReminders();
        assertTrue(context.notificationChecks > permissionsBefore);
        Intent reminder = new Intent(context, ReminderReceiver.class).setAction(FocusReminders.ACTION);
        assertNull(PendingIntent.getBroadcast(context, 101, reminder,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE));
        clock.advance(70_000);
        assertEquals(70_000, focus.elapsedMs(focus.active()));
        assertEquals(Session.COMPLETED, focus.finish(true).state);
        try (Repository repository = new Repository(context, false)) {
            assertTrue(repository.getTask(task.id).completed);
        }
    }

    private FocusController controller() {
        return new FocusController(context, prefs, clock, () -> clock.boot);
    }

    private Task saveTask(String title, int minutes) {
        Task task = task(title, minutes, Place.ANY);
        try (Repository repository = new Repository(context, prefs.isDemo())) {
            repository.saveTask(task);
        }
        return task;
    }

    private static Course course(String title, int start, int end) {
        Course course = new Course();
        course.title = title;
        course.dayOfWeek = 4;
        course.startMinute = start;
        course.endMinute = end;
        return course;
    }

    private static Task task(String title, int minutes, Place place) {
        Task task = new Task();
        task.title = title;
        task.estimateMinutes = minutes;
        task.place = place;
        return task;
    }

    private static final class TestClock implements TimeSource {
        long now = AppPrefs.defaultDemoTime();
        long elapsed = SystemClock.elapsedRealtime();
        int boot;

        TestClock(Context context) { boot = AppPrefs.bootCount(context); }

        @Override public long nowMillis() { return now; }
        @Override public long elapsedMillis() { return elapsed; }

        void advance(long millis) {
            now += millis;
            elapsed += millis;
        }
    }

    private static final class TestContext extends ContextWrapper {
        private final String prefix = "kexi_test_" + SystemClock.elapsedRealtimeNanos() + "_";
        private final Set<String> databases = new HashSet<>();
        private final Set<String> preferences = new HashSet<>();
        boolean denyNotifications;
        int notificationChecks;

        TestContext(Context base) { super(base); }

        @Override public Context getApplicationContext() { return this; }

        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            preferences.add(prefix + name);
            return super.getSharedPreferences(prefix + name, mode);
        }

        @Override public File getDatabasePath(String name) {
            databases.add(prefix + name);
            return super.getDatabasePath(prefix + name);
        }

        @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                                                              SQLiteDatabase.CursorFactory factory) {
            databases.add(prefix + name);
            return super.openOrCreateDatabase(prefix + name, mode, factory);
        }

        @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                SQLiteDatabase.CursorFactory factory, DatabaseErrorHandler errorHandler) {
            databases.add(prefix + name);
            return super.openOrCreateDatabase(prefix + name, mode, factory, errorHandler);
        }

        @Override public int checkSelfPermission(String permission) {
            if (Manifest.permission.POST_NOTIFICATIONS.equals(permission)) {
                notificationChecks++;
                if (denyNotifications) return PackageManager.PERMISSION_DENIED;
            }
            return super.checkSelfPermission(permission);
        }

        void clearTestStorage() {
            for (String name : databases) super.deleteDatabase(name);
            for (String name : preferences) super.deleteSharedPreferences(name);
        }
    }
}
