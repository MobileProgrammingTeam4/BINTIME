package com.team4.bintime.auth;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;

import com.team4.bintime.R;
import com.team4.bintime.MainActivity;
import com.team4.bintime.profile.ProfileRepositories;
import com.team4.bintime.timetable.TimetableSelectModeActivity;

/**
 * 학교 이메일 링크 인증 화면 (Figma 100:1411, 235:1961, 268:1969, 268:2004, 268:2039).
 * (BT-003 / Issue #3, BT-013 / Issue #13)
 *
 * Firebase Auth 이메일 링크 인증 방식에 맞추어 6자리 OTP 입력창 없이
 * 링크 발송 안내, 앱 복귀 대기, 재전송 및 링크 만료/오류 예외 흐름을 제공합니다.
 *
 * google-services.json 이 있으면 실제 Firebase 링크가 App Link 로 이 화면에 돌아오고,
 * 없으면 Mock 저장소와 시연 버튼으로 같은 흐름을 재현한다.
 * 화면 상태(만료·잘못된 링크·이메일 재입력)는 저장소 검증의 실패 사유에 따라 전환됩니다.
 */
public class EmailAuthActivity extends AppCompatActivity {

    private static final String STATE_AUTH = "authState";
    private static final String STATE_OTHER_DEVICE_LINK = "otherDeviceLink";
    private static final String STATE_CONSENT_EMAIL = "consentedEmail";
    /** 시연용: 발송한 적 없는 형식의 링크. */
    private static final String DEMO_INVALID_LINK = MockAuthRepository.LINK_PREFIX + "invalid";

    private AuthRepository authRepository;
    /** Mock 모드에서만 존재. 시연 버튼이 발급 링크를 꺼내는 데 쓴다. */
    private MockAuthRepository mockRepository;
    /** status 와 "인증 링크를 보낸 이메일" 을 보관한다. 입력창 내용은 EditText 가 직접 복원한다. */
    private EmailVerificationState authState = new EmailVerificationState();
    /** 다른 기기에서 연 링크. 이 기기에는 요청 이메일 정보가 없으므로 사용자가 이메일을 다시 입력한다. */
    private String otherDeviceLink;
    /** 발송 요청 중 중복 클릭 방지. 링크 검증 중 여부는 {@link EmailAuthViewModel#isVerifying()}. */
    private boolean requestInFlight;
    /** 링크 검증 요청을 화면 회전 뒤에도 유지한다. */
    private EmailAuthViewModel viewModel;

    private TextView tvMainTitle;
    private TextView tvSubTitle;
    private LinearLayout layoutEmailInputSection;
    private EditText etEmail;
    private TextView tvEmailHelper;

    /** 목업 시연 버튼 영역. Figma 에 없는 영역이며 Mock 모드에서 링크 발송 후에만 보인다. */
    private LinearLayout layoutSentInfoSection;
    private TextView btnSimulateLinkClick;

