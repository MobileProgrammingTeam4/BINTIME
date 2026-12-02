package com.team4.bintime.auth;

import android.graphics.Bitmap;
import android.widget.EditText;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.team4.bintime.R;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Mock runner: 운영 메일·Firebase·사용자 데이터를 사용하지 않는다. */
@RunWith(AndroidJUnit4.class)
public class PrivacyConsentDeviceTest {
    @Before public void reset() { MockAuthRepository.shared().signOut(); }

    @Test public void sendOpensSheetAndConsentSurvivesRotation() throws Exception {
        try (ActivityScenario<EmailAuthActivity> scenario = ActivityScenario.launch(EmailAuthActivity.class)) {
            scenario.onActivity(a -> {
                assertTrue(AuthRepositories.get(a) instanceof MockAuthRepository);
                ((EditText) a.findViewById(R.id.etEmail)).setText("consent-ui@kookmin.ac.kr");
                assertTrue(a.findViewById(R.id.btnPrimaryAction).isEnabled());
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                assertNull(MockAuthRepository.shared().getPendingEmail());
                View v = sheet(a).requireView();
                assertFalse(v.findViewById(R.id.consentConfirm).isEnabled());
                ((MaterialCheckBox) v.findViewById(R.id.consentAge)).setChecked(true);
                assertEquals(MaterialCheckBox.STATE_INDETERMINATE, ((MaterialCheckBox) v.findViewById(R.id.consentAll)).getCheckedState());
                v.findViewById(R.id.privacyConsentDetails).performClick();
                sheet(a).getChildFragmentManager().executePendingTransactions();
                assertNotNull(sheet(a).getChildFragmentManager().findFragmentByTag(PrivacyConsentSheet.TAG));
                assertFalse(((MaterialCheckBox) v.findViewById(R.id.privacyConsent)).isChecked());
            });
            screenshot("consent-details.png");
            scenario.onActivity(a -> {
                AuthConsentSheet s = sheet(a);
                ((PrivacyConsentSheet) s.getChildFragmentManager().findFragmentByTag(PrivacyConsentSheet.TAG)).dismiss();
                s.getChildFragmentManager().executePendingTransactions();
                s.requireView().findViewById(R.id.consentAll).performClick();
                assertTrue(s.requireView().findViewById(R.id.consentConfirm).isEnabled());
            });
            scenario.recreate();
            scenario.onActivity(a -> {
                View v = sheet(a).requireView();
                assertTrue(v.findViewById(R.id.consentConfirm).isEnabled());
                assertTrue(((MaterialCheckBox) v.findViewById(R.id.consentAll)).isChecked());
                ((MaterialCheckBox) v.findViewById(R.id.privacyConsent)).setChecked(false);
                assertFalse(v.findViewById(R.id.consentConfirm).isEnabled());
                assertEquals(MaterialCheckBox.STATE_INDETERMINATE, ((MaterialCheckBox) v.findViewById(R.id.consentAll)).getCheckedState());
                v.findViewById(R.id.consentAll).performClick();
                v.findViewById(R.id.consentAll).performClick();
                assertFalse(((MaterialCheckBox) v.findViewById(R.id.consentAge)).isChecked());
                assertFalse(((MaterialCheckBox) v.findViewById(R.id.consentTerms)).isChecked());
                assertFalse(((MaterialCheckBox) v.findViewById(R.id.privacyConsent)).isChecked());
                v.findViewById(R.id.consentAll).performClick();
                int[] allPosition = new int[2], agePosition = new int[2];
                v.findViewById(R.id.consentAll).getLocationOnScreen(allPosition);
                v.findViewById(R.id.consentAge).getLocationOnScreen(agePosition);
                assertTrue(allPosition[1] > agePosition[1]);
            });
            screenshot("consent-checked.png");
            scenario.onActivity(a -> {
                sheet(a).requireView().findViewById(R.id.consentConfirm).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                assertEquals("consent-ui@kookmin.ac.kr", MockAuthRepository.shared().getPendingEmail());
                assertNull(a.getSupportFragmentManager().findFragmentByTag(AuthConsentSheet.TAG));
            });
        }
    }

    @Test public void dismissAndStaleEmailDoNotSend() {
        try (ActivityScenario<EmailAuthActivity> scenario = ActivityScenario.launch(EmailAuthActivity.class)) {
            scenario.onActivity(a -> {
                EditText email = a.findViewById(R.id.etEmail);
                email.setText("consent-old@kookmin.ac.kr");
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                assertEquals(View.GONE, sheet(a).requireView().findViewById(R.id.matchSelectionClose).getVisibility());
                sheet(a).requireDialog().onBackPressed();
                a.getSupportFragmentManager().executePendingTransactions();
                assertNull(MockAuthRepository.shared().getPendingEmail());
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                View v = sheet(a).requireView();
                assertFalse(((MaterialCheckBox) v.findViewById(R.id.consentAll)).isChecked());
                email.setText("consent-new@kookmin.ac.kr");
                v.findViewById(R.id.consentAll).performClick();
                v.findViewById(R.id.consentConfirm).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                assertNull(MockAuthRepository.shared().getPendingEmail());
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                View fresh = sheet(a).requireView();
                fresh.findViewById(R.id.consentAll).performClick();
                fresh.findViewById(R.id.consentConfirm).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                assertEquals("consent-new@kookmin.ac.kr", MockAuthRepository.shared().getPendingEmail());
            });
        }
    }

    private static AuthConsentSheet sheet(EmailAuthActivity a) {
        AuthConsentSheet sheet = (AuthConsentSheet) a.getSupportFragmentManager().findFragmentByTag(AuthConsentSheet.TAG);
        assertNotNull(sheet);
        return sheet;
    }
    private static void screenshot(String name) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.waitForIdleSync();
        android.os.SystemClock.sleep(700);
        Bitmap bitmap = instrumentation.getUiAutomation().takeScreenshot();
        assertNotNull(bitmap);
        try (FileOutputStream out = new FileOutputStream(new File(instrumentation.getTargetContext().getExternalFilesDir(null), name))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        } finally { bitmap.recycle(); }
    }
}
