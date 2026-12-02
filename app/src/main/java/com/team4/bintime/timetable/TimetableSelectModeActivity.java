package com.team4.bintime.timetable;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.button.MaterialButton;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.auth.AuthRepository;
import com.team4.bintime.common.NetworkStatus;
import com.team4.bintime.data.model.Timetable;
import com.team4.bintime.data.repository.AsyncTimetableRepository;
import com.team4.bintime.data.repository.TimetableFailure;
import com.team4.bintime.data.repository.TimetableRepositories;
import com.team4.bintime.matching.MatchReasonCache;
import com.team4.bintime.profile.ProfileRepositories;
import com.team4.bintime.profile.ProfileSaveViewModel;
import com.team4.bintime.profile.ProfileSetupActivity;
import com.team4.bintime.signup.SignupProfileDrafts;
import com.team4.bintime.signup.SignupProfileFirst;

import java.util.Collections;

/**
 * 시간표 등록 방식 선택(직접 입력 / 이미지). [BT-015] 저장은 이후 {@link TimetableRegistrationActivity}의
 * 등록 완료에서 끝나므로 여기서는 결과만 받아 다음 화면으로 넘어간다.
 * <p>
 * 가입 중 프로필 먼저 입력(docs/timetable-improvement.md): 시간표 분석을 기다리며 입력해 둔 프로필이 있으면
 * 시간표 저장이 끝난 뒤 여기서 저장하고 메인으로 간다. 없으면 지금처럼 프로필 화면(MODE_CREATE)을 연다.
 */
public class TimetableSelectModeActivity extends AppCompatActivity {
    private static final String EXTRA_SIGNUP_EMAIL = "timetable_signup_email";
    private static final String STATE_SAVE_FAILED = "signup_profile_save_failed";
    private AsyncTimetableRepository.Registration loading;
    /** Mock은 콜백을 즉시 부르므로 Registration 대신 별도 플래그로 중복 클릭을 막는다. */
    private boolean loadingDraft;
    /** 가입 중 보관한 프로필 저장. 화면이 회전해도 저장이 이어진다. */
    private ProfileSaveViewModel profileSave;
    /** 저장 진행·실패 안내 덮개. 덮개가 떠 있으면 아래 버튼을 누를 수 없다. */
    private FrameLayout saveOverlay;
    /** 마지막 저장 실패 문구. null 이면 실패 상태가 아니다(회전 시 복원). */
    private String saveFailedMessage;
    /** 가입을 다음 화면으로 넘겼는지. 넘기지 않고 닫히면(뒤로 나감) 보관한 프로필을 비운다. */
    private boolean handedOff;