    private TextView tvSecondaryAction;
    private TextView btnPrimaryAction;
    private String consentedEmail;
    private ConsentRecordStore consentRecords;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_email_auth);

        authRepository = AuthRepositories.get(this);
        consentRecords = new ConsentRecordStore(this);
        if (authRepository instanceof MockAuthRepository) {
            mockRepository = (MockAuthRepository) authRepository;
        }
        viewModel = new ViewModelProvider(this).get(EmailAuthViewModel.class);

        if (savedInstanceState != null) {
            EmailVerificationState restoredState =
                    (EmailVerificationState) savedInstanceState.getSerializable(STATE_AUTH);
            if (restoredState != null) authState = restoredState;
            otherDeviceLink = savedInstanceState.getString(STATE_OTHER_DEVICE_LINK);
        }

        initViews();
        if (savedInstanceState != null) consentedEmail = savedInstanceState.getString(STATE_CONSENT_EMAIL);
        bindEvents();
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleBack();
            }
        });
        updateUiForState(authState.getStatus());

        // 검증 결과 구독. 회전 중 끝난 검증 결과도 여기서 받아 다음 화면으로 이동한다.
        viewModel.getVerification().observe(this, this::onVerificationResult);

        // 메일의 링크로 앱이 처음 열린 경우. 회전 등으로 재생성된 경우는 이미 처리했으므로 건너뛴다.
        if (savedInstanceState == null) {
            if (!restorePendingSentState(getIntent())) handleIncomingLink(getIntent());
        }
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingLink(intent);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putSerializable(STATE_AUTH, authState);
        outState.putString(STATE_OTHER_DEVICE_LINK, otherDeviceLink);
        outState.putString(STATE_CONSENT_EMAIL, consentedEmail);
    }

    @Override protected void onRestoreInstanceState(@NonNull Bundle state) {
        super.onRestoreInstanceState(state);
        updateUiForState(authState.getStatus());
    }

    /**
     * BT-030 인증 미완료 복원: 링크를 보낸 뒤 앱을 껐다 켜서 이 화면에 다시 왔다면(링크로 연 게 아님),
     * 이메일 입력부터 다시 시키지 않고 "메일을 확인해 주세요"(Figma 235:1961) 상태로 돌려놓는다.
     * 재발송·이메일 다시 입력은 그 화면의 버튼 그대로다.
     *
     * @return 복원했으면 true
     */
    private boolean restorePendingSentState(Intent intent) {
        if (intent != null && intent.getData() != null) return false; // 링크로 열림 → 링크 처리
        if (authRepository.isSignedIn()) return false;
        String pendingEmail = authRepository.getPendingEmail();
        if (pendingEmail == null || pendingEmail.isEmpty()) return false;
        authState.setEmail(pendingEmail);
        etEmail.setText(pendingEmail);
        updateUiForState(EmailVerificationState.Status.SENT);
        return true;
    }

    /**
     * 메일 링크(App Link)로 돌아온 경우 처리.
     * 같은 기기에서 요청했다면 저장된 이메일로 바로 인증하고, 아니면 이메일 재입력 화면을 보여 준다.
     */
    private void handleIncomingLink(Intent intent) {
        if (intent == null) return;
        Uri data = intent.getData();
        if (data == null) return;
        String link = data.toString();
        if (!authRepository.isSignInLink(link)) {
            updateUiForState(EmailVerificationState.Status.INVALID_LINK);
            return;
        }

        String pendingEmail = authRepository.getPendingEmail();
        if (pendingEmail != null && !pendingEmail.isEmpty() && consentRecords.matches(pendingEmail)) {
            authState.setEmail(pendingEmail);
            // 발송 성공 후 저장된 pendingEmail과 기기의 동의 기록을 함께 확인한다.
            consentedEmail = pendingEmail;
            etEmail.setText(pendingEmail);
            onVerificationLinkOpened(pendingEmail, link);
        } else {
            otherDeviceLink = link;
            etEmail.setText(pendingEmail == null ? "" : pendingEmail);
            updateUiForState(EmailVerificationState.Status.DIFFERENT_DEVICE);
        }
    }

    private void initViews() {
        findViewById(R.id.btnBack).setOnClickListener(v -> handleBack());

        tvMainTitle = findViewById(R.id.tvMainTitle);
        tvSubTitle = findViewById(R.id.tvSubTitle);
        layoutEmailInputSection = findViewById(R.id.layoutEmailInputSection);
        etEmail = findViewById(R.id.etEmail);
        tvEmailHelper = findViewById(R.id.tvEmailHelper);

        layoutSentInfoSection = findViewById(R.id.layoutSentInfoSection);
        btnSimulateLinkClick = findViewById(R.id.btnSimulateLinkClick);

        tvSecondaryAction = findViewById(R.id.tvSecondaryAction);
        btnPrimaryAction = findViewById(R.id.btnPrimaryAction);
    }

    private void bindEvents() {
        getSupportFragmentManager().setFragmentResultListener(AuthConsentSheet.TAG, this, (key, result) -> {
            String email = result.getString("email");
            if (requestInFlight || viewModel.isVerifying() || email == null
                    || !email.equalsIgnoreCase(currentActionEmail())
                    || !authState.getStatus().name().equals(result.getString("status"))) return;
            if (!consentRecords.record(email)) {
                Toast.makeText(this, R.string.consent_save_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            consentedEmail = email;
            performPrimaryAction();
        });
        // 실시간 이메일 도메인 유효성 검증
        etEmail.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int count, int after) {
                if (consentedEmail != null && !consentedEmail.equalsIgnoreCase(s.toString().trim())) consentedEmail = null;
                validateInputEmail();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        // 메인 액션 버튼 클릭
        btnPrimaryAction.setOnClickListener(v -> {
            if (requestInFlight || viewModel.isVerifying()) return;
            performPrimaryAction();
        });

        // 보조 액션 버튼 클릭 (이메일 다시 입력하기 등)
        tvSecondaryAction.setOnClickListener(v -> {
            if (authState.getStatus() == EmailVerificationState.Status.DIFFERENT_DEVICE) {
                etEmail.setText("");
                otherDeviceLink = null;
            }
            updateUiForState(EmailVerificationState.Status.INPUT);
        });

        if (mockRepository == null) return;

        // 목업 시연용: 받은 메일의 링크를 이 기기에서 연 경우 (정상 인증)
        btnSimulateLinkClick.setOnClickListener(v ->
                onVerificationLinkOpened(authState.getEmail(), mockRepository.getIssuedLinkForDemo()));

        // 목업 시연용 예외: 실제로 저장소 검증을 거쳐 실패 사유에 맞는 화면으로 전환된다.
        findViewById(R.id.btnSimulateExpired).setOnClickListener(v -> {
            String link = mockRepository.getIssuedLinkForDemo();
            mockRepository.expirePendingLinkForDemo();
            onVerificationLinkOpened(authState.getEmail(), link);
        });
        findViewById(R.id.btnSimulateInvalid).setOnClickListener(v ->
                onVerificationLinkOpened(authState.getEmail(), DEMO_INVALID_LINK));
        findViewById(R.id.btnSimulateOtherDevice).setOnClickListener(v -> {
            // 다른 기기에는 요청 이메일이 저장되어 있지 않으므로 링크만 가진 채 이메일을 다시 입력받는다.
            otherDeviceLink = mockRepository.getIssuedLinkForDemo();
            etEmail.setText("");
            updateUiForState(EmailVerificationState.Status.DIFFERENT_DEVICE);
        });
    }

    private void validateInputEmail() {
        if (authState.getStatus() != EmailVerificationState.Status.INPUT &&
                authState.getStatus() != EmailVerificationState.Status.DIFFERENT_DEVICE) {
            return;
        }

        String input = etEmail.getText().toString().trim();
        boolean isValid = EmailVerificationState.isValidUniversityEmail(input);

        if (input.isEmpty()) {
            tvEmailHelper.setVisibility(View.GONE);
            setPrimaryButtonEnabled(false);
        } else if (!isValid) {
            if (input.contains("@")) {
                tvEmailHelper.setText(R.string.auth_error_invalid_domain);
                tvEmailHelper.setVisibility(View.VISIBLE);
            } else {
                tvEmailHelper.setVisibility(View.GONE);
            }
            setPrimaryButtonEnabled(false);
        } else {
            tvEmailHelper.setVisibility(View.GONE);
            setPrimaryButtonEnabled(true);
        }
    }

    private void setPrimaryButtonEnabled(boolean enabled) {
        enabled = enabled && !requestInFlight && !viewModel.isVerifying();
        btnPrimaryAction.setEnabled(enabled);
        if (enabled) {
            btnPrimaryAction.setBackgroundResource(R.drawable.bg_pill_primary);
            btnPrimaryAction.setTextColor(ContextCompat.getColor(this, R.color.bg_card));
        } else {
            btnPrimaryAction.setBackgroundResource(R.drawable.bg_btn_disabled);
            btnPrimaryAction.setTextColor(ContextCompat.getColor(this, R.color.form_text_disabled));
        }
    }

    private void sendEmailLink() {
        if (!requirePrivacyConsent()) return;
        String email = etEmail.getText().toString().trim();
        if (!EmailVerificationState.isValidUniversityEmail(email)) {
            showEmailHelper(getString(R.string.auth_error_invalid_domain));
            return;
        }
        // 같은 이메일로 방금 보냈다면 재발송 제한을 그대로 적용한다.
        if (email.equalsIgnoreCase(authState.getEmail()) && isResendCoolingDown()) return;

        requestInFlight = true;
        updateUiForState(authState.getStatus());
        authRepository.sendSignInLink(email, new AuthRepository.Callback<Void>() {
            @Override
            public void onSuccess(Void result) {
                requestInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                authState.setEmail(email);
                authState.setSentTimestamp(System.currentTimeMillis());
                updateUiForState(EmailVerificationState.Status.SENT);
            }

            @Override
            public void onError(String message) {
                requestInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(EmailAuthActivity.this, message, Toast.LENGTH_SHORT).show();
                updateUiForState(authState.getStatus());
            }
        });
    }

    private void resendEmailLink() {
        if (!requirePrivacyConsent()) return;
        String email = authState.getEmail();
        if (email.isEmpty()) {
            email = etEmail.getText().toString().trim();
        }
        if (isResendCoolingDown()) return;

        requestInFlight = true;
        updateUiForState(authState.getStatus());
        final String target = email;
        authRepository.resendSignInLink(target, new AuthRepository.Callback<Void>() {
            @Override
            public void onSuccess(Void result) {
                requestInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                authState.setEmail(target);
                authState.setSentTimestamp(System.currentTimeMillis());
                Toast.makeText(EmailAuthActivity.this, R.string.auth_resend_success, Toast.LENGTH_SHORT).show();
                updateUiForState(EmailVerificationState.Status.SENT);
            }

            @Override
            public void onError(String message) {
                requestInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(EmailAuthActivity.this, message, Toast.LENGTH_SHORT).show();
                updateUiForState(authState.getStatus());
            }
        });
    }

    /** 재발송 쿨다운 중이면 남은 시간을 안내하고 true. */
    private boolean isResendCoolingDown() {
        int seconds = authState.remainingResendCooldownSeconds(System.currentTimeMillis());
        if (seconds <= 0) return false;
        Toast.makeText(this, getString(R.string.auth_resend_cooldown, seconds), Toast.LENGTH_SHORT).show();
        return true;
    }

    private void completeDifferentDeviceAuth() {
        if (!requirePrivacyConsent()) return;
        String email = etEmail.getText().toString().trim();
        if (!EmailVerificationState.isValidUniversityEmail(email)) {
            showEmailHelper(getString(R.string.auth_error_invalid_domain));
            return;
        }

        onVerificationLinkOpened(email, otherDeviceLink);
    }

    /**
     * 사용자가 수신된 이메일 링크를 클릭하여 앱으로 복귀했을 때의 콜백 처리.
     * 저장소 검증을 통과해야만 첫 가입의 시간표 등록 또는 기존 계정의 메인 화면으로 이동한다.
     */
    private void onVerificationLinkOpened(String email, String link) {
        if (!requirePrivacyConsent()) return;
        // 다른 기기 인증도 실패 뒤 만료/잘못된 링크 화면에서 같은 이메일로 재발송할 수 있게 보존한다.
        authState.setEmail(email);
        // 검증과 프로필 조회는 ViewModel 이 들고 있어 도중에 화면이 회전해도 결과가 새 Activity 로 전달된다.
        viewModel.verify(authRepository, ProfileRepositories.get(this), email, link);
    }

    private boolean requirePrivacyConsent() {
        if (hasRequiredConsent()) return true;
        String email = currentActionEmail();
        if (!EmailVerificationState.isValidUniversityEmail(email)) return false;
        if (!getSupportFragmentManager().isStateSaved()
                && getSupportFragmentManager().findFragmentByTag(AuthConsentSheet.TAG) == null) {
            hideKeyboard();
            // 즉시 등록해야 다음 클릭에서도 같은 태그를 찾아 중복 시트를 막는다.
            AuthConsentSheet.create(email, authState.getStatus()).showNow(getSupportFragmentManager(), AuthConsentSheet.TAG);
        }
        return false;
    }

    private boolean hasRequiredConsent() {
        return consentedEmail != null && consentedEmail.equalsIgnoreCase(currentActionEmail());
    }

    private String currentActionEmail() {
        switch (authState.getStatus()) {
            case SENT: case EXPIRED: case INVALID_LINK: return authState.getEmail();
            default: return etEmail.getText().toString().trim();
        }
    }

    private void performPrimaryAction() {
        if (requestInFlight || viewModel.isVerifying()) return;
        switch (authState.getStatus()) {
            case INPUT: sendEmailLink(); break;
            case SENT: case EXPIRED: case INVALID_LINK: resendEmailLink(); break;
            case DIFFERENT_DEVICE: completeDifferentDeviceAuth(); break;
            default: break;
        }
    }

    /** ViewModel 이 전달한 검증 결과 처리. 회전 전에 끝난 결과도 새 Activity 가 한 번만 받는다. */
    private void onVerificationResult(EmailAuthViewModel.Result result) {
        if (result == null || !result.consume()) return;
        if (isFinishing() || isDestroyed()) return;
        if (result.isSuccess()) {
            authState.setStatus(EmailVerificationState.Status.VERIFIED);
            otherDeviceLink = null;
            Toast.makeText(this, "학생 인증이 완료되었습니다!", Toast.LENGTH_SHORT).show();
            navigateAfterVerification(result);
        } else if (result.failure != null) {
            handleVerificationFailure(result.failure, result.message);
        } else {
            Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show();
        }
    }

    private void handleVerificationFailure(AuthRepository.Failure failure, String message) {
        switch (failure) {
            case LINK_EXPIRED:
                updateUiForState(EmailVerificationState.Status.EXPIRED);
                break;
            case INVALID_LINK:
            case LINK_ALREADY_USED:
                updateUiForState(EmailVerificationState.Status.INVALID_LINK);
                break;
            case EMAIL_MISMATCH:
            case INVALID_EMAIL:
                if (authState.getStatus() == EmailVerificationState.Status.DIFFERENT_DEVICE) {
                    // 이메일 재입력 화면에 머무르며 입력값 오류를 안내한다.
                    showEmailHelper(message);
                } else {
                    // 저장된 이메일로 자동 인증하다 실패한 경우: 이메일을 직접 입력받는다.
                    if (otherDeviceLink == null) otherDeviceLink = getIntent() != null && getIntent().getData() != null
                            ? getIntent().getData().toString() : null;
                    etEmail.setText("");
                    updateUiForState(EmailVerificationState.Status.DIFFERENT_DEVICE);
                    showEmailHelper(message);
                }
                break;
            case ACCOUNT_DISABLED:
                // BT-030: 사용 중지된 계정은 다시 시도해도 막히므로 "만료"가 아니라 사유를 그대로 알리고 입력 화면으로 돌린다.
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                updateUiForState(EmailVerificationState.Status.INPUT);
                break;
            case NETWORK:
            case TOO_MANY_REQUESTS:
            case UNKNOWN:
                // 링크는 그대로 유효할 수 있으므로 현재 화면에 머무르고 다시 시도하게 한다.
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
                break;
            case LINK_NOT_SENT:
            default:
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
                updateUiForState(EmailVerificationState.Status.INPUT);
                break;
        }
    }

    private void showEmailHelper(String message) {
        tvEmailHelper.setText(message);
        tvEmailHelper.setVisibility(View.VISIBLE);
    }

    /**
     * BT-014: 프로필을 만든 계정은 메인으로, 아니면 가입 단계(시간표 → 프로필)로 보낸다.
     * 프로필 완료 여부는 ViewModel 이 이미 조회해 두었으므로 여기서는 비동기 작업 없이 바로 이동한다.
     */
    private void navigateAfterVerification(EmailAuthViewModel.Result result) {
        Intent intent;
        if (result.profileCompleted == null) {
            // 로그인은 끝났지만 프로필을 확인하지 못했다. 온보딩이 다시 확인하고, 실패하면 재시도 버튼을 보여 준다.
            if (result.message != null) Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show();
            intent = new Intent(this, OnboardingActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        } else if (result.profileCompleted) {
            intent = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        } else {
            intent = TimetableSelectModeActivity.forSignup(this, result.email);
        }
        startActivity(intent);
        finish();
    }

    /** 시연 버튼 영역은 Mock 모드의 발송 완료 화면에서만 보인다. */
    private int demoVisibility(boolean show) {
        return show && mockRepository != null ? View.VISIBLE : View.GONE;
    }

    private void updateUiForState(EmailVerificationState.Status status) {
        authState.setStatus(status);

        switch (status) {
            case INPUT:
                tvMainTitle.setText(R.string.auth_email_input_title);
                tvSubTitle.setText(R.string.auth_email_input_subtitle);
                layoutEmailInputSection.setVisibility(View.VISIBLE);
                layoutSentInfoSection.setVisibility(View.GONE);
                tvSecondaryAction.setVisibility(View.GONE);

                btnPrimaryAction.setText(R.string.auth_send_link_button);
                validateInputEmail();
                break;

            case SENT:
                tvMainTitle.setText(R.string.auth_check_email_title);
                tvSubTitle.setText(R.string.auth_check_email_subtitle);
                layoutEmailInputSection.setVisibility(View.GONE);
                layoutSentInfoSection.setVisibility(demoVisibility(true));

                tvSecondaryAction.setVisibility(View.VISIBLE);
                tvSecondaryAction.setText(R.string.auth_reenter_email);

                btnPrimaryAction.setText(R.string.auth_resend_link_button);
                btnPrimaryAction.setEnabled(true);
                btnPrimaryAction.setBackgroundResource(R.drawable.bg_pill_outline);
                btnPrimaryAction.setTextColor(ContextCompat.getColor(this, R.color.action_primary));
                break;

            case EXPIRED:
                tvMainTitle.setText(R.string.auth_expired_title);
                tvSubTitle.setText(R.string.auth_expired_subtitle);
                layoutEmailInputSection.setVisibility(View.GONE);
                layoutSentInfoSection.setVisibility(View.GONE);

                tvSecondaryAction.setVisibility(View.VISIBLE);
                tvSecondaryAction.setText(R.string.auth_reenter_email);

                btnPrimaryAction.setText(R.string.auth_resend_link_button);
                btnPrimaryAction.setEnabled(true);
                btnPrimaryAction.setBackgroundResource(R.drawable.bg_pill_outline);
                btnPrimaryAction.setTextColor(ContextCompat.getColor(this, R.color.action_primary));
                break;

            case INVALID_LINK:
                tvMainTitle.setText(R.string.auth_invalid_link_title);
                tvSubTitle.setText(R.string.auth_invalid_link_subtitle);
                layoutEmailInputSection.setVisibility(View.GONE);
                layoutSentInfoSection.setVisibility(View.GONE);

                tvSecondaryAction.setVisibility(View.VISIBLE);
                tvSecondaryAction.setText(R.string.auth_reenter_email);

                btnPrimaryAction.setText(R.string.auth_resend_link_button);
                btnPrimaryAction.setEnabled(true);
                btnPrimaryAction.setBackgroundResource(R.drawable.bg_pill_outline);
                btnPrimaryAction.setTextColor(ContextCompat.getColor(this, R.color.action_primary));
                break;

            case DIFFERENT_DEVICE:
                tvMainTitle.setText(R.string.auth_different_device_title);
                tvSubTitle.setText(R.string.auth_different_device_subtitle);
                layoutEmailInputSection.setVisibility(View.VISIBLE);
                layoutSentInfoSection.setVisibility(View.GONE);

                tvSecondaryAction.setVisibility(View.VISIBLE);
                tvSecondaryAction.setText(R.string.auth_other_email_link);

                btnPrimaryAction.setText(R.string.auth_complete_button);
                validateInputEmail();
                break;

            default:
                break;
        }

        boolean busy = requestInFlight || viewModel.isVerifying();
        if (busy) setPrimaryButtonEnabled(false);

        // 입력창이 없는 화면(발송 완료·만료·잘못된 링크)에서는 키보드를 내려 코드 입력 화면으로 오해하지 않게 한다.
        if (layoutEmailInputSection.getVisibility() != View.VISIBLE) hideKeyboard();
    }

    private void hideKeyboard() {
        etEmail.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(etEmail.getWindowToken(), 0);
    }

    private void handleBack() {
        if (authState.getStatus() != EmailVerificationState.Status.INPUT) {
            updateUiForState(EmailVerificationState.Status.INPUT);
        } else {
            finish();
        }
    }
}
