package com.team4.bintime.review;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.TextView;

import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.chat.PartnerSummary;
import com.team4.bintime.report.ReportActivity;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * BT-061 후기 → 신고 UI 연결(Mock 전용). 후기 작성 화면의 '만나지 못했나요?' 가 같은 상대·같은 약속(matchId)으로
 * 신고 화면을 열고, 사유를 고르기 전에는 제출할 수 없는지 본다. 신고 저장·열람 제어는 B(BT-051) 테스트가 맡는다.
 * Mock 모드(FirebaseApp 없음, BinTimeTestRunner)라 운영 호출이 없고, 이 테스트는 신고를 제출하지 않는다.
 */
@RunWith(AndroidJUnit4.class)
public class ReviewReportLinkDeviceTest {
    private static final String MATCH_ID = "match-seoyeon";
    private static final long TIMEOUT_MILLIS = 5_000;
    private Context context;

    @Before public void mockOnly() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
    }

    @Test public void notMetLink_opensReportForSamePartnerAndMatch_withoutSubmitting() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        PartnerSummary partner = new PartnerSummary("mock-seoyeon", "서연", "시각디자인학과 4학년 · 여성", false,
                "오늘 16:33 ~ 19:00", "2시간 27분 겹침");
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(ReportActivity.class.getName(), null, false);
        try (ActivityScenario<ReviewWriteActivity> scenario =
                     ActivityScenario.launch(ReviewWriteActivity.intent(context, MATCH_ID, partner))) {
            scenario.moveToState(Lifecycle.State.RESUMED);
            scenario.onActivity(a -> {
                TextView notMet = a.findViewById(R.id.reviewNotMet);
                assertEquals(a.getString(R.string.review_not_met, "서연"), notMet.getText().toString());
                notMet.performClick();
            });

            Activity report = instrumentation.waitForMonitorWithTimeout(monitor, TIMEOUT_MILLIS);
            assertNotNull("5초 안에 신고 화면이 열리지 않음", report);
            try {
                Intent intent = report.getIntent();
                assertEquals("후기와 같은 약속으로 신고한다", MATCH_ID, intent.getStringExtra("matchId"));
                PartnerSummary reported = PartnerSummary.fromBundle(intent.getBundleExtra("partner"));
                assertNotNull(reported);
                assertEquals("mock-seoyeon", reported.uid);
                assertEquals("서연", reported.name);
                assertEquals("오늘 16:33 ~ 19:00", reported.timeLabel);

                instrumentation.waitForIdleSync();
                instrumentation.runOnMainSync(() -> {
                    assertEquals(View.VISIBLE, report.findViewById(R.id.reportForm).getVisibility());
                    assertTrue("상대 카드에 이름이 보인다", texts(report.findViewById(R.id.reportPartner)).contains("서연"));
                    assertFalse("사유를 고르기 전에는 제출할 수 없다", report.findViewById(R.id.reportSubmit).isEnabled());
                });
            } finally {
                instrumentation.runOnMainSync(report::finish);
            }
            // 신고 화면을 닫으면 후기 작성 화면으로 돌아온다(후기 흐름이 끊기지 않음).
            instrumentation.waitForIdleSync();
            scenario.onActivity(a -> assertFalse(a.isFinishing()));
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    private static String texts(View view) {
        StringBuilder out = new StringBuilder();
        collect(view, out);
        return out.toString();
    }

    private static void collect(View view, StringBuilder out) {
        if (view instanceof TextView) out.append(((TextView) view).getText()).append('\n');
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), out);
        }
    }
}
