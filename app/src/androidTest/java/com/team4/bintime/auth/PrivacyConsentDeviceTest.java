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
                v.findViewById(R.id.consentNoticeToggle).performClick();
                assertEquals(View.VISIBLE, v.findViewById(R.id.consentNotice).getVisibility());
                assertFalse(((MaterialCheckBox) v.findViewById(R.id.privacyConsent)).isChecked());
                v.findViewById(R.id.consentNoticeToggle).performClick();
            });
            scenario.onActivity(a -> {
                AuthConsentSheet s = sheet(a);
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

    @Test public void freshActivityWithPendingEmailRestoresConsentAndVerifiesLink() {
        MockAuthRepository mock = MockAuthRepository.shared();
        String target = "consent-restart@kookmin.ac.kr";
        try (ActivityScenario<EmailAuthActivity> scenario = ActivityScenario.launch(EmailAuthActivity.class)) {
            scenario.onActivity(a -> {
                ((EditText) a.findViewById(R.id.etEmail)).setText(target);
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                sheet(a).requireView().findViewById(R.id.consentAll).performClick();
                sheet(a).requireView().findViewById(R.id.consentConfirm).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                assertEquals(target, mock.getPendingEmail());
                assertTrue(new ConsentRecordStore(a).matches(target));
                assertFalse(new ConsentRecordStore(a).matches("other@kookmin.ac.kr"));
            });
        }
        String link = mock.getIssuedLinkForDemo();
        android.content.Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        // Bundle 없는 새 Activity에서 저장된 내역으로 링크 복귀를 검증한다.
        android.content.Intent intent = new android.content.Intent(context, EmailAuthActivity.class)
                .setAction(android.content.Intent.ACTION_VIEW).setData(android.net.Uri.parse(link))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try (ActivityScenario<EmailAuthActivity> ignored = ActivityScenario.launch(intent)) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertTrue(mock.isSignedIn());
            assertNull(mock.getPendingEmail());
        }
    }
    @Test public void pendingEmailWithoutMatchingRecordStillRequiresConsent() {
        MockAuthRepository mock = MockAuthRepository.shared();
        String target = "consent-unrecorded@kookmin.ac.kr";
        android.content.Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue(new ConsentRecordStore(context).record("different@kookmin.ac.kr"));
        mock.sendSignInLink(target, null);
        android.content.Intent intent = new android.content.Intent(context, EmailAuthActivity.class)
                .setAction(android.content.Intent.ACTION_VIEW).setData(android.net.Uri.parse(mock.getIssuedLinkForDemo()))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try (ActivityScenario<EmailAuthActivity> scenario = ActivityScenario.launch(intent)) {
            scenario.onActivity(a -> {
                assertFalse(mock.isSignedIn());
                assertEquals(target, ((EditText) a.findViewById(R.id.etEmail)).getText().toString());
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                assertFalse(sheet(a).requireView().findViewById(R.id.consentConfirm).isEnabled());
            });
        }
    }

    @Test public void legalDetailsOpenPublicPagesWithoutCheckingConsent() {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        android.content.IntentFilter filter = new android.content.IntentFilter(android.content.Intent.ACTION_VIEW);
        filter.addCategory(android.content.Intent.CATEGORY_BROWSABLE);
        filter.addDataScheme("https");
        // 브라우저 실행을 가로채 실제 네트워크 없이 전문 보기 액션만 검증한다.
        android.app.Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(filter,
                new android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null), true);
        try (ActivityScenario<EmailAuthActivity> scenario = ActivityScenario.launch(EmailAuthActivity.class)) {
            scenario.onActivity(a -> {
                assertEquals("https://bintime-mobile.web.app/privacy", com.team4.bintime.profile.LegalPages.Page.PRIVACY.url());
                assertEquals("https://bintime-mobile.web.app/terms", com.team4.bintime.profile.LegalPages.Page.TERMS.url());
                ((EditText) a.findViewById(R.id.etEmail)).setText("consent-links@kookmin.ac.kr");
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                View v = sheet(a).requireView();
                v.findViewById(R.id.privacyConsentDetails).performClick();
                assertEquals(1, monitor.getHits());
                v.findViewById(R.id.consentTermsDetails).performClick();
                assertEquals(2, monitor.getHits());
                assertFalse(((MaterialCheckBox) v.findViewById(R.id.privacyConsent)).isChecked());
                assertFalse(((MaterialCheckBox) v.findViewById(R.id.consentTerms)).isChecked());
                assertFalse(v.findViewById(R.id.consentConfirm).isEnabled());
            });
        } finally { instrumentation.removeMonitor(monitor); }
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
