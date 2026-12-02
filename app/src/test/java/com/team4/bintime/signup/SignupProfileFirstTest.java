package com.team4.bintime.signup;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.team4.bintime.signup.SignupProfileFirst.AfterTimetable;
import com.team4.bintime.signup.SignupProfileFirst.AnalyzeStart;
import com.team4.bintime.signup.SignupProfileFirst.Draft;
import com.team4.bintime.signup.SignupProfileFirst.Store;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 가입 중 프로필 먼저 입력: 보관소와 화면 분기 판정. 이메일·이름은 가짜 값이다. */
public class SignupProfileFirstTest {

    private static final String EMAIL = "student@test.ac.kr";
    private final Store store = new Store();

    private static Draft draft(String email) {
        return new Draft(email, "닉네임", "테스트학과", "2학년", "여성", "소개", Arrays.asList("운동", "카페"),
                new byte[]{1, 2, 3});
    }

    // ── 보관소 ─────────────────────────────────────────────────

    @Test
    public void putThenGet_sameEmail_returnsDraft() {
        Draft d = draft(EMAIL);
        assertTrue(store.put(d));
        assertSame(d, store.get(EMAIL));
        assertTrue(store.has(EMAIL));
        assertArrayEquals(new byte[]{1, 2, 3}, store.get(EMAIL).photoJpeg());
        assertEquals(Arrays.asList("운동", "카페"), store.get(EMAIL).tags);
    }

    @Test
    public void emailIsComparedIgnoringCaseAndSpaces() {
        store.put(draft(EMAIL));
        assertTrue(store.has(" Student@TEST.ac.kr "));
    }

    @Test
    public void differentEmail_returnsNothing() {
        store.put(draft(EMAIL));
        assertNull(store.get("other@test.ac.kr"));
        assertFalse(store.has(null));
        assertFalse(store.has(""));
    }

    @Test
    public void blankEmail_isNotStored() {
        assertFalse(store.put(draft(null)));
        assertFalse(store.put(draft("  ")));
        assertFalse(store.put(null));
        assertNull(store.get(EMAIL));
    }

    @Test
    public void clear_removesDraft() {
        store.put(draft(EMAIL));
        store.clear();
        assertNull(store.get(EMAIL));
        store.clear(); // 두 번 불러도 안전
    }

    @Test
    public void secondSignupAttempt_replacesAndDoesNotMix() {
        store.put(draft("first@test.ac.kr"));
        store.put(draft(EMAIL));
        assertNull(store.get("first@test.ac.kr"));
        assertTrue(store.has(EMAIL));
    }

    @Test
    public void photoBytes_areCopied_andEmptyMeansNoPhoto() {
        byte[] jpeg = {9, 8, 7};
        Draft d = new Draft(EMAIL, "닉네임", "학과", "1학년", "남성", "소개", null, jpeg);
        jpeg[0] = 0; // 넣은 뒤 원본을 바꿔도 보관한 값은 그대로
        assertArrayEquals(new byte[]{9, 8, 7}, d.photoJpeg());
        d.photoJpeg()[0] = 0; // 꺼낸 값을 바꿔도 그대로
        assertArrayEquals(new byte[]{9, 8, 7}, d.photoJpeg());
        assertFalse(new Draft(EMAIL, "n", "d", "1학년", "남성", "b", null, new byte[0]).hasPhoto());
        assertNull(d.withPhoto(null).photoJpeg());
        assertEquals("닉네임", d.withPhoto(null).nickname);
    }

    @Test
    public void clear_dropsPhotoBytesToo() {
        store.put(draft(EMAIL));
        store.clear();
        assertNull(store.get(EMAIL));
    }

    @Test
    public void tagsAreCopied_andToStringHidesValues() {
        List<String> tags = new ArrayList<>(Arrays.asList("운동"));
        Draft d = new Draft(EMAIL, "닉네임", "학과", "1학년", "남성", "소개", tags, null);
        tags.add("추가");
        assertEquals(1, d.tags.size());
        assertFalse(d.toString().contains("닉네임"));
        assertFalse(d.toString().contains(EMAIL));
        String withPhoto = draft(EMAIL).toString();
        assertFalse(withPhoto.contains("[1, 2, 3]"));
        assertFalse(withPhoto.contains("[B@"));
    }

    // ── 프로필 먼저 열지 ──────────────────────────────────────

