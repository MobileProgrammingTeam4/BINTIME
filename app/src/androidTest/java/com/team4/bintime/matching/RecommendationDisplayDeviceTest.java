package com.team4.bintime.matching;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.graphics.Bitmap;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.auth.MockAuthRepository;
import com.team4.bintime.model.MatchCandidate;
import com.team4.bintime.notification.MatchRequestDialog;
import com.team4.bintime.notification.NotificationPreferences;
import com.team4.bintime.request.MatchAcceptedActivity;
import com.team4.bintime.request.RequestRepository;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.io.File;
import java.io.FileOutputStream;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class RecommendationDisplayDeviceTest {
    private Context context;
    private String uid;
    private static final String REASON = "관심사와 공통 수업이 있어요";
    @Before public void mockOnly() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
        MockAuthRepository auth = MockAuthRepository.shared();
        String email = "recommendation-display@kookmin.ac.kr";
        auth.sendSignInLink(email, null); auth.verifySignInLink(email, auth.getIssuedLinkForDemo(), null);
        uid = AuthRepositories.get(context).getCurrentUid(); assertNotNull(uid);
        new NotificationPreferences(context).suppressToday(true);
        MatchReasonCache.shared().clear();
    }
    @After public void restore() {
        MatchReasonCache.shared().clear();
        new NotificationPreferences(context).suppressToday(false);
        MockAuthRepository.shared().signOut();
    }
    private MatchCandidate candidate(String date, java.util.List<String> reasons) {
        MatchCandidate c = new MatchCandidate("u1", "테스트 학우", "컴퓨터공학과", 3, "여성", 0, "",
                "14:00", "15:30", "스터디", Collections.emptyList(), reasons, "");
        c.meetingDate = date; return c;
    }
    private void remember(String date) {
        MatchReasonCache.shared().remember(uid, true, candidate(date, Collections.singletonList(REASON)), System.currentTimeMillis());
    }
    private static void state(View root, boolean detailed) {
        assertEquals(detailed ? View.VISIBLE : View.GONE, root.findViewById(R.id.reasons).getVisibility());
        assertEquals(detailed ? View.VISIBLE : View.GONE, root.findViewById(R.id.timeOverlapDivider).getVisibility());
        if (detailed) assertEquals(REASON, ((TextView)root.findViewById(R.id.reasons)).getText().toString());
    }
    @Test public void searchCardRecyclesBetweenDetailedAndCompactWithoutHidingZeroScore() throws Exception {
        try (ActivityScenario<MainActivity> s = ActivityScenario.launch(MainActivity.class)) {
            idle();
            s.onActivity(a -> {
                androidx.recyclerview.widget.RecyclerView list = a.findViewById(R.id.recycler);
                assertTrue(list.getChildCount() > 0);
                View summary = list.getChildAt(0).findViewById(R.id.summary);
                MatchSummaryBinder.bind(summary, candidate("2026-12-01", Collections.singletonList(REASON)), false);
                state(summary, true);
                MatchSummaryBinder.bind(summary, candidate("2026-12-01", Arrays.asList(" ", "")), false);
                state(summary, false);
                assertEquals(View.VISIBLE, summary.findViewById(R.id.matchRate).getVisibility());
                assertEquals("매칭률 0%", ((TextView)summary.findViewById(R.id.matchRate)).getText().toString());
            });
            capture("07-matching-compact");
            s.onActivity(a -> {
                androidx.recyclerview.widget.RecyclerView list = a.findViewById(R.id.recycler);
                View summary = list.getChildAt(0).findViewById(R.id.summary);
                MatchSummaryBinder.bind(summary, candidate("2026-12-01", Collections.singletonList(REASON)), false);
                state(summary, true);
                LinearLayout.LayoutParams params = (LinearLayout.LayoutParams)summary.findViewById(R.id.time).getLayoutParams();
                assertEquals(0f, params.weight, 0f);
                assertEquals(LinearLayout.LayoutParams.WRAP_CONTENT, params.width);
            });
        }
    }
    @Test public void allRequestTabsShowOnlyMatchingCachedReasonsAndUseSnapshotTimes() throws Exception {
        try (ActivityScenario<MainActivity> s = ActivityScenario.launch(MainActivity.class)) {
            idle();
            for (RequestRepository.Tab tab : RequestRepository.Tab.values()) {
                s.onActivity(a -> {
                    a.openRequestTab(tab);
                    RequestRepository.Item item = a.requests().list(tab).get(0);
                    remember(item.meetingDate); a.requests().retry();
                    View card = ((LinearLayout)a.findViewById(R.id.requestCards)).getChildAt(0);
                    state(card, true);
                    assertTrue(((TextView)card.findViewById(R.id.time)).getText().toString().contains("14:00 ~ 15:30"));
                });
                capture("08-request-" + tab.name().toLowerCase(java.util.Locale.ROOT));
                s.onActivity(a -> {
                    MatchReasonCache.shared().clear(); a.requests().retry();
                    state(((LinearLayout)a.findViewById(R.id.requestCards)).getChildAt(0), false);
                });
            }
        }
    }
    @Test public void popupAndAcceptedScreenReuseReasonsAndRecoverWithoutCache() throws Exception {
        try (ActivityScenario<MainActivity> s = ActivityScenario.launch(MainActivity.class)) {
            idle();
            for (boolean cached : new boolean[]{true, false}) {
                s.onActivity(a -> {
                    MatchReasonCache.shared().clear();
                    if (cached) remember(a.requests().find("received-1").meetingDate);
                    MatchRequestDialog.showRequest(a.getSupportFragmentManager(), "received-1");
                });
                idle();
                s.onActivity(a -> {
                    MatchRequestDialog dialog = (MatchRequestDialog)a.getSupportFragmentManager().findFragmentByTag(MatchRequestDialog.RESULT);
                    state(dialog.requireDialog().findViewById(R.id.summary), cached);
                });
                if (cached) capture("09-popup-reasons");
                s.onActivity(a -> ((MatchRequestDialog)a.getSupportFragmentManager().findFragmentByTag(MatchRequestDialog.RESULT)).dismiss());
                idle();
            }
        }
        String date = LocalDate.now(ZoneId.of("Asia/Seoul")).toString();
        RequestRepository.Item accepted = new RequestRepository.Item("accepted-ui", "u1", uid, uid, "스터디", date,
                840, 930, RequestRepository.Status.ACCEPTED, RequestRepository.MatchStatus.ACTIVE, 0);
        for (boolean cached : new boolean[]{true, false}) {
            MatchReasonCache.shared().clear(); if (cached) remember(date);
            try (ActivityScenario<MatchAcceptedActivity> s = ActivityScenario.launch(MatchAcceptedActivity.intent(context, accepted))) {
                s.onActivity(a -> state(a.findViewById(android.R.id.content), cached));
                if (cached) capture("10-accepted-reasons");
            }
        }
    }
    private static void idle() { InstrumentationRegistry.getInstrumentation().waitForIdleSync(); }
    private void capture(String name) throws Exception {
        idle(); Thread.sleep(150);
        Bitmap image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        File dir = new File(context.getExternalFilesDir(null), "bt055-qa");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) { image.compress(Bitmap.CompressFormat.PNG, 100, out); }
        image.recycle();
    }
}
