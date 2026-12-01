package com.team4.bintime.common;

import android.view.View;
import android.widget.TextView;

/**
 * 선택 입력(자기소개·관심 태그)이 비어 있으면 그 줄을 숨긴다(BT-055 · #164 팀 합의).
 * 기존에 소개·태그 없이 가입한 계정도 카드·상세·요청 팝업에 빈 공간이 생기지 않는다.
 */
public final class OptionalViews {

    private OptionalViews() {}

    /** 공백뿐인 글은 비어 있는 것으로 본다. */
    public static boolean isBlank(CharSequence text) {
        return text == null || text.toString().trim().isEmpty();
    }

    /** 글이 있으면 보여 주고, 없으면 줄을 숨긴다. */
    public static void text(TextView view, CharSequence text) {
        boolean blank = isBlank(text);
        view.setText(blank ? "" : text);
        view.setVisibility(blank ? View.GONE : View.VISIBLE);
    }

    /** 칩이 하나도 없으면 칩 줄(과 함께 숨길 제목·스크롤 틀)을 숨긴다. */
    public static void showIfAny(boolean any, View... views) {
        for (View view : views) if (view != null) view.setVisibility(any ? View.VISIBLE : View.GONE);
    }
}
