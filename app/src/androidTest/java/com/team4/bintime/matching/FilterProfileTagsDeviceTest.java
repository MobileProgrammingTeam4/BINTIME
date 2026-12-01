package com.team4.bintime.matching;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.lifecycle.ViewModelProvider;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.auth.MockAuthRepository;
import com.team4.bintime.model.MatchFilter;
import com.team4.bintime.profile.MockProfileRepository;
import com.team4.bintime.profile.ProfileRepository;
import com.team4.bintime.profile.UserProfile;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class FilterProfileTagsDeviceTest {
    private Context context;
    private String uid;
    @Before public void mockOnly() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
        MockAuthRepository auth = MockAuthRepository.shared(); String email = "filter-tags-qa@kookmin.ac.kr";
        auth.sendSignInLink(email, null); auth.verifySignInLink(email, auth.getIssuedLinkForDemo(), null); uid = auth.getCurrentUid();
        UserProfile p = UserProfile.createDefault(); p.setUid(uid); p.setEmail(email);
        p.setNickname("필터 QA"); p.setBio("기존 자기소개"); p.setInterestTags(Arrays.asList("스터디", "AI저장태그"));
        MockProfileRepository.shared().saveProfile(p, null);
        new com.team4.bintime.notification.NotificationPreferences(context).suppressToday(true);
    }
    @After public void restore() { new com.team4.bintime.notification.NotificationPreferences(context).suppressToday(false); MockAuthRepository.shared().signOut(); }
    private ActivityScenario<FilterActivity> launchForResult() {
        return ActivityScenario.launchActivityForResult(new Intent(context, FilterActivity.class));
    }
    private ActivityScenario<FilterActivity> launch() {
        return ActivityScenario.launch(new Intent(context, FilterActivity.class));
    }
    private TextView chip(FilterActivity a, String name) {
        for (int id : new int[]{R.id.groupAiTags, R.id.groupBaseTags}) {
            ViewGroup group = a.findViewById(id);
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView chip = (TextView)group.getChildAt(i);
                if (name.equals(chip.getText().toString())) return chip;
            }
        }
        throw new AssertionError("태그 없음: " + name);
    }
    private void selectOnlyCafe(FilterActivity a) {
        for (int id : new int[]{R.id.groupAiTags, R.id.groupBaseTags}) {
            ViewGroup group = a.findViewById(id);
            for (int i = 0; i < group.getChildCount(); i++)
                if (group.getChildAt(i).isSelected()) group.getChildAt(i).performClick();
        }
        chip(a, "#카페").performClick();
    }
    private void stored(List<String> expected) {
        MockProfileRepository.shared().getProfile(uid, new ProfileRepository.Callback<UserProfile>() {
            @Override public void onSuccess(UserProfile p) {
                assertEquals(expected, p.getInterestTags()); assertEquals("필터 QA", p.getNickname()); assertEquals("기존 자기소개", p.getBio());
            }
            @Override public void onError(String message) { fail(message); }
        });
    }
    @Test public void savedAiTagsAreLoadedAndSuccessfulApplyUpdatesProfile() throws Exception {
        try (ActivityScenario<FilterActivity> s = launch()) {
            s.onActivity(a -> {
                assertTrue(chip(a, "#AI저장태그").isSelected()); assertTrue(chip(a, "#스터디").isSelected());
            });
            capture();
            s.onActivity(a -> selectOnlyCafe(a));
            s.recreate(); // 회전해도 고르던 태그를 유지하고 저장된 태그로 되돌리지 않는다
            s.onActivity(a -> {
                assertFalse(chip(a, "#스터디").isSelected()); assertFalse(chip(a, "#AI저장태그").isSelected());
                assertTrue(chip(a, "#카페").isSelected());
                a.findViewById(R.id.btnApply).performClick();
                assertTrue(a.isFinishing()); stored(Collections.singletonList("카페"));
            });
        }
    }
    /** #164 팀 합의: 선호 태그는 강조용이라 0개도 적용된다(강조 없음). 프로필 관심 태그도 비운다. */
    @Test public void emptySelectionAppliesAndClearsProfileTags() {
        try (ActivityScenario<FilterActivity> s = launchForResult()) {
            s.onActivity(a -> {
                chip(a, "#AI저장태그").performClick(); chip(a, "#스터디").performClick();
                a.findViewById(R.id.btnApply).performClick();
                assertTrue(a.isFinishing());
                assertEquals(View.GONE, a.findViewById(R.id.filterTagState).getVisibility());
            });
            assertEquals(Activity.RESULT_OK, s.getResult().getResultCode());
            MatchFilter applied = (MatchFilter) s.getResult().getResultData().getSerializableExtra(FilterActivity.EXTRA_FILTER);
            assertTrue(applied.tags.isEmpty());
            stored(Collections.emptyList());
        }
    }
    /** 태그가 그대로면 프로필을 다시 쓰지 않고 바로 적용한다(겹침 시간·목적만 바꾼 경우, 오프라인 포함). */
    @Test public void unchangedTagsApplyWithoutProfileWrite() {
        try (ActivityScenario<FilterActivity> s = launchForResult()) {
            s.onActivity(a -> {
                ViewGroup overlap = a.findViewById(R.id.groupOverlap);
                overlap.getChildAt(overlap.getChildCount() - 1).performClick(); // 180분 이상
                a.findViewById(R.id.btnApply).performClick();
                assertTrue(a.isFinishing());
                // 저장(updateInterestTags)을 거쳤다면 ViewModel 에 결과가 남는다.
                FilterProfileViewModel model = new ViewModelProvider(a).get(FilterProfileViewModel.class);
                assertFalse(model.isSaving()); assertNull(model.result().getValue());
            });
            MatchFilter applied = (MatchFilter) s.getResult().getResultData().getSerializableExtra(FilterActivity.EXTRA_FILTER);
            assertEquals(180, applied.minOverlapMinutes);
            stored(Arrays.asList("스터디", "AI저장태그"));
        }
    }
    @Test public void switchingOffDoesNotWaitForPendingProfileTags() {
        try (ActivityScenario<com.team4.bintime.MainActivity> s = ActivityScenario.launch(com.team4.bintime.MainActivity.class)) {
            s.onActivity(a -> {
                MatchingFragment fragment = (MatchingFragment)a.getSupportFragmentManager().findFragmentByTag("tab_" + R.id.nav_matching);
                assertNotNull(fragment);
                a.setMatchingOn(true);
                ((com.google.android.material.materialswitch.MaterialSwitch)a.findViewById(R.id.switchMatching)).setChecked(true);
                int[] calls = {0};
                MatchSearchRepository source = (matchingOn, filter, callback) -> {
                    assertFalse(matchingOn); calls[0]++;
                    callback.onResult(MatchSearchRepository.Result.of(MatchSearchRepository.Status.MATCHING_OFF));
                };
                try {
                    java.lang.reflect.Field repository = MatchingFragment.class.getDeclaredField("searchRepository");
                    repository.setAccessible(true); repository.set(fragment, source);
                    java.lang.reflect.Field loading = MatchingFragment.class.getDeclaredField("profileTagsLoading");
                    loading.setAccessible(true); loading.setBoolean(fragment, true);
                    ((com.google.android.material.materialswitch.MaterialSwitch)a.findViewById(R.id.switchMatching)).setChecked(false);
                    assertEquals(1, calls[0]); assertFalse(loading.getBoolean(fragment));
                } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
            });
        }
    }

    /** #169: 프로필 관심 태그와 같은 상한(20개). 넘게 고르면 선택하지 않고 안내한다. */
    @Test public void cannotSelectMoreThanTwentyTags() {
        List<String> twenty = new java.util.ArrayList<>(Collections.singletonList("스터디"));
        for (int i = 1; i < 20; i++) twenty.add("저장태그" + i);
        MockProfileRepository.shared().updateInterestTags(uid, twenty, null);
        try (ActivityScenario<FilterActivity> s = launch()) {
            s.onActivity(a -> {
                assertTrue(chip(a, "#저장태그19").isSelected());
                chip(a, "#카페").performClick();
                assertFalse(chip(a, "#카페").isSelected());
                assertEquals(View.VISIBLE, a.findViewById(R.id.filterTagState).getVisibility());
                assertEquals("관심 태그는 20개까지 선택할 수 있어요", ((TextView) a.findViewById(R.id.filterTagState)).getText().toString());
                // 하나를 빼면 다른 태그를 고를 수 있다.
                chip(a, "#저장태그19").performClick(); chip(a, "#카페").performClick();
                assertTrue(chip(a, "#카페").isSelected());
            });
        }
    }

    private void capture() throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync(); Thread.sleep(150);
        android.graphics.Bitmap image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        java.io.File dir = new java.io.File(context.getExternalFilesDir(null), "bt055-qa");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, "11-filter-profile-tags.png"))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        }
        image.recycle();
    }

    @Test public void cancelDoesNotSaveAndProfileChangesAreReloaded() {
        try (ActivityScenario<FilterActivity> s = launch()) {
            s.onActivity(a -> { selectOnlyCafe(a); a.findViewById(R.id.btnBack).performClick(); });
            stored(Arrays.asList("스터디", "AI저장태그"));
        }
        try (ActivityScenario<FilterActivity> s = launch()) {
            MockProfileRepository.shared().updateInterestTags(uid, Arrays.asList("밥", "새AI태그"), null);
            s.recreate();
            s.onActivity(a -> { assertTrue(chip(a, "#새AI태그").isSelected()); assertTrue(chip(a, "#밥").isSelected()); });
        }
    }
    @Test public void failedSaveStaysOnPageAndPendingSaveSurvivesRotationOnce() {
        try (ActivityScenario<FilterActivity> s = launch()) {
            final ProfileRepository.Callback<Void>[] pending = new ProfileRepository.Callback[1];
            int[] calls = {0};
            ProfileRepository delayed = (ProfileRepository)java.lang.reflect.Proxy.newProxyInstance(ProfileRepository.class.getClassLoader(),
                    new Class<?>[]{ProfileRepository.class}, (proxy, method, args) -> {
                if (!method.getName().equals("updateInterestTags")) throw new AssertionError(method.getName());
                calls[0]++; pending[0] = (ProfileRepository.Callback<Void>)args[2]; return null;
            });
            MatchFilter filter = new MatchFilter(); filter.tags.add("#카페");
            s.onActivity(a -> {
                FilterProfileViewModel model = new ViewModelProvider(a).get(FilterProfileViewModel.class);
                model.save(uid, filter, delayed); pending[0].onError("테스트 저장 실패");
                assertFalse(a.isFinishing()); assertEquals("테스트 저장 실패", ((TextView)a.findViewById(R.id.filterTagState)).getText().toString());
                model.save(uid, filter, delayed);
            });
            s.recreate();
            s.onActivity(a -> {
                assertFalse(a.findViewById(R.id.btnApply).isEnabled()); assertEquals(2, calls[0]);
                MockProfileRepository.shared().updateInterestTags(uid, Collections.singletonList("카페"), pending[0]);
                assertTrue(a.isFinishing()); stored(Collections.singletonList("카페"));
            });
        }
    }
}
