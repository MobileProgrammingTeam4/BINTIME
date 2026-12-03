package com.team4.bintime.profile;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.team4.bintime.R;

/**
 * 개인정보처리방침·이용약관 공개 페이지(#186, Firebase Hosting)를 기본 브라우저로 연다.
 * 원스토어 심사는 앱 안에서 방침을 볼 수 있는지 확인한다. 페이지 내용은 docs/PRIVACY-POLICY-DRAFT.md·
 * docs/TERMS-OF-SERVICE.md 에서 만든 hosting/privacy·hosting/terms 이고, 앱에는 주소만 둔다.
 * 주소는 운영 Hosting 기본 도메인으로 고정한다(Mock·에뮬레이터 빌드에서도 같은 공개 페이지를 연다).
 */
public final class LegalPages {

    public static final String BASE_URL = "https://bintime-mobile.web.app";

    public enum Page {
        PRIVACY("/privacy", R.string.legal_privacy),
        TERMS("/terms", R.string.legal_terms);

        public final String path;
        public final int label;

        Page(String path, int label) {
            this.path = path;
            this.label = label;
        }

        public String url() {
            return BASE_URL + path;
        }
    }

    private LegalPages() {
    }

    /** 브라우저로 연다. 열 수 있는 앱이 없으면 안내만 띄운다(앱이 죽지 않게). */
    public static void open(@NonNull Context context, @NonNull Page page) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(page.url()))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(context, R.string.legal_open_failed, Toast.LENGTH_SHORT).show();
        }
    }
}
