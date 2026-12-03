package com.team4.bintime;

import android.content.Intent;
import android.os.Bundle;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.auth.OnboardingActivity;
import com.team4.bintime.auth.SessionGuard;
import com.team4.bintime.chat.ChatListFragment;
import com.team4.bintime.matching.MatchingFragment;
import com.team4.bintime.notification.NotificationListFragment;
import com.team4.bintime.notification.NotificationPermission;
import com.team4.bintime.profile.MyPageFragment;
import com.team4.bintime.request.MockRequestRepository;
import com.team4.bintime.request.RequestRepository;
import com.team4.bintime.request.RequestRepositories;
import com.team4.bintime.timetable.TimetableWeekFragment;

/**
 * 공통 화면 이동 담당: 하단 탭 4개를 Fragment show/hide 로 전환한다 (탭 상태 유지).
 * 각 탭 화면은 담당자가 PlaceholderFragment 자리를 자기 Fragment 로 바꾸면 된다 → createTab() 만 수정.
 */
public class MainActivity extends AppCompatActivity {

    private static final int[] TAB_IDS = {R.id.nav_matching, R.id.nav_chat, R.id.nav_timetable, R.id.nav_my};

    private BottomNavigationView bottomNav;
    private RequestRepository requests;
    private boolean popupShown;
    private boolean matchingOn = true;
    private int matchingMinimum = 60;
    public int matchingMinimum() { return matchingMinimum; }
    public void setMatchingMinimum(int minutes) { matchingMinimum = minutes; }
    private int navigationGeneration;
    /** 알림 조회·후기 진입 중 다른 메인 화면을 방문하면 이전 이동 요청은 무효다. */
    public java.util.function.BooleanSupplier currentNavigation() {
        int started = navigationGeneration;
        return () -> started == navigationGeneration;
    }
    public boolean isMatchingOn() { return matchingOn; }
    public void setMatchingOn(boolean enabled) { matchingOn = enabled; }
    public RequestRepository requests() { return requests; }
    public boolean claimRequestPopup() {
        if (popupShown) return false;
        popupShown = true;
        return true;
    }
    public void openNotifications() {
        FragmentManager fm = getSupportFragmentManager();
        if (fm.isStateSaved() || fm.findFragmentByTag("notifications") != null) return;
        navigationGeneration++;
        FragmentTransaction tx = fm.beginTransaction().setReorderingAllowed(true);
        for (Fragment f : fm.getFragments()) if (f.isVisible()) tx.hide(f);
        tx.add(R.id.container, new NotificationListFragment(), "notifications")
                .addToBackStack("notifications").commit();
    }
    @Override protected void onSaveInstanceState(@NonNull Bundle out) {
        if (requests instanceof MockRequestRepository) out.putSerializable("sharedRequests", (MockRequestRepository) requests);
        out.putBoolean("requestPopupShown", popupShown);
        out.putBoolean("matchingOn", matchingOn);
        out.putInt("matchingMinimum", matchingMinimum);
        super.onSaveInstanceState(out);
    }

