package com.team4.bintime.matching;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.PopupWindow;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.materialswitch.MaterialSwitch;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;
import com.team4.bintime.data.MockMatchRepository;
import com.team4.bintime.model.MatchCandidate;
import com.team4.bintime.model.MatchFilter;
import com.team4.bintime.common.ChipViews;
import com.team4.bintime.common.StateView;
import com.team4.bintime.common.ActionMenu;

import com.team4.bintime.request.MockRequestRepository;
import com.team4.bintime.request.RequestRepository;
import com.team4.bintime.request.RequestTabsController;
import com.team4.bintime.request.MatchAcceptedActivity;
import com.team4.bintime.notification.MatchRequestDialog;
import com.team4.bintime.notification.NotificationPreferences;
import com.team4.bintime.notification.RequestPopupCoordinator;

import java.util.Collections;
import java.util.List;

/**
 * 매칭 메인(매칭 찾기) 화면.
 * 상태: 스위치 OFF → 공강 없음 → 조건에 맞는 후보 없음 → 카드 리스트 순으로 판정해 상황별 안내를 보여준다.
 */
public class MatchingFragment extends Fragment {

    private MatchFilter filter = MatchFilter.defaults();

    private final MatchingAdapter adapter = new MatchingAdapter();
    private ActivityResultLauncher<Intent> filterLauncher;
    private ActivityResultLauncher<Intent> acceptedLauncher;
    private PopupWindow sortMenu;

    private View statusCard, matchContent;
    private TextView statusTitle, statusDesc, count;
    private RequestRepository requestRepository;
    private RequestTabsController requestTabs;
    private View requestContent;
    private int selectedTab;
    private RequestPopupCoordinator popupCoordinator;
    private StateView stateView;
    private TextView[] tabs;
    private MaterialSwitch switchMatching;
    private LinearLayout appliedFilters;
    private RecyclerView recycler;
    private MatchSearchRepository searchRepository;
    /** 마지막 검색 결과. null 이면 불러오는 중이거나 실패(searchError). */
    private MatchSearchRepository.Result result;
    private String searchError;
    /** 늦게 도착한 이전 검색 응답을 버리기 위한 순번 */
    private int searchSeq;
    private int profileTagsSeq;
    private boolean profileTagsLoading;
    @Nullable private String inFlightKey;
    private RequestRepository.Registration occupancyWatch;
    private String occupancyKey;
    private final android.os.Handler occupancyHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable occupancyReload = () -> { if (getView() != null && isResumed() && !isHidden()) reload(); };
    public void refreshAfterTimeChanged() {
        searchSeq++; inFlightKey = null; result = null;
        if (getView() != null && !isHidden()) reload();
    }

