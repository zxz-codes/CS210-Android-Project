package edu.campus.kexi.core;

/** 课程、任务和专注记录的简单数据模型；不依赖 Android，方便单元测试。 */
public final class Models {
    private Models() {}

    public enum Place {
        ANY("任意地点"), TEACHING("教学区"), LIBRARY("图书馆"), DORM("宿舍"), OTHER("其他区域");

        private final String label;
        Place(String label) { this.label = label; }
        public String label() { return label; }
        @Override public String toString() { return label; }
    }

    public static class Course {
        public long id;
        public String title = "";
        public String room = "";
        /** ISO 星期：1 为周一，7 为周日。 */
        public int dayOfWeek = 1;
        public int startMinute = 540;
        public int endMinute = 600;
        public Place place = Place.TEACHING;
        public Course() {}
    }

    public static class Task {
        public long id;
        public String title = "";
        public int estimateMinutes = 20;
        /** 1 = 低，2 = 中，3 = 高。 */
        public int priority = 2;
        public Long deadlineMillis;
        public Place place = Place.ANY;
        public boolean completed;
        public long createdAt;
        public long completedAt;
        public Task() {}
    }

    public static class Session {
        public static final String RUNNING = "RUNNING";
        public static final String PAUSED = "PAUSED";
        public static final String COMPLETED = "COMPLETED";
        public static final String STOPPED = "STOPPED";

        public long id;
        public long taskId;
        /** 保存快照，修改或删除原任务不改变历史记录。 */
        public String taskTitle = "";
        public int estimateMinutes;
        public String state = PAUSED;
        public long accumulatedMs;
        public long runningSinceElapsed;
        public long bootCount;
        public long startedAt;
        public long endedAt;
        public long checkpointMs;
        public Place place = Place.TEACHING;
        public Session() {}

        public boolean isOpen() { return RUNNING.equals(state) || PAUSED.equals(state); }
    }
}
