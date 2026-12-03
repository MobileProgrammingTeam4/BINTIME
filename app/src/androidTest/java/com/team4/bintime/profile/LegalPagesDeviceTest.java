package com.team4.bintime.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.widget.ListView;

import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.auth.MockAuthRepository;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * 마이 페이지 「이용약관 및 개인정보 처리방침」이 선택 창을 띄우고, 고른 문서의 공개 페이지를 브라우저로 여는지.
 * 브라우저는 실제로 열지 않는다(ActivityMonitor 가 https VIEW 인텐트를 가로채 막는다). Mock 모드.
 */
@RunWith(AndroidJUnit4.class)
public class LegalPagesDeviceTest {

    private static final String EMAIL = "legal.qa@kookmin.ac.kr";
    private Context context;
    private String previousSuppression;

    @Before
    public void mockOnly() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
        previousSuppression = context.getSharedPreferences("mockNotificationSettings", Context.MODE_PRIVATE)
                .getString("suppressedDate", "");
        // Mock 받은 요청 팝업이 선택 창을 가리지 않게 오늘 팝업을 숨긴다(DeleteAccountDeviceTest 와 같음).
        new com.team4.bintime.notification.NotificationPreferences(context).suppressToday(true);
        MockAuthRepository auth = MockAuthRepository.shared();
        auth.sendSignInLink(EMAIL, null);
        auth.verifySignInLink(EMAIL, auth.getIssuedLinkForDemo(), null);
        assertTrue(auth.isSignedIn());
    }

    @After
    public void signOut() {
        context.getSharedPreferences("mockNotificationSettings", Context.MODE_PRIVATE)
                .edit().putString("suppressedDate", previousSuppression).commit();
        MockAuthRepository.shared().signOut();
    }

    @Test
    public void menuOpensChooserAndEachPageInBrowser() throws Exception {
        for (LegalPages.Page page : LegalPages.Page.values()) {
            assertOpens(page);
        }
    }

    private void assertOpens(LegalPages.Page page) throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        // https VIEW 인텐트를 가로채 기록하고 실제 브라우저는 열지 않는다.
        Intent[] opened = {null};
        Instrumentation.ActivityMonitor browser = new Instrumentation.ActivityMonitor() {
            @Override
            public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (!Intent.ACTION_VIEW.equals(intent.getAction()) || intent.getData() == null
                        || !"https".equals(intent.getData().getScheme())) return null;
                opened[0] = intent;
                return new Instrumentation.ActivityResult(0, null);
            }
        };
        instrumentation.addMonitor(browser);
        try (ActivityScenario<MainActivity> main = ActivityScenario.launch(MainActivity.class)) {
            main.onActivity(a -> ((BottomNavigationView) a.findViewById(R.id.bottomNav)).setSelectedItemId(R.id.nav_my));
            idle();
            // 빠르게 두 번 눌러도 선택 창은 하나만 뜬다.
            main.onActivity(a -> {
                a.findViewById(R.id.menuTerms).performClick();
                a.findViewById(R.id.menuTerms).performClick();
            });
            idle();
            main.onActivity(a -> {
                assertEquals(1, countDialogs(a));
                AlertDialog dialog = (AlertDialog) findDialog(a).requireDialog();
                ListView list = dialog.getListView();
                assertEquals(2, list.getAdapter().getCount());
                assertEquals(a.getString(page.label), list.getAdapter().getItem(page.ordinal()).toString());
                list.performItemClick(list.getChildAt(page.ordinal()), page.ordinal(), page.ordinal());
            });
            idle();
            assertNotNull("브라우저 인텐트가 없음: " + page, opened[0]);
            assertEquals(page.url(), opened[0].getData().toString());
            assertTrue(opened[0].hasCategory(Intent.CATEGORY_BROWSABLE));
            main.onActivity(a -> assertEquals(0, countDialogs(a))); // 고르면 창이 닫힌다
        } finally {
            instrumentation.removeMonitor(browser);
        }
    }

    private static DialogFragment findDialog(MainActivity activity) {
        for (Fragment fragment : activity.getSupportFragmentManager().getFragments()) {
            if (!(fragment instanceof MyPageFragment)) continue;
            Fragment dialog = fragment.getChildFragmentManager().findFragmentByTag(LegalPagesDialog.TAG);
            if (dialog instanceof DialogFragment) return (DialogFragment) dialog;
        }
        return null;
    }

    private static int countDialogs(MainActivity activity) {
        int count = 0;
        for (Fragment fragment : activity.getSupportFragmentManager().getFragments()) {
            if (!(fragment instanceof MyPageFragment)) continue;
            for (Fragment child : fragment.getChildFragmentManager().getFragments()) {
                if (child instanceof LegalPagesDialog) count++;
            }
        }
        return count;
    }

    private static void idle() throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(900);
    }
}