    @Override public void onStart() {
        super.onStart();
        occupancyKey = com.team4.bintime.request.ConfirmedMatchWindow.fingerprint(requestRepository.activeMatches());
        occupancyWatch = requestRepository.observe(() -> {
            String key = com.team4.bintime.request.ConfirmedMatchWindow.fingerprint(requestRepository.activeMatches());
            if (key.equals(occupancyKey)) return;
            occupancyKey = key;
            searchSeq++; inFlightKey = null; result = null;
            occupancyHandler.removeCallbacks(occupancyReload);
            occupancyHandler.postDelayed(occupancyReload, 250);
        });
    }
    @Override public void onStop() {
        if (occupancyWatch != null) { occupancyWatch.remove(); occupancyWatch = null; }
        occupancyHandler.removeCallbacks(occupancyReload);
        super.onStop();
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestRepository = ((MainActivity) requireActivity()).requests();
        searchRepository = MatchSearchRepositories.get(requireContext());
        if (savedInstanceState != null) {
            filter = (MatchFilter) savedInstanceState.getSerializable(FilterActivity.EXTRA_FILTER);
            selectedTab = savedInstanceState.getInt("matchingTab", 0);

        }
        acceptedLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() != android.app.Activity.RESULT_OK) return;
            selectedTab = 0;
            if (tabs != null) selectTopTab(tabs[0]);
            if (result.getData() != null && result.getData().getBooleanExtra(MatchAcceptedActivity.EXTRA_OPEN_CHAT, false)) {
                ((MainActivity) requireActivity()).selectTab(R.id.nav_chat);
            }
        });
        getChildFragmentManager().setFragmentResultListener(MatchRequestDialog.RESULT, this, (key, data) -> {
            if (requestRepository.respond(data.getString("id"), MockRequestRepository.Status.valueOf(data.getString("status")))) {
                if (getView() != null) render();
                if ("ACCEPTED".equals(data.getString("status"))) acceptedLauncher.launch(MatchAcceptedActivity.intent(requireContext(), requestRepository.find(data.getString("id"))));
            }
        });
        filterLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() == android.app.Activity.RESULT_OK && result.getData() != null) {
                filter = (MatchFilter) result.getData().getSerializableExtra(FilterActivity.EXTRA_FILTER);
                profileTagsSeq++; profileTagsLoading = false;
                if (getView() != null) reload();
            }
        });
    }

    // 화면 회전·다크모드 전환으로 Fragment가 다시 만들어져도 적용한 필터 유지 (스위치는 View가 스스로 복원)
    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putSerializable(FilterActivity.EXTRA_FILTER, filter);
        outState.putInt("matchingTab", selectedTab);

    }

    // 프로필 상세에서 매칭 신청 후 돌아오면 카드 버튼도 '신청 완료'로 갱신
    @Override
    public void onResume() {
        super.onResume();
        if (getView() != null) {
            reload(); // 시간표에서 공강을 바꾸고 돌아와도 서버 기준으로 다시 검색
            if (requestTabs != null) requestTabs.render();
            if (!requestRepository.isMock()) {
                if (popupCoordinator == null) popupCoordinator = new RequestPopupCoordinator(this, requestRepository);
                popupCoordinator.start();
            }
            getView().post(() -> {
                if (!isResumed() || isHidden() || getView() == null || getChildFragmentManager().isStateSaved()) return;
                NotificationPreferences prefs = new NotificationPreferences(requireContext());
                List<MockRequestRepository.Item> pending = requestRepository.list(MockRequestRepository.Tab.RECEIVED);
                if (requestRepository.isMock() && !pending.isEmpty() && prefs.canShowPopup() && ((MainActivity) requireActivity()).claimRequestPopup())
                    MatchRequestDialog.showRequest(getChildFragmentManager(), pending.get(0).id);
            });
        }
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_matching, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle savedInstanceState) {
        statusCard = v.findViewById(R.id.statusCard);
        statusTitle = v.findViewById(R.id.statusTitle);
        statusDesc = v.findViewById(R.id.statusDesc);
        switchMatching = v.findViewById(R.id.switchMatching);
        appliedFilters = v.findViewById(R.id.appliedFilters);
        count = v.findViewById(R.id.count);
        recycler = v.findViewById(R.id.recycler);
        stateView = v.findViewById(R.id.stateView);
        matchContent = v.findViewById(R.id.matchContent);
        requestContent = v.findViewById(R.id.requestContent);
        requestTabs = new RequestTabsController(this, requestContent, requestRepository, acceptedLauncher::launch);

        recycler.setLayoutManager(new LinearLayoutManager(requireContext()));
        recycler.setAdapter(adapter);

        tabs = new TextView[]{v.findViewById(R.id.tabFind), v.findViewById(R.id.tabSent),
                v.findViewById(R.id.tabReceived), v.findViewById(R.id.tabDone)};
        for (TextView tab : tabs) tab.setOnClickListener(t -> selectTopTab((TextView) t));
        selectTopTab(tabs[Math.max(0, Math.min(selectedTab, tabs.length - 1))]);

        v.findViewById(R.id.btnBell).setOnClickListener(b -> ((MainActivity) requireActivity()).openNotifications());
        v.findViewById(R.id.btnFilter).setOnClickListener(b -> openFilter());
        v.findViewById(R.id.btnSort).setOnClickListener(anchor -> {
            if (sortMenu != null && sortMenu.isShowing()) return;
            sortMenu = ActionMenu.show(anchor, new String[]{getString(R.string.matching_sort_ai),
                    getString(R.string.matching_sort_time)}, 0, index -> {
                if (index == 1) toast(getString(R.string.matching_sort_pending));
            });
        });
        v.findViewById(R.id.btnChangeSlot).setOnClickListener(b -> goTimetable());
        switchMatching.setOnCheckedChangeListener((b, checked) -> {
            // render()가 저장된 값에 맞춰 스위치를 바꿀 때는 다시 검색하지 않는다(앱 시작 시 검색 2회 방지, BT-049).
            if (checked == ((MainActivity) requireActivity()).isMatchingOn()) return;
            ((MainActivity) requireActivity()).setMatchingOn(checked);
            reload();
        });
        // 데모용: 타이틀 길게 누르면 '공강 없음' 상태 토글 (시간표 연동 전 시연용)
        v.findViewById(R.id.title).setOnLongClickListener(t -> {
            MockMatchRepository.hasFreeSlot = !MockMatchRepository.hasFreeSlot;
            toast(MockMatchRepository.hasFreeSlot ? "데모: 공강 있음" : "데모: 공강 없음");
            reload();
            return true;
        });
        render();
    }

    /** 기존 매칭 찾기와 D 담당 요청 탭을 같은 공강 상태 카드 아래에서 전환한다. */
    private void selectTopTab(TextView selected) {
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setSelected(tabs[i] == selected);
            if (tabs[i] == selected) selectedTab = i;
        }
        boolean find = selectedTab == 0;
        matchContent.setVisibility(find ? View.VISIBLE : View.GONE);
        requestContent.setVisibility(find ? View.GONE : View.VISIBLE);
        if (find) adapter.notifyDataSetChanged();
        if (!find) requestTabs.show(MockRequestRepository.Tab.values()[selectedTab - 1]);
    }

    /** Notification entry point; null opens matching search, otherwise the existing request tab. */
    public void openRequestTab(RequestRepository.Tab tab) {
        selectedTab = tab == null ? 0 : tab.ordinal() + 1;
        if (tabs != null && getView() != null) selectTopTab(tabs[selectedTab]);
    }

    @Override public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (popupCoordinator != null) { if (hidden) popupCoordinator.close(); else popupCoordinator.start(); }
        if (!hidden && getView() != null) {
            reload();
            if (requestTabs != null) requestTabs.render();
        }
    }
    @Override public void onPause() { if (popupCoordinator != null) popupCoordinator.close(); super.onPause(); }

    @Override
    public void onDestroyView() {
        if (sortMenu != null) sortMenu.dismiss();
        sortMenu = null;
        super.onDestroyView();
        profileTagsSeq++; profileTagsLoading = false;
        recycler.setAdapter(null);
        requestTabs = null;
        requestContent = null;
        statusCard = matchContent = null;
        statusTitle = statusDesc = count = null;
        stateView = null;
        tabs = null;
        switchMatching = null;
        appliedFilters = null;
        recycler = null;
    }

    /** 스위치·필터를 저장하고 다시 검색한다. 결과가 오면 render(). */
    private void reload() {
        if (getView() == null) return;
        occupancyHandler.removeCallbacks(occupancyReload);
        ((MainActivity) requireActivity()).setMatchingMinimum(filter.minOverlapMinutes);
        // Switching OFF must not wait for a slow profile read or leave server matching ON.
        if (!((MainActivity)requireActivity()).isMatchingOn()) {
            profileTagsSeq++; profileTagsLoading = false; searchWithProfileTags(); return;
        }
        if (profileTagsLoading) return;
        profileTagsLoading = true;
        int visit = ++profileTagsSeq;
        String uid = com.team4.bintime.auth.AuthRepositories.get(requireContext()).getCurrentUid();
        com.team4.bintime.profile.ProfileRepositories.get(requireContext()).getProfile(uid,
                new com.team4.bintime.profile.ProfileRepository.Callback<com.team4.bintime.profile.UserProfile>() {
            private boolean current() { return getView() != null && visit == profileTagsSeq
                    && java.util.Objects.equals(uid, com.team4.bintime.auth.AuthRepositories.currentUid()); }
            @Override public void onSuccess(com.team4.bintime.profile.UserProfile profile) {
                if (!current()) return;
                profileTagsLoading = false;
                filter.tags = new java.util.LinkedHashSet<>(com.team4.bintime.profile.InterestTags.chips(
                        profile == null ? Collections.emptyList() : profile.getInterestTags()));
                searchWithProfileTags();
            }
            @Override public void onError(String message) {
                if (!current()) return;
                profileTagsLoading = false; inFlightKey = null; result = null; searchError = message; render();
            }
        });
    }

    private void searchWithProfileTags() {
        boolean matchingOn = ((MainActivity) requireActivity()).isMatchingOn();
        // 같은 조건 검색이 이미 진행 중이면 그 결과를 기다린다(필터 복귀·화면 복귀가 겹쳐 AI 평가가 두 번 되는 것 방지, BT-049).
        String key = matchingOn + "|" + filter.minOverlapMinutes + "|" + filter.purpose + "|" + filter.tags;
        key += "|" + occupancyKey;
        if (key.equals(inFlightKey)) return;
        inFlightKey = key;
        int seq = ++searchSeq;
        result = null;
        searchError = null;
        render();
        searchRepository.search(matchingOn, filter.copy(), new MatchSearchRepository.Callback() {
            @Override public void onResult(MatchSearchRepository.Result r) {
                if (seq != searchSeq) return;
                inFlightKey = null; // 화면이 사라진 뒤 도착해도 풀어 둬야 다음 검색이 막히지 않는다
                if (getView() == null) return;
                result = r;
                MatchSearchRepositories.remember(r.candidates);
                render();
            }

            @Override public void onError(String message) {
                if (seq != searchSeq) return;
                inFlightKey = null;
                if (getView() == null) return;
                searchError = message;
                render();
            }
        });
    }

    private void render() {
        // 상태 카드
        boolean matchingOn = ((MainActivity) requireActivity()).isMatchingOn();
        MatchSearchRepository.Status status = result == null ? null : result.status;
        if (switchMatching.isChecked() != matchingOn) switchMatching.setChecked(matchingOn);
        statusCard.setBackgroundResource(matchingOn ? R.drawable.bg_status_on : R.drawable.bg_status_off);
        if (!matchingOn || status == MatchSearchRepository.Status.MATCHING_OFF) {
            statusTitle.setText("매칭이 꺼져있어요");
            statusDesc.setText("공강시간에 함께할 공강메이트를 찾아보세요");
        } else if (status == MatchSearchRepository.Status.NO_FREE_SLOT) {
            statusTitle.setText("매칭 할 공강이 없어요");
            statusDesc.setText("시간표에서 공강시간을 선택해주세요");
        } else if (status == MatchSearchRepository.Status.OK) {
            statusTitle.setText(result.slotLabel + " 공강 매칭중");
            statusDesc.setText("가장 가까운 공강으로 매칭 중이에요");
        } else if (searchError != null) {
            // 검색 실패 시 아래 오류 화면과 맞춘다(로딩 문구로 남지 않게).
            statusTitle.setText("공강을 확인하지 못했어요");
            statusDesc.setText("아래 다시 시도를 눌러주세요");
        } else {
            statusTitle.setText("공강을 확인하고 있어요");
            statusDesc.setText("잠시만 기다려 주세요");
        }

        // 적용된 필터
        appliedFilters.removeAllViews();
        addAppliedChip(MatchFilter.formatDuration(filter.minOverlapMinutes) + " 이상");
        addAppliedChip(filter.purpose);

        // 결과 / 상황별 안내
        List<MatchCandidate> results = matchingOn && status == MatchSearchRepository.Status.OK
                ? result.candidates : Collections.emptyList();
        adapter.submit(results, filter.tags);
        count.setText(String.valueOf(results.size()));
        recycler.setVisibility(results.isEmpty() ? View.GONE : View.VISIBLE);

        if (!matchingOn || status == MatchSearchRepository.Status.MATCHING_OFF) {
            stateView.showEmpty("매칭 스위치가 꺼져있어요", "매칭 스위치를 켜고\n공강 메이트를 찾아보세요.");
        } else if (searchError != null) {
            stateView.showError(searchError).primary("다시 시도", b -> reload());
        } else if (status == null) {
            stateView.showLoading();
        } else if (status == MatchSearchRepository.Status.NO_FREE_SLOT) {
            stateView.showEmpty("매칭 할 공강시간이 없어요", "내 시간표에서 공강시간을\n선택해주세요")
                    .primary("시간표에서 공강시간 선택하기", b -> goTimetable());
        } else if (results.isEmpty()) {
            stateView.showEmpty("조건에 맞는 친구가 없어요", "공강 시간이나 목적을 바꿔\n새로운 친구를 찾아보세요.")
                    .secondary("필터 초기화", b -> {
                        filter = MatchFilter.defaults();
                        reload();
                    })
                    .primary("필터 변경", b -> openFilter());
        } else {
            stateView.hide();
        }
    }

    private void addAppliedChip(String label) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(ChipViews.dp(requireContext(), 8));
        appliedFilters.addView(ChipViews.filter(requireContext(), label, false), lp);
    }

    private void openFilter() {
        filterLauncher.launch(new Intent(requireContext(), FilterActivity.class)
                .putExtra(FilterActivity.EXTRA_FILTER, filter));
    }

    private void goTimetable() {
        ((MainActivity) requireActivity()).selectTab(R.id.nav_timetable);
    }

    private void toast(String msg) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show();
    }
}
