package com.team4.bintime.profile;

import android.app.Dialog;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.team4.bintime.R;

/**
 * 마이 페이지 「이용약관 및 개인정보 처리방침」: 두 문서 중 하나를 골라 브라우저로 연다.
 * DialogFragment 라 화면을 돌려도 다시 만들어진다.
 */
public class LegalPagesDialog extends DialogFragment {

    public static final String TAG = "legalPages";

    /**
     * 이미 떠 있으면 다시 띄우지 않는다(연타 방지). show() 는 비동기로 붙어 빠른 두 번 탭에 두 개가 뜰 수 있어
     * showNow() 로 바로 붙인다. 상태 저장 뒤(화면이 멈춘 뒤)에는 띄우지 않는다.
     */
    public static void show(@NonNull FragmentManager manager) {
        if (manager.isStateSaved() || manager.findFragmentByTag(TAG) != null) return;
        new LegalPagesDialog().showNow(manager, TAG);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        LegalPages.Page[] pages = LegalPages.Page.values();
        CharSequence[] labels = new CharSequence[pages.length];
        for (int i = 0; i < pages.length; i++) labels[i] = getString(pages[i].label);
        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.my_menu_terms)
                .setItems(labels, (dialog, which) -> LegalPages.open(requireContext(), pages[which]))
                .setNegativeButton(R.string.legal_close, null)
                .create();
    }
}
