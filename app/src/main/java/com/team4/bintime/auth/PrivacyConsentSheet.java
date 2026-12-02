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
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.team4.bintime.R;
import com.team4.bintime.common.ChipViews;

/** 인증 단계 고지 UI. 열기/닫기는 동의 상태를 바꾸지 않는다. 최종 문구는 방침 담당자가 확정한다. */
public final class PrivacyConsentSheet extends BottomSheetDialogFragment {
    public static final String TAG = "privacyConsentDetails";
    public static PrivacyConsentSheet forTerms() {
        PrivacyConsentSheet sheet = new PrivacyConsentSheet();
        Bundle args = new Bundle();
        args.putBoolean("terms", true);
        sheet.setArguments(args);
        return sheet;
    }

    @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
            @Nullable ViewGroup container, @Nullable Bundle state) {
        // 기존 약속 선택 시트의 배경·핸들·타이포·스크롤·닫기 버튼을 재사용한다.
        View view = inflater.inflate(R.layout.sheet_match_selection, container, false);
        boolean terms = getArguments() != null && getArguments().getBoolean("terms");
        ((TextView) view.findViewById(R.id.matchSelectionTitle)).setText(terms ? R.string.consent_terms_title : R.string.consent_title);
        ((TextView) view.findViewById(R.id.matchSelectionHint)).setText(R.string.consent_mock_intro);
        LinearLayout rows = view.findViewById(R.id.matchSelectionRows);
        int[][] sections = terms ? new int[][] {{R.string.consent_terms_section, R.string.consent_terms_body}}
                : new int[][] {{R.string.consent_items_title, R.string.consent_items},
                {R.string.consent_purpose_title, R.string.consent_purpose},
                {R.string.consent_retention_title, R.string.consent_retention},
                {R.string.consent_refusal_title, R.string.consent_refusal},
                {R.string.consent_processor_title, R.string.consent_processor}};
        for (int[] section : sections) {
            TextView title = new TextView(requireContext());
            title.setTextAppearance(R.style.TextAppearance_BinTime_H3);
            title.setText(section[0]);
            rows.addView(title);
            TextView body = new TextView(requireContext());
            body.setTextAppearance(R.style.TextAppearance_BinTime_BodyM);
            body.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary));
            body.setText(section[1]);
            body.setPadding(0, ChipViews.dp(requireContext(), 8), 0, ChipViews.dp(requireContext(), 24));
            rows.addView(body);
        }
        view.findViewById(R.id.matchSelectionClose).setOnClickListener(v -> dismiss());
        int height = (int) (getResources().getDisplayMetrics().heightPixels * 0.8f);
        view.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        LinearLayout.LayoutParams scroll = (LinearLayout.LayoutParams) view.findViewById(R.id.matchSelectionScroll).getLayoutParams();
        scroll.height = 0;
        scroll.weight = 1;
        return view;
    }

    @Override public void onStart() {
        super.onStart();
        BottomSheetDialog dialog = (BottomSheetDialog) requireDialog();
        View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheet != null) sheet.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
    }
}
