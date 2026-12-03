package edu.campus.kexi.core;

import edu.campus.kexi.core.Models.Course;
import edu.campus.kexi.core.Models.Place;
import edu.campus.kexi.core.Models.Task;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 可解释的课间任务推荐。先判断每项任务能否独立完成，再排序取三项。
 * 所有边界用毫秒比较，避免将 44 分 59 秒四舍五入为 45 分钟而错误推荐。
 */
public final class RecommendationEngine {
    public static final int SAFETY_MINUTES = 5;
    public static final int FREE_WINDOW_MINUTES = 60;
    public static final long MINUTE_MS = 60_000L;
    private static final long DAY_MS = 24 * 60 * MINUTE_MS;

    public RecommendationEngine() {}

    public static final class Recommendation {
        public Task task;
        public int outboundMinutes;
        public int returnMinutes;
        /** 预计任务完成时间，不包括离开任务地点后的赶课时间。 */
        public long finishMillis;
        public long windowEndMillis;
        public String reason;
    }

    public static final class Result {
        public Course currentCourse;
        public Course nextCourse;
        public long currentCourseEndMillis;
        public long nextCourseStartMillis;
        public long windowEndMillis;
        public boolean freeWindow;
        public String emptyReason = "";
        public final List<Recommendation> recommendations = new ArrayList<>();
        /** 包含不符合条件的任务及原因；符合条件但排序靠后的任务不在这里。 */
        public final Map<Long, String> rejections = new LinkedHashMap<>();
    }

    public static Result evaluate(long nowMillis, ZoneId zone, Place currentPlace,
                                  List<Course> courses, List<Task> tasks, int travelMinutes) {
        Objects.requireNonNull(zone, "时区不能为空");
        Objects.requireNonNull(courses, "课程列表不能为空");
        Objects.requireNonNull(tasks, "任务列表不能为空");
        if (currentPlace == null || currentPlace == Place.ANY) {
            throw new IllegalArgumentException("请选择当前所在区域");
        }
        if (travelMinutes < 0) throw new IllegalArgumentException("通勤预留不能为负数");

        Result result = new Result();
        LocalDate today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate();
        List<Course> todayCourses = coursesOn(courses, today);

        for (Course course : todayCourses) {
            long start = atMinute(today, course.startMinute, zone);
            long end = atMinute(today, course.endMinute, zone);
            // 课程是左闭右开区间；到下课的一刻即可重新推荐。
            if (start <= nowMillis && nowMillis < end && result.currentCourse == null) {
                result.currentCourse = course;
                result.currentCourseEndMillis = end;
            }
            if (start > nowMillis && result.nextCourse == null) {
                result.nextCourse = course;
                result.nextCourseStartMillis = start;
            }
        }

        if (result.nextCourse != null) {
            result.windowEndMillis = result.nextCourseStartMillis;
        } else {
            result.freeWindow = true;
            result.windowEndMillis = nowMillis + FREE_WINDOW_MINUTES * MINUTE_MS;
            // 深夜的自由时段也不能穿过次日凌晨课程。
            LocalDate tomorrow = today.plusDays(1);
            for (Course course : coursesOn(courses, tomorrow)) {
                long start = atMinute(tomorrow, course.startMinute, zone);
                if (start <= result.windowEndMillis) {
                    result.nextCourse = course;
                    result.nextCourseStartMillis = start;
                    result.windowEndMillis = start;
                    result.freeWindow = false;
                    break;
                }
            }
        }

        if (result.currentCourse != null) {
            result.emptyReason = "当前正在上课，下课后再看看适合做什么";
            for (Task task : tasks) {
                if (task != null && !task.completed) result.rejections.put(task.id, "当前正在上课");
            }
            return result;
        }

        List<Recommendation> eligible = new ArrayList<>();
        for (Task task : tasks) {
            if (task == null) continue;
            if (task.completed) {
                result.rejections.put(task.id, "已完成");
                continue;
            }
            try {
                validateTask(task);
            } catch (IllegalArgumentException exception) {
                result.rejections.put(task.id, exception.getMessage());
                continue;
            }
            Place taskPlace = task.place == Place.ANY ? currentPlace : task.place;
            int outbound = travelBetween(currentPlace, taskPlace, travelMinutes);
            int toClass = result.nextCourse == null ? 0
                    : travelBetween(taskPlace, result.nextCourse.place, travelMinutes);
            long finish = nowMillis + (outbound + (long) task.estimateMinutes) * MINUTE_MS;
            long finishWithSafety = finish + SAFETY_MINUTES * MINUTE_MS;

            if (task.deadlineMillis != null && task.deadlineMillis <= nowMillis) {
                result.rejections.put(task.id, "已逾期");
                continue;
            }
            if (task.deadlineMillis != null && finishWithSafety > task.deadlineMillis) {
                result.rejections.put(task.id, "预计无法按时完成");
                continue;
            }
            // 同一个 5 分钟余量同时用于截止校验与赶课校验，不重复累计。
            if (finishWithSafety + toClass * MINUTE_MS > result.windowEndMillis) {
                result.rejections.put(task.id, "当前空档不足（已计入通勤与 5 分钟安全余量）");
                continue;
            }

            Recommendation rec = new Recommendation();
            rec.task = task;
            rec.outboundMinutes = outbound;
            rec.returnMinutes = toClass;
            rec.finishMillis = finish;
            rec.windowEndMillis = result.windowEndMillis;
            long spareMinutes = (result.windowEndMillis - finishWithSafety
                    - toClass * MINUTE_MS) / MINUTE_MS;
            rec.reason = (dueSoon(task, nowMillis) ? "24 小时内截止 · " : "")
                    + priorityLabel(task.priority) + "优先级\n"
                    + "任务 " + task.estimateMinutes + " 分钟 + 前往 " + outbound + " 分钟"
                    + (result.nextCourse == null ? "" : " + 赶课 " + toClass + " 分钟")
                    + " + 安全预留 " + SAFETY_MINUTES + " 分钟\n"
                    + "完成后还余 " + spareMinutes + " 分钟 · 任选一项开始";
            eligible.add(rec);
        }

        eligible.sort(Comparator
                .comparingInt((Recommendation rec) -> dueSoon(rec.task, nowMillis) ? 0 : 1)
                .thenComparingInt(rec -> -rec.task.priority)
                .thenComparingLong(rec -> rec.task.deadlineMillis == null
                        ? Long.MAX_VALUE : rec.task.deadlineMillis)
                .thenComparingLong(rec -> (long) rec.outboundMinutes + rec.returnMinutes)
                .thenComparingLong(rec -> rec.task.id));
        result.recommendations.addAll(eligible.subList(0, Math.min(3, eligible.size())));
        if (result.recommendations.isEmpty()) {
            boolean hasTodo = tasks.stream().anyMatch(task -> task != null && !task.completed);
            result.emptyReason = hasTodo
                    ? "暂时没有适合这个空档的任务，可添加短任务，或查看任务列表中的原因"
                    : "还没有待办任务，添加一件现在想完成的小事吧";
        }
        return result;
    }

