package edu.campus.kexi.core;

import edu.campus.kexi.core.Models.Course;
import edu.campus.kexi.core.Models.Place;
import edu.campus.kexi.core.Models.Task;
import edu.campus.kexi.core.RecommendationEngine.Recommendation;
import edu.campus.kexi.core.RecommendationEngine.Result;

import org.junit.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static edu.campus.kexi.core.RecommendationEngine.MINUTE_MS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class RecommendationEngineTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Macau");
    private static final long THURSDAY_1005 = millis(19, 10, 5);
    private static final long THURSDAY_1050 = millis(19, 10, 50);
    private static final int TRAVEL_MINUTES = 10;

    @Test public void crossCampusWorkFitsExactlyButOneSecondLaterDoesNot() {
        Course next = course(4, 10 * 60 + 50, 12 * 60, Place.TEACHING);
        Task library = task(1, 20, 2, null, Place.LIBRARY);

        Result exact = evaluate(THURSDAY_1005, Place.TEACHING, List.of(next), library);
        assertSame(next, exact.nextCourse);
        assertEquals(THURSDAY_1050, exact.windowEndMillis);
        assertEquals(List.of(1L), ids(exact));
        Recommendation item = exact.recommendations.get(0);
        assertEquals(10, item.outboundMinutes);
        assertEquals(10, item.returnMinutes);
        assertEquals(THURSDAY_1005 + 30 * MINUTE_MS, item.finishMillis);
        assertTrue(item.reason.contains("还余 0 分钟"));

        Result oneSecondLess = evaluate(THURSDAY_1005 + 1_000, Place.TEACHING, List.of(next), library);
        assertTrue(oneSecondLess.recommendations.isEmpty());
        assertTrue(oneSecondLess.rejections.get(library.id).contains("空档不足"));
    }

    @Test public void anywhereUsesCurrentAreaAndEveryCandidateGetsTheFullWindow() {
        Course next = course(4, 10 * 60 + 50, 12 * 60, Place.TEACHING);
        Task anywhere = task(1, 30, 2, null, Place.ANY);
        Task sameArea = task(2, 30, 2, null, Place.LIBRARY);

        Result result = evaluate(THURSDAY_1005, Place.LIBRARY, List.of(next), anywhere, sameArea);
        assertEquals(List.of(1L, 2L), ids(result));
        for (Recommendation item : result.recommendations) {
            assertEquals(0, item.outboundMinutes);
            assertEquals(10, item.returnMinutes);
            assertEquals(THURSDAY_1005 + 30 * MINUTE_MS, item.finishMillis);
        }

        Recommendation alreadyAtClass = evaluate(THURSDAY_1005, Place.TEACHING, List.of(next), anywhere)
                .recommendations.get(0);
        assertEquals(0, alreadyAtClass.outboundMinutes);
        assertEquals(0, alreadyAtClass.returnMinutes);
    }

    @Test public void coursesStartInclusivelyAndEndExclusively() {
        Course current = course(4, 10 * 60 + 5, 10 * 60 + 50, Place.TEACHING);
        Course adjacent = course(4, 10 * 60 + 50, 12 * 60, Place.TEACHING);
        Task quick = task(1, 5, 2, null, Place.ANY);

        Result atStart = evaluate(THURSDAY_1005, Place.TEACHING, List.of(adjacent, current), quick);
        assertSame(current, atStart.currentCourse);
        assertSame(adjacent, atStart.nextCourse);
        assertEquals(THURSDAY_1050, atStart.currentCourseEndMillis);
        assertTrue(atStart.recommendations.isEmpty());
        assertEquals("当前正在上课", atStart.rejections.get(quick.id));

        Result atTransition = evaluate(THURSDAY_1050, Place.TEACHING, List.of(adjacent, current), quick);
        assertSame(adjacent, atTransition.currentCourse);
        assertNull(atTransition.nextCourse);

        Result afterClass = evaluate(millis(19, 12, 0), Place.TEACHING, List.of(adjacent, current), quick);
        assertNull(afterClass.currentCourse);
        assertEquals(List.of(1L), ids(afterClass));
    }

    @Test public void freeWindowIsSixtyMinutesAndClipsToMondayClassAcrossMidnight() {
        long sunday = millis(22, 23, 50);
        Task fullHour = task(1, 55, 2, null, Place.ANY);
        Result noClass = evaluate(sunday, Place.TEACHING, List.of(), fullHour);
        assertTrue(noClass.freeWindow);
        assertEquals(sunday + 60 * MINUTE_MS, noClass.windowEndMillis);
        assertEquals(List.of(1L), ids(noClass));

        Course afterMidnight = course(1, 15, 60, Place.TEACHING);
        Task twenty = task(2, 20, 2, null, Place.ANY);
        Result clipped = evaluate(sunday, Place.TEACHING, List.of(afterMidnight), fullHour, twenty);
        assertFalse(clipped.freeWindow);
        assertSame(afterMidnight, clipped.nextCourse);
        assertEquals(millis(23, 0, 15), clipped.windowEndMillis);
        assertEquals(List.of(2L), ids(clipped));
        assertTrue(clipped.rejections.get(fullHour.id).contains("空档不足"));
    }

    @Test public void sameDayNextCourseCanBeBeyondSixtyMinutes() {
        Course afternoon = course(4, 14 * 60, 15 * 60, Place.TEACHING);
        Task ninetyMinutes = task(1, 90, 2, null, Place.ANY);

        Result result = evaluate(THURSDAY_1005, Place.TEACHING, List.of(afternoon), ninetyMinutes);
        assertFalse(result.freeWindow);
        assertEquals(millis(19, 14, 0), result.windowEndMillis);
        assertEquals(List.of(1L), ids(result));
    }

    @Test public void cutoffIncludesOutboundAndSafetyAndKeepsEachRejectionReason() {
        long exactDeadline = THURSDAY_1005 + 25 * MINUTE_MS;
        Task exact = task(1, 10, 2, exactDeadline, Place.LIBRARY);
        Task shortByOneMs = task(2, 10, 2, exactDeadline - 1, Place.LIBRARY);
        Task alreadyOverdue = task(3, 10, 2, THURSDAY_1005, Place.ANY);
        Task alreadyDone = task(4, 10, 2, null, Place.ANY);
        alreadyDone.completed = true;
        Course next = course(4, 10 * 60 + 50, 12 * 60, Place.TEACHING);

        Result result = evaluate(THURSDAY_1005, Place.TEACHING, List.of(next),
                exact, shortByOneMs, alreadyOverdue, alreadyDone);
        assertEquals(List.of(1L), ids(result));
        assertEquals("预计无法按时完成", result.rejections.get(shortByOneMs.id));
        assertEquals("已逾期", result.rejections.get(alreadyOverdue.id));
        assertEquals("已完成", result.rejections.get(alreadyDone.id));
    }

    @Test public void sortingUsesUrgencyThenPriorityThenEarlierDeadlineAndReturnsOnlyThree() {
        long twentyFourHours = THURSDAY_1005 + 24 * 60 * MINUTE_MS;
        Task lowDueWithin24Hours = task(1, 5, 1, twentyFourHours, Place.ANY);
        Task highOutside24Hours = task(2, 5, 3, twentyFourHours + 1, Place.ANY);
        Task mediumDueSoon = task(3, 5, 2, THURSDAY_1005 + 120 * MINUTE_MS, Place.ANY);
        Task highDueEarlier = task(4, 5, 3, THURSDAY_1005 + 60 * MINUTE_MS, Place.ANY);
        Task highDueLater = task(5, 5, 3, twentyFourHours, Place.ANY);

        Result sorted = evaluate(THURSDAY_1005, Place.TEACHING, List.of(),
                lowDueWithin24Hours, highOutside24Hours, mediumDueSoon, highDueLater, highDueEarlier);
        assertEquals(List.of(4L, 5L, 3L), ids(sorted));
        assertTrue(sorted.rejections.isEmpty());
        assertEquals(List.of(1L, 2L), ids(evaluate(THURSDAY_1005, Place.TEACHING, List.of(),
                highOutside24Hours, lowDueWithin24Hours)));
    }

    @Test public void tiesFavorShorterTotalTravelThenLowerTaskId() {
        Course next = course(4, 10 * 60 + 50, 12 * 60, Place.TEACHING);
        Task farther = task(1, 5, 2, null, Place.LIBRARY);
        Task nearHigherId = task(3, 5, 2, null, Place.ANY);
        Task nearLowerId = task(2, 5, 2, null, Place.TEACHING);

        Result result = evaluate(THURSDAY_1005, Place.TEACHING, List.of(next),
                farther, nearHigherId, nearLowerId);
        assertEquals(List.of(2L, 3L, 1L), ids(result));
    }

    @Test public void validatesInputAndRecognizesAdjacentCourses() {
        Course first = course(4, 540, 600, Place.TEACHING);
        Course adjacent = course(4, 600, 660, Place.TEACHING);
        Course sameDayOverlap = course(4, 599, 660, Place.TEACHING);
        Course otherDay = course(5, 540, 600, Place.TEACHING);
        assertFalse(RecommendationEngine.overlaps(first, adjacent));
        assertTrue(RecommendationEngine.overlaps(first, sameDayOverlap));
        assertFalse(RecommendationEngine.overlaps(first, otherDay));

        assertThrows(IllegalArgumentException.class, () -> RecommendationEngine.validateCourse(
                course(4, 660, 600, Place.TEACHING)));
        assertThrows(IllegalArgumentException.class, () -> RecommendationEngine.validateCourse(
                course(4, 600, 660, Place.ANY)));
        assertThrows(IllegalArgumentException.class, () -> RecommendationEngine.validateTask(
                task(1, 0, 2, null, Place.ANY)));
        assertThrows(IllegalArgumentException.class, () -> RecommendationEngine.validateTask(
                task(1, 10, 4, null, Place.ANY)));
        assertThrows(IllegalArgumentException.class, () -> evaluate(THURSDAY_1005, Place.ANY, List.of()));
    }

    private static Result evaluate(long time, Place place, List<Course> courses, Task... tasks) {
        return RecommendationEngine.evaluate(time, ZONE, place, courses, Arrays.asList(tasks), TRAVEL_MINUTES);
    }

    private static Course course(int day, int start, int end, Place place) {
        Course course = new Course();
        course.title = "课程";
        course.dayOfWeek = day;
        course.startMinute = start;
        course.endMinute = end;
        course.place = place;
        return course;
    }

    private static Task task(long id, int minutes, int priority, Long deadline, Place place) {
        Task task = new Task();
        task.id = id;
        task.title = "任务 " + id;
        task.estimateMinutes = minutes;
        task.priority = priority;
        task.deadlineMillis = deadline;
        task.place = place;
        return task;
    }

    private static List<Long> ids(Result result) {
        return result.recommendations.stream().map(item -> item.task.id).collect(Collectors.toList());
    }

    private static long millis(int day, int hour, int minute) {
        return LocalDateTime.of(2026, 11, day, hour, minute).atZone(ZONE).toInstant().toEpochMilli();
    }
}
