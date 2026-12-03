package com.team4.bintime.auth;

import android.content.Context;
import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** 기기 전용 동의 내역. 이메일 원문·인증 링크를 추가 저장하지 않으며 서버로 보내지 않는다. */
final class ConsentRecordStore {
    static final String VERSION = "signup-2026-12-03";
    private final SharedPreferences preferences;
    ConsentRecordStore(Context context) {
        preferences = context.getSharedPreferences(AuthRepositories.isFirebaseEnabled(context)
                ? "signupConsent" : "signupConsentMock", Context.MODE_PRIVATE);
    }
    boolean record(String email) {
        return preferences.edit().putString("emailHash", hash(email))
                .putString("termsVersion", VERSION).putString("privacyVersion", VERSION)
                .putBoolean("adultStudent", true).putLong("acceptedAt", System.currentTimeMillis()).commit();
    }
    boolean matches(String email) {
        return email != null && hash(email).equals(preferences.getString("emailHash", null))
                && VERSION.equals(preferences.getString("termsVersion", null))
                && VERSION.equals(preferences.getString("privacyVersion", null))
                && preferences.getBoolean("adultStudent", false) && preferences.getLong("acceptedAt", 0) > 0;
    }
    private static String hash(String email) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(email.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte value : bytes) result.append(String.format(Locale.ROOT, "%02x", value & 255));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