    private final ActivityResultLauncher<Intent> registration = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                TimetableDraft draft = TimetableDraft.read(result.getData());
                if (result.getResultCode() != RESULT_OK || draft == null) return;
                String email = getIntent().getStringExtra(EXTRA_SIGNUP_EMAIL);
                switch (SignupProfileFirst.afterTimetableSaved(SignupProfileFirst.ENABLED, email,
                        SignupProfileFirst.store())) {
                    case SAVE_DRAFT:
                        // 시간표 저장이 끝났으니 분석을 기다리며 입력해 둔 프로필을 이제 저장한다.
                        saveKeptProfile();
                        return;
                    case OPEN_PROFILE:
                        openProfileSetup(email);
                        return;
                    default:
                        setResult(RESULT_OK);
                        finish();
                }
            });

    public static Intent forSignup(Context context, String email) {
        return new Intent(context, TimetableSelectModeActivity.class).putExtra(EXTRA_SIGNUP_EMAIL, email);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_timetable_select_mode);
        profileSave = new ViewModelProvider(this).get(ProfileSaveViewModel.class);
        findViewById(R.id.btnBack).setOnClickListener(v -> handleBack());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleBack();
            }
        });
        findViewById(R.id.btnManualInput).setOnClickListener(v -> {
            if (!getIntent().hasExtra(EXTRA_SIGNUP_EMAIL)) {
                // 새로 등록: 저장하면 기존 수업이 바뀌므로 등록 화면에서 교체 확인을 받는다(BT-026 결정 0-3).
                registration.launch(TimetableDraft.open(this, CourseDirectInputActivity.class,
                        new TimetableDraft(Collections.emptyList()).markReplacesExisting()));
                return;
            }
            // 가입 중: 이미 저장한 시간표가 있으면 이어서 수정, 없으면 빈 초안으로 시작한다.
            if (loadingDraft) return;
            loadingDraft = true;
            setManualInputEnabled(false);
            loading = TimetableLoader.loadOnce(TimetableRepositories.get(this),
                    new AsyncTimetableRepository.Callback<Timetable>() {
                        @Override
                        public void onSuccess(Timetable timetable) {
                            loadingDraft = false;
                            if (isFinishing() || isDestroyed()) return;
                            setManualInputEnabled(true);
                            TimetableDraft draft = timetable == null || timetable.getCourseCount() == 0
                                    ? new TimetableDraft(Collections.emptyList())
                                            .markReplacesExisting()
                                    : TimetableDraftMapper.toDraft(timetable);
                            registration.launch(TimetableDraft.open(TimetableSelectModeActivity.this,
                                    CourseDirectInputActivity.class, draft));
                        }

                        @Override
                        public void onError(TimetableFailure failure) {
                            loadingDraft = false;
                            if (isFinishing() || isDestroyed()) return;
                            setManualInputEnabled(true);
                            Toast.makeText(TimetableSelectModeActivity.this, TimetableMessages.LOAD_FAILED,
                                    Toast.LENGTH_LONG).show();
                        }
                    });
        });
        findViewById(R.id.btnImageUpload).setOnClickListener(v -> {
            // 가입 중이면 가입 이메일을 넘겨 분석을 기다리는 동안 프로필을 먼저 입력받게 한다. 마이 페이지에서는 넘기지 않는다.
            String email = getIntent().getStringExtra(EXTRA_SIGNUP_EMAIL);
            registration.launch(email != null && SignupProfileFirst.ENABLED
                    ? TimetableUploadActivity.forSignup(this, email)
                    : new Intent(this, TimetableUploadActivity.class));
        });

        if (savedInstanceState != null) saveFailedMessage = savedInstanceState.getString(STATE_SAVE_FAILED);
        if (profileSave.isSaving()) showSaving();
        else if (saveFailedMessage != null) showSaveFailed(saveFailedMessage);
        profileSave.getResult().observe(this, this::onProfileSaved);
    }

    /** 저장 중에는 나가지 않는다(저장은 시작하면 취소할 수 없다). 그 밖에는 지금처럼 닫는다. */
    private void handleBack() {
        if (profileSave.isSaving()) {
            Toast.makeText(this, R.string.profile_saving_wait, Toast.LENGTH_SHORT).show();
            return;
        }
        finish();
    }

    /** 지금처럼 프로필 화면(MODE_CREATE)을 열고 닫는다. */
    private void openProfileSetup(String email) {
        Intent profile = new Intent(this, ProfileSetupActivity.class);
        profile.putExtra(ProfileSetupActivity.EXTRA_USER_EMAIL, email);
        startActivity(profile);
        handedOff = true;
        finish();
    }

    /** 보관한 가입 프로필을 프로필 화면과 같은 경로(ProfileSaveViewModel)로 저장한다. */
    private void saveKeptProfile() {
        if (profileSave.isSaving()) return; // 중복 저장 방지
        String email = getIntent().getStringExtra(EXTRA_SIGNUP_EMAIL);
        SignupProfileFirst.Draft kept = SignupProfileFirst.store().get(email);
        if (kept == null) {
            openProfileSetup(email);
            return;
        }
        // BT-030 과 같이 오프라인이면 시작하지 않는다(끝나지 않는 저장을 막음).
        if (!NetworkStatus.isOnline(this)) {
            showSaveFailed(getString(R.string.profile_save_offline));
            return;
        }
        AuthRepository auth = AuthRepositories.get(this);
        showSaving();
        profileSave.save(ProfileRepositories.get(this), getApplicationContext().getContentResolver(),
                SignupProfileDrafts.toProfile(kept, auth.getCurrentUid(), auth.getCurrentEmail()),
                kept.photoUri == null ? null : Uri.parse(kept.photoUri),
                getString(R.string.profile_photo_load_failed));
    }

    /** 저장 결과. 회전 중에 끝난 결과도 새 화면이 한 번만 받는다. 성공 처리는 ProfileSetupActivity(MODE_CREATE)와 같다. */
    private void onProfileSaved(ProfileSaveViewModel.Result result) {
        if (result == null || !result.consume()) return;
        if (isFinishing() || isDestroyed()) return;
        if (!result.isSuccess()) {
            // 보관소는 그대로 두어 다시 시도할 수 있게 한다.
            showSaveFailed(result.message);
            return;
        }
        MatchReasonCache.shared().clear();
        SignupProfileFirst.store().clear();
        Toast.makeText(this, "프로필이 생성되었습니다!", Toast.LENGTH_SHORT).show();
        handedOff = true;
        // 온보딩·인증 화면으로 뒤로 돌아가지 않도록 태스크를 새로 시작한다.
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }

    private void showSaving() {
        saveFailedMessage = null;
        LinearLayout panel = overlayPanel();
        panel.addView(new ProgressBar(this));
        panel.addView(overlayText(getString(R.string.signup_profile_saving)));
    }

    /** 실패 안내: 다시 시도 또는 프로필 다시 입력(MODE_CREATE, 보관한 입력은 버림). 가장 단순한 두 갈래만 둔다. */
    private void showSaveFailed(String message) {
        saveFailedMessage = message == null ? "" : message;
        LinearLayout panel = overlayPanel();
        panel.addView(overlayText(getString(R.string.signup_profile_save_failed, saveFailedMessage)));
        panel.addView(overlayButton(R.string.signup_profile_retry, v -> saveKeptProfile()));
        panel.addView(overlayButton(R.string.signup_profile_reenter, v -> {
            SignupProfileFirst.store().clear();
            openProfileSetup(getIntent().getStringExtra(EXTRA_SIGNUP_EMAIL));
        }));
    }

    /** 화면 전체를 덮는 덮개를 (다시) 만든다. 덮개가 터치를 받아 아래 버튼 연타를 막는다. */
    private LinearLayout overlayPanel() {
        if (saveOverlay == null) {
            saveOverlay = new FrameLayout(this);
            saveOverlay.setBackgroundColor(0xF2FFFFFF);
            saveOverlay.setClickable(true);
            saveOverlay.setFocusable(true);
            addContentView(saveOverlay, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        saveOverlay.removeAllViews();
        saveOverlay.setVisibility(View.VISIBLE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);
        panel.setPadding(pad, pad, pad, pad);
        saveOverlay.addView(panel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return panel;
    }

    private TextView overlayText(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setGravity(Gravity.CENTER);
        view.setTextSize(15);
        int pad = Math.round(12 * getResources().getDisplayMetrics().density);
        view.setPadding(0, pad, 0, pad);
        return view;
    }

    private MaterialButton overlayButton(int label, View.OnClickListener listener) {
        MaterialButton button = new MaterialButton(this);
        button.setText(label);
        button.setOnClickListener(listener);
        button.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return button;
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (saveFailedMessage != null) outState.putString(STATE_SAVE_FAILED, saveFailedMessage);
    }

    private void setManualInputEnabled(boolean enabled) {
        View manual = findViewById(R.id.btnManualInput);
        manual.setEnabled(enabled);
        manual.setAlpha(enabled ? 1f : 0.5f);
    }

    @Override
    protected void onDestroy() {
        if (loading != null) loading.remove();
        // 가입 중 다음 화면으로 넘기지 않고 나가면(뒤로) 미리 입력한 프로필을 비운다. 회전은 해당하지 않는다.
        if (isFinishing() && !handedOff && getIntent().hasExtra(EXTRA_SIGNUP_EMAIL)) {
            SignupProfileFirst.store().clear();
        }
        super.onDestroy();
    }
}
