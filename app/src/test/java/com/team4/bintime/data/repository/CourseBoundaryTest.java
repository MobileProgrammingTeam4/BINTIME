package com.team4.bintime.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import com.team4.bintime.data.availability.FreeTimeCalculator;
import com.team4.bintime.data.model.Course;
import com.team4.bintime.data.model.TimeSlot;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * [BT-056] 수업 중복과 하루 경계. CourseValidatorTest·FreeTimeCalculatorTest 에 없는 경우만 둔다:
 * 자정을 사이에 둔 두 요일, 하루 전체 수업과 처음·마지막 1분, 마지막 한 시간 수업에 맞닿거나 1분 겹치는 수업,
 * 첫·마지막 칸에 1분만 걸친 수업.
 */
public class CourseBoundaryTest {

    private static final int MON = 1;
    private static final int TUE = 2;
    private static final int SUN = 7;

    private static Course course(String id, int day, int start, int end) {
        return new Course(id, "수업" + id, null, null, null,
                new ArrayList<>(Collections.singletonList(new TimeSlot(day, start, end))));
    }

    private static void assertOverlap(Course candidate, List<Course> existing) {
        TimetableFailure failure = CourseValidator.validate(candidate, existing);
        assertNotNull(failure);
        assertEquals(TimetableFailure.Code.OVERLAP, failure.getCode());
    }

    @Test
    public void endAt2400_andStartAt0000NextDay_doNotOverlap_evenAcrossWeek() {
        List<Course> existing = Arrays.asList(course("mon", MON, 1380, 1440), course("sun", SUN, 1380, 1440));
        assertNull(CourseValidator.validate(course("tue", TUE, 0, 60), existing));
        assertNull(CourseValidator.validate(course("mon2", MON, 0, 60), existing));
    }

    @Test
    public void wholeDayCourse_rejectsFirstAndLastMinute_otherDayAllowed() {
        List<Course> existing = Collections.singletonList(course("all", MON, 0, 1440));
        assertOverlap(course("first", MON, 0, 1), existing);
        assertOverlap(course("last", MON, 1439, 1440), existing);
        assertNull(CourseValidator.validate(course("other", TUE, 0, 1440), existing));
    }

    @Test
    public void lastHourCourse_touchingAllowed_oneMinuteOverlapRejected() {
        List<Course> existing = Collections.singletonList(course("late", MON, 1380, 1440));
        assertNull(CourseValidator.validate(course("before", MON, 1320, 1380), existing));
        assertOverlap(course("over", MON, 1320, 1381), existing);
    }

    @Test
    public void oneMinuteInFirstAndLastCell_blocksOnlyThoseCells() {
        List<TimeSlot> busy = Arrays.asList(new TimeSlot(MON, 0, 1), new TimeSlot(MON, 1439, 1440));
        long all = (1L << 48) - 1;
        assertEquals(all & ~1L & ~(1L << 47), FreeTimeCalculator.selectableCells(busy, MON));
        assertEquals(all, FreeTimeCalculator.selectableCells(busy, TUE));
    }
}
