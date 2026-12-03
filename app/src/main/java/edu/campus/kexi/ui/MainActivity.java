package edu.campus.kexi.ui;

import android.Manifest;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import edu.campus.kexi.R;
import edu.campus.kexi.core.Models.Course;
import edu.campus.kexi.core.Models.Place;
import edu.campus.kexi.core.Models.Session;
import edu.campus.kexi.core.Models.Task;
import edu.campus.kexi.core.RecommendationEngine;
import edu.campus.kexi.core.RecommendationEngine.Recommendation;
import edu.campus.kexi.core.RecommendationEngine.Result;
import edu.campus.kexi.data.AppPrefs;
import edu.campus.kexi.data.FocusController;
import edu.campus.kexi.data.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends AppCompatActivity {
    private enum Page {
        TODAY("今日"), COURSES("课表"), TASKS("任务"), STATISTICS("统计"), SETTINGS("设置"), FOCUS("专注");

        final String title;
        Page(String title) { this.title = title; }
    }

    private static final int TEAL = 0xff17695b;
    private static final int INK = 0xff183e36;
    private static final int MUTED = 0xff51675e;
    private static final int TINT = 0xffe7f2eb;
    private static final int PAPER = Color.WHITE;
    private static final int URGENT = 0xff942e1b;
    private static final Place[] AREAS = {Place.TEACHING, Place.LIBRARY, Place.DORM, Place.OTHER};
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("M月d日 EEEE HH:mm", Locale.SIMPLIFIED_CHINESE);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private static final int REQUEST_NOTIFICATIONS = 42;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Cards cards = new Cards();
    private final List<Button> tabButtons = new ArrayList<>();
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateVisibleTime();
            for (String message : focus.pollDemoReminders()) tell(message);
            if (++ticksSinceCheckpoint >= 10) {
                focus.checkpoint();
                ticksSinceCheckpoint = 0;
            }
            handler.postDelayed(this, 1000);
        }
    };

    private AppPrefs prefs;
    private FocusController focus;
    private Repository repository;
    private ManagementPages management;
    private ZoneId zone;
    private Page page = Page.TODAY;
    private RecyclerView list;
    private TextView brand;
    private TextView mode;
    private TextView subtitle;
    private TextView windowText;
    private TextView focusTime;
    private TextView focusStatus;
    private TextView focusClass;
    private Session displayedSession;
    private List<Course> focusCourses;
    private List<Course> todayCourses;
    private List<Task> todayTasks;
    private String todayKey = "";
    private int ticksSinceCheckpoint;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        View root = findViewById(R.id.root);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowCompat.getInsetsController(getWindow(), root).setAppearanceLightNavigationBars(true);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);

        brand = findViewById(R.id.brand);
        mode = findViewById(R.id.mode_badge);
        shade(mode, TINT, 12);
        subtitle = findViewById(R.id.subtitle);
        list = findViewById(R.id.content_list);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(cards);
        list.setItemAnimator(null);
        createNavigation(findViewById(R.id.navigation));

        prefs = new AppPrefs(this);
        focus = new FocusController(this, prefs);
        openRepository();
        if (state != null) page = Page.valueOf(state.getString("page", Page.TODAY.name()));
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (page != Page.TODAY) show(Page.TODAY);
                else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                    setEnabled(true);
                }
            }
        });
    }

    @Override protected void onResume() {
        super.onResume();
        if (!ZoneId.systemDefault().equals(zone)) configureManagement();
        Session active = focus.active();
        if (page == Page.FOCUS && active == null) page = Page.TODAY;
        if (active != null && focus.recoveredAfterReboot(active)) page = Page.FOCUS;
        focus.refreshReminders();
        render(false);
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 1000);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        focus.checkpoint();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("page", page.name());
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        if (repository != null) repository.close();
        super.onDestroy();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == REQUEST_NOTIFICATIONS) {
            focus.refreshReminders();
            render(true);
        }
    }

    private void openRepository() {
        if (repository != null) repository.close();
        repository = new Repository(this, prefs.isDemo());
        if (prefs.isDemo()) repository.seedDemoIfEmpty(prefs.nowMillis());
        configureManagement();
    }

    private void configureManagement() {
        zone = ZoneId.systemDefault();
        management = new ManagementPages(this, prefs, zone, this::afterEdit, this::reviewTask);
    }

    private void afterEdit() {
        focus.refreshReminders();
        render(true);
    }

    private void createNavigation(LinearLayout navigation) {
        for (Page tab : Page.values()) {
            if (tab == Page.FOCUS) continue;
            Button button = new Button(this);
            button.setText(tab.title);
            button.setAllCaps(false);
            button.setTextSize(14);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setPadding(dp(2), 0, dp(2), 0);
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(0, dp(48), 1);
            layout.setMargins(dp(3), 0, dp(3), 0);
            navigation.addView(button, layout);
            button.setOnClickListener(view -> show(tab));
            tabButtons.add(button);
        }
    }

    private void show(Page next) {
        boolean same = next == page;
        page = next;
        render(same);
    }

    private void render(boolean keepScroll) {
        long now = prefs.nowMillis();
        for (Button tab : tabButtons) {
            boolean selected = tab.getText().toString().equals(page.title);
            tab.setSelected(selected);
            tab.setTextColor(selected ? TEAL : MUTED);
            tab.setBackgroundTintList(ColorStateList.valueOf(selected ? TINT : PAPER));
        }
        brand.setText(page == Page.TODAY ? "课隙" : page.title);
        mode.setText(prefs.isDemo() ? "演示模式" : "本地模式");
        subtitle.setText(DATE_TIME.format(localTime(now)));
        windowText = null;
        focusTime = null;
        focusStatus = null;
        focusClass = null;
        displayedSession = null;

        List<View> rows;
        switch (page) {
            case TODAY:
                todayCourses = repository.getCourses();
                todayTasks = repository.getTasks();
                rows = todayRows(now, todayResult(now));
                break;
            case COURSES:
                rows = management.courses(repository);
                break;
            case TASKS:
                rows = management.tasks(repository);
                break;
            case STATISTICS:
                rows = management.statistics(repository);
                break;
            case SETTINGS:
                rows = settingsRows();
                break;
            case FOCUS:
                rows = focusRows();
                break;
            default:
                rows = Collections.emptyList();
        }
        replaceRows(rows, keepScroll);
    }

    private void replaceRows(List<View> rows, boolean keepScroll) {
        LinearLayoutManager layout = (LinearLayoutManager) list.getLayoutManager();
        int position = keepScroll ? layout.findFirstVisibleItemPosition() : 0;
        View first = layout.findViewByPosition(position);
        int offset = keepScroll && first != null ? first.getTop() - list.getPaddingTop() : 0;
        cards.replace(rows);
        if (!rows.isEmpty()) layout.scrollToPositionWithOffset(Math.max(0, Math.min(position, rows.size() - 1)), offset);
    }

    private void updateVisibleTime() {
        long now = prefs.nowMillis();
        subtitle.setText(DATE_TIME.format(localTime(now)));
        if (page == Page.TODAY && todayCourses != null) {
            Result result = todayResult(now);
            if (!todayKey.equals(todaySignature(result))) {
                replaceRows(todayRows(now, result), true);
            } else {
                updateWindowLabel(now, result);
            }
        } else if (page == Page.FOCUS && displayedSession != null) {
            updateTimer(now);
        }
    }

    private Result todayResult(long now) {
        return RecommendationEngine.evaluate(now, zone, prefs.currentPlace(),
                todayCourses, todayTasks, prefs.travelMinutes());
    }

    private String todaySignature(Result result) {
        StringBuilder key = new StringBuilder(result.emptyReason);
        if (result.currentCourse != null) key.append('|').append(result.currentCourse.id);
        key.append('/');
        if (result.nextCourse != null) key.append('|').append(result.nextCourse.id).append('|').append(result.nextCourseStartMillis);
        for (Recommendation item : result.recommendations) {
            key.append('|').append(item.task.id).append('|').append(item.reason);
        }
        return key.toString();
    }

    private List<View> todayRows(long now, Result result) {
        todayKey = todaySignature(result);
        List<View> rows = new ArrayList<>();
        LinearLayout overview = card(TINT);
        heading(overview, result.currentCourse == null ? "可用空档" : "正在上课");
        windowText = addText(overview, "", 34, INK, true);
        updateWindowLabel(now, result);
        if (result.currentCourse != null) {
            addText(overview, courseDetails(result.currentCourse), 15, INK, false);
        }
        if (result.nextCourse != null) {
            String start = localTime(result.nextCourseStartMillis).toLocalDate().equals(localTime(now).toLocalDate())
                    ? CLOCK.format(localTime(result.nextCourseStartMillis))
                    : "明天 " + CLOCK.format(localTime(result.nextCourseStartMillis));
            addText(overview, "下一节  " + start + " · " + courseDetails(result.nextCourse), 15, INK, false);
        } else {
            addText(overview, "当天没有后续课程", 15, INK, false);
        }
        action(overview, "当前区域 · " + prefs.currentPlace().label(), false, this::chooseArea);
        rows.add(overview);

        Session active = repository.getActiveSession();
        if (active != null) {
            LinearLayout ongoing = card(PAPER);
            heading(ongoing, Session.RUNNING.equals(active.state) ? "正在专注" : "专注已暂停");
            addText(ongoing, active.taskTitle, 17, INK, true);
            action(ongoing, "返回专注", true, () -> show(Page.FOCUS));
            rows.add(ongoing);
            return rows;
        }

        if (result.recommendations.isEmpty()) {
            LinearLayout empty = card(PAPER);
            heading(empty, "现在做什么");
            addText(empty, result.emptyReason, 15, MUTED, false);
            if (result.currentCourse == null) {
                action(empty, "新增任务", true, () -> management.editTask(repository, null));
                action(empty, "查看任务", false, () -> show(Page.TASKS));
            }
            rows.add(empty);
        } else {
            LinearLayout section = new LinearLayout(this);
            section.setPadding(dp(4), 0, dp(4), 0);
            heading(section, "推荐任务");
            rows.add(section);
            for (Recommendation recommendation : result.recommendations) {
                LinearLayout row = card(PAPER);
                heading(row, recommendation.task.title);
                addText(row, recommendation.task.place.label(), 14, TEAL, true);
                addText(row, recommendation.reason, 14, MUTED, false);
                boolean crossArea = recommendation.task.place != Place.ANY
                        && recommendation.task.place != prefs.currentPlace();
                action(row, crossArea ? "前往任务地点" : "查看并开始", true,
                        () -> reviewTask(recommendation.task.id));
                rows.add(row);
            }
        }
        return rows;
    }

    private void updateWindowLabel(long now, Result result) {
        if (windowText == null) return;
        String label;
        if (result.currentCourse != null) {
            label = CLOCK.format(localTime(result.currentCourseEndMillis)) + " 下课";
        } else {
            long remaining = Math.max(0, result.windowEndMillis - now);
            long seconds = remaining / 1_000;
            label = seconds / 60 + " 分钟 " + seconds % 60 + " 秒";
            if (remaining < 5 * 60_000L) label += " · 时间紧张";
        }
        windowText.setText(label);
        windowText.setTextColor(result.currentCourse == null && result.windowEndMillis - now < 5 * 60_000L
                ? URGENT : INK);
    }

    private String courseDetails(Course course) {
        return course.title + " · " + course.place.label()
                + (course.room.isEmpty() ? "" : " · " + course.room);
    }

    private void chooseArea() {
        String[] labels = new String[AREAS.length];
        int checked = 0;
        for (int index = 0; index < AREAS.length; index++) {
            labels[index] = AREAS[index].label();
            if (AREAS[index] == prefs.currentPlace()) checked = index;
        }
        new AlertDialog.Builder(this).setTitle("当前所在区域")
                .setSingleChoiceItems(labels, checked, (dialog, index) -> {
                    prefs.setCurrentPlace(AREAS[index]);
                    dialog.dismiss();
                    afterEdit();
                }).setNegativeButton("取消", null).show();
    }

    private void reviewTask(long id) {
        try {
            FocusController.Check check = focus.check(id);
            if (check.reason != null) {
                tell(check.reason);
                render(true);
                return;
            }
            String message = check.requiresArrival
                    ? "请前往" + check.place.label() + "。到达后确认，课隙会重新检查剩余时间。"
                    : "预计专注 " + check.task.estimateMinutes + " 分钟。";
            new AlertDialog.Builder(this).setTitle(check.task.title).setMessage(message)
                    .setNegativeButton("取消", null)
                    .setPositiveButton(check.requiresArrival ? "已到达，开始" : "开始专注",
                            (dialog, button) -> runChange(() -> {
                                focus.start(id, check.requiresArrival);
                                show(Page.FOCUS);
                            })).show();
        } catch (IllegalArgumentException | IllegalStateException error) {
            tell(error.getMessage());
            render(true);
        }
    }

    private List<View> focusRows() {
        displayedSession = focus.active();
        LinearLayout row = card(TINT);
        if (displayedSession == null) {
            heading(row, "没有进行中的专注");
            action(row, "返回今日", true, () -> show(Page.TODAY));
            return Collections.singletonList(row);
        }
        heading(row, displayedSession.taskTitle);
        addText(row, displayedSession.place.label() + " · 预计 " + displayedSession.estimateMinutes + " 分钟", 15, MUTED, false);
        focusTime = addText(row, "", 44, INK, true);
        focusTime.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        focusStatus = addText(row, "", 15, TEAL, true);
        focusClass = addText(row, "", 15, MUTED, false);
        focusCourses = repository.getCourses();
        if (focus.recoveredAfterReboot(displayedSession)) {
            addText(row, "设备已重启，已按最后保存的时长恢复并暂停。", 15, URGENT, true);
        }
        updateTimer(prefs.nowMillis());
        boolean running = Session.RUNNING.equals(displayedSession.state);
        action(row, running ? "暂停" : "继续", true, () -> runChange(() -> {
            if (running) focus.pause(); else focus.resume();
            render(true);
        }));
        action(row, "完成任务", false, () -> finishFocus(true));
        action(row, "结束未完成", false, () -> new AlertDialog.Builder(this)
                .setTitle("结束本次专注？").setMessage("本次专注时长会计入统计，任务仍保留在待办中。")
                .setNegativeButton("取消", null).setPositiveButton("结束专注", (dialog, which) -> finishFocus(false)).show());
        return Collections.singletonList(row);
    }

    private void updateTimer(long now) {
        long elapsed = focus.elapsedMs(displayedSession);
        long seconds = elapsed / 1000;
        focusTime.setText(String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60));
        boolean overtime = elapsed >= displayedSession.estimateMinutes * 60_000L;
        String status = Session.RUNNING.equals(displayedSession.state) ? "计时中" : "已暂停";
        focusStatus.setText(overtime ? status + " · 已达预计耗时" : status);
        focusStatus.setTextColor(overtime ? URGENT : TEAL);
        Result schedule = RecommendationEngine.evaluate(now, zone, displayedSession.place,
                focusCourses, Collections.emptyList(), prefs.travelMinutes());
        if (schedule.currentCourse != null) {
            focusClass.setText("课程已开始 · " + courseDetails(schedule.currentCourse));
            focusClass.setTextColor(URGENT);
        } else if (schedule.nextCourse != null) {
            int commute = RecommendationEngine.travelBetween(displayedSession.place,
                    schedule.nextCourse.place, prefs.travelMinutes());
            long leave = schedule.nextCourseStartMillis
                    - (commute + RecommendationEngine.SAFETY_MINUTES) * RecommendationEngine.MINUTE_MS;
            String start = CLOCK.format(localTime(schedule.nextCourseStartMillis));
            String departure = now >= leave ? "该出发去上课了" : "建议 " + CLOCK.format(localTime(leave)) + " 出发";
            focusClass.setText(start + " · " + schedule.nextCourse.title + "\n" + departure);
            focusClass.setTextColor(now >= leave ? URGENT : MUTED);
        } else {
            focusClass.setText("当天没有后续课程");
            focusClass.setTextColor(MUTED);
        }
    }

    private void finishFocus(boolean completed) {
        runChange(() -> {
            focus.finish(completed);
            tell(completed ? "任务已完成，专注记录已保存" : "专注记录已保存");
            show(completed ? Page.STATISTICS : Page.TODAY);
        });
    }

    private List<View> settingsRows() {
        List<View> rows = new ArrayList<>();
        LinearLayout travel = card(PAPER);
        heading(travel, "通勤预留");
        addText(travel, "同一区域按 0 分钟计算。跨区域每程预留 " + prefs.travelMinutes() + " 分钟。", 15, MUTED, false);
        action(travel, "修改单程时间", false, this::editTravel);
        rows.add(travel);

        LinearLayout notices = card(PAPER);
        heading(notices, "专注提醒");
        boolean enabled = prefs.notificationsEnabled();
        boolean systemAllowed = NotificationManagerCompat.from(this).areNotificationsEnabled();
        String delivery = prefs.isDemo() ? "演示提醒显示在应用内。"
                : systemAllowed ? "预计耗时到点和赶课前发送系统通知。" : "系统通知权限未开启。";
        addText(notices, (enabled ? "已开启。 " : "已关闭。 ") + delivery, 15, MUTED, false);
        action(notices, enabled ? "关闭提醒" : "开启提醒", false, () -> {
            prefs.setNotificationsEnabled(!enabled);
            afterEdit();
        });
        if (!prefs.isDemo() && enabled && !systemAllowed) {
            action(notices, "开启系统通知权限", false, this::enableSystemNotifications);
        }
        rows.add(notices);

        LinearLayout demo = card(TINT);
        heading(demo, "演示模式");
        addText(demo, "演示课表、任务和记录独立保存。示例从周四 10:05 开始，时间随使用推进。", 15, MUTED, false);
        action(demo, prefs.isDemo() ? "返回本地模式" : "进入演示模式", true, () -> changeMode(!prefs.isDemo()));
        if (prefs.isDemo()) {
            action(demo, "调整模拟时间", false, this::chooseDemoDate);
            action(demo, "重置演示", false, this::confirmResetDemo);
        }
        rows.add(demo);

        LinearLayout help = card(PAPER);
        heading(help, "怎么用");
        addText(help, "先在课表和任务页准备内容，再到今日确认所在区域。每项推荐都独立计算，选择一项开始，完成后在统计查看记录。", 15, MUTED, false);
        rows.add(help);
        return rows;
    }

    private void editTravel() {
        View form = getLayoutInflater().inflate(R.layout.dialog_form, null);
        LinearLayout fields = form.findViewById(R.id.form_fields);
        EditText value = new EditText(this);
        value.setHint("单程分钟数（0–120）");
        value.setContentDescription("单程通勤分钟数");
        value.setInputType(InputType.TYPE_CLASS_NUMBER);
        value.setText(Integer.toString(prefs.travelMinutes()));
        value.selectAll();
        fields.addView(value);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("修改通勤预留")
                .setView(form).setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                prefs.setTravelMinutes(Integer.parseInt(value.getText().toString().trim()));
                dialog.dismiss();
                afterEdit();
            } catch (IllegalArgumentException error) {
                value.setError("请输入 0–120 的整数");
            }
        }));
        dialog.show();
    }

    private void enableSystemNotifications() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && (!getPreferences(MODE_PRIVATE).getBoolean("requested_notifications", false)
                    || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("requested_notifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
        } else {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        }
    }

    private void changeMode(boolean demo) {
        runChange(() -> {
            focus.checkpoint();
            prefs.setDemo(demo);
            openRepository();
            focus.refreshReminders();
            show(Page.TODAY);
        });
    }

    private void chooseDemoDate() {
        runChange(() -> {
            requireDemoClockEditable();
            LocalDateTime current = localTime(prefs.nowMillis());
            new DatePickerDialog(this, (date, year, month, day) ->
                    new TimePickerDialog(this, (time, hour, minute) -> runChange(() -> {
                        long selected = LocalDateTime.of(year, month + 1, day, hour, minute)
                                .atZone(zone).toInstant().toEpochMilli();
                        prefs.setDemoTime(selected);
                        afterEdit();
                    }), current.getHour(), current.getMinute(), true).show(),
                    current.getYear(), current.getMonthValue() - 1, current.getDayOfMonth()).show();
        });
    }

    private void confirmResetDemo() {
        runChange(() -> {
            requireDemoClockEditable();
            new AlertDialog.Builder(this).setTitle("重置演示数据？")
                    .setMessage("演示课表、任务、专注记录和偏好将恢复为初始示例。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("重置演示", (dialog, button) -> runChange(() -> {
                        repository.resetDemo(AppPrefs.defaultDemoTime());
                        prefs.resetDemoPreferences();
                        afterEdit();
                        tell("演示已重置");
                    })).show();
        });
    }

    private void requireDemoClockEditable() {
        Session active = focus.active();
        if (active != null && Session.RUNNING.equals(active.state)) {
            throw new IllegalStateException("请先暂停专注计时");
        }
    }

    private void runChange(Runnable change) {
        try {
            change.run();
        } catch (IllegalArgumentException | IllegalStateException error) {
            tell(error.getMessage());
            render(true);
        }
    }

    private LocalDateTime localTime(long millis) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime();
    }

    private void tell(String text) {
        if (text != null) Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private LinearLayout card(int color) {
        LinearLayout view = (LinearLayout) getLayoutInflater().inflate(R.layout.item_card, list, false);
        shade(view, color, 18);
        return view;
    }

    private void heading(LinearLayout parent, String text) {
        TextView heading = addText(parent, text, 19, INK, true);
        ViewCompat.setAccessibilityHeading(heading, true);
    }

    private TextView addText(LinearLayout parent, String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextColor(color);
        text.setTextSize(size);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        text.setLineSpacing(dp(2), 1);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        if (parent.getChildCount() > 0) params.topMargin = dp(6);
        parent.addView(text, params);
        return text;
    }

    private void action(LinearLayout parent, String title, boolean primary, Runnable handle) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setGravity(Gravity.CENTER);
        button.setTextColor(primary ? PAPER : TEAL);
        button.setBackgroundTintList(ColorStateList.valueOf(primary ? TEAL : TINT));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(5);
        parent.addView(button, params);
        button.setOnClickListener(view -> handle.run());
    }

    private void shade(View view, int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        view.setBackground(shape);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class Cards extends RecyclerView.Adapter<CardHolder> {
        private List<View> rows = Collections.emptyList();

        void replace(List<View> views) {
            rows = views;
            notifyDataSetChanged();
        }

        @Override public CardHolder onCreateViewHolder(ViewGroup parent, int type) {
            FrameLayout frame = new FrameLayout(parent.getContext());
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(-1, -2);
            params.bottomMargin = dp(10);
            frame.setLayoutParams(params);
            return new CardHolder(frame);
        }

        @Override public void onBindViewHolder(CardHolder holder, int position) {
            FrameLayout frame = (FrameLayout) holder.itemView;
            frame.removeAllViews();
            View row = rows.get(position);
            if (row.getParent() instanceof ViewGroup) ((ViewGroup) row.getParent()).removeView(row);
            frame.addView(row, new FrameLayout.LayoutParams(-1, -2));
        }

        @Override public int getItemCount() { return rows.size(); }
    }

    private static final class CardHolder extends RecyclerView.ViewHolder {
        CardHolder(View item) { super(item); }
    }
}
