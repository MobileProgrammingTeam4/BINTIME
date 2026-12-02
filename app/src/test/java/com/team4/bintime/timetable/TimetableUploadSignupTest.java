package com.team4.bintime.timetable;

import static org.junit.Assert.assertEquals;

import com.team4.bintime.signup.SignupProfileFirst.AnalyzeStart;

import org.junit.Test;

/** 가입 중 프로필 먼저 입력: 분석 시작 결과를 판정 입력으로 바꾸는 규칙. */
public class TimetableUploadSignupTest {

    @Test
    public void analyzeResultMapsToStart() {
        assertEquals(AnalyzeStart.NONE, TimetableUploadActivity.toStart(null));
        assertEquals(AnalyzeStart.NONE,
                TimetableUploadActivity.toStart(TimetableUploadController.AnalyzeResult.IGNORED));
        assertEquals(AnalyzeStart.STARTED,
                TimetableUploadActivity.toStart(TimetableUploadController.AnalyzeResult.STARTED));
        assertEquals(AnalyzeStart.RECOGNIZING,
                TimetableUploadActivity.toStart(TimetableUploadController.AnalyzeResult.RECOGNIZING));
        assertEquals(AnalyzeStart.OPEN_REVIEW,
                TimetableUploadActivity.toStart(TimetableUploadController.AnalyzeResult.OPEN_REVIEW));
    }

    @Test
    public void everyAnalyzeResultIsMapped() {
        // 새 값이 생기면 여기서 알 수 있게 모든 값을 돌려 본다(예외 없이 NONE 이상으로 바뀐다).
        for (TimetableUploadController.AnalyzeResult r : TimetableUploadController.AnalyzeResult.values()) {
            TimetableUploadActivity.toStart(r);
        }
    }
}
