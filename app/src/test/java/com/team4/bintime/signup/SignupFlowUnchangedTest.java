package com.team4.bintime.signup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import com.team4.bintime.signup.SignupProfileFirst.AfterTimetable;
import com.team4.bintime.signup.SignupProfileFirst.AnalyzeStart;

import org.junit.After;
import org.junit.Test;

import java.util.Collections;

/**
 * 가입이 아닌 흐름(마이 페이지·검수 화면에서 시간표 새로 등록)은 가입 이메일이 없다(null).
 * 공유 보관소에 다른 값이 남아 있어도 지금과 똑같이 동작해야 한다.
 */
public class SignupFlowUnchangedTest {

    @After
    public void tearDown() {
        SignupProfileFirst.store().clear();
    }

    @Test
    public void myPageNewTimetable_neverOpensProfile_andJustFinishes() {
        SignupProfileFirst.store().put(new SignupProfileFirst.Draft("someone@test.ac.kr", "n", "d", "1학년", "여성",
                "b", Collections.singletonList("t"), null));
        for (AnalyzeStart start : AnalyzeStart.values()) {
            assertFalse(SignupProfileFirst.shouldOpenDeferredProfile(SignupProfileFirst.ENABLED, null, false,
                    SignupProfileFirst.store(), start));
        }
        assertEquals(AfterTimetable.FINISH, SignupProfileFirst.afterTimetableSaved(SignupProfileFirst.ENABLED, null,
                SignupProfileFirst.store()));
    }

    @Test
    public void signupWithoutKeptProfile_opensProfileLikeBefore() {
        assertEquals(AfterTimetable.OPEN_PROFILE, SignupProfileFirst.afterTimetableSaved(SignupProfileFirst.ENABLED,
                "new@test.ac.kr", SignupProfileFirst.store()));
    }

    @Test
    public void abandonedSignup_clearedStore_isNotReusedOnNextAttempt() {
        SignupProfileFirst.store().put(new SignupProfileFirst.Draft("new@test.ac.kr", "n", "d", "1학년", "여성",
                "b", Collections.singletonList("t"), null));
        SignupProfileFirst.store().clear(); // 가입 화면에서 뒤로 나감
        assertEquals(AfterTimetable.OPEN_PROFILE, SignupProfileFirst.afterTimetableSaved(SignupProfileFirst.ENABLED,
                "new@test.ac.kr", SignupProfileFirst.store()));
    }
}
