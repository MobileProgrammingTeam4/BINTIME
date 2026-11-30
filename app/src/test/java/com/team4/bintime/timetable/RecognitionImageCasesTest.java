package com.team4.bintime.timetable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.team4.bintime.data.recognition.RecognitionMerger;
import com.team4.bintime.data.recognition.RecognitionResult;
import com.team4.bintime.data.recognition.RecognitionReview;
import com.team4.bintime.data.recognition.RecognitionReview.Flag;
import com.team4.bintime.data.recognition.RecognizedCourse;
import com.team4.bintime.data.repository.CourseValidator;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * [BT-057] 여러 장(A)·중복(B)·잘린 이미지(C)·시간 이상(D5) 사례. 인식 결과를 합성해 병합 → 검수 판정을 본다.
 * 이미지를 읽지 않으므로 "모델이 잘린 이미지를 어떻게 읽는지"는 확인하지 않는다(docs/BT-057.md AVD 확인 절차).
 */
public class RecognitionImageCasesTest {

    private static RecognizedCourse c(String name, int day, int start, int end, double confidence, int image) {
        return new RecognizedCourse(name, day, start, end, null, "강의실 1", confidence, image);
    }

    private static TimetableDraft draft(int images, RecognizedCourse... courses) {
        return RecognitionDrafts.toDraft(
                new RecognitionResult(Arrays.asList(courses), Collections.emptyList(), 0, images));
    }

    private static List<String> days(TimetableDraft draft) {
        List<String> days = new ArrayList<>();
        for (Course row : draft.courses) days.add(row.getDay());
        return days;
    }

    // ── A. 여러 장 ─────────────────────────────────────────────

    @Test
    public void a2_twoToFiveImages_keepEveryCourse_andSourceImage() {
        for (int images = 2; images <= 5; images++) {
            List<RecognizedCourse> courses = new ArrayList<>();
            for (int i = 0; i < images; i++) courses.add(c("과목 " + (char) ('A' + i), i + 1, 540, 615, 0.9, i));
            RecognitionResult result = new RecognitionResult(courses, Collections.emptyList(), 0, images);

            List<RecognitionMerger.MergedCourse> merged = RecognitionMerger.merge(result);
            assertEquals("images=" + images, images, merged.size());
            for (int i = 0; i < images; i++) {
                assertEquals(Collections.singletonList(i), merged.get(i).slots.get(0).sourceImages);
            }
            TimetableDraft draft = RecognitionDrafts.toDraft(result);
            assertTrue(RecognitionReview.canConfirm(RecognitionDrafts.check(draft)));
            assertNull(CourseValidator.validateAll(TimetableDraftMapper.toCourses(draft)));
        }
    }

    @Test
    public void a4_differentDaysPerImage_areCombinedInDayOrder_evenIfImagesAreReversed() {
        // 0번 이미지가 목~금, 1번 이미지가 월~수.
        TimetableDraft draft = draft(2,
                c("과목 D", 4, 540, 615, 0.9, 0), c("과목 E", 5, 540, 615, 0.9, 0),
                c("과목 A", 1, 540, 615, 0.9, 1), c("과목 B", 2, 540, 615, 0.9, 1),
                c("과목 C", 3, 540, 615, 0.9, 1));
        assertEquals(Arrays.asList("월", "화", "수", "목", "금"), days(draft));
        for (Set<Flag> flags : RecognitionDrafts.check(draft)) assertTrue(flags.isEmpty());
    }

    @Test
    public void a4_sameCourseSplitAcrossImagesByDay_becomesOneCourseWithTwoSlots() {
        TimetableDraft draft = draft(2, c("과목 A", 4, 540, 615, 0.9, 1), c("과목 A", 1, 540, 615, 0.9, 0));
        List<com.team4.bintime.data.model.Course> courses = TimetableDraftMapper.toCourses(draft);
        assertEquals(1, courses.size());
        assertEquals(2, courses.get(0).getTimeSlots().size());
        // 요일이 다르므로 중복 병합 표시는 없다.
        for (Set<Flag> flags : RecognitionDrafts.check(draft)) assertFalse(flags.contains(Flag.MERGED_DUPLICATE));
    }

    // ── B. 중복 ────────────────────────────────────────────────

    @Test
    public void b1_sameTimetableInTwoFiles_isMergedIntoOneSet() {
        // URI 가 다른 같은 사진은 선택에서 걸러지지 않는다. 인식이 같으면 병합에서 한 벌이 된다.
        TimetableDraft draft = draft(2,
                c("과목 A", 1, 540, 615, 0.9, 0), c("과목 B", 2, 600, 690, 0.8, 0),
                c("과목 A", 1, 540, 615, 0.9, 1), c("과목 B", 2, 600, 690, 0.9, 1));
        assertEquals(2, draft.courses.size());
        List<Set<Flag>> flags = RecognitionDrafts.check(draft);
        for (Set<Flag> f : flags) assertEquals(Collections.singleton(Flag.MERGED_DUPLICATE), f);
        assertTrue(RecognitionReview.canConfirm(flags));
    }

