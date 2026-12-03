package com.team4.bintime.request;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.fragment.app.Fragment;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.auth.MockAuthRepository;
import com.team4.bintime.notification.NotificationPreferences;
import com.team4.bintime.review.ReviewWriteActivity;
import org.junit.Before;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

/** #156 리뷰 회귀. Mock 프로세스만 사용하며 운영 데이터·FCM을 호출하지 않는다. */
@RunWith(AndroidJUnit4.class)
public class RequestReviewRegressionDeviceTest {
    private Context context;
    private String oldSuppression;
    @Before public void mockOnly() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
        oldSuppression = context.getSharedPreferences("mockNotificationSettings", Context.MODE_PRIVATE).getString("suppressedDate", "");
        new NotificationPreferences(context).suppressToday(true);
        MockAuthRepository auth = MockAuthRepository.shared();
        String email = "request-review@kookmin.ac.kr";
        auth.sendSignInLink(email, null); auth.verifySignInLink(email, auth.getIssuedLinkForDemo(), null);
    }
    @After public void restore() {
        context.getSharedPreferences("mockNotificationSettings", Context.MODE_PRIVATE).edit().putString("suppressedDate", oldSuppression).commit();
        MockAuthRepository.shared().signOut();
    }

    @Test public void leavingTabDropsDelayedReviewAndNextVisitCanOpenAgain() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> {
                a.openRequestTab(RequestRepository.Tab.COMPLETED);
                java.util.function.BooleanSupplier notificationVisit = a.currentNavigation();
                a.findViewById(R.id.requestSecondary).performClick(); // Mock 응답은 300ms 뒤
                a.selectTab(R.id.nav_timetable);
                assertFalse(notificationVisit.getAsBoolean());
            });
            Thread.sleep(900);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                for (Activity a : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED))
                    assertFalse("원래 탭을 떠난 조회가 후기 화면을 열면 안 된다", a instanceof ReviewWriteActivity);
            });
            scenario.onActivity(a -> {
                a.openRequestTab(RequestRepository.Tab.COMPLETED);
                a.findViewById(R.id.requestSecondary).performClick();
            });
            boolean[] opened = {false};
            for (int i = 0; i < 25 && !opened[0]; i++) {
                Thread.sleep(200);
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    for (Activity a : new ArrayList<>(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)))
                        if (a instanceof ReviewWriteActivity) { opened[0] = true; a.finish(); }
                });
            }
            assertTrue("무효 응답의 pending을 해제해 다음 클릭이 열려야 한다", opened[0]);
        }
    }

    @Test public void matchFailureKeepsPendingCardsAndMalformedMatchOnlyShowsRetry() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> {
                a.openRequestTab(RequestRepository.Tab.COMPLETED);
                Fragment fragment = a.getSupportFragmentManager().findFragmentByTag("tab_" + R.id.nav_matching);
                View root = a.findViewById(R.id.requestContent);
                FaultRepository repository = new FaultRepository();
                RequestTabsController controller = new RequestTabsController(fragment, root, repository, intent -> {}, (uid, cb) -> cb.onSuccess(null));
                repository.matchLoad.fail("매칭 조회 실패");
                controller.show(RequestRepository.Tab.SENT);
                assertEquals(1, ((LinearLayout) root.findViewById(R.id.requestCards)).getChildCount());
                assertTrue(root.findViewById(R.id.requestSecondary).isEnabled());
                controller.show(RequestRepository.Tab.RECEIVED);
                assertEquals(1, ((LinearLayout) root.findViewById(R.id.requestCards)).getChildCount());
                assertTrue(root.findViewById(R.id.requestPrimary).isEnabled());
                controller.show(RequestRepository.Tab.COMPLETED);
                assertEquals(0, ((LinearLayout) root.findViewById(R.id.requestCards)).getChildCount());
                assertEquals("매칭 조회 실패", ((TextView) root.findViewById(R.id.stateMessage)).getText().toString());
                repository.matchLoad.success();
                controller.render();
                LinearLayout cards = root.findViewById(R.id.requestCards);
                assertEquals(2, cards.getChildCount());
                assertEquals(a.getString(R.string.request_retry), ((TextView) cards.getChildAt(0).findViewById(R.id.requestSecondary)).getText().toString());
                assertEquals(a.getString(R.string.request_review), ((TextView) cards.getChildAt(1).findViewById(R.id.requestSecondary)).getText().toString());
            });
        }
    }

    private static final class FaultRepository implements RequestRepository {
        final RequestMatchLoad matchLoad = new RequestMatchLoad();
        public List<Item> list(Tab tab) {
            if (tab == Tab.COMPLETED) return java.util.Arrays.asList(item("bad", Status.ACCEPTED, null, true), item("good", Status.ACCEPTED, MatchStatus.ENDED, true));
            return Collections.singletonList(item("pending", Status.PENDING, null, tab == Tab.SENT));
        }
        private Item item(String id, Status status, MatchStatus match, boolean sent) {
            return new Item(id, "u1", sent, "2026-11-27", 600, 690, status, match);
        }
        public Item find(String id) { return null; }
        public boolean isMock() { return true; }
        public Registration observe(Runnable listener) { listener.run(); return () -> {}; }
        public boolean isLoading() { return false; }
        public String error() { return null; }
        public boolean isLoading(Tab tab) { return matchLoad.isLoading(tab, false); }
        public String error(Tab tab) { return matchLoad.error(tab, null); }
        public String matchError(String id) { return "bad".equals(id) ? "invalid" : null; }
        public void retry() {}
        public boolean isUpdating(String id) { return false; }
        public boolean hasPendingRequest(String uid) { return false; }
        public boolean isSubmitting(String uid) { return false; }
        public void create(RequestDraft draft, Callback callback) { throw new AssertionError(); }
        public void cancel(String id, Callback callback) { throw new AssertionError(); }
        public boolean respond(String id, Status status) { throw new AssertionError(); }
    }
}
