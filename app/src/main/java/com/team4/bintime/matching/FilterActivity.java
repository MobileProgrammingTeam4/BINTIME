package com.team4.bintime.matching;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.common.ChipViews;
import com.team4.bintime.common.NetworkStatus;
import com.team4.bintime.model.MatchFilter;
import com.team4.bintime.profile.InterestTags;
import com.team4.bintime.profile.ProfileRepositories;
import com.team4.bintime.profile.ProfileRepository;
import com.team4.bintime.profile.ProfileSetupActivity;
import com.team4.bintime.profile.UserProfile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashSet;

/** Filter apply saves the same interest tags as the profile; cancel performs no writes. */
public class FilterActivity extends AppCompatActivity {
    public static final String EXTRA_FILTER = "filter";
    private MatchFilter filter;
    private ViewGroup groupOverlap, groupPurpose, groupAiTags, groupBaseTags;
    private TextView tagState;
    private List<String> savedTags = Collections.emptyList();
    private boolean loaded, preserveDraft;
    private String owner;
    private int generation;
    private FilterProfileViewModel save;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_filter);
        save = new ViewModelProvider(this).get(FilterProfileViewModel.class);
        MatchFilter given = (MatchFilter)(state == null ? getIntent().getSerializableExtra(EXTRA_FILTER) : state.getSerializable(EXTRA_FILTER));
        filter = given == null ? MatchFilter.defaults() : given.copy();
        preserveDraft = state != null;
        if (state != null) {
            ArrayList<String> restoredTags = state.getStringArrayList("profileTagOptions");
            if (restoredTags != null) savedTags = restoredTags;
            owner = state.getString("profileTagOwner");
            loaded = state.getBoolean("profileTagsLoaded");
            if (!java.util.Objects.equals(owner, AuthRepositories.get(this).getCurrentUid())) {
                loaded = false; savedTags = Collections.emptyList(); filter.tags.clear();
            }
        }
        groupOverlap = findViewById(R.id.groupOverlap); groupPurpose = findViewById(R.id.groupPurpose);
        groupAiTags = findViewById(R.id.groupAiTags); groupBaseTags = findViewById(R.id.groupBaseTags);
        tagState = findViewById(R.id.filterTagState);
        findViewById(R.id.btnBack).setOnClickListener(v -> back());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { back(); }
        });
        findViewById(R.id.btnReset).setOnClickListener(v -> {
            if (save.isSaving()) return;
            filter = MatchFilter.defaults(); filter.tags.addAll(savedTags); bind();
        });
        findViewById(R.id.btnRetryTags).setOnClickListener(v -> loadProfile());
        findViewById(R.id.btnProfileTags).setOnClickListener(v -> {
            if (!save.isSaving()) startActivity(new Intent(this, ProfileSetupActivity.class)
                    .putExtra(ProfileSetupActivity.EXTRA_MODE, ProfileSetupActivity.MODE_EDIT));
        });
        findViewById(R.id.btnApply).setOnClickListener(v -> apply());
        save.result().observe(this, result -> {
            if (result == null || !result.consume()) return;
            if (result.error != null) { showState(result.error); bind(); return; }
            MatchReasonCache.shared().clear();
            setResult(RESULT_OK, new Intent().putExtra(EXTRA_FILTER, result.filter)); finish();
        });
        bind();
    }
    @Override protected void onResume() { super.onResume(); if (!save.isSaving()) loadProfile(); else bind(); }
    @Override protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out); out.putSerializable(EXTRA_FILTER, filter);
        out.putStringArrayList("profileTagOptions", new ArrayList<>(savedTags));
        out.putString("profileTagOwner", owner); out.putBoolean("profileTagsLoaded", loaded);
    }
    @Override protected void onDestroy() { generation++; super.onDestroy(); }
    private void back() {
        if (save.isSaving()) Toast.makeText(this, R.string.profile_saving_wait, Toast.LENGTH_SHORT).show();
        else finish();
    }
    private void loadProfile() {
        int visit = ++generation; loaded = false;
        owner = AuthRepositories.get(this).getCurrentUid();
        showState(getString(R.string.filter_tags_loading));
        findViewById(R.id.btnRetryTags).setVisibility(View.GONE); bind();
        String requestedOwner = owner;
        if (owner == null) { showState(getString(R.string.filter_tags_session_changed)); return; }
        ProfileRepositories.get(this).getProfile(owner, new ProfileRepository.Callback<UserProfile>() {
            private boolean current() { return visit == generation && !isFinishing() && !isDestroyed()
                    && requestedOwner != null && requestedOwner.equals(AuthRepositories.get(FilterActivity.this).getCurrentUid()); }
            @Override public void onSuccess(UserProfile profile) {
                if (!current()) return;
                if (profile == null) { onError(getString(R.string.filter_tags_missing_profile)); return; }
                List<String> latest = InterestTags.chips(profile.getInterestTags());
                if (!preserveDraft || !savedTags.equals(latest)) filter.tags = new LinkedHashSet<>(latest);
                savedTags = latest;
                preserveDraft = true; loaded = true;
                tagState.setVisibility(View.GONE); bind();
            }
            @Override public void onError(String message) {
                if (!current()) return;
                showState(message); findViewById(R.id.btnRetryTags).setVisibility(View.VISIBLE); bind();
            }
        });
    }
    private void apply() {
        if (!loaded || save.isSaving()) return;
        if (owner == null || !owner.equals(AuthRepositories.get(this).getCurrentUid())) { showState(getString(R.string.filter_tags_session_changed)); return; }
        com.team4.bintime.profile.ProfileValidator.Error tooMany = com.team4.bintime.profile.ProfileValidator.validateTagCount(filter.tags);
        if (tooMany != null) { showState(tooMany.getMessage()); return; } // 예전에 20개 넘게 저장된 프로필도 줄여야 적용
        // #164 팀 합의: 선호 태그는 검색을 거르지 않고 같은 태그를 강조만 한다. 0개도 적용할 수 있고(강조 없음),
        // 태그가 그대로면 프로필을 다시 쓰지 않는다(겹침 시간·목적만 바꿀 때 오프라인에서도 적용, 불필요한 쓰기 없음).
        if (InterestTags.plain(filter.tags).equals(InterestTags.plain(savedTags))) {
            setResult(RESULT_OK, new Intent().putExtra(EXTRA_FILTER, filter.copy())); finish(); return;
        }
        if (!NetworkStatus.isOnline(this)) { showState(getString(R.string.profile_save_offline)); return; }
        save.save(owner, filter, ProfileRepositories.get(this)); bind();
    }
    private void showState(String text) { tagState.setText(text); tagState.setVisibility(View.VISIBLE); }
    private void bind() {
        boolean enabled = !save.isSaving();
        findViewById(R.id.btnApply).setEnabled(loaded && enabled);
        ((TextView)findViewById(R.id.btnApply)).setText(save.isSaving() ? R.string.filter_tags_saving : R.string.filter_apply);
        findViewById(R.id.btnReset).setEnabled(loaded && enabled);
        findViewById(R.id.btnProfileTags).setEnabled(enabled);
        groupOverlap.removeAllViews();
        for (int minutes : MatchFilter.OVERLAP_OPTIONS) {
            TextView chip = ChipViews.filter(this, MatchFilter.formatDuration(minutes) + " 이상", minutes == filter.minOverlapMinutes);
            chip.setEnabled(enabled); chip.setOnClickListener(v -> { filter.minOverlapMinutes = minutes; bind(); }); groupOverlap.addView(chip);
        }
        groupPurpose.removeAllViews();
        for (String purpose : MatchFilter.PURPOSE_OPTIONS) {
            TextView chip = ChipViews.filter(this, purpose, purpose.equals(filter.purpose));
            chip.setEnabled(enabled); chip.setOnClickListener(v -> { filter.purpose = purpose; bind(); }); groupPurpose.addView(chip);
        }
        List<String> defaults = InterestTags.chips(ProfileRepositories.get(this).getDefaultTags());
        List<String> additional = new ArrayList<>(savedTags); additional.removeAll(defaults);
        // Keep an edited additional tag available until this page is closed, even when unselected.
        bindTags(groupAiTags, additional); bindTags(groupBaseTags, defaults);
        findViewById(R.id.filterSavedTagLabel).setVisibility(additional.isEmpty() ? View.GONE : View.VISIBLE);
        groupAiTags.setVisibility(additional.isEmpty() ? View.GONE : View.VISIBLE);
    }
    private void bindTags(ViewGroup group, List<String> tags) {
        group.removeAllViews();
        for (String tag : tags) {
            TextView chip = ChipViews.interest(this, tag, filter.tags.contains(tag));
            chip.setEnabled(loaded && !save.isSaving());
            chip.setOnClickListener(v -> {
                if (!filter.tags.remove(tag)) {
                    // 프로필 관심 태그와 같은 상한(20개). 넘게 고르지 않고 안내한다(#169).
                    if (InterestTags.plain(filter.tags).size() >= com.team4.bintime.profile.ProfileValidator.MAX_INTEREST_TAGS) {
                        showState(com.team4.bintime.profile.ProfileValidator.Error.TAGS_TOO_MANY.getMessage()); return;
                    }
                    filter.tags.add(tag);
                }
                v.setSelected(filter.tags.contains(tag));
                if (!filter.tags.isEmpty()) tagState.setVisibility(View.GONE);
            }); group.addView(chip);
        }
    }
}
