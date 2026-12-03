package edu.campus.kexi.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import edu.campus.kexi.core.Models.Course;
import edu.campus.kexi.core.Models.Task;
import edu.campus.kexi.core.Models.Session;
import edu.campus.kexi.core.Models.Place;

/** SQLite 是唯一数据真相；真实/演示库物理隔离，不使用 destructive migration。 */
public final class Repository implements AutoCloseable {
    private final Helper helper;
    private final boolean demo;
    public Repository(Context context, boolean demo) {
        this.demo = demo;
        helper = new Helper(context.getApplicationContext(), demo ? "kexi_demo.db" : "kexi_real.db");
    }
    public boolean isDemo() { return demo; }
    private SQLiteDatabase db() { return helper.getWritableDatabase(); }
    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context, String name) { super(context, name, null, 1); }
        @Override public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true); }
        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE courses (id INTEGER PRIMARY KEY AUTOINCREMENT,title TEXT NOT NULL,room TEXT NOT NULL,day_of_week INTEGER NOT NULL,start_minute INTEGER NOT NULL,end_minute INTEGER NOT NULL,place TEXT NOT NULL)");
            db.execSQL("CREATE TABLE tasks (id INTEGER PRIMARY KEY AUTOINCREMENT,title TEXT NOT NULL,estimate_minutes INTEGER NOT NULL,priority INTEGER NOT NULL,deadline INTEGER,place TEXT NOT NULL,completed INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL,completed_at INTEGER NOT NULL DEFAULT 0)");
            // 故意保留任务快照与逻辑 task_id：删除任务不会删除历史专注记录。
            db.execSQL("CREATE TABLE sessions (id INTEGER PRIMARY KEY AUTOINCREMENT,task_id INTEGER NOT NULL,task_title TEXT NOT NULL,estimate_minutes INTEGER NOT NULL,state TEXT NOT NULL,accumulated_ms INTEGER NOT NULL,running_since INTEGER NOT NULL,boot_count INTEGER NOT NULL,started_at INTEGER NOT NULL,ended_at INTEGER NOT NULL,checkpoint_ms INTEGER NOT NULL,place TEXT NOT NULL)");
            db.execSQL("CREATE UNIQUE INDEX one_active_session ON sessions((1)) WHERE state IN ('RUNNING','PAUSED')");
            db.execSQL("CREATE TABLE metadata (key TEXT PRIMARY KEY,value TEXT NOT NULL)");
        }
        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            throw new IllegalStateException("尚未定义数据库版本迁移：" + oldVersion + " → " + newVersion);
        }
    }
    public synchronized List<Course> getCourses() {
        List<Course> out = new ArrayList<>();
        try (Cursor c = db().query("courses", null, null, null, null, null, "day_of_week,start_minute,id")) {
            while (c.moveToNext()) out.add(readCourse(c));
        }
        return out;
    }
    public synchronized long saveCourse(Course course) {
        if (course == null) throw new IllegalArgumentException("课程不能为空");
        course.title = text(course.title, "课程名称");
        if (course.dayOfWeek < 1 || course.dayOfWeek > 7 || course.startMinute < 0 || course.endMinute > 1440 || course.startMinute >= course.endMinute)
            throw new IllegalArgumentException("请设置同一天内有效的开始和结束时间");
        if (course.place == null || course.place == Place.ANY) throw new IllegalArgumentException("请选择课程所在区域");
        SQLiteDatabase db = db(); db.beginTransaction();
        try {
            try (Cursor c = db.rawQuery("SELECT id FROM courses WHERE day_of_week=? AND start_minute<? AND end_minute>? AND id<>? LIMIT 1", new String[]{""+course.dayOfWeek,""+course.endMinute,""+course.startMinute,""+course.id})) {
                if (c.moveToFirst()) throw new IllegalArgumentException("该时间与已有课程重叠，请调整起止时间");
            }
            ContentValues values = new ContentValues();
            values.put("title", course.title); values.put("room", course.room == null ? "" : course.room.trim());
            values.put("day_of_week", course.dayOfWeek); values.put("start_minute", course.startMinute);
            values.put("end_minute", course.endMinute); values.put("place", course.place.name());
            course.id = upsert(db, "courses", course.id, values);
            db.setTransactionSuccessful(); return course.id;
        } finally { db.endTransaction(); }
    }
    public synchronized void deleteCourse(long id) { db().delete("courses", "id=?", new String[]{""+id}); }
    public synchronized List<Task> getTasks() {
        List<Task> out = new ArrayList<>();
        try (Cursor c = db().query("tasks", null, null, null, null, null, "completed,created_at DESC,id DESC")) {
            while (c.moveToNext()) out.add(readTask(c));
        }
        return out;
    }
    public synchronized Task getTask(long id) {
        try (Cursor c = db().query("tasks", null, "id=?", new String[]{""+id}, null, null, null)) {
            return c.moveToFirst() ? readTask(c) : null;
        }
    }
    public synchronized long saveTask(Task task) {
        if (task == null) throw new IllegalArgumentException("任务不能为空");
        task.title = text(task.title, "任务标题");
        if (task.estimateMinutes < 1 || task.estimateMinutes > 720) throw new IllegalArgumentException("预计耗时应为 1–720 分钟");
        if (task.priority < 1 || task.priority > 3 || task.place == null) throw new IllegalArgumentException("请选择优先级和地点");
        if (task.createdAt == 0) task.createdAt = System.currentTimeMillis();
        ContentValues v = new ContentValues();
        v.put("title", task.title); v.put("estimate_minutes", task.estimateMinutes); v.put("priority", task.priority);
        if (task.deadlineMillis == null) v.putNull("deadline"); else v.put("deadline", task.deadlineMillis);
        v.put("place", task.place.name()); v.put("completed", task.completed ? 1 : 0);
        v.put("created_at", task.createdAt); v.put("completed_at", task.completedAt);
        return inTransaction(() -> {
            if (task.id != 0) ensureNotActive(task.id);
            task.id = upsert(db(), "tasks", task.id, v);
            return task.id;
        });
    }
    public synchronized void setTaskCompleted(long id, boolean completed, long now) {
        inTransaction(() -> {
            ensureNotActive(id);
            markTask(id, completed, now);
            return null;
        });
    }
    private void markTask(long id, boolean completed, long now) {
        ContentValues v = new ContentValues(); v.put("completed", completed ? 1 : 0); v.put("completed_at", completed ? now : 0);
        db().update("tasks", v, "id=?", new String[]{""+id});
    }
    public synchronized void deleteTask(long id) {
        inTransaction(() -> {
            ensureNotActive(id);
            db().delete("tasks", "id=?", new String[]{""+id});
            return null;
        });
    }
    private void ensureNotActive(long taskId) {
        Session s = getActiveSession();
        if (s != null && s.taskId == taskId) throw new IllegalStateException("请先结束该任务的专注会话，再编辑或删除任务");
    }
    public synchronized List<Session> getSessions() {
        List<Session> out = new ArrayList<>();
        try (Cursor c = db().query("sessions", null, null, null, null, null, "started_at DESC,id DESC")) {
            while (c.moveToNext()) out.add(readSession(c));
        }
        return out;
    }
    public synchronized Session getActiveSession() {
        try (Cursor c = db().query("sessions", null, "state IN ('RUNNING','PAUSED')", null, null, null, "id DESC", "1")) {
            return c.moveToFirst() ? readSession(c) : null;
        }
    }
    public synchronized long saveSession(Session s) {
        if (s == null || s.state == null || s.place == null) throw new IllegalArgumentException("会话数据不完整");
        if (!s.isOpen() && !Session.COMPLETED.equals(s.state) && !Session.STOPPED.equals(s.state))
            throw new IllegalArgumentException("未知会话状态");
        if (s.accumulatedMs < 0 || s.checkpointMs < 0) throw new IllegalArgumentException("专注时长不能小于零");
        SQLiteDatabase db = db(); db.beginTransaction();
        try {
            Session other = getActiveSession();
            if (other != null && other.id != s.id && s.isOpen())
                throw new IllegalStateException("请先结束当前专注会话");
            ContentValues v = new ContentValues();
            v.put("task_id", s.taskId); v.put("task_title", s.taskTitle); v.put("estimate_minutes", s.estimateMinutes);
            v.put("state", s.state); v.put("accumulated_ms", s.accumulatedMs); v.put("running_since", s.runningSinceElapsed);
            v.put("boot_count", s.bootCount); v.put("started_at", s.startedAt); v.put("ended_at", s.endedAt);
            v.put("checkpoint_ms", s.checkpointMs); v.put("place", s.place.name());
            s.id = upsert(db, "sessions", s.id, v); db.setTransactionSuccessful(); return s.id;
        } finally { db.endTransaction(); }
    }
    synchronized void finishSession(Session session, boolean completed, long now) {
        inTransaction(() -> {
            session.state = completed ? Session.COMPLETED : Session.STOPPED;
            session.endedAt = now;
            saveSession(session);
            if (completed) markTask(session.taskId, true, now);
            db().delete("metadata", "key LIKE ?", new String[]{"focus." + session.id + ".%"});
            return null;
        });
    }
    synchronized <T> T inTransaction(Supplier<T> operation) {
        SQLiteDatabase db = db();
        db.beginTransaction();
        try {
            T result = operation.get();
            db.setTransactionSuccessful();
            return result;
        } finally { db.endTransaction(); }
    }
    synchronized boolean hasMetadata(String key) {
        try (Cursor cursor = db().query("metadata", new String[]{"key"}, "key=?",
                new String[]{key}, null, null, null)) {
            return cursor.moveToFirst();
        }
    }
    synchronized void putMetadata(String key) {
        ContentValues values = new ContentValues();
        values.put("key", key);
        values.put("value", "1");
        db().insertWithOnConflict("metadata", null, values, SQLiteDatabase.CONFLICT_IGNORE);
    }
    synchronized void removeMetadata(String key) {
        db().delete("metadata", "key=?", new String[]{key});
    }
    private static long upsert(SQLiteDatabase db, String table, long id, ContentValues values) {
        if (id == 0) return db.insertOrThrow(table, null, values);
        if (db.update(table, values, "id=?", new String[]{""+id}) != 1) throw new IllegalStateException("记录已不存在，请刷新后重试");
        return id;
    }
    private static String text(String value, String label) {
        String out = value == null ? "" : value.trim();
        if (out.isEmpty() || out.length() > 100) throw new IllegalArgumentException(label + "应为 1–100 个字符");
        return out;
    }
    private static int i(Cursor c, String name) { return c.getInt(c.getColumnIndexOrThrow(name)); }
    private static long l(Cursor c, String name) { return c.getLong(c.getColumnIndexOrThrow(name)); }
    private static String s(Cursor c, String name) { return c.getString(c.getColumnIndexOrThrow(name)); }
    private static Course readCourse(Cursor c) {
        Course x = new Course(); x.id=l(c,"id");x.title=s(c,"title");x.room=s(c,"room");x.dayOfWeek=i(c,"day_of_week");
        x.startMinute=i(c,"start_minute");x.endMinute=i(c,"end_minute");x.place=Place.valueOf(s(c,"place"));return x;
    }
    private static Task readTask(Cursor c) {
        Task x=new Task();x.id=l(c,"id");x.title=s(c,"title");x.estimateMinutes=i(c,"estimate_minutes");x.priority=i(c,"priority");
        int deadline=c.getColumnIndexOrThrow("deadline"); x.deadlineMillis=c.isNull(deadline)?null:c.getLong(deadline);
        x.place=Place.valueOf(s(c,"place"));x.completed=i(c,"completed")==1;x.createdAt=l(c,"created_at");x.completedAt=l(c,"completed_at");return x;
    }
    private static Session readSession(Cursor c) {
        Session x=new Session();x.id=l(c,"id");x.taskId=l(c,"task_id");x.taskTitle=s(c,"task_title");x.estimateMinutes=i(c,"estimate_minutes");
        x.state=s(c,"state");x.accumulatedMs=l(c,"accumulated_ms");x.runningSinceElapsed=l(c,"running_since");x.bootCount=l(c,"boot_count");
        x.startedAt=l(c,"started_at");x.endedAt=l(c,"ended_at");x.checkpointMs=l(c,"checkpoint_ms");x.place=Place.valueOf(s(c,"place"));return x;
    }
    public synchronized void seedDemoIfEmpty(long now) {
        if (!demo) return;
        inTransaction(() -> {
            if (!hasMetadata("seeded")) seedDemo(now);
            return null;
        });
    }
    public synchronized void resetDemo(long now) {
        if (!demo) throw new IllegalStateException("不能重置真实数据库");
        inTransaction(() -> {
            Session active = getActiveSession();
            if (active != null && Session.RUNNING.equals(active.state))
                throw new IllegalStateException("请先暂停演示计时");
            SQLiteDatabase db = db();
            db.delete("sessions", null, null);
            db.delete("tasks", null, null);
            db.delete("courses", null, null);
            db.delete("metadata", null, null);
            seedDemo(now);
            return null;
        });
    }
    private void seedDemo(long now) {
        SQLiteDatabase db = db(); db.beginTransaction();
        try {
            demoCourse("移动应用开发", "教学楼 A302",4,650,740,Place.TEACHING);
            demoCourse("数据库原理", "教学楼 B201",4,840,930,Place.TEACHING);
            demoCourse("大学英语", "综合楼 205",1,540,630,Place.TEACHING);
            demoCourse("数据结构", "教学楼 A108",2,600,690,Place.TEACHING);
            demoCourse("软件工程", "教学楼 B303",3,840,930,Place.TEACHING);
            demoCourse("体育", "运动中心",5,900,990,Place.OTHER);
            demoTask("整理 Java 课堂笔记",20,3,now+6*3600000L,Place.ANY,now);
            demoTask("归还图书馆借书",15,2,now+8*3600000L,Place.LIBRARY,now);
            demoTask("复习 15 个英语单词",10,2,null,Place.ANY,now);
            demoTask("取宿舍里的实验资料",20,1,null,Place.DORM,now);
            demoTask("完成 Android 页面布局",60,3,now+2*86400000L,Place.ANY,now);
            demoTask("提交小组讨论记录",20,3,now+10*60000L,Place.ANY,now);
            demoTask("补交上周阅读反馈",10,2,now-3600000L,Place.ANY,now);
            demoTask("整理书包和充电器",5,1,null,Place.ANY,now);
            LocalDate date = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate();
            for(int days=1;days<=3;days++) {
                long when=date.minusDays(days).atTime(16,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                Task t=demoTask(new String[]{"","复习数据库范式","完成英语听力","整理课程文件"}[days],15+days*5,2,null,Place.ANY,when-3600000);
                markTask(t.id,true,when);
                Session session=new Session();session.taskId=t.id;session.taskTitle=t.title;session.estimateMinutes=t.estimateMinutes;
                session.state="COMPLETED";session.accumulatedMs=(14+days*5)*60000L;session.checkpointMs=session.accumulatedMs;
                session.startedAt=when-session.accumulatedMs;session.endedAt=when;session.place=Place.TEACHING;saveSession(session);
            }
            ContentValues v=new ContentValues();v.put("key","seeded");v.put("value","1");db.insertWithOnConflict("metadata",null,v,SQLiteDatabase.CONFLICT_REPLACE);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    private void demoCourse(String title,String room,int day,int start,int end,Place place) {
        Course c=new Course();c.title=title;c.room=room;c.dayOfWeek=day;c.startMinute=start;c.endMinute=end;c.place=place;saveCourse(c);
    }
    private Task demoTask(String title,int mins,int priority,Long deadline,Place place,long now) {
        Task t=new Task();t.title=title;t.estimateMinutes=mins;t.priority=priority;t.deadlineMillis=deadline;t.place=place;t.createdAt=now;saveTask(t);return t;
    }
    @Override public synchronized void close() { helper.close(); }
}
