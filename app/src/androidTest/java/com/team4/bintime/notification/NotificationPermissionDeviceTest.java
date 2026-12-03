package com.team4.bintime.notification;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.widget.TextView;
import androidx.fragment.app.DialogFragment;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Mock 모드에서 안내 UI만 검증한다. 운영 Firebase·FCM·계정·OS 권한을 변경하지 않는다. */
@RunWith(AndroidJUnit4.class)
public class NotificationPermissionDeviceTest {
    @Test public void explanationSurvivesRotationAndLaterDoesNotRequestPermission() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs = context.getSharedPreferences("notificationPermission", Context.MODE_PRIVATE);
        boolean hadExplained = prefs.contains("explained");
        boolean explained = prefs.getBoolean("explained", false);
        boolean hadAsked = prefs.contains("asked");
        boolean asked = prefs.getBoolean("asked", false);
        prefs.edit().remove("explained").remove("asked").commit();
        try (ActivityScenario<NotificationSettingsActivity> scenario = ActivityScenario.launch(NotificationSettingsActivity.class)) {
            scenario.onActivity(a -> {
                assertFalse(AuthRepositories.isFirebaseEnabled(a));
                NotificationPermission.showExplanation(a);
                a.getSupportFragmentManager().executePendingTransactions();
            });
            scenario.recreate();
            scenario.onActivity(a -> {
                DialogFragment dialog = (DialogFragment) a.getSupportFragmentManager().findFragmentByTag(NotificationPermission.EXPLANATION);
                assertNotNull(dialog);
                assertEquals(a.getString(R.string.notification_permission_later),
                        ((TextView) dialog.requireDialog().findViewById(R.id.dialogNegative)).getText().toString());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            // 앞선 인증 가드 검증의 Toast까지 사라진 화면을 촬영한다.
            android.os.SystemClock.sleep(3000);
            Bitmap bitmap = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
            assertNotNull(bitmap);
            try (FileOutputStream out = new FileOutputStream(new File(context.getExternalFilesDir(null), "notification-permission.png"))) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            } finally { bitmap.recycle(); }
            scenario.onActivity(a -> {
                DialogFragment dialog = (DialogFragment) a.getSupportFragmentManager().findFragmentByTag(NotificationPermission.EXPLANATION);
                dialog.requireDialog().findViewById(R.id.dialogNegative).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                assertNull(a.getSupportFragmentManager().findFragmentByTag(NotificationPermission.EXPLANATION));
                assertFalse(a.isFinishing());
                assertTrue(prefs.getBoolean("explained", false));
                assertFalse(prefs.getBoolean("asked", false));
            });
        } finally {
            SharedPreferences.Editor edit = prefs.edit();
            if (hadExplained) edit.putBoolean("explained", explained); else edit.remove("explained");
            if (hadAsked) edit.putBoolean("asked", asked); else edit.remove("asked");
            edit.commit();
        }
    }
}