    @Test
    public void opensOnce_onlyWhenSignupAndAnalysisStarted() {
        assertTrue(SignupProfileFirst.shouldOpenDeferredProfile(true, EMAIL, false, store, AnalyzeStart.STARTED));
        assertTrue(SignupProfileFirst.shouldOpenDeferredProfile(true, EMAIL, false, store, AnalyzeStart.RECOGNIZING));
        // 한 번만: 이미 열었으면(회전 후 포함) 다시 열지 않는다.
        assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(true, EMAIL, true, store, AnalyzeStart.STARTED));
    }

    @Test
    public void sequence_openThenReanalyze_neverOpensAgain() {
        boolean opened = false;
        // 첫 분석 시작: 연다.
        if (SignupProfileFirst.shouldOpenDeferredProfile(true, EMAIL, opened, store, AnalyzeStart.STARTED)) {
            opened = true;
        }
        assertTrue(opened);
        // 프로필 화면에서 뒤로 나가 보관한 값이 없어도, 인식 실패 뒤 다시 분석할 때 다시 열지 않는다.
        assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(true, EMAIL, opened, store,
                AnalyzeStart.RECOGNIZING));
        assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(true, EMAIL, opened, store, AnalyzeStart.STARTED));
        // 시간표 저장 뒤에는 보관한 값이 없으므로 지금처럼 프로필 화면을 연다.
        assertEquals(AfterTimetable.OPEN_PROFILE, SignupProfileFirst.afterTimetableSaved(true, EMAIL, store));
    }

    @Test
    public void sequence_profileKeptThenAnalysisFails_storeSurvivesForManualInput() {
        store.put(draft(EMAIL));
        // 분석이 실패해 직접 입력으로 바꿔도 보관소는 그대로다(비우는 곳은 성공·뒤로 나감·로그아웃뿐).
        assertEquals(AfterTimetable.SAVE_DRAFT, SignupProfileFirst.afterTimetableSaved(true, EMAIL, store));
    }

    @Test
    public void doesNotOpen_whenNotSignup() {
        assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(true, null, false, store, AnalyzeStart.STARTED));
        assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(true, " ", false, store, AnalyzeStart.STARTED));
    }

    @Test
    public void doesNotOpen_whenAnalysisDidNotStart() {
        assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(true, EMAIL, false, store, AnalyzeStart.NONE));
        assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(true, EMAIL, false, store, AnalyzeStart.OPEN_REVIEW));
        assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(true, EMAIL, false, store, null));
    }

    @Test
    public void doesNotOpen_whenProfileAlreadyEntered() {
        store.put(draft(EMAIL));
        assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(true, EMAIL, false, store, AnalyzeStart.STARTED));
        // 다른 가입(이메일)의 입력은 이번 가입의 것이 아니다.
        assertTrue(SignupProfileFirst.shouldOpenDeferredProfile(true, "other@test.ac.kr", false, store,
                AnalyzeStart.STARTED));
    }

    @Test
    public void doesNotOpen_whenDisabled() {
        assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(false, EMAIL, false, store, AnalyzeStart.STARTED));
    }

    // ── 시간표 저장 뒤 분기 ───────────────────────────────────

    @Test
    public void afterTimetable_notSignup_finishesLikeBefore() {
        store.put(draft(EMAIL));
        assertEquals(AfterTimetable.FINISH, SignupProfileFirst.afterTimetableSaved(true, null, store));
    }

    @Test
    public void afterTimetable_signupWithoutDraft_opensProfileLikeBefore() {
        assertEquals(AfterTimetable.OPEN_PROFILE, SignupProfileFirst.afterTimetableSaved(true, EMAIL, store));
        store.put(draft("other@test.ac.kr"));
        assertEquals(AfterTimetable.OPEN_PROFILE, SignupProfileFirst.afterTimetableSaved(true, EMAIL, store));
        // 기존 콜백은 null 만 가입이 아닌 것으로 봤다. 빈 문자열도 지금처럼 프로필 화면을 연다.
        assertEquals(AfterTimetable.OPEN_PROFILE, SignupProfileFirst.afterTimetableSaved(true, "", store));
    }

    @Test
    public void afterTimetable_signupWithDraft_savesDraft() {
        store.put(draft(EMAIL));
        assertEquals(AfterTimetable.SAVE_DRAFT, SignupProfileFirst.afterTimetableSaved(true, EMAIL, store));
    }

    @Test
    public void afterTimetable_disabled_ignoresDraft() {
        store.put(draft(EMAIL));
        assertEquals(AfterTimetable.OPEN_PROFILE, SignupProfileFirst.afterTimetableSaved(false, EMAIL, store));
    }

    @Test
    public void sharedStoreIsSingleInstance() {
        assertSame(SignupProfileFirst.store(), SignupProfileFirst.store());
    }
}
