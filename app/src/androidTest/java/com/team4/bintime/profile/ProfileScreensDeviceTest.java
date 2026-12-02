package com.team4.bintime.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.EditText;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.auth.EmailAuthActivity;
import com.team4.bintime.auth.MockAuthRepository;
import com.team4.bintime.auth.OnboardingActivity;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;

/**
 * BT-055 온보딩·인증·프로필·마이·차단 목록 화면을 세로·가로, 긴 입력·오류 상태로 띄워
 * 주요 버튼이 화면 밖으로 잘리지 않고(보이거나 스크롤로 닿음) 오류 문구가 보이는지 확인하고 화면을 남긴다.
 * Mock 전용(FirebaseApp 없음): 운영 계정·데이터에 영향이 없다.
 * 스크린샷: /sdcard/Android/data/com.team4.bintime/files/bt055-qa/
 */
@RunWith(AndroidJUnit4.class)
public class ProfileScreensDeviceTest {

    private static final String EMAIL = "bt055.qa@kookmin.ac.kr";
    private static final String LONG_NAME = "가나다라마바사아자차"; // 닉네임 최대 10자
    private static final String LONG_BIO = repeat("공강에 같이 스터디하고 밥 먹을 사람을 찾아요. ", 6).substring(0, 150);
    private static final int[] ORIENTATIONS = {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE};

    private Context context;

