package com.team4.bintime.auth;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.widget.EditText;
import android.widget.TextView;
import androidx.fragment.app.Fragment;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.team4.bintime.R;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** #190: 다른 기기 인증 실패 후 재발송·동의 시트 중복 회귀. Mock 전용, 운영 Firebase·메일 미사용. */
@RunWith(AndroidJUnit4.class)
public class PrivacyConsentRegressionDeviceTest {
    @Before public void mockOnly() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
        MockAuthRepository.shared().signOut();
        context.getSharedPreferences("signupConsentMock", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test public void rapidDoubleTapOpensOnlyOneConsentSheet() throws Exception {
        try (ActivityScenario<EmailAuthActivity> scenario = ActivityScenario.launch(EmailAuthActivity.class)) {
            scenario.onActivity(a -> {
                ((EditText) a.findViewById(R.id.etEmail)).setText("consent-double@kookmin.ac.kr");
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
            });
            screenshot("pr190-double-tap.png");
            scenario.onActivity(a -> {
                int count = 0;
                for (Fragment fragment : a.getSupportFragmentManager().getFragments()) {
                    if (fragment instanceof AuthConsentSheet) count++;
                }
                assertEquals("Rapid send taps must create only one consent sheet", 1, count);
                AuthConsentSheet sheet = (AuthConsentSheet) a.getSupportFragmentManager().findFragmentByTag(AuthConsentSheet.TAG);
                sheet.requireView().findViewById(R.id.consentAll).performClick();
                sheet.requireView().findViewById(R.id.consentConfirm).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                assertEquals("consent-double@kookmin.ac.kr", MockAuthRepository.shared().getPendingEmail());
                assertNull(a.getSupportFragmentManager().findFragmentByTag(AuthConsentSheet.TAG));
            });
        }
    }

    @Test public void expiredDifferentDeviceLinkCanBeResent() throws Exception {
        failedDifferentDeviceLinkCanBeResent(true);
    }

    @Test public void invalidDifferentDeviceLinkCanBeResent() throws Exception {
        failedDifferentDeviceLinkCanBeResent(false);
    }

    private void failedDifferentDeviceLinkCanBeResent(boolean expired) throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        MockAuthRepository mock = MockAuthRepository.shared();
        String target = expired ? "consent-expired-other@kookmin.ac.kr" : "consent-invalid-other@kookmin.ac.kr";
        mock.sendSignInLink(target, null);
        String oldLink = mock.getIssuedLinkForDemo();
        if (expired) mock.expirePendingLinkForDemo();
        Intent incoming = new Intent(context, EmailAuthActivity.class)
                .setAction(Intent.ACTION_VIEW).setData(Uri.parse(expired ? oldLink : MockAuthRepository.LINK_PREFIX + "invalid"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try (ActivityScenario<EmailAuthActivity> scenario = ActivityScenario.launch(incoming)) {
            scenario.onActivity(a -> {
                assertEquals(a.getString(R.string.auth_different_device_title),
                        ((TextView) a.findViewById(R.id.tvMainTitle)).getText().toString());
                ((EditText) a.findViewById(R.id.etEmail)).setText(target);
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                AuthConsentSheet sheet = (AuthConsentSheet) a.getSupportFragmentManager().findFragmentByTag(AuthConsentSheet.TAG);
                assertNotNull(sheet);
                sheet.requireView().findViewById(R.id.consentAll).performClick();
                sheet.requireView().findViewById(R.id.consentConfirm).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a -> {
                assertEquals(a.getString(expired ? R.string.auth_expired_title : R.string.auth_invalid_link_title),
                        ((TextView) a.findViewById(R.id.tvMainTitle)).getText().toString());
                assertTrue(a.findViewById(R.id.btnPrimaryAction).isEnabled());
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
            });
            screenshot(expired ? "pr190-expired-resend.png" : "pr190-invalid-resend.png");
            assertNotEquals("Resend must issue a fresh link after consent", oldLink, mock.getIssuedLinkForDemo());
            assertEquals(target, mock.getPendingEmail());
            scenario.onActivity(a -> assertEquals(a.getString(R.string.auth_check_email_title),
                    ((TextView) a.findViewById(R.id.tvMainTitle)).getText().toString()));
        }
    }

    @Test public void validDifferentDeviceLinkVerifiesAfterConsent() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        MockAuthRepository mock = MockAuthRepository.shared();
        String target = "consent-valid-other@kookmin.ac.kr";
        mock.sendSignInLink(target, null);
        Intent incoming = new Intent(context, EmailAuthActivity.class)
                .setAction(Intent.ACTION_VIEW).setData(Uri.parse(mock.getIssuedLinkForDemo()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try (ActivityScenario<EmailAuthActivity> scenario = ActivityScenario.launch(incoming)) {
            scenario.onActivity(a -> {
                a.findViewById(R.id.btnPrimaryAction).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
                AuthConsentSheet sheet = (AuthConsentSheet) a.getSupportFragmentManager().findFragmentByTag(AuthConsentSheet.TAG);
                assertNotNull(sheet);
                sheet.requireView().findViewById(R.id.consentAll).performClick();
                sheet.requireView().findViewById(R.id.consentConfirm).performClick();
                a.getSupportFragmentManager().executePendingTransactions();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertTrue(mock.isSignedIn());
            assertNull(mock.getPendingEmail());
        }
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
