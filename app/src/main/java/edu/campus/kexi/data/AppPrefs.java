package edu.campus.kexi.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.provider.Settings;
import java.time.LocalDateTime;
import java.time.ZoneId;
import edu.campus.kexi.core.Models.Place;
import edu.campus.kexi.core.Models.Session;
import edu.campus.kexi.core.TimeSource;

/** 正式与演示使用不同偏好；模拟时间按单调时钟自然流动。 */
public final class AppPrefs implements TimeSource {
    private final Context context;
    private final SharedPreferences global;
    public AppPrefs(Context context) {
        this.context = context.getApplicationContext();
        global = this.context.getSharedPreferences("kexi_mode", Context.MODE_PRIVATE);
    }
    public boolean isDemo() { return global.getBoolean("demo", false); }
    private SharedPreferences mode() {
        return context.getSharedPreferences(isDemo() ? "kexi_demo_prefs" : "kexi_real_prefs", Context.MODE_PRIVATE);
    }
    public void setDemo(boolean demo) {
        if (demo == isDemo()) return;
        requireNoRunningSession();
        global.edit().putBoolean("demo", demo).commit();
    }
    public int travelMinutes() { return mode().getInt("travel", 10); }
    public void setTravelMinutes(int value) {
        if (value < 0 || value > 120) throw new IllegalArgumentException("单程通勤时间应为 0–120 分钟");
        mode().edit().putInt("travel", value).apply();
    }
    public Place currentPlace() {
        try { return Place.valueOf(mode().getString("place", "TEACHING")); }
        catch (IllegalArgumentException ex) { return Place.TEACHING; }
    }
    public void setCurrentPlace(Place place) {
        if (place == null || place == Place.ANY) throw new IllegalArgumentException("请选择当前区域");
        mode().edit().putString("place", place.name()).apply();
    }
    public boolean notificationsEnabled() { return mode().getBoolean("notifications", true); }
    public void setNotificationsEnabled(boolean value) { mode().edit().putBoolean("notifications", value).apply(); }
    @Override public long elapsedMillis() { return SystemClock.elapsedRealtime(); }
    public static long defaultDemoTime() {
        return LocalDateTime.of(2026, 11, 19, 10, 5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
    public static int bootCount(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, 0);
    }
    @Override public synchronized long nowMillis() {
        if (!isDemo()) return System.currentTimeMillis();
        SharedPreferences p = mode();
        long elapsed = elapsedMillis();
        int boot = bootCount(context);
        if (!p.contains("demo_anchor")) setClock(defaultDemoTime(), elapsed, boot);
        else if (p.getInt("demo_boot", -1) != boot) {
            // 不把设备关机时间算作演示流逝；从最近保存的位置重新启动。
            setClock(p.getLong("demo_last", p.getLong("demo_anchor", defaultDemoTime())), elapsed, boot);
        }
        return p.getLong("demo_anchor", defaultDemoTime()) + Math.max(0, elapsed - p.getLong("demo_elapsed", elapsed));
    }
    private void setClock(long wall, long elapsed, int boot) {
        mode().edit().putLong("demo_anchor", wall).putLong("demo_elapsed", elapsed)
            .putInt("demo_boot", boot).putLong("demo_last", wall).commit();
    }
    public void checkpointClock() {
        if (isDemo()) mode().edit().putLong("demo_last", nowMillis()).apply();
    }
    public void setDemoTime(long time) {
        if (!isDemo()) throw new IllegalStateException("仅演示模式可以调整模拟时间");
        requireNoRunningSession();
        setClock(time, elapsedMillis(), bootCount(context));
    }
    public void resetDemoTime() { setDemoTime(defaultDemoTime()); }
    public void resetDemoPreferences() {
        if (!isDemo()) throw new IllegalStateException("请先进入演示模式");
        requireNoRunningSession();
        mode().edit().clear().commit();
        resetDemoTime();
    }
    private void requireNoRunningSession() {
        try (Repository repo = new Repository(context, isDemo())) {
            Session session = FocusController.restore(repo, bootCount(context), elapsedMillis());
            if (session != null && Session.RUNNING.equals(session.state))
                throw new IllegalStateException("请先暂停当前计时，再切换模式或调整时间");
        }
    }
}
