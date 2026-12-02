package com.team4.bintime.timetable;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.auth.MockAuthRepository;
import com.team4.bintime.data.model.Timetable;
import com.team4.bintime.data.model.TimeSlot;
import com.team4.bintime.data.repository.MockTimetableRepositoryImpl;
import com.team4.bintime.request.MockRequestRepository;
import com.team4.bintime.request.RequestRepository;
import com.team4.bintime.request.RequestRepositories;
import com.team4.bintime.notification.NotificationPreferences;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import static org.junit.Assert.*;

/** Pixel 10 visible UI, Mock only: an actual-date overlay never rewrites selected weekly cells. */
@RunWith(AndroidJUnit4.class)
public class ConfirmedTimetableDeviceTest {
    private TextView match(View view) {
        if (view instanceof TextView && "확정된\n매칭".contentEquals(((TextView)view).getText())) return (TextView)view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup)view).getChildCount(); i++) {
            TextView found = match(((ViewGroup)view).getChildAt(i)); if (found != null) return found;
        }
        return null;
    }
    @Test public void confirmedBlockAppearsAndEndRemovesOnlyOverlay() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
        MockAuthRepository auth = MockAuthRepository.shared();
        String email = "remaining170@kookmin.ac.kr";
        auth.sendSignInLink(email, null); auth.verifySignInLink(email, auth.getIssuedLinkForDemo(), null);
        String uid = auth.getCurrentUid();
        assertNotNull("시간표 테스트 계정의 이메일 링크 인증이 완료되어야 합니다", uid);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        Timetable timetable = new Timetable("fixture", uid, "2026-2");
        timetable.setFreeSlots(Collections.singletonList(new TimeSlot(today.getDayOfWeek().getValue(), 780, 1020)));
        MockTimetableRepositoryImpl.getInstance().saveTimetable(uid, timetable);
        com.team4.bintime.data.repository.TimetableRepositories.get(context).saveFreeSlots(timetable.getFreeSlots(), null);
        MockRequestRepository requests = new MockRequestRepository(uid, false);
        RequestRepository.Item item = new RequestRepository.Item("fixture170", uid, "partner", uid, "스터디",
                today.toString(), 840, 900, RequestRepository.Status.ACCEPTED, RequestRepository.MatchStatus.ACTIVE, 0);
        java.lang.reflect.Method add = MockRequestRepository.class.getDeclaredMethod("add", RequestRepository.Item.class);
        add.setAccessible(true); add.invoke(requests, item);
        RequestRepositories.restoreMock(context, requests);
        new NotificationPreferences(context).suppressToday(true);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> a.selectTab(R.id.nav_timetable));
            Thread.sleep(1200);
            scenario.onActivity(a -> {
                TextView block = match(a.findViewById(R.id.timetable_week)); assertNotNull(block);
                assertTrue(block.isShown());
                assertTrue(block.getContentDescription().toString().contains("14:00 ~ 15:00"));
                assertEquals(64, Math.round(block.getHeight() / a.getResources().getDisplayMetrics().density));
                block.requestRectangleOnScreen(new Rect(0, 0, block.getWidth(), block.getHeight()), true);
            });
            Thread.sleep(300);
            Bitmap screenshot = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
            File dir = new File(context.getExternalFilesDir(null), "matching170"); assertTrue(dir.isDirectory() || dir.mkdirs());
            try (FileOutputStream out = new FileOutputStream(new File(dir, "confirmed-timetable.png"))) { screenshot.compress(Bitmap.CompressFormat.PNG, 100, out); }
            screenshot.recycle();
            java.lang.reflect.Field status = RequestRepository.Item.class.getDeclaredField("matchStatus"); status.setAccessible(true);
            scenario.onActivity(a -> {
                try { status.set(item, RequestRepository.MatchStatus.ENDED); } catch (IllegalAccessException e) { throw new AssertionError(e); }
                requests.retry();
                assertNull(match(a.findViewById(R.id.timetable_week)));
            });
            assertEquals(1, MockTimetableRepositoryImpl.getInstance().getTimetable(uid).getFreeSlots().size());
            assertEquals(780, MockTimetableRepositoryImpl.getInstance().getTimetable(uid).getFreeSlots().get(0).getStartMinute());
        } finally { auth.signOut(); }
    }
}