    private static List<Course> coursesOn(List<Course> courses, LocalDate day) {
        List<Course> matching = new ArrayList<>();
        for (Course course : courses) {
            if (course == null || course.dayOfWeek != day.getDayOfWeek().getValue()) continue;
            // 写入时会校验；再次防御旧数据，避免损坏记录让整个首页崩溃。
            try { validateCourse(course); } catch (IllegalArgumentException ignored) { continue; }
            matching.add(course);
        }
        matching.sort(Comparator.comparingInt((Course course) -> course.startMinute)
                .thenComparingLong(course -> course.id));
        return matching;
    }

    public static long atMinute(LocalDate date, int minute, ZoneId zone) {
        if (minute == 1440) return date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        return date.atTime(minute / 60, minute % 60).atZone(zone).toInstant().toEpochMilli();
    }

    public static int travelBetween(Place from, Place to, int travelMinutes) {
        return from == to ? 0 : travelMinutes;
    }

    private static boolean dueSoon(Task task, long nowMillis) {
        return task.deadlineMillis != null && task.deadlineMillis > nowMillis
                && task.deadlineMillis - nowMillis <= DAY_MS;
    }

    public static String priorityLabel(int priority) {
        return priority == 3 ? "高" : priority == 2 ? "中" : "低";
    }

    public static void validateCourse(Course course) {
        if (course == null) throw new IllegalArgumentException("课程不能为空");
        if (course.title == null || course.title.trim().isEmpty()) {
            throw new IllegalArgumentException("请输入课程名称");
        }
        if (course.dayOfWeek < 1 || course.dayOfWeek > 7) {
            throw new IllegalArgumentException("请选择周一到周日");
        }
        if (course.startMinute < 0 || course.startMinute >= 1440
                || course.endMinute <= course.startMinute || course.endMinute > 1440) {
            throw new IllegalArgumentException("结束时间须晚于开始时间，课程不能跨午夜");
        }
        if (course.place == null || course.place == Place.ANY) {
            throw new IllegalArgumentException("请选择课程所在区域");
        }
    }

    public static void validateTask(Task task) {
        if (task == null) throw new IllegalArgumentException("任务不能为空");
        if (task.title == null || task.title.trim().isEmpty()) {
            throw new IllegalArgumentException("请输入任务标题");
        }
        if (task.estimateMinutes <= 0) throw new IllegalArgumentException("预计耗时须为正整数分钟");
        if (task.priority < 1 || task.priority > 3) throw new IllegalArgumentException("请选择任务优先级");
        if (task.place == null) throw new IllegalArgumentException("请选择任务执行地点");
    }

    /** 相邻课程允许首尾相接；调用方应先排除正在编辑的同一条记录。 */
    public static boolean overlaps(Course a, Course b) {
        return a.dayOfWeek == b.dayOfWeek
                && a.startMinute < b.endMinute && b.startMinute < a.endMinute;
    }
}
