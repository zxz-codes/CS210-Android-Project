package edu.campus.kexi.ui;

import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;

import edu.campus.kexi.R;
import edu.campus.kexi.core.Models.Course;
import edu.campus.kexi.core.Models.Place;
import edu.campus.kexi.core.Models.Session;
import edu.campus.kexi.core.Models.Task;
import edu.campus.kexi.core.RecommendationEngine;
import edu.campus.kexi.data.AppPrefs;
import edu.campus.kexi.data.Repository;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.LongConsumer;

/** 课表、任务和统计都是主列表的卡片，表单在当前页面修改本地数据。 */
final class ManagementPages {
    private static final int INK = Color.rgb(24, 62, 54);
    private static final int TEAL = Color.rgb(23, 105, 91);
    private static final int MUTED = Color.rgb(76, 96, 88);
    private static final int ALERT = Color.rgb(149, 55, 31);
    private static final int STROKE = Color.rgb(226, 232, 224);
    private static final int TRACK = Color.rgb(223, 235, 227);
    private static final String[] DAYS = {
            "周一", "周二", "周三", "周四", "周五", "周六", "周日"
    };
    private static final Place[] REGIONS = {
            Place.TEACHING, Place.LIBRARY, Place.DORM, Place.OTHER
    };
    private static final String[] PRIORITIES = {"低", "中", "高"};
    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE);

    private enum Filter {
        TODO("待办"), DONE("已完成"), OVERDUE("逾期");

        private final String label;

        Filter(String label) {
            this.label = label;
        }

        @Override public String toString() {
            return label;
        }

        boolean includes(Task task, boolean isOverdue) {
            switch (this) {
                case TODO: return !task.completed;
                case DONE: return task.completed;
                case OVERDUE: return isOverdue;
            }
            throw new AssertionError(this);
        }
    }

    private final AppCompatActivity activity;
    private final AppPrefs prefs;
    private final ZoneId zone;
    private final Runnable refresh;
    private final LongConsumer onStartTask;
    private Boolean lastDemo;
    private int courseDay;
    private Filter filter = Filter.TODO;

    ManagementPages(AppCompatActivity activity, AppPrefs prefs, ZoneId zone,
                    Runnable refresh, LongConsumer onStartTask) {
        this.activity = activity;
        this.prefs = prefs;
        this.zone = zone;
        this.refresh = refresh;
        this.onStartTask = onStartTask;
    }

    List<View> courses(Repository repo) {
        syncMode(repo);
        List<View> rows = new ArrayList<>();
        LinearLayout controls = card(rows);
        Spinner days = select(controls, "上课日", DAYS, courseDay - 1);
        onSelection(days, day -> {
            if (courseDay == day + 1) return;
            courseDay = day + 1;
            refresh.run();
        });
        action(controls, "新增课程", () -> editCourse(repo, null));
        for (Course course : repo.getCourses()) {
            if (course.dayOfWeek != courseDay) continue;
            LinearLayout row = card(rows);
            heading(row, course.title);
            label(row, timeOfDay(course.startMinute) + " – " + timeOfDay(course.endMinute), 19, INK);
            label(row, course.place.label() + (course.room.isEmpty() ? "" : " · " + course.room), 15, MUTED);
            LinearLayout actions = actionRow(row);
            textAction(actions, "编辑", () -> editCourse(repo, course));
            textAction(actions, "删除", () -> confirmDelete(
                    "删除课程", course.title, () -> repo.deleteCourse(course.id)));
        }
        if (rows.size() == 1) label(card(rows), "这一天还没有课程", 16, MUTED);
        return rows;
    }

    List<View> tasks(Repository repo) {
        syncMode(repo);
        long now = prefs.nowMillis();
        List<Task> tasks = repo.getTasks();
        RecommendationEngine.Result evaluation = RecommendationEngine.evaluate(
                now, zone, prefs.currentPlace(), repo.getCourses(), tasks, prefs.travelMinutes());
        Session active = repo.getActiveSession();
        List<View> rows = new ArrayList<>();
        LinearLayout controls = card(rows);
        Spinner filters = select(controls, "任务状态", Filter.values(), filter.ordinal());
        onSelection(filters, index -> {
            Filter chosen = Filter.values()[index];
            if (filter == chosen) return;
            filter = chosen;
            refresh.run();
        });
        action(controls, "新增任务", () -> editTask(repo, null));

        for (Task task : tasks) {
            boolean overdue = !task.completed && task.deadlineMillis != null && task.deadlineMillis <= now;
            if (!filter.includes(task, overdue)) continue;
            LinearLayout row = card(rows);
            heading(row, task.title);
            label(row, task.estimateMinutes + " 分钟 · "
                    + RecommendationEngine.priorityLabel(task.priority)
                    + "优先级 · " + task.place.label(), 15, MUTED);
            if (task.deadlineMillis != null) {
                String deadline = (overdue ? "已逾期 · 截止 " : "截止 ") + formatDateTime(task.deadlineMillis);
                label(row, deadline, 15, overdue ? ALERT : MUTED);
            }
            boolean ownsSession = active != null && active.taskId == task.id;
            if (ownsSession) {
                label(row, "已有专注会话，请从专注页结束或继续计时", 15, TEAL);
                continue;
            }
            if (task.completed) {
                label(row, "已完成", 15, TEAL);
            } else if (!overdue) {
                String reason = evaluation.rejections.get(task.id);
                if (reason != null) {
                    label(row, reason, 15, ALERT);
                } else {
                    label(row, "可在当前空档完成", 15, TEAL);
                    if (active == null) action(row, "开始专注", () -> onStartTask.accept(task.id));
                }
            }
            LinearLayout actions = actionRow(row);
            textAction(actions, "编辑", () -> editTask(repo, task));
            textAction(actions, task.completed ? "恢复为待办" : "标记完成",
                    () -> update(() -> repo.setTaskCompleted(task.id, !task.completed, prefs.nowMillis())));
            textAction(actions, "删除", () -> confirmDelete(
                    "删除任务", task.title, () -> repo.deleteTask(task.id)));
        }
        if (rows.size() == 1) {
            String empty = filter == Filter.OVERDUE ? "没有逾期任务"
                    : filter == Filter.DONE ? "还没有已完成的任务" : "还没有待办任务";
            label(card(rows), empty, 16, MUTED);
        }
        return rows;
    }

    List<View> statistics(Repository repo) {
        long now = prefs.nowMillis();
        LocalDate today = localDate(now);
        LocalDate weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate recentStart = today.minusDays(6);
        List<Session> recent = new ArrayList<>();
        Set<Long> completedTasks = new HashSet<>();
        long weekFocus = 0;

        for (Task task : repo.getTasks()) {
            if (task.completed && task.completedAt > 0 && task.completedAt <= now
                    && !localDate(task.completedAt).isBefore(weekStart)) {
                completedTasks.add(task.id);
            }
        }
        for (Session session : repo.getSessions()) {
            if (session.isOpen() || session.endedAt == 0 || session.endedAt > now) continue;
            LocalDate date = localDate(session.endedAt);
            if (!date.isBefore(weekStart)) {
                weekFocus += session.accumulatedMs;
                if (Session.COMPLETED.equals(session.state)) completedTasks.add(session.taskId);
            }
            if (!date.isBefore(recentStart)) recent.add(session);
        }
        recent.sort(Comparator.comparingLong((Session session) -> session.endedAt).reversed()
                .thenComparing(Comparator.comparingLong((Session session) -> session.id).reversed()));

        List<View> rows = new ArrayList<>();
        LinearLayout summary = card(rows);
        heading(summary, "本周进度");
        label(summary, "完成 " + completedTasks.size() + " 项任务", 22, INK);
        label(summary, "累计专注 " + duration(weekFocus), 18, TEAL);

        LinearLayout timeline = card(rows);
        heading(timeline, "近七天专注记录");
        if (recent.isEmpty()) {
            label(timeline, "近七天还没有已结束的专注会话", 16, MUTED);
        }
        for (Session session : recent) {
            LinearLayout row = card(rows);
            heading(row, session.taskTitle);
            String result = Session.COMPLETED.equals(session.state) ? "已完成" : "结束未完成";
            label(row, formatDateTime(session.endedAt) + " · " + result, 14, MUTED);
            long estimateMs = session.estimateMinutes * RecommendationEngine.MINUTE_MS;
            long scale = Math.max(estimateMs, session.accumulatedMs);
            compare(row, "预计 " + session.estimateMinutes + " 分钟", estimateMs, scale, MUTED);
            compare(row, "实际 " + duration(session.accumulatedMs), session.accumulatedMs, scale, TEAL);
        }
        return rows;
    }

    void editCourse(Repository repo, Course existing) {
        syncMode(repo);
        Course original = existing == null ? new Course() : existing;
        int day = existing == null ? courseDay : original.dayOfWeek;
        Form form = new Form();
        EditText title = input(form.fields, "课程名称", "例如：数据库原理",
                original.title, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        Spinner days = select(form.fields, "星期", DAYS, day - 1);
        int[] times = {original.startMinute, original.endMinute};
        timeField(form.fields, "上课时间", times[0], false, minute -> times[0] = minute);
        timeField(form.fields, "下课时间", times[1], true, minute -> times[1] = minute);
        EditText room = input(form.fields, "教室（可选）", "例如：教学楼 B201",
                original.room, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        Spinner region = select(form.fields, "上课区域", REGIONS,
                Math.max(0, Arrays.asList(REGIONS).indexOf(original.place)));
        form.show(existing == null ? "新增课程" : "编辑课程", () -> {
            Course course = new Course();
            course.id = original.id;
            course.title = value(title);
            course.room = value(room);
            course.dayOfWeek = days.getSelectedItemPosition() + 1;
            course.startMinute = times[0];
            course.endMinute = times[1];
            course.place = (Place) region.getSelectedItem();
            repo.saveCourse(course);
            courseDay = course.dayOfWeek;
        });
    }

    void editTask(Repository repo, Task existing) {
        syncMode(repo);
        Task original = existing == null ? new Task() : existing;
        Form form = new Form();
        EditText title = input(form.fields, "任务标题", "例如：整理实验笔记", original.title,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        EditText minutes = input(form.fields, "预计耗时（分钟）", "1–720",
                Integer.toString(original.estimateMinutes), InputType.TYPE_CLASS_NUMBER);
        Spinner priority = select(form.fields, "优先级", PRIORITIES, original.priority - 1);
        Spinner place = select(form.fields, "任务地点", Place.values(), original.place.ordinal());
        Long[] deadline = {original.deadlineMillis};
        TextView deadlineLabel = label(form.fields, "截止时间（可选）", 15, INK);
        Button deadlineButton = button(form.fields, deadlineText(deadline[0]), false);
        deadlineLabel.setLabelFor(deadlineButton.getId());
        deadlineButton.setOnClickListener(view ->
                chooseDeadline(deadline[0], chosen -> {
                    deadline[0] = chosen;
                    deadlineButton.setText(deadlineText(chosen));
                }));
        textAction(form.fields, "清除截止时间", () -> {
            deadline[0] = null;
            deadlineButton.setText(deadlineText(null));
        });
        form.show(existing == null ? "新增任务" : "编辑任务", () -> {
            Task task = new Task();
            task.id = original.id;
            task.title = value(title);
            try {
                task.estimateMinutes = Integer.parseInt(value(minutes));
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("请输入 1–720 分钟的整数");
            }
            task.priority = priority.getSelectedItemPosition() + 1;
            task.place = (Place) place.getSelectedItem();
            task.deadlineMillis = deadline[0];
            task.completed = original.completed;
            task.createdAt = existing == null ? prefs.nowMillis() : original.createdAt;
            task.completedAt = original.completedAt;
            repo.saveTask(task);
            if (existing == null) filter = Filter.TODO;
        });
    }

    private final class Form {
        private final View body = activity.getLayoutInflater().inflate(R.layout.dialog_form, null);
        private final LinearLayout fields = body.findViewById(R.id.form_fields);

        void show(String title, Runnable save) {
            TextView error = label(fields, "", 15, ALERT);
            error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            error.setVisibility(View.GONE);
            AlertDialog dialog = new AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setView(body)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("保存", null)
                    .create();
            dialog.setOnShowListener(ignored ->
                    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(view -> {
                        try {
                            save.run();
                        } catch (IllegalArgumentException | IllegalStateException ex) {
                            error.setText(ex.getMessage());
                            error.setVisibility(View.VISIBLE);
                            error.post(() -> error.requestRectangleOnScreen(
                                    new Rect(0, 0, error.getWidth(), error.getHeight())));
                            return;
                        }
                        dialog.dismiss();
                        refresh.run();
                    }));
            dialog.show();
            if (dialog.getWindow() != null) {
                dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                        | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            }
        }
    }

    private void syncMode(Repository repo) {
        if (lastDemo == null || lastDemo != repo.isDemo()) {
            courseDay = localDate(prefs.nowMillis()).getDayOfWeek().getValue();
            filter = Filter.TODO;
            lastDemo = repo.isDemo();
        }
    }

    private void confirmDelete(String title, String record, Runnable delete) {
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage("确定删除“" + record + "”？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> update(delete))
                .show();
    }

    private void update(Runnable mutation) {
        try {
            mutation.run();
            refresh.run();
        } catch (IllegalArgumentException | IllegalStateException ex) {
            Toast.makeText(activity, ex.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private LinearLayout card(List<View> rows) {
        ViewGroup content = activity.findViewById(R.id.content_list);
        LinearLayout row = (LinearLayout) activity.getLayoutInflater()
                .inflate(R.layout.item_card, content, false);
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(Color.WHITE);
        surface.setCornerRadius(dp(18));
        surface.setStroke(dp(1), STROKE);
        row.setBackground(surface);
        rows.add(row);
        return row;
    }

    private TextView label(LinearLayout parent, String text, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(size);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(4);
        parent.addView(view, params);
        return view;
    }

    private void heading(LinearLayout parent, String text) {
        TextView view = label(parent, text, 19, INK);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        ViewCompat.setAccessibilityHeading(view, true);
    }

    private void action(LinearLayout parent, String text, Runnable click) {
        button(parent, text, false).setOnClickListener(view -> click.run());
    }

    private void textAction(LinearLayout parent, String text, Runnable click) {
        button(parent, text, true).setOnClickListener(view -> click.run());
    }

    private LinearLayout actionRow(LinearLayout parent) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private Button button(LinearLayout parent, String text, boolean subtle) {
        Button button = subtle
                ? new Button(activity, null, android.R.attr.borderlessButtonStyle) : new Button(activity);
        button.setId(View.generateViewId());
        button.setText(text);
        button.setAllCaps(false);
        button.setSingleLine(false);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setTextColor(subtle ? TEAL : Color.WHITE);
        if (!subtle) button.setBackgroundTintList(ColorStateList.valueOf(TEAL));
        LinearLayout.LayoutParams params = parent.getOrientation() == LinearLayout.HORIZONTAL
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1)
                : new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        parent.addView(button, params);
        return button;
    }

    private EditText input(LinearLayout parent, String title, String hint, String text, int inputType) {
        TextView fieldLabel = label(parent, title, 15, INK);
        EditText field = new EditText(activity);
        field.setId(View.generateViewId());
        fieldLabel.setLabelFor(field.getId());
        field.setSingleLine(true);
        field.setInputType(inputType);
        field.setText(text);
        field.setHint(hint);
        parent.addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return field;
    }

    private <T> Spinner select(LinearLayout parent, String title, T[] options, int selected) {
        TextView fieldLabel = label(parent, title, 15, INK);
        Spinner spinner = new Spinner(activity, Spinner.MODE_DROPDOWN);
        spinner.setId(View.generateViewId());
        fieldLabel.setLabelFor(spinner.getId());
        spinner.setMinimumHeight(dp(48));
        ArrayAdapter<T> adapter = new ArrayAdapter<>(
                activity, android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(selected);
        parent.addView(spinner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return spinner;
    }

    private void onSelection(Spinner spinner, IntConsumer selection) {
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                selection.accept(position);
            }

            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
    }

    private void timeField(LinearLayout parent, String title, int initial, boolean end,
                           IntConsumer changed) {
        TextView fieldLabel = label(parent, title, 15, INK);
        Button button = button(parent, timeOfDay(initial), false);
        fieldLabel.setLabelFor(button.getId());
        int[] minuteOfDay = {initial};
        IntConsumer setTime = minute -> {
            minuteOfDay[0] = minute;
            button.setText(timeOfDay(minute));
            changed.accept(minute);
        };
        button.setOnClickListener(view -> {
            int displayed = minuteOfDay[0] == 1440 ? 0 : minuteOfDay[0];
            TimePickerDialog picker = new TimePickerDialog(activity,
                    (dialog, hour, minute) -> setTime.accept(hour * 60 + minute),
                    displayed / 60, displayed % 60, true);
            if (end) {
                picker.setButton(DialogInterface.BUTTON_NEUTRAL, "24:00",
                        (dialog, which) -> setTime.accept(1440));
            }
            picker.show();
        });
    }

    private void chooseDeadline(Long existing, LongConsumer picked) {
        long initial = existing == null ? prefs.nowMillis() + 60 * RecommendationEngine.MINUTE_MS : existing;
        LocalDateTime date = LocalDateTime.ofInstant(Instant.ofEpochMilli(initial), zone);
        new DatePickerDialog(activity, (view, year, month, day) ->
                new TimePickerDialog(activity, (clock, hour, minute) -> {
                    long deadline = LocalDateTime.of(year, month + 1, day, hour, minute)
                            .atZone(zone).toInstant().toEpochMilli();
                    picked.accept(deadline);
                }, date.getHour(), date.getMinute(), true).show(),
                date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth()).show();
    }

    private void compare(LinearLayout parent, String title, long millis, long scale, int tint) {
        label(parent, title, 15, tint);
        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(TRACK));
        bar.setProgressTintList(ColorStateList.valueOf(tint));
        bar.setMax(100);
        bar.setProgress(scale == 0 ? 0 : (int) Math.round(100.0 * millis / scale));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
        params.bottomMargin = dp(8);
        parent.addView(bar, params);
    }

    private String deadlineText(Long millis) {
        return millis == null ? "选择截止日期与时间" : formatDateTime(millis);
    }

    private String formatDateTime(long millis) {
        return DATE_TIME.format(Instant.ofEpochMilli(millis).atZone(zone));
    }

    private LocalDate localDate(long millis) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate();
    }

    private static String duration(long millis) {
        long seconds = millis / 1000;
        return (seconds / 60) + " 分钟" + (seconds % 60 == 0 ? "" : " " + seconds % 60 + " 秒");
    }

    private static String timeOfDay(int minute) {
        return String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60);
    }

    private static String value(EditText field) {
        return field.getText().toString().trim();
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
