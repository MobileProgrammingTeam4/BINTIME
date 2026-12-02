package com.team4.bintime.profile;

import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.chip.ChipGroup;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.common.ChipViews;
import com.team4.bintime.common.ConfirmDialog;
import com.team4.bintime.common.NetworkStatus;
import com.team4.bintime.signup.SignupProfileFirst;

import java.util.ArrayList;
import java.util.List;

/**
 * 프로필 최초 설정 및 프로필 수정 화면 (Figma 41:10218, 102:2684, 122:1959).
 * (BT-004 / Issue #4)
 *
 * (BT-014 / Issue #14) 로그인 UID 의 프로필을 {@link ProfileRepositories#get} 저장소(Firestore 또는 Mock)에 저장하고,
 * 새로 고른 사진은 압축 후 Cloud Storage 에 올린다. 마이페이지와 같은 저장소라 저장 즉시 반영된다.
 * 화면 회전 시에는 저장소를 다시 읽지 않고 작성 중인 값(입력·선택 태그)을 그대로 복원한다.
 * 단, 수정 모드에서 기존 프로필 조회가 끝나기 전에 회전했다면 다시 조회한다. 조회가 끝나기 전에는
 * 빈 값으로 기존 프로필(소개·태그·사진·성별)을 덮어쓰지 않도록 저장을 막는다 (#79 리뷰 반영).
 * 저장(사진 압축·업로드·프로필 저장)은 {@link ProfileSaveViewModel} 이 진행해, 업로드 중 회전해도 저장이 누락되지 않는다.
 */
public class ProfileSetupActivity extends AppCompatActivity {

    public static final String EXTRA_MODE = "extra_mode";
    public static final String EXTRA_USER_EMAIL = "userEmail";
    public static final int MODE_CREATE = 0;
    public static final int MODE_EDIT = 1;
    /**
     * 가입 중 시간표 분석을 기다리는 동안 미리 입력(docs/timetable-improvement.md 「가입 중 프로필 먼저 입력」).
     * 화면·검증은 MODE_CREATE 와 같고, 제출하면 저장하지 않고 입력을 {@link SignupProfileFirst} 보관소에 둔 뒤
     * RESULT_OK 로 닫는다. 저장은 시간표 저장이 끝난 뒤 시간표 방식 선택 화면이 한다. EXTRA_USER_EMAIL(가입 이메일)이 필요하다.
     */
    public static final int MODE_CREATE_DEFERRED = 2;

    private static final String STATE_MODE = "profileMode";
    private static final String STATE_PROFILE = "userProfile";
    private static final String STATE_SELECTED_TAGS = "selectedTags";
    private static final String STATE_AI_FEEDBACK = "aiFeedbackVisible";
    private static final String STATE_AI_FEEDBACK_TEXT = "aiFeedbackText";
    private static final String STATE_AI_TAGS = "aiSuggestedTags";
    private static final String STATE_PHOTO_URI = "selectedPhotoUri";
    private static final String STATE_PROFILE_LOADED = "profileLoaded";
    private static final String KEY_CANCEL_EDIT = "profileCancelEdit";

    private int mode = MODE_CREATE;
    private ProfileRepository profileRepo;
    private UserProfile profile = UserProfile.empty();
    /** 저장 기준이 되는 프로필이 준비됐는지. 수정 모드는 원격 조회 성공 후에만 true. */
    private boolean profileLoaded;
    /** 기존 프로필 조회 중. 저장 버튼 연타로 조회가 중복되지 않게 한다. */
    private boolean profileLoading;
    private final ArrayList<String> selectedTags = new ArrayList<>();
    /** 이번 화면에서 새로 고른 사진. 저장할 때만 업로드한다. */
    private Uri selectedPhotoUri;
    private ActivityResultLauncher<PickVisualMediaRequest> photoPicker;
    /** 저장 작업. 화면이 다시 만들어져도 유지된다. */
    private ProfileSaveViewModel saveViewModel;
    /** BT-029 AI 자기소개 요청. 화면이 다시 만들어져도 유지된다. */
    private ProfileAiViewModel aiViewModel;
    /** 마지막 AI 추천 태그(# 없이). 사용자가 골라야 selectedTags 에 들어간다. */
    private final ArrayList<String> aiSuggestedTags = new ArrayList<>();

