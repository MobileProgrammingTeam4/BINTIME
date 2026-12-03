package com.team4.bintime.auth;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.team4.bintime.R;

/** 이메일 발송 전에만 확인하는 UI. 실제 정책 버전·서버 증빙 연결은 후속 담당 범위다. */
public final class AuthConsentSheet extends BottomSheetDialogFragment {
    public static final String TAG = "authRequiredConsent";
    private MaterialCheckBox age, terms, privacy, all;
    private TextView confirm;
    private boolean syncing, submitted;

    public static AuthConsentSheet create(String email, EmailVerificationState.Status status) {
        AuthConsentSheet sheet = new AuthConsentSheet();
        Bundle args = new Bundle();
        args.putString("email", email);
        args.putString("status", status.name());
        sheet.setArguments(args);
        return sheet;
    }

    @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
            @Nullable ViewGroup container, @Nullable Bundle state) {
        View view = inflater.inflate(R.layout.sheet_match_selection, container, false);
        ((TextView) view.findViewById(R.id.matchSelectionTitle)).setText(R.string.consent_section_title);
        ((TextView) view.findViewById(R.id.matchSelectionHint)).setText(R.string.consent_section_hint);
        LinearLayout rows = view.findViewById(R.id.matchSelectionRows);
        View items = inflater.inflate(R.layout.view_auth_consent_items, rows, false);
        rows.addView(items);
        // 공통 시트의 배경·핸들을 재사용하고, 동의 시트는 드래그/뒤로로 닫는다.
        LinearLayout root = (LinearLayout) view;
        View action = inflater.inflate(R.layout.view_auth_consent_action, root, false);
        root.addView(action, root.indexOfChild(view.findViewById(R.id.matchSelectionClose)));
        view.findViewById(R.id.matchSelectionClose).setVisibility(View.GONE);
        confirm = action.findViewById(R.id.consentConfirm);
        if (EmailVerificationState.Status.DIFFERENT_DEVICE.name().equals(requireArguments().getString("status"))) {
            confirm.setText(R.string.consent_verify);
        }
        age = items.findViewById(R.id.consentAge);
        terms = items.findViewById(R.id.consentTerms);
        privacy = items.findViewById(R.id.privacyConsent);
        all = items.findViewById(R.id.consentAll);
        if (state != null) {
            age.setChecked(state.getBoolean("age"));
            terms.setChecked(state.getBoolean("terms"));
            privacy.setChecked(state.getBoolean("privacy"));
        }
        age.setOnCheckedChangeListener((button, checked) -> refresh());
        terms.setOnCheckedChangeListener((button, checked) -> refresh());
        privacy.setOnCheckedChangeListener((button, checked) -> refresh());
        all.addOnCheckedStateChangedListener((button, checked) -> {
            if (syncing) return;
            syncing = true;
            boolean selected = checked == MaterialCheckBox.STATE_CHECKED;
            age.setChecked(selected); terms.setChecked(selected); privacy.setChecked(selected);
            syncing = false;
            refresh();
        });
        items.findViewById(R.id.consentTermsDetails).setOnClickListener(v -> details(true));
        items.findViewById(R.id.privacyConsentDetails).setOnClickListener(v -> details(false));
        TextView noticeToggle = items.findViewById(R.id.consentNoticeToggle);
        View notice = items.findViewById(R.id.consentNotice);
        noticeToggle.setOnClickListener(v -> {
            boolean expanded = notice.getVisibility() != View.VISIBLE;
            notice.setVisibility(expanded ? View.VISIBLE : View.GONE);
            noticeToggle.setText(expanded ? R.string.consent_notice_hide : R.string.consent_notice_toggle);
        });
        confirm.setOnClickListener(v -> {
            if (submitted || !accepted()) return;
            submitted = true;
            confirm.setEnabled(false);
            getParentFragmentManager().setFragmentResult(TAG, new Bundle(requireArguments()));
            dismiss();
        });
        view.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scroll = (LinearLayout.LayoutParams) view.findViewById(R.id.matchSelectionScroll).getLayoutParams();
        scroll.height = ViewGroup.LayoutParams.WRAP_CONTENT; scroll.weight = 1;
        scroll.topMargin = com.team4.bintime.common.ChipViews.dp(requireContext(), 12);
        ((android.widget.ScrollView) view.findViewById(R.id.matchSelectionScroll)).setFillViewport(false);
        LinearLayout.LayoutParams title = (LinearLayout.LayoutParams) view.findViewById(R.id.matchSelectionTitle).getLayoutParams();
        title.topMargin = com.team4.bintime.common.ChipViews.dp(requireContext(), 16);
        refresh();
        return view;
    }

    private void details(boolean terms) {
        com.team4.bintime.profile.LegalPages.open(requireContext(), terms
                ? com.team4.bintime.profile.LegalPages.Page.TERMS : com.team4.bintime.profile.LegalPages.Page.PRIVACY);
    }

    private boolean accepted() { return age.isChecked() && terms.isChecked() && privacy.isChecked(); }

    private void refresh() {
        if (!syncing) {
            syncing = true;
            all.setCheckedState(accepted() ? MaterialCheckBox.STATE_CHECKED
                    : age.isChecked() || terms.isChecked() || privacy.isChecked()
                    ? MaterialCheckBox.STATE_INDETERMINATE : MaterialCheckBox.STATE_UNCHECKED);
            syncing = false;
        }
        boolean enabled = accepted() && !submitted;
        confirm.setEnabled(enabled);
        confirm.setBackgroundResource(enabled ? R.drawable.bg_pill_primary : R.drawable.bg_btn_disabled);
        confirm.setTextColor(ContextCompat.getColor(requireContext(), enabled ? R.color.bg_card : R.color.form_text_disabled));
    }

    @Override public void onViewStateRestored(@Nullable Bundle state) {
        super.onViewStateRestored(state);
        refresh();
    }

    @Override public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("age", age.isChecked());
        state.putBoolean("terms", terms.isChecked());
        state.putBoolean("privacy", privacy.isChecked());
    }

    @Override public void onStart() {
        super.onStart();
        BottomSheetDialog dialog = (BottomSheetDialog) requireDialog();
        View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheet != null) sheet.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        dialog.getBehavior().setMaxHeight((int) (getResources().getDisplayMetrics().heightPixels * 0.85f));
        dialog.getBehavior().setHideable(true);
        dialog.getBehavior().setDraggable(true);
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
    }
}