    // 뒤로가기 규칙: 매칭 외 탭에서는 매칭 탭으로 돌아오고, 매칭 탭에서는 기본 동작(앱 종료)
    private final OnBackPressedCallback backToMatching = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            if (getSupportFragmentManager().getBackStackEntryCount() > 0) getSupportFragmentManager().popBackStack();
            else selectTab(R.id.nav_matching);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // BT-013: 미인증 사용자는 핵심 기능(메인 탭)에 들어올 수 없다.
        // Firebase 모드에서만 확인한다. Mock 로그인은 메모리에만 있어 프로세스 복원 시 로그아웃으로 보이고,
        // MainActivity 는 exported=false 라 Mock 모드에서는 가입 흐름을 거쳐야만 들어온다.
        if (AuthRepositories.isFirebaseEnabled(this) && !AuthRepositories.get(this).isSignedIn()) {
            super.onCreate(savedInstanceState);
            startActivity(new Intent(this, OnboardingActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            finish();
            return;
        }
        if (savedInstanceState != null) {
            MockRequestRepository restored = (MockRequestRepository) savedInstanceState.getSerializable("sharedRequests");
            if (restored != null) RequestRepositories.restoreMock(this, restored);
            popupShown = savedInstanceState.getBoolean("requestPopupShown");
            matchingOn = savedInstanceState.getBoolean("matchingOn", true);
            matchingMinimum = savedInstanceState.getInt("matchingMinimum", 60);
        }
        requests = RequestRepositories.get(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bottomNav = findViewById(R.id.bottomNav);
        getSupportFragmentManager().addOnBackStackChangedListener(() -> navigationGeneration++);
        bottomNav.setItemActiveIndicatorEnabled(false);
        bottomNav.setOnItemSelectedListener(item -> {
            getSupportFragmentManager().popBackStackImmediate(null, FragmentManager.POP_BACK_STACK_INCLUSIVE);
            showTab(item.getItemId());
            backToMatching.setEnabled(item.getItemId() != R.id.nav_matching);
            return true;
        });
        getOnBackPressedDispatcher().addCallback(this, backToMatching);
        if (savedInstanceState == null) showTab(R.id.nav_matching);
        com.team4.bintime.notification.NotificationNavigator.fromIntent(this, getIntent());
    }

    /** BT-030(B): 다시 보일 때 로그인이 끊겼으면 온보딩으로, 보이는 동안 끊기면 바로 온보딩으로. */
    private SessionGuard.Watch sessionWatch;

    @Override protected void onPostResume() {
        super.onPostResume();
        NotificationPermission.requestOnce(this);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (SessionGuard.redirectIfSignedOut(this)) return;
        sessionWatch = SessionGuard.watch(this);
        com.team4.bintime.notification.NotificationDevices.register(getApplicationContext());
    }

    @Override
    protected void onStop() {
        if (sessionWatch != null) {
            sessionWatch.stop();
            sessionWatch = null;
        }
        super.onStop();
    }

    @Override
    protected void onRestoreInstanceState(@NonNull Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        // 회전 후 복원된 탭 기준으로 뒤로가기 규칙을 다시 맞춘다 (복원 시엔 선택 리스너가 안 불림)
        backToMatching.setEnabled(bottomNav.getSelectedItemId() != R.id.nav_matching);
    }

    /** 다른 화면에서 탭 이동이 필요할 때 사용 (예: 매칭 → 시간표). */
    public void selectTab(@IdRes int tabId) {
        bottomNav.setSelectedItemId(tabId);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent);
        com.team4.bintime.notification.NotificationNavigator.fromIntent(this, intent);
    }
    public void openRequestTab(RequestRepository.Tab tab) {
        selectTab(R.id.nav_matching);
        getSupportFragmentManager().executePendingTransactions();
        Fragment fragment = getSupportFragmentManager().findFragmentByTag("tab_" + R.id.nav_matching);
        if (fragment instanceof MatchingFragment) ((MatchingFragment) fragment).openRequestTab(tab);
    }

    private void showTab(@IdRes int tabId) {
        navigationGeneration++;
        FragmentManager fm = getSupportFragmentManager();
        FragmentTransaction tx = fm.beginTransaction().setReorderingAllowed(true);
        for (int id : TAB_IDS) {
            String tag = "tab_" + id;
            Fragment f = fm.findFragmentByTag(tag);
            if (id == tabId) {
                if (f == null) tx.add(R.id.container, createTab(id), tag);
                else tx.show(f);
            } else if (f != null) {
                tx.hide(f);
            }
        }
        tx.commit();
    }

    private Fragment createTab(@IdRes int tabId) {
        if (tabId == R.id.nav_chat) return new ChatListFragment();
        if (tabId == R.id.nav_timetable) return new TimetableWeekFragment();
        if (tabId == R.id.nav_my) return new MyPageFragment();
        return new MatchingFragment();
    }
}