    private ImageView imgProfilePhoto;
    private TextView tvPhotoLabel;
    private EditText etNickname;
    private TextView tvNicknameCount;
    private TextView tvNicknameError;
    private TextView tvDepartment;
    private ActivityResultLauncher<Intent> departmentLauncher;
    private TextView tvDepartmentError;
    private Spinner spinnerGender;
    private Spinner spinnerGrade;
    private TextView tvGenderNotice;
    private EditText etBio;
    private TextView tvBioCount;
    private TextView tvBioError, tvTagsError;
    private TextView tvAiFeedback;
    private TextView btnAiBio;
    private TextView tvAiTagsLabel;
    private ChipGroup chipGroupAiTags;
    private ChipGroup chipGroupDefaultTags;
    private TextView btnSubmit;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_profile_setup);
        profileRepo = ProfileRepositories.get(this);
        saveViewModel = new ViewModelProvider(this).get(ProfileSaveViewModel.class);
        aiViewModel = new ViewModelProvider(this).get(ProfileAiViewModel.class);
        photoPicker = registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
            if (uri == null) return; // 선택 취소
            selectedPhotoUri = uri;
            bindPhoto();
        });
        departmentLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
            String department = result.getData().getStringExtra(DepartmentSearchActivity.EXTRA_DEPARTMENT);
            if (department == null) return;
            tvDepartment.setText(department);
            tvDepartmentError.setVisibility(View.GONE);
        });
        // 확인 다이얼로그 결과는 화면 회전 뒤에도 받도록 매번 등록한다.
        getSupportFragmentManager().setFragmentResultListener(KEY_CANCEL_EDIT, this, (key, result) -> handleCancelConfirmed());

        mode = getIntent().getIntExtra(EXTRA_MODE, MODE_CREATE);
        boolean restored = false;

        if (savedInstanceState != null) {
            mode = savedInstanceState.getInt(STATE_MODE, mode);
            UserProfile restoredProfile = (UserProfile) savedInstanceState.getSerializable(STATE_PROFILE);
            ArrayList<String> restoredTags = savedInstanceState.getStringArrayList(STATE_SELECTED_TAGS);
            selectedPhotoUri = savedInstanceState.getParcelable(STATE_PHOTO_URI);
            ArrayList<String> restoredAiTags = savedInstanceState.getStringArrayList(STATE_AI_TAGS);
            if (restoredAiTags != null) aiSuggestedTags.addAll(restoredAiTags);
            // 조회 완료 전에 회전한 경우 복원값은 초기 빈 프로필이므로 복원으로 보지 않고 다시 조회한다.
            if (restoredProfile != null && savedInstanceState.getBoolean(STATE_PROFILE_LOADED)) {
                profile = restoredProfile;
                selectedTags.clear();
                if (restoredTags != null) selectedTags.addAll(restoredTags);
                restored = true;
            }
        }

        initViews();
        setupSpinners();
        // 입력값과 스피너 선택은 View 상태 복원으로 유지되므로, 회전 시에는 저장소 값으로 덮어쓰지 않는다.
        if (restored) {
            profileLoaded = true;
            bindPhoto();
            tvAiFeedback.setVisibility(savedInstanceState.getBoolean(STATE_AI_FEEDBACK) ? View.VISIBLE : View.GONE);
            String feedback = savedInstanceState.getString(STATE_AI_FEEDBACK_TEXT);
            if (feedback != null) tvAiFeedback.setText(feedback);
        } else if (mode == MODE_EDIT) {
            loadProfileData();
        } else {
            initCreateProfile();
        }
        setupTags();
        bindEvents();
        updateCharCounters(); // 프로필을 불러오기 전에도 "0/10" 을 보인다(BT-055).
        // 회전 전에 시작한 저장이 아직 진행 중이면 버튼을 막아 두고, 끝나면 결과를 받아 이동한다.
        btnSubmit.setEnabled(!saveViewModel.isSaving() && !saveViewModel.isPreparing());
        saveViewModel.getResult().observe(this, this::onSaveResult);
        saveViewModel.getPrepared().observe(this, this::onDeferredPrepared);
        // BT-029: 회전 전에 누른 AI 작성이 진행 중이면 버튼을 '작성 중'으로 두고, 끝나면 결과를 받는다.
        setAiLoading(aiViewModel.isRunning());
        aiViewModel.getResult().observe(this, this::onAiResult);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleBackAction();
            }
        });
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_MODE, mode);
        outState.putSerializable(STATE_PROFILE, profile);
        outState.putStringArrayList(STATE_SELECTED_TAGS, selectedTags);
        outState.putBoolean(STATE_AI_FEEDBACK, tvAiFeedback.getVisibility() == View.VISIBLE);
        outState.putString(STATE_AI_FEEDBACK_TEXT, tvAiFeedback.getText().toString());
        outState.putStringArrayList(STATE_AI_TAGS, aiSuggestedTags);
        outState.putParcelable(STATE_PHOTO_URI, selectedPhotoUri);
        outState.putBoolean(STATE_PROFILE_LOADED, profileLoaded);
    }

    private void initViews() {
        findViewById(R.id.btnBack).setOnClickListener(v -> handleBackAction());

        imgProfilePhoto = findViewById(R.id.imgProfilePhoto);
        tvPhotoLabel = findViewById(R.id.tvPhotoLabel);
        etNickname = findViewById(R.id.etNickname);
        tvNicknameCount = findViewById(R.id.tvNicknameCount);
        tvNicknameError = findViewById(R.id.tvNicknameError);
        tvDepartment = findViewById(R.id.tvDepartment);
        tvDepartmentError = findViewById(R.id.tvDepartmentError);
        spinnerGender = findViewById(R.id.spinnerGender);
        spinnerGrade = findViewById(R.id.spinnerGrade);
        tvGenderNotice = findViewById(R.id.tvGenderNotice);
        etBio = findViewById(R.id.etBio);
        tvBioCount = findViewById(R.id.tvBioCount);
        tvBioError = findViewById(R.id.tvBioError);
        tvTagsError = findViewById(R.id.tvTagsError);
        tvAiFeedback = findViewById(R.id.tvAiFeedback);
        btnAiBio = findViewById(R.id.btnAiBio);
        tvAiTagsLabel = findViewById(R.id.tvAiTagsLabel);
        chipGroupAiTags = findViewById(R.id.chipGroupAiTags);
        chipGroupDefaultTags = findViewById(R.id.chipGroupDefaultTags);
        btnSubmit = findViewById(R.id.btnSubmit);

        if (mode == MODE_EDIT) {
            // 수정에서는 자기소개·태그가 선택이므로 "(필수)" 표시를 뺀다.
            ((TextView) findViewById(R.id.tvBioLabel)).setText(R.string.profile_bio_label_optional);
            ((TextView) findViewById(R.id.tvTagsTitle)).setText(R.string.profile_tags_title_optional);
            ((TextView) findViewById(R.id.tvTagsSubtitle)).setText(R.string.profile_tags_subtitle_optional);
            tvPhotoLabel.setText(R.string.profile_change_photo);
            btnSubmit.setText(R.string.profile_save_button);
            // 성별은 1회 선택 후 수정 불가 (Figma 102:2684: 회색 칸, 화살표 없음, 라벨·값 연회색)
            spinnerGender.setEnabled(false);
            findViewById(R.id.layoutGenderField).setBackgroundResource(R.drawable.bg_input_disabled);
            findViewById(R.id.imgGenderChevron).setVisibility(View.GONE);
            ((TextView) findViewById(R.id.tvGenderLabel))
                    .setTextColor(ContextCompat.getColor(this, R.color.form_text_disabled));
        } else {
            tvPhotoLabel.setText(R.string.profile_add_photo);
            btnSubmit.setText(mode == MODE_CREATE_DEFERRED
                    ? R.string.profile_deferred_button : R.string.profile_start_button);
            spinnerGender.setEnabled(true);
        }
    }

    private void setupSpinners() {
        spinnerGender.setAdapter(createSpinnerAdapter(new String[]{"여성", "남성"}, spinnerGender));
        spinnerGrade.setAdapter(createSpinnerAdapter(
                new String[]{"1학년", "2학년", "3학년", "4학년"}, spinnerGrade));
    }

    /** 선택값은 Figma 입력칸 모양(item_profile_spinner), 펼친 목록은 기본 항목. 비활성 칸은 연회색 글씨. */
    private ArrayAdapter<String> createSpinnerAdapter(String[] items, Spinner owner) {
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, R.layout.item_profile_spinner, items) {
            @NonNull
            @Override
            public View getView(int position, View convertView, @NonNull android.view.ViewGroup parent) {
                TextView view = (TextView) super.getView(position, convertView, parent);
                view.setTextColor(ContextCompat.getColor(getContext(),
                        owner.isEnabled() ? R.color.text_primary : R.color.form_text_disabled));
                return view;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return adapter;
    }

    private void loadProfileData() {
        if (profileLoading) return;
        profileLoading = true;
        profileLoaded = false;
        String uid = AuthRepositories.get(this).getCurrentUid();
        profileRepo.getProfile(uid, new ProfileRepository.Callback<UserProfile>() {
            @Override
            public void onSuccess(UserProfile user) {
                if (isFinishing() || isDestroyed()) return;
                profileLoading = false;
                profileLoaded = true;
                if (user == null) {
                    // 원격 문서가 아직 없으면 본인 UID 의 빈 프로필로 수정을 시작한다.
                    user = UserProfile.empty();
                    user.setUid(uid);
                    user.setEmail(AuthRepositories.get(ProfileSetupActivity.this).getCurrentEmail());
                }
                profile = user;
                etNickname.setText(profile.getNickname());
                tvDepartment.setText(profile.getDepartment());
                etBio.setText(profile.getBio());

                if ("남성".equals(profile.getGender())) spinnerGender.setSelection(1);
                else spinnerGender.setSelection(0);

                if ("1학년".equals(profile.getGrade())) spinnerGrade.setSelection(0);
                else if ("2학년".equals(profile.getGrade())) spinnerGrade.setSelection(1);
                else if ("3학년".equals(profile.getGrade())) spinnerGrade.setSelection(2);
                else spinnerGrade.setSelection(3);

                bindPhoto();

                selectedTags.clear();
                if (profile.getInterestTags() != null) {
                    selectedTags.addAll(profile.getInterestTags());
                }
                // 칩은 조회 전에 만들어졌을 수 있으므로 기존 태그가 선택 상태로 보이도록 다시 그린다.
                setupTags();

                updateCharCounters();
            }

            @Override
            public void onError(String message) {
                if (isFinishing() || isDestroyed()) return;
                profileLoading = false;
                Toast.makeText(ProfileSetupActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** 최초 생성: 시연용 기본 프로필을 채우지 않고 인증된 계정 정보만 연결한 빈 폼으로 시작한다. */
    private void initCreateProfile() {
        profileLoaded = true;
        profile = UserProfile.empty();
        profile.setUid(AuthRepositories.get(this).getCurrentUid());
        // 인증된 계정 이메일을 우선 사용하고, Mock 모드에서는 가입 화면이 넘긴 값을 쓴다.
        String email = AuthRepositories.get(this).getCurrentEmail();
        profile.setEmail(email != null ? email : getIntent().getStringExtra(EXTRA_USER_EMAIL));
        selectedTags.clear();
        updateCharCounters();
    }

    /** 새로 고른 사진 → 저장된 Storage 사진 → 시연 리소스 순으로 표시한다. */
    private void bindPhoto() {
        if (selectedPhotoUri != null) {
            imgProfilePhoto.setImageURI(selectedPhotoUri);
        } else if (profile.getPhotoPath() != null && !profile.getPhotoPath().isEmpty()) {
            profileRepo.loadProfilePhoto(profile.getPhotoPath(), new ProfileRepository.Callback<Bitmap>() {
                @Override
                public void onSuccess(Bitmap bitmap) {
                    if (isFinishing() || isDestroyed() || selectedPhotoUri != null) return;
                    imgProfilePhoto.setImageBitmap(bitmap);
                }

                @Override
                public void onError(String message) {
                    // 사진을 못 불러와도 나머지 프로필 수정은 계속할 수 있다.
                }
            });
        } else if (profile.getPhotoResId() != 0) {
            imgProfilePhoto.setImageResource(profile.getPhotoResId());
        }
    }

    /**
     * 'AI 추천' 줄: 이번에 AI 가 추천한 태그 + 이미 고른 태그 중 기본 목록에 없는 것(예전에 AI 추천으로 고른 태그).
     * 기본 목록에 없는 저장 태그가 화면에서 사라져 선택을 풀 수 없던 문제도 함께 막는다. 보여 줄 것이 없으면 줄을 숨긴다.
     */
    private void setupTags() {
        List<String> defaults = profileRepo.getDefaultTags();
        List<String> aiRow = ProfileTagRows.aiRow(aiSuggestedTags, selectedTags, defaults);
        chipGroupAiTags.removeAllViews();
        for (String tag : aiRow) {
            chipGroupAiTags.addView(createTagChip(tag));
        }
        int aiVisibility = aiRow.isEmpty() ? View.GONE : View.VISIBLE;
        tvAiTagsLabel.setVisibility(aiVisibility);
        chipGroupAiTags.setVisibility(aiVisibility);

        chipGroupDefaultTags.removeAllViews();
        for (String tag : defaults) {
            chipGroupDefaultTags.addView(createTagChip(tag));
        }
    }

    /** AI 작성 중에는 버튼을 막고 '작성 중'으로 바꾼다(중복 요청 방지). */
    private void setAiLoading(boolean loading) {
        btnAiBio.setEnabled(!loading);
        btnAiBio.setAlpha(loading ? 0.5f : 1f);
        btnAiBio.setText(loading ? R.string.profile_ai_writing : R.string.profile_ai_write_button);
    }

    private void requestAiBio() {
        String department = tvDepartment.getText() != null ? tvDepartment.getText().toString() : "";
        Object grade = spinnerGrade.getSelectedItem();
        setAiLoading(true);
        aiViewModel.generate(getApplicationContext(), profileRepo, department,
                AiProfileMapper.gradeNumber(grade != null ? grade.toString() : null),
                new ArrayList<>(selectedTags), etBio.getText() != null ? etBio.getText().toString() : "");
        // 학과가 없는 등 바로 끝난 경우 결과 관찰자가 버튼을 되돌린다.
    }

    /** AI 결과: 성공이면 초안을 입력칸에 넣고(수정 가능) 추천 태그를 보여 준다. 실패해도 직접 입력은 그대로 할 수 있다. */
    private void onAiResult(ProfileAiViewModel.Result result) {
        if (result == null || !result.consume()) return;
        setAiLoading(false);
        if (!result.isSuccess()) {
            Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show();
            return;
        }
        etBio.setText(result.draft.bio);
        etBio.setSelection(etBio.getText().length());
        tvAiFeedback.setText(AiProfileMapper.feedbackText(result.courseNames));
        tvAiFeedback.setVisibility(View.VISIBLE);
        aiSuggestedTags.clear();
        aiSuggestedTags.addAll(result.draft.suggestedTags);
        setupTags();
        Toast.makeText(this, R.string.profile_ai_done, Toast.LENGTH_SHORT).show();
    }

    /** 공통 Figma Chip(Type=Interest). 선택 상태는 View.setSelected 로 표현한다. */
    private TextView createTagChip(String tag) {
        TextView chip = ChipViews.interest(this, "#" + tag, selectedTags.contains(tag));
        chip.setOnClickListener(v -> {
            if (!selectedTags.remove(tag)) {
                // 상한(20개)에 닿으면 더 고르지 않고 안내한다(Rules 도 21개부터 거부, #169).
                if (InterestTags.plain(selectedTags).size() >= ProfileValidator.MAX_INTEREST_TAGS) {
                    showFieldError(tvTagsError, ProfileValidator.Error.TAGS_TOO_MANY);
                    return;
                }
                selectedTags.add(tag);
            }
            v.setSelected(selectedTags.contains(tag));
            ProfileValidator.Error countError = ProfileValidator.validateTagCount(selectedTags);
            if (countError != null) showFieldError(tvTagsError, countError);
            else if (ProfileValidator.validateRequiredTags(selectedTags) == null || mode == MODE_EDIT) tvTagsError.setVisibility(View.GONE);
        });
        return chip;
    }

    private void bindEvents() {
        etNickname.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int count, int after) {
                int len = s != null ? s.length() : 0;
                showCount(tvNicknameCount, len, ProfileValidator.NICKNAME_MAX_LENGTH);
                tvNicknameError.setVisibility(View.GONE);
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        // 학과 칸 → 학과 검색 화면. 뒤로가기(선택 취소)면 기존 학과를 그대로 둔다.
        tvDepartment.setOnClickListener(v ->
                departmentLauncher.launch(new Intent(this, DepartmentSearchActivity.class)));

        etBio.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int count, int after) {
                int len = s != null ? s.length() : 0;
                showCount(tvBioCount, len, ProfileValidator.BIO_MAX_LENGTH);
                if (ProfileValidator.validateRequiredBio(s == null ? null : s.toString()) == null)
                    tvBioError.setVisibility(View.GONE);
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        // AI로 자기소개 작성하기 (BT-029): 학과·학년·고른 태그·시간표 수업 이름·작성 중인 소개로 초안을 만든다.
        btnAiBio.setOnClickListener(v -> requestAiBio());

        // 프로필 사진 변경 클릭 시 토스트
        // 시스템 사진 선택기: 저장소 권한 없이 사용자가 고른 사진 1장만 접근한다.
        findViewById(R.id.layoutPhotoContainer).setOnClickListener(v ->
                photoPicker.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build()));

        // 하단 버튼 클릭 (시작하기 / 변경하기)
        btnSubmit.setOnClickListener(v -> saveProfileAndFinish());
    }

    private void updateCharCounters() {
        int nickLen = etNickname.getText() != null ? etNickname.getText().length() : 0;
        showCount(tvNicknameCount, nickLen, ProfileValidator.NICKNAME_MAX_LENGTH);

        int bioLen = etBio.getText() != null ? etBio.getText().length() : 0;
        showCount(tvBioCount, bioLen, ProfileValidator.BIO_MAX_LENGTH);
    }

    /** 글자 수 "3/10". 스크린 리더는 "최대 10자 중 3자 입력"으로 읽는다(BT-055). */
    private void showCount(TextView view, int length, int max) {
        view.setText(getString(R.string.profile_char_count, length, max));
        view.setContentDescription(getString(R.string.profile_char_count_description, length, max));
    }

    private void saveProfileAndFinish() {
        if (!profileLoaded) {
            // 기존 프로필을 아직 못 읽었다: 빈 값으로 덮어쓰지 않고 다시 불러온다.
            Toast.makeText(this, R.string.profile_not_loaded_retry, Toast.LENGTH_SHORT).show();
            loadProfileData();
            return;
        }
        String nickname = etNickname.getText().toString().trim();
        String department = tvDepartment.getText().toString().trim();

        // 닉네임·학과는 항상 필수. 자기소개·관심 태그는 신규 가입에서만 필수다(#164 SM 결정).
        // 수정에서는 소개·태그가 빈 기존 계정도 다른 항목만 바꿔 저장할 수 있게 소개 길이만 본다.
        boolean signup = requiresSignupFields(mode);
        ProfileValidator.Error nicknameError = ProfileValidator.validateNickname(nickname);
        ProfileValidator.Error departmentError = ProfileValidator.validateDepartment(department);
        String bio = etBio.getText().toString();
        ProfileValidator.Error bioError = signup ? ProfileValidator.validateRequiredBio(bio) : ProfileValidator.validateBio(bio);
        ProfileValidator.Error tagsError = signup ? ProfileValidator.validateRequiredTags(selectedTags)
                : ProfileValidator.validateTagCount(selectedTags);
        showFieldError(tvNicknameError, nicknameError);
        showFieldError(tvDepartmentError, departmentError);
        showFieldError(tvBioError, bioError);
        showFieldError(tvTagsError, tagsError);
        if (nicknameError != null || departmentError != null || bioError != null || tagsError != null) {
            if (nicknameError != null) etNickname.requestFocus();
            else if (bioError != null) etBio.requestFocus();
            else if (departmentError == null && tagsError != null)
                tvTagsError.post(() -> ((android.widget.ScrollView) findViewById(R.id.scrollViewContent)).fullScroll(View.FOCUS_DOWN));
            Toast.makeText(this, R.string.profile_error_check_required, Toast.LENGTH_SHORT).show();
            return;
        }

        // 미리 입력: 저장·사진 업로드 없이 입력만 보관하고 닫는다(네트워크 불필요). 저장은 시간표 저장 뒤에 한다.
        if (!savesNow(mode)) {
            keepForLaterAndFinish(nickname, department, bio);
            return;
        }

        // BT-030: 오프라인이면 저장을 시작하지 않는다(Firestore 가 연결될 때까지 끝내지 않아 버튼이 눌린 채 멈춤).
        if (!NetworkStatus.isOnline(this)) {
            Toast.makeText(this, R.string.profile_save_offline, Toast.LENGTH_SHORT).show();
            return;
        }

        UserProfile draft = profile.copy();
        draft.setNickname(nickname);
        draft.setDepartment(department);
        draft.setGrade(spinnerGrade.getSelectedItem().toString());
        if (mode == MODE_CREATE) {
            draft.setGender(spinnerGender.getSelectedItem().toString());
        }
        draft.setBio(etBio.getText().toString().trim());
        draft.setInterestTags(new ArrayList<>(selectedTags));

        if (saveViewModel.isSaving()) return;
        btnSubmit.setEnabled(false); // 중복 저장 방지
        // 새 사진이 있으면 압축 → Storage 업로드 → 경로를 프로필에 넣어 저장. 진행은 ViewModel 이 맡는다.
        saveViewModel.save(profileRepo, getApplicationContext().getContentResolver(), draft,
                selectedPhotoUri, getString(R.string.profile_photo_load_failed));
    }

    /** 자기소개·관심 태그를 필수로 보는 가입 모드인지. 수정(MODE_EDIT)은 아니다. */
    static boolean requiresSignupFields(int mode) {
        return mode == MODE_CREATE || mode == MODE_CREATE_DEFERRED;
    }

    /** 제출하면 바로 저장하는지. 미리 입력(MODE_CREATE_DEFERRED)만 저장하지 않고 보관한다. */
    static boolean savesNow(int mode) {
        return mode != MODE_CREATE_DEFERRED;
    }

    /** MODE_CREATE_DEFERRED 제출: 검증을 통과한 입력을 메모리 보관소에 두고 RESULT_OK 로 닫는다. */
    private void keepForLaterAndFinish(String nickname, String department, String bio) {
        if (saveViewModel.isPreparing()) return;
        String signupEmail = getIntent().getStringExtra(EXTRA_USER_EMAIL);
        SignupProfileFirst.Draft base = new SignupProfileFirst.Draft(signupEmail, nickname, department,
                spinnerGrade.getSelectedItem().toString(), spinnerGender.getSelectedItem().toString(), bio.trim(),
                new ArrayList<>(selectedTags), null);
        // 사진 Uri 권한은 이 화면이 닫히면 사라질 수 있어, 고른 사진은 지금 압축해 바이트로 보관한다(UI 스레드 밖).
        btnSubmit.setEnabled(false);
        saveViewModel.prepareDeferred(base, getApplicationContext().getContentResolver(), selectedPhotoUri);
    }

    /** 미리 입력 압축이 끝났다: 보관하고 RESULT_OK 로 닫는다. 회전 중에 끝난 결과도 새 화면이 한 번만 받는다. */
    private void onDeferredPrepared(ProfileSaveViewModel.Prepared prepared) {
        if (prepared == null || !prepared.consume()) return;
        if (isFinishing() || isDestroyed()) return;
        boolean kept = SignupProfileFirst.store().put(prepared.draft);
        if (!kept) {
            // 가입 이메일이 없으면 보관할 수 없다. 시간표 저장 뒤 지금처럼 프로필 화면이 다시 열린다.
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        if (prepared.photoFailed) {
            Toast.makeText(this, R.string.profile_deferred_photo_failed, Toast.LENGTH_LONG).show();
        }
        Toast.makeText(this, R.string.profile_deferred_kept, Toast.LENGTH_SHORT).show();
        setResult(RESULT_OK);
        finish();
    }

    /** ViewModel 이 전달한 저장 결과. 회전 중에 끝난 결과도 새 Activity 가 한 번만 받는다. */
    private void onSaveResult(ProfileSaveViewModel.Result result) {
        if (result == null || !result.consume()) return;
        if (isFinishing() || isDestroyed()) return;
        if (!result.isSuccess()) {
            btnSubmit.setEnabled(true);
            Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show();
            return;
        }
        com.team4.bintime.matching.MatchReasonCache.shared().clear();
        profile = result.saved;
        selectedPhotoUri = null;
        if (mode == MODE_CREATE) {
            // 가입 중 미리 입력한 프로필이 남아 있으면 이제 필요 없다.
            SignupProfileFirst.store().clear();
            Toast.makeText(this, "프로필이 생성되었습니다!", Toast.LENGTH_SHORT).show();
            // 온보딩·인증 화면으로 뒤로 돌아가지 않도록 태스크를 새로 시작한다.
            Intent intent = new Intent(this, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(intent);
        } else {
            Toast.makeText(this, "프로필이 수정되었습니다!", Toast.LENGTH_SHORT).show();
            setResult(RESULT_OK);
        }
        finish();
    }

    private void showFieldError(TextView errorView, ProfileValidator.Error error) {
        if (error == null) {
            errorView.setVisibility(View.GONE);
        } else {
            errorView.setText(error.getMessage());
            errorView.setVisibility(View.VISIBLE);
        }
    }

    private void handleBackAction() {
        // 저장(업로드)은 시작하면 취소할 수 없다. 나가도 저장되므로 "저장되지 않아요" 안내와 어긋나지 않게
        // 저장 중에는 나가기·수정 취소를 막는다(#79 D 리뷰). 회전 시 작업 유지와는 별개다.
        if (saveViewModel.isSaving()) {
            Toast.makeText(this, R.string.profile_saving_wait, Toast.LENGTH_SHORT).show();
            return;
        }
        if (mode == MODE_EDIT) {
            showCancelConfirmDialog();
        } else {
            finish();
        }
    }

    /** '수정 취소하기' 확인. 다이얼로그가 떠 있는 사이 저장이 시작됐다면 닫지 않는다. */
    private void handleCancelConfirmed() {
        if (saveViewModel.isSaving()) {
            Toast.makeText(this, R.string.profile_saving_wait, Toast.LENGTH_SHORT).show();
            return;
        }
        finish();
    }

    /** 수정 취소 확인 (Figma 122:1959). 공통 ConfirmDialog 를 써서 화면 회전 후에도 유지된다. */
    private void showCancelConfirmDialog() {
        if (getSupportFragmentManager().findFragmentByTag(KEY_CANCEL_EDIT) != null) return;
        ConfirmDialog.show(getSupportFragmentManager(), KEY_CANCEL_EDIT,
                getString(R.string.profile_cancel_dialog_title),
                getString(R.string.profile_cancel_dialog_desc),
                getString(R.string.profile_cancel_dialog_confirm),
                getString(R.string.profile_cancel_dialog_close));
    }
}
