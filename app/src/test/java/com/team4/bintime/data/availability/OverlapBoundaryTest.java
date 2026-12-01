package com.team4.bintime.data.availability;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.team4.bintime.data.model.TimeSlot;
import com.team4.bintime.util.TimeUtils;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * [BT-056] 겹침 계산 경계값. TimeUtilsTest·TimeSlotTest·FreeTimeCalculatorTest 에 없는 경우만 둔다:
 * 실제 겹침 계산의 전체 경계 길이, 30분 단위 길이 × 필터 표, 하루 시작·끝의 필터 경계, 떨어진 겹침, 한쪽 공강 없음.
 */
public class OverlapBoundaryTest {

    private static final int MON = 1;
    private static final int[] FILTERS = {60, 90, 120, 150, 180};

    private static List<TimeSlot> one(int start, int end) {
        return Collections.singletonList(new TimeSlot(MON, start, end));
    }

    @Test
    public void overlapMinutes_everyBoundaryLength_sameInBothDirections() {
        for (int length : new int[]{0, 30, 59, 60, 61, 89, 90, 91, 119, 120, 121, 149, 150, 151, 179, 180, 181}) {
            // 상대 공강이 내 공강(10:00~14:00)의 끝 length 분만 덮는다.
            int start = 840 - length;
            assertEquals(length, TimeUtils.overlapMinutes(600, 840, start, 900));
            assertEquals(length, TimeUtils.overlapMinutes(start, 900, 600, 840));
            assertEquals(length, new TimeSlot(MON, 600, 840).overlapMinutes(new TimeSlot(MON, start, 900)));
            assertEquals(length, new TimeSlot(MON, start, 900).overlapMinutes(new TimeSlot(MON, 600, 840)));
        }
    }

    @Test
    public void matchableOverlaps_thirtyMinuteSteps_passOnlyAtOrAboveEachFilter() {
        for (int min : FILTERS) {
            for (int length = 30; length <= 210; length += 30) {
                List<TimeSlot> expected = length >= min ? one(600, 600 + length) : Collections.emptyList();
                assertEquals("length=" + length + ", min=" + min, expected,
                        FreeTimeCalculator.matchableOverlaps(one(540, 600 + length), one(600, 900), min));
            }
        }
    }

    @Test
    public void matchableOverlaps_atDayStartAndEnd_exactPasses_thirtyShortFails() {
        for (int min : FILTERS) {
            List<TimeSlot> exact = Arrays.asList(new TimeSlot(MON, 0, min), new TimeSlot(MON, 1440 - min, 1440));
            List<TimeSlot> shorter = Arrays.asList(
                    new TimeSlot(MON, 0, min - 30), new TimeSlot(MON, 1470 - min, 1440));
            assertEquals("min=" + min, exact, FreeTimeCalculator.matchableOverlaps(exact, one(0, 1440), min));
            assertTrue("min=" + min,
                    FreeTimeCalculator.matchableOverlaps(shorter, one(0, 1440), min).isEmpty());
        }
    }

    @Test
    public void matchableOverlaps_separateOverlapsAreNotAddedTogether() {
        for (int min : FILTERS) {
            // 30분 떨어진 두 겹침은 합이 필터 이상이어도 각각 필터보다 짧으면 제외한다.
            int part = min - 30;
            List<TimeSlot> split = Arrays.asList(
                    new TimeSlot(MON, 0, part), new TimeSlot(MON, part + 30, part * 2 + 30));
            assertTrue("sum must reach min=" + min, part * 2 >= min);
            assertTrue("min=" + min, FreeTimeCalculator.matchableOverlaps(split, one(0, 1440), min).isEmpty());
        }
    }

    @Test
    public void matchableOverlaps_noFreeTimeOnEitherSide_none() {
        for (int min : FILTERS) {
            for (List<TimeSlot> none : Arrays.<List<TimeSlot>>asList(null, new ArrayList<>())) {
                assertTrue(FreeTimeCalculator.matchableOverlaps(none, one(0, 1440), min).isEmpty());
                assertTrue(FreeTimeCalculator.matchableOverlaps(one(0, 1440), none, min).isEmpty());
                assertTrue(FreeTimeCalculator.matchableOverlaps(none, none, min).isEmpty());
            }
        }
        assertTrue(FreeTimeCalculator.matchableFreeSlots(null).isEmpty());
        assertTrue(FreeTimeCalculator.matchableFreeSlots(new ArrayList<>()).isEmpty());
    }
}