    @Before
    public void mockOnly() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
    }

    @After
    public void restore() {
        if (MockAuthRepository.shared().isSignedIn()) {
            // 이 테스트 계정(Mock)의 팝업 숨김 설정만 되돌린다.
            new com.team4.bintime.notification.NotificationPreferences(context).suppressToday(false);
        }
        MockAuthRepository.shared().signOut();
    }

    @Test
    public void signedOutScreensFitInBothOrientations() throws Exception {
        MockAuthRepository.shared().signOut();
        for (int orientation : ORIENTATIONS) {
            String suffix = suffix(orientation);
            try (ActivityScenario<OnboardingActivity> s = ActivityScenario.launch(OnboardingActivity.class)) {
                rotate(s, orientation);
                s.onActivity(a -> {
                    assertReachable(a, R.id.btnStart);
                    assertReachable(a, R.id.tvOnboardingTitle); // 가로에서 제목이 버튼 뒤로 잘리지 않는다
                });
                capture("01-onboarding-" + suffix);
            }
            try (ActivityScenario<EmailAuthActivity> s = ActivityScenario.launch(EmailAuthActivity.class)) {
                rotate(s, orientation);
                s.onActivity(a -> {
                    EditText email = a.findViewById(R.id.etEmail);
                    assertEquals("국민대학교 이메일(@kookmin.ac.kr)", email.getHint().toString());
                    email.setText("very.long.student.address.for.testing@kookmin.ac.kr");
                    email.requestFocus();
                    a.getSystemService(android.view.inputmethod.InputMethodManager.class)
                            .showSoftInput(email, 0);
                });
                Thread.sleep(1200); // 키보드가 올라온 뒤 크기 조정(adjustResize)
                s.onActivity(a -> {
                    assertReachable(a, R.id.btnPrimaryAction);
                    assertReachable(a, R.id.etEmail);
                    assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE,
                            a.findViewById(R.id.tvEmailHelper).getAccessibilityLiveRegion());
                    assertDescribed(a, R.id.btnBack);
                });
                capture("02-email-keyboard-" + suffix);
            }
        }
    }

    @Test
    public void signedInScreensFitWithLongTextAndErrors() throws Exception {
        MockAuthRepository auth = MockAuthRepository.shared();
        auth.sendSignInLink(EMAIL, null);
        auth.verifySignInLink(EMAIL, auth.getIssuedLinkForDemo(), null);
        assertTrue(auth.isSignedIn());
        // Mock 받은 요청 팝업이 마이 화면을 가리지 않게 이 계정의 오늘 팝업을 숨긴다(설정은 계정별).
        new com.team4.bintime.notification.NotificationPreferences(context).suppressToday(true);
        UserProfile profile = UserProfile.createDefault();
        profile.setUid(auth.getCurrentUid());
        profile.setEmail(EMAIL);
        profile.setNickname(LONG_NAME);
        profile.setBio(LONG_BIO);
        profile.setInterestTags(Arrays.asList("스터디", "밥약", "운동", "카페", "산책", "게임", "독서", "영화"));
        MockProfileRepository.shared().saveProfile(profile, null);

        for (int orientation : ORIENTATIONS) {
            String suffix = suffix(orientation);
            Intent create = new Intent(context, ProfileSetupActivity.class)
                    .putExtra(ProfileSetupActivity.EXTRA_MODE, ProfileSetupActivity.MODE_CREATE)
                    .putExtra(ProfileSetupActivity.EXTRA_USER_EMAIL, EMAIL);
            try (ActivityScenario<ProfileSetupActivity> s = ActivityScenario.launch(create)) {
                rotate(s, orientation);
                s.onActivity(a -> {
                    ((EditText) a.findViewById(R.id.etNickname)).setText("");
                    ((EditText) a.findViewById(R.id.etBio)).setText(LONG_BIO);
                    a.findViewById(R.id.btnSubmit).performClick(); // 닉네임·학과 비어 있음 → 오류 표시
                });
                idle();
                s.onActivity(a -> {
                    assertEquals(View.VISIBLE, a.findViewById(R.id.tvNicknameError).getVisibility());
                    assertEquals(View.VISIBLE, a.findViewById(R.id.tvDepartmentError).getVisibility());
                    assertReachable(a, R.id.btnSubmit);
                    assertReachable(a, R.id.tvBioCount);
                    // 오류는 스크린 리더가 읽고, 글자 수는 문장으로 읽는다.
                    assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE,
                            a.findViewById(R.id.tvNicknameError).getAccessibilityLiveRegion());
                    assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE,
                            a.findViewById(R.id.tvDepartmentError).getAccessibilityLiveRegion());
                    assertEquals("0/10", ((android.widget.TextView) a.findViewById(R.id.tvNicknameCount)).getText().toString());
                    assertEquals("최대 150자 중 150자 입력", a.findViewById(R.id.tvBioCount).getContentDescription().toString());
                    assertEquals("학과를 선택해 주세요",
                            ((android.widget.TextView) a.findViewById(R.id.tvDepartmentError)).getText().toString());
                    assertDescribed(a, R.id.btnBack);
                });
                capture("03-profile-errors-" + suffix);
            }
            try (ActivityScenario<MainActivity> s = ActivityScenario.launch(MainActivity.class)) {
                s.onActivity(a -> ((BottomNavigationView) a.findViewById(R.id.bottomNav)).setSelectedItemId(R.id.nav_my));
                rotate(s, orientation);
                s.onActivity(a -> ((BottomNavigationView) a.findViewById(R.id.bottomNav)).setSelectedItemId(R.id.nav_my));
                Thread.sleep(2500); // 앞 화면의 토스트가 사라진 뒤 찍는다
                idle();
                s.onActivity(a -> {
                    assertDescribed(a, R.id.imgMyPhoto);
                    assertEquals(LONG_NAME, ((android.widget.TextView) a.findViewById(R.id.tvMyName)).getText().toString());
                    assertReachable(a, R.id.menuDeleteAccount);
                });
                capture("04-my-long-" + suffix);
            }
            try (ActivityScenario<BlockedUsersActivity> s = ActivityScenario.launch(BlockedUsersActivity.class)) {
                rotate(s, orientation);
                s.onActivity(a -> assertReachable(a, R.id.blockedState));
                capture("05-blocked-empty-" + suffix);
            }
        }
    }

    @Test
    public void clippedChildInsideScrollDoesNotPassReachability() {
        MockAuthRepository.shared().signOut();
        try (ActivityScenario<OnboardingActivity> s = ActivityScenario.launch(OnboardingActivity.class)) {
            s.onActivity(a -> {
                android.widget.ScrollView scroll = new android.widget.ScrollView(a);
                android.widget.FrameLayout clip = new android.widget.FrameLayout(a);
                android.widget.TextView target = new android.widget.TextView(a);
                target.setId(R.id.tvOnboardingTitle);
                target.setText("잘린 테스트 문구");
                clip.addView(target, new android.widget.FrameLayout.LayoutParams(200, 100));
                scroll.addView(clip, new android.widget.ScrollView.LayoutParams(200, 20));
                a.setContentView(scroll);
            });
            idle();
            s.onActivity(a -> org.junit.Assert.assertThrows(AssertionError.class,
                    () -> assertReachable(a, R.id.tvOnboardingTitle)));
        }
    }

    /** 신규 가입은 자기소개·관심 태그 1개 이상이 필수다(#164 SM 결정: 신규 가입만 필수). */
    @Test public void signupCannotSaveWithoutBioAndAtLeastOneTag() {
        MockAuthRepository auth = MockAuthRepository.shared();
        auth.sendSignInLink(EMAIL, null);
        auth.verifySignInLink(EMAIL, auth.getIssuedLinkForDemo(), null);
        UserProfile original = UserProfile.createDefault();
        original.setUid(auth.getCurrentUid()); original.setEmail(EMAIL);
        original.setNickname("저장 전 이름");
        MockProfileRepository.shared().saveProfile(original, null);
        for (int mode : new int[]{ProfileSetupActivity.MODE_CREATE}) {
            Intent intent = new Intent(context, ProfileSetupActivity.class).putExtra(ProfileSetupActivity.EXTRA_MODE, mode);
            try (ActivityScenario<ProfileSetupActivity> s = ActivityScenario.launch(intent)) {
                s.onActivity(a -> {
                    ((EditText)a.findViewById(R.id.etNickname)).setText("저장 후 이름");
                    ((android.widget.TextView)a.findViewById(R.id.tvDepartment)).setText("컴퓨터공학과");
                    ((EditText)a.findViewById(R.id.etBio)).setText("   ");
                    for (int group : new int[]{R.id.chipGroupAiTags, R.id.chipGroupDefaultTags}) {
                        android.view.ViewGroup chips = a.findViewById(group);
                        for (int i = 0; i < chips.getChildCount(); i++)
                            if (chips.getChildAt(i).isSelected()) chips.getChildAt(i).performClick();
                    }
                    a.findViewById(R.id.btnSubmit).performClick();
                    assertEquals(View.VISIBLE, a.findViewById(R.id.tvBioError).getVisibility());
                    assertEquals(View.VISIBLE, a.findViewById(R.id.tvTagsError).getVisibility());
                    assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, a.findViewById(R.id.tvBioError).getAccessibilityLiveRegion());
                    assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, a.findViewById(R.id.tvTagsError).getAccessibilityLiveRegion());
                    assertFalse(a.isFinishing());
                    MockProfileRepository.shared().getProfile(auth.getCurrentUid(), new ProfileRepository.Callback<UserProfile>() {
                        @Override public void onSuccess(UserProfile p) { assertEquals("저장 전 이름", p.getNickname()); }
                        @Override public void onError(String message) { org.junit.Assert.fail(message); }
                    });
                    ((EditText)a.findViewById(R.id.etBio)).setText("같이 공부할 친구를 찾아요");
                    assertEquals(View.GONE, a.findViewById(R.id.tvBioError).getVisibility());
                    a.findViewById(R.id.btnSubmit).performClick(); // 자기소개만 채워도 태그 없이는 저장 불가
                    assertEquals(View.VISIBLE, a.findViewById(R.id.tvTagsError).getVisibility());
                    assertTrue(a.findViewById(R.id.btnSubmit).isEnabled());
                    assertFalse(a.isFinishing());
                    android.view.ViewGroup chips = a.findViewById(R.id.chipGroupDefaultTags);
                    assertTrue(chips.getChildCount() > 0); chips.getChildAt(0).performClick();
                    assertEquals(View.GONE, a.findViewById(R.id.tvTagsError).getVisibility());
                    ((EditText)a.findViewById(R.id.etBio)).setText("");
                    a.findViewById(R.id.btnSubmit).performClick(); // 태그만 채워도 자기소개 없이는 저장 불가
                    assertEquals(View.VISIBLE, a.findViewById(R.id.tvBioError).getVisibility());
                    assertEquals(View.GONE, a.findViewById(R.id.tvTagsError).getVisibility());
                    assertTrue(a.findViewById(R.id.btnSubmit).isEnabled());
                    assertFalse(a.isFinishing());
                });
            }
        }
    }

    /** 프로필 수정은 자기소개·태그가 선택이다. 둘 다 빈 기존 계정도 닉네임만 바꿔 저장할 수 있다. */
    @Test public void editSavesLegacyProfileWithoutBioOrTags() throws Exception {
        MockAuthRepository auth = MockAuthRepository.shared();
        auth.sendSignInLink(EMAIL, null);
        auth.verifySignInLink(EMAIL, auth.getIssuedLinkForDemo(), null);
        UserProfile legacy = UserProfile.createDefault();
        legacy.setUid(auth.getCurrentUid()); legacy.setEmail(EMAIL);
        legacy.setNickname("예전 계정"); legacy.setBio(""); legacy.setInterestTags(java.util.Collections.emptyList());
        MockProfileRepository.shared().saveProfile(legacy, null);
        Intent intent = new Intent(context, ProfileSetupActivity.class)
                .putExtra(ProfileSetupActivity.EXTRA_MODE, ProfileSetupActivity.MODE_EDIT);
        try (ActivityScenario<ProfileSetupActivity> s = ActivityScenario.launch(intent)) {
            idle();
            s.onActivity(a -> {
                assertEquals("자기소개", ((android.widget.TextView) a.findViewById(R.id.tvBioLabel)).getText().toString());
                assertEquals("선호하는 활동 태그", ((android.widget.TextView) a.findViewById(R.id.tvTagsTitle)).getText().toString());
                ((EditText) a.findViewById(R.id.etNickname)).setText("바꾼 이름");
                a.findViewById(R.id.btnSubmit).performClick();
                assertEquals(View.GONE, a.findViewById(R.id.tvBioError).getVisibility());
                assertEquals(View.GONE, a.findViewById(R.id.tvTagsError).getVisibility());
            });
            String[] saved = {null};
            for (int i = 0; i < 50 && !"바꾼 이름".equals(saved[0]); i++) {
                Thread.sleep(100);
                MockProfileRepository.shared().getProfile(auth.getCurrentUid(), new ProfileRepository.Callback<UserProfile>() {
                    @Override public void onSuccess(UserProfile p) { saved[0] = p.getNickname(); }
                    @Override public void onError(String message) { }
                });
            }
            assertEquals("바꾼 이름", saved[0]);
        }
    }

    /** #169: 관심 태그는 20개까지. 넘게 고르지 못하고, 예전에 21개가 저장된 계정은 저장할 때 안내한다. */
    @Test public void interestTagsStopAtTwenty() throws Exception {
        MockAuthRepository auth = MockAuthRepository.shared();
        auth.sendSignInLink(EMAIL, null);
        auth.verifySignInLink(EMAIL, auth.getIssuedLinkForDemo(), null);
        for (int count : new int[]{20, 21}) {
            UserProfile saved = UserProfile.createDefault();
            saved.setUid(auth.getCurrentUid()); saved.setEmail(EMAIL); saved.setNickname("태그상한");
            java.util.List<String> tags = new java.util.ArrayList<>();
            for (int i = 0; i < count; i++) tags.add("저장태그" + i);
            saved.setInterestTags(tags);
            if (count <= 20) MockProfileRepository.shared().saveProfile(saved, null);
            else { // 상한이 생기기 전에 저장된 예전 문서: 저장소 검사를 거치지 않고 넣는다(테스트 전용)
                java.lang.reflect.Field field = MockProfileRepository.class.getDeclaredField("currentProfile");
                field.setAccessible(true); field.set(MockProfileRepository.shared(), saved);
            }
            Intent intent = new Intent(context, ProfileSetupActivity.class)
                    .putExtra(ProfileSetupActivity.EXTRA_MODE, ProfileSetupActivity.MODE_EDIT);
            try (ActivityScenario<ProfileSetupActivity> s = ActivityScenario.launch(intent)) {
                idle();
                s.onActivity(a -> {
                    android.widget.TextView error = a.findViewById(R.id.tvTagsError);
                    if (count == 20) {
                        android.view.ViewGroup defaults = a.findViewById(R.id.chipGroupDefaultTags);
                        View unselected = null;
                        for (int i = 0; i < defaults.getChildCount(); i++)
                            if (!defaults.getChildAt(i).isSelected()) { unselected = defaults.getChildAt(i); break; }
                        org.junit.Assert.assertNotNull(unselected);
                        unselected.performClick();
                        assertFalse(unselected.isSelected());
                    } else {
                        a.findViewById(R.id.btnSubmit).performClick();
                        assertFalse(a.isFinishing());
                    }
                    assertEquals(View.VISIBLE, error.getVisibility());
                    assertEquals("관심 태그는 20개까지 선택할 수 있어요", error.getText().toString());
                });
            }
        }
    }

    // ── 도우미 ────────────────────────────────────────────────

    private static <A extends Activity> void rotate(ActivityScenario<A> s, int orientation) throws Exception {
        s.onActivity(a -> a.setRequestedOrientation(orientation));
        Thread.sleep(1200); // 회전·재생성
        idle();
    }

    /** 스크롤을 실제 적용한 뒤 뷰 전체가 창 안에 보이는지 확인한다. */
    private static void assertReachable(Activity a, int id) {
        com.team4.bintime.common.ReachabilityAssertions.assertReachable(a.findViewById(id));
    }

    private static void assertDescribed(Activity a, int id) {
        CharSequence d = a.findViewById(id).getContentDescription();
        assertTrue("접근성 설명 없음: " + a.getResources().getResourceEntryName(id), d != null && d.length() > 0);
    }

    private static String suffix(int orientation) {
        return orientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT ? "portrait" : "landscape";
    }

    private static void idle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }

    private void capture(String name) throws Exception {
        idle();
        Bitmap image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        File dir = new File(context.getExternalFilesDir(null), "bt055-qa");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        image.recycle();
    }
}