    @Test
    public void b1_sameCourseReadWithDifferentTimes_isNotMergedSilently_butBlocked() {
        // 같은 사진이라도 장마다 시각을 다르게 읽으면 어느 쪽이 맞는지 앱이 고르지 않는다.
        TimetableDraft draft = draft(2, c("과목 A", 1, 540, 615, 0.9, 0), c("과목 A", 1, 540, 630, 0.9, 1));
        assertEquals(2, draft.courses.size());
        List<Set<Flag>> flags = RecognitionDrafts.check(draft);
        for (Set<Flag> f : flags) assertTrue(f.contains(Flag.CONFLICT));
        assertFalse(RecognitionReview.canConfirm(flags));

        draft.courses.remove(0);
        assertTrue(RecognitionReview.canConfirm(RecognitionDrafts.check(draft)));
    }

    @Test
    public void b3_differentCoursesAtSameTimeFromTwoImages_bothStayAndAreMarked_othersAreNot() {
        TimetableDraft draft = draft(2,
                c("과목 A", 1, 540, 630, 0.9, 0), c("과목 B", 1, 540, 630, 0.9, 1),
                c("과목 C", 2, 540, 630, 0.9, 1));
        List<Set<Flag>> flags = RecognitionDrafts.check(draft);
        assertEquals(3, flags.size());
        assertTrue(flags.get(0).contains(Flag.CONFLICT));
        assertTrue(flags.get(1).contains(Flag.CONFLICT));
        assertFalse(flags.get(2).contains(Flag.CONFLICT));
        assertEquals(2, RecognitionReview.blockingCount(flags));
        assertFalse(RecognitionReview.canConfirm(flags));
    }

    // ── C. 잘린 이미지 ─────────────────────────────────────────

    @Test
    public void c1_c2_missingCoursesAreNotInvented_andUserCanAddThem() {
        // 아래쪽(늦은 시간)이 잘림: 오전 수업만. 오른쪽이 잘림: 월~수만.
        TimetableDraft bottomCut = draft(1, c("과목 A", 1, 540, 615, 0.9, 0), c("과목 B", 5, 600, 690, 0.9, 0));
        TimetableDraft rightCut = draft(1, c("과목 A", 1, 540, 615, 0.9, 0), c("과목 B", 3, 600, 690, 0.9, 0));
        assertEquals(Arrays.asList("월", "금"), days(bottomCut));
        assertEquals(Arrays.asList("월", "수"), days(rightCut));

        // 빠진 수업은 사용자가 검수에서 추가한다.
        bottomCut.courses.add(new Course("과목 C", "강의실 2", "금", "18:00", "19:30"));
        rightCut.courses.add(new Course("과목 D", "강의실 2", "목", "09:00", "10:30"));
        for (TimetableDraft draft : Arrays.asList(bottomCut, rightCut)) {
            assertTrue(RecognitionReview.canConfirm(RecognitionDrafts.check(draft)));
            List<com.team4.bintime.data.model.Course> courses = TimetableDraftMapper.toCourses(draft);
            assertEquals(3, courses.size());
            assertNull(CourseValidator.validateAll(courses));
        }
    }

    @Test
    public void c3_partialBlockWithLowConfidence_isHighlighted_untilUserEditsIt() {
        TimetableDraft draft = draft(1, c("과목 A", 1, 1020, 1050, 0.6, 0));
        List<Set<Flag>> flags = RecognitionDrafts.check(draft);
        assertEquals(Collections.singleton(Flag.LOW_CONFIDENCE), flags.get(0));
        assertTrue(RecognitionReview.canConfirm(flags)); // 강조만 하고 막지 않는다(docs/BT-026.md 4장)

        Course edited = new Course("과목 A", "강의실 1", "월", "17:00", "18:30");
        edited.keepIdentityOf(draft.courses.get(0));
        draft.courses.set(0, edited);
        assertTrue(RecognitionDrafts.check(draft).get(0).isEmpty());
    }

    @Test
    public void c3_partialAndFullBlockFromTwoImages_conflictInsteadOfPickingOne() {
        // 0번 이미지에서는 블록 아래가 잘려 일찍 끝나고, 1번 이미지에는 전체가 보인다.
        TimetableDraft draft = draft(2, c("과목 A", 1, 1020, 1050, 0.6, 0), c("과목 A", 1, 1020, 1110, 0.95, 1));
        List<Set<Flag>> flags = RecognitionDrafts.check(draft);
        assertEquals(2, flags.size());
        assertTrue(flags.get(0).contains(Flag.CONFLICT));
        assertTrue(flags.get(1).contains(Flag.CONFLICT));
        assertFalse(RecognitionReview.canConfirm(flags));
    }

    // ── D5. 30분 단위가 아닌 시각 ──────────────────────────────

    @Test
    public void d5_timesOffTheThirtyMinuteGrid_areKeptAsRead() {
        // 수업 시각은 분 단위 계약이라 30분 단위가 아니어도 정상이다(30분 단위는 공강 선택에만 쓴다).
        TimetableDraft draft = draft(1, c("과목 A", 1, 545, 620, 0.9, 0));
        assertEquals("09:05", draft.courses.get(0).getStartTime());
        assertEquals("10:20", draft.courses.get(0).getEndTime());
        assertTrue(RecognitionDrafts.check(draft).get(0).isEmpty());
        assertNull(CourseValidator.validateAll(TimetableDraftMapper.toCourses(draft)));
    }
}
