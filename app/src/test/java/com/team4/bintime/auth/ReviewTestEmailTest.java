package com.team4.bintime.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.team4.bintime.BuildConfig;

import org.junit.Test;

/**
 * #185 원스토어 심사용 예외 주소. 서버 emailPolicy.isAllowedTestEmail 과 같은 기준(정확한 주소 하나만).
 * 테스트 주소는 가짜 example 주소만 쓴다.
 */
public class ReviewTestEmailTest {

    private static final String REVIEW = "reviewer@example.com";

    @Test
    public void committedBuild_hasNoReviewAddress() {
        // 저장소 기본 빌드(로컬 값 없음)에서는 예외가 꺼져 있어야 한다. CI·일반 개발 빌드가 여기에 해당한다.
        assertEquals("", BuildConfig.REVIEW_TEST_EMAIL);
        assertFalse(EmailVerificationState.isValidUniversityEmail(REVIEW));
    }

    @Test
    public void reviewAddress_exactMatchOnly() {
        assertTrue(EmailVerificationState.isAllowedEmail(REVIEW, REVIEW));
        assertTrue(EmailVerificationState.isAllowedEmail("  Reviewer@Example.COM ", REVIEW));
        assertTrue(EmailVerificationState.isAllowedEmail(REVIEW, " REVIEWER@example.com "));

        assertFalse(EmailVerificationState.isAllowedEmail("reviewer+1@example.com", REVIEW));
        assertFalse(EmailVerificationState.isAllowedEmail("someone@example.com", REVIEW));
        assertFalse(EmailVerificationState.isAllowedEmail("reviewer@example.com.evil.com", REVIEW));
        assertFalse(EmailVerificationState.isAllowedEmail("reviewer@mail.example.com", REVIEW));
    }

    @Test
    public void emptyReviewAddress_disablesException() {
        assertFalse(EmailVerificationState.isAllowedEmail(REVIEW, ""));
        assertFalse(EmailVerificationState.isAllowedEmail(REVIEW, "   "));
        assertFalse(EmailVerificationState.isAllowedEmail(REVIEW, null));
        assertFalse(EmailVerificationState.isAllowedEmail("", ""));
    }

    @Test
    public void kookminStillAllowed_withOrWithoutReviewAddress() {
        assertTrue(EmailVerificationState.isAllowedEmail("student@kookmin.ac.kr", ""));
        assertTrue(EmailVerificationState.isAllowedEmail("student@kookmin.ac.kr", REVIEW));
        assertFalse(EmailVerificationState.isAllowedEmail("student@snu.ac.kr", REVIEW));
    }
}
