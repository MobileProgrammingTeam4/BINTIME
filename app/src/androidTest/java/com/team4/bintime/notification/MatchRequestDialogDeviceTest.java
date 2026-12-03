package com.team4.bintime.notification;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.auth.MockAuthRepository;
import com.team4.bintime.common.ReachabilityAssertions;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import static org.junit.Assert.*;

/** Mock only: real touch events reach actions after scrolling in both orientations. */
@RunWith(AndroidJUnit4.class)
public class MatchRequestDialogDeviceTest {
    private Context context;
    private boolean wasSuppressed;

    @Before public void mockOnly() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
        MockAuthRepository auth = MockAuthRepository.shared();
        String email = "popup-layout-qa@kookmin.ac.kr";
        auth.sendSignInLink(email, null);
        auth.verifySignInLink(email, auth.getIssuedLinkForDemo(), null);
        assertTrue(auth.isSignedIn());
        NotificationPreferences prefs = new NotificationPreferences(context);
        wasSuppressed = prefs.suppressedToday();
        prefs.suppressToday(true);
    }

    @After public void restore() {
        new NotificationPreferences(context).suppressToday(wasSuppressed);
        MockAuthRepository.shared().signOut();
    }

    @Test public void portraitActionsRemainReachable() throws Exception {
        checkActions(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, "portrait");
    }

    @Test public void landscapeActionsRemainReachable() throws Exception {
        checkActions(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, "landscape");
    }

    private void checkActions(int orientation, String suffix) throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> a.setRequestedOrientation(orientation));
            Thread.sleep(1200);
            idle();
            Bundle[] result = {null};
            scenario.onActivity(a -> {
                a.getSupportFragmentManager().setFragmentResultListener(MatchRequestDialog.RESULT, a,
                        (key, bundle) -> result[0] = bundle);
                MatchRequestDialog.showRequest(a.getSupportFragmentManager(), "received-1");
            });
            idle();
            scenario.onActivity(a -> {
                TextView intro = dialog(a).requireDialog().findViewById(R.id.popupIntro);
                StringBuilder longBio = new StringBuilder();
                for (int i = 0; i < 6; i++) longBio.append("긴 자기소개와 요청 내용을 스크롤해서 확인합니다. ");
                intro.setText(longBio.substring(0, 150));
            });
            idle();
            capture("06-request-initial-" + suffix);
            scenario.onActivity(a -> {
                ReachabilityAssertions.assertFullyVisible(dialog(a).requireDialog().findViewById(R.id.popupAccept));
                ReachabilityAssertions.assertFullyVisible(dialog(a).requireDialog().findViewById(R.id.popupReject));
                ReachabilityAssertions.assertFullyVisible(dialog(a).requireDialog().findViewById(R.id.popupToday));
                // The body still scrolls, while the action footer never leaves the window.
                ReachabilityAssertions.assertReachable(dialog(a).requireDialog().findViewById(R.id.popupIntro));
            });
            idle();
            scenario.onActivity(a -> {
                ReachabilityAssertions.assertFullyVisible(dialog(a).requireDialog().findViewById(R.id.popupIntro));
                ReachabilityAssertions.assertFullyVisible(dialog(a).requireDialog().findViewById(R.id.popupAccept));
                ReachabilityAssertions.assertFullyVisible(dialog(a).requireDialog().findViewById(R.id.popupReject));
                if (orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) {
                    android.widget.ScrollView body = dialog(a).requireDialog().findViewById(R.id.popupContent);
                    assertTrue("가로 화면의 본문이 실제로 스크롤되어야 한다", body.getScrollY() > 0);
                }
            });
            capture("06-request-actions-" + suffix);
            scenario.onActivity(a -> ReachabilityAssertions.assertReachable(
                    dialog(a).requireDialog().findViewById(R.id.popupToday)));
            capture("07-request-today-" + suffix);
            tap(scenario, R.id.popupAccept);
            assertNotNull("실제 터치로 수락 결과가 전달되어야 한다", result[0]);
            assertEquals("ACCEPTED", result[0].getString("status"));
            assertEquals("received-1", result[0].getString("id"));
            result[0] = null;
            scenario.onActivity(a -> MatchRequestDialog.showRequest(a.getSupportFragmentManager(), "received-1"));
            idle();
            tap(scenario, R.id.popupReject);
            assertNotNull("실제 터치로 거절 결과가 전달되어야 한다", result[0]);
            assertEquals("REJECTED", result[0].getString("status"));
        }
    }

    private static MatchRequestDialog dialog(MainActivity a) {
        return (MatchRequestDialog) a.getSupportFragmentManager().findFragmentByTag(MatchRequestDialog.RESULT);
    }

    private static void tap(ActivityScenario<MainActivity> scenario, int id) {
        int[] point = new int[2];
        scenario.onActivity(a -> {
            View view = dialog(a).requireDialog().findViewById(id);
            ReachabilityAssertions.assertReachable(view);
            assertTrue(view.isEnabled());
            view.getLocationOnScreen(point);
            point[0] += view.getWidth() / 2;
            point[1] += view.getHeight() / 2;
        });
        long down = SystemClock.uptimeMillis();
        MotionEvent press = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, point[0], point[1], 0);
        MotionEvent release = MotionEvent.obtain(down, down + 80, MotionEvent.ACTION_UP, point[0], point[1], 0);
        try {
            InstrumentationRegistry.getInstrumentation().sendPointerSync(press);
            InstrumentationRegistry.getInstrumentation().sendPointerSync(release);
        } finally { press.recycle(); release.recycle(); }
        idle();
    }

    private static void idle() { InstrumentationRegistry.getInstrumentation().waitForIdleSync(); }

    private void capture(String name) throws Exception {
        idle();
        Thread.sleep(150); // let the scrolled frame draw before taking UI evidence
        Bitmap image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        File dir = new File(context.getExternalFilesDir(null), "bt055-qa");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        image.recycle();
    }
}
