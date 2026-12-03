package com.team4.bintime.timetable;

import android.app.Activity;
import android.content.Context;
import android.widget.LinearLayout;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.auth.MockAuthRepository;
import com.team4.bintime.data.model.Timetable;
import com.team4.bintime.data.repository.MockTimetableRepositoryImpl;
import org.junit.Before;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.ArrayList;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ManualRegistrationDeviceTest {
    private Context context;
    private String uid;
    @Before public void mockOnly() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
        MockAuthRepository auth = MockAuthRepository.shared();
        String email = "manual-empty-ui@kookmin.ac.kr";
        auth.sendSignInLink(email, null); auth.verifySignInLink(email, auth.getIssuedLinkForDemo(), null);
        uid = auth.getCurrentUid(); assertNotNull(uid);
        MockTimetableRepositoryImpl.getInstance().saveTimetable(uid, new Timetable("test", uid, "2026-2"));
    }
    @After public void restore() { MockAuthRepository.shared().signOut(); }
    @Test public void signupStartsEmptyWithoutAddingExampleCourse() { openAndCheck(0); }
    @Test public void signupKeepsAnExistingSavedCourse() {
        MockTimetableRepositoryImpl.getInstance().saveCourse(uid,
                com.team4.bintime.data.model.Course.createSingle("내가 저장한 과목", "공학관 302호", "월", "10:00", "11:30"));
        openAndCheck(1);
    }
    private void openAndCheck(int count) {
        try (ActivityScenario<TimetableSelectModeActivity> s = ActivityScenario.launch(TimetableSelectModeActivity.forSignup(context, "manual-empty-ui@kookmin.ac.kr"))) {
            s.onActivity(a -> a.findViewById(R.id.btnManualInput).performClick());
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            boolean[] found = {false};
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                for (Activity a : new ArrayList<>(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED))) {
                    if (!(a instanceof CourseDirectInputActivity)) continue;
                    found[0] = true;
                    TimetableDraft draft = TimetableDraft.read(a.getIntent());
                    assertNotNull(draft); assertEquals(count, draft.courses.size());
                    assertEquals(count, ((LinearLayout)a.findViewById(R.id.layoutCourseList)).getChildCount());
                    if (count == 1) assertEquals("내가 저장한 과목", draft.courses.get(0).getName());
                    a.finish();
                }
            });
            assertTrue("직접 입력 화면이 열려야 한다", found[0]);
        }
    }
}
