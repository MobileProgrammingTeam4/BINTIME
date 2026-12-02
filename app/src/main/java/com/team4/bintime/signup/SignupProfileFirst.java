package com.team4.bintime.signup;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 가입 중 프로필 먼저 입력(docs/timetable-improvement.md 「가입 중 프로필 먼저 입력」).
 * <p>
 * 가입 때 시간표 분석을 기다리는 동안 프로필 입력을 먼저 받아 메모리에만 두고, 시간표 저장이 끝난 뒤 저장한다.
 * 프로필을 시간표보다 먼저 저장하지 않는다(프로필만 있고 시간표가 없는 계정을 만들지 않는다).
 * 보관한 프로필이 없으면 기존 흐름(시간표 저장 뒤 프로필 화면)이 그대로 동작한다.
 * <p>
 * 보관소는 앱 프로세스 메모리에만 있다. 디스크·로그에 쓰지 않는다. 프로세스가 끝나면 사라지고 기존 흐름으로 돌아간다.
 * Android 에 의존하지 않아 JVM 단위 테스트로 검증한다. 메인 스레드에서만 쓰지만 동기화해 둔다.
 */
public final class SignupProfileFirst {

    /** false 면 새 동작을 모두 끄고 기존 흐름만 남는다(발표 전 한 줄로 끌 수 있게). */
    public static final boolean ENABLED = true;

    private static final Store SHARED = new Store();

    private SignupProfileFirst() {
    }

    /** 앱 전체에서 쓰는 보관소. */
    public static Store store() {
        return SHARED;
    }

    /**
     * 가입 중 입력한 프로필 값. 사진은 제출할 때 압축한 JPEG 바이트(없으면 null)로 둔다. Uri 는 그 화면이 닫히면
     * 읽기 권한이 사라질 수 있어 보관하지 않는다. 불변(바이트는 넣고 꺼낼 때 복사한다).
     */
    public static final class Draft {
        public final String email;
        public final String nickname;
        public final String department;
        public final String grade;
        public final String gender;
        public final String bio;
        public final List<String> tags;
        private final byte[] photoJpeg;

        public Draft(String email, String nickname, String department, String grade, String gender, String bio,
                     List<String> tags, byte[] photoJpeg) {
            this.email = email;
            this.nickname = nickname;
            this.department = department;
            this.grade = grade;
            this.gender = gender;
            this.bio = bio;
            this.tags = Collections.unmodifiableList(new ArrayList<>(tags == null ? Collections.emptyList() : tags));
            this.photoJpeg = photoJpeg == null || photoJpeg.length == 0 ? null : photoJpeg.clone();
        }

        /** 같은 입력값에 사진만 바꾼 값. */
        public Draft withPhoto(byte[] jpeg) {
            return new Draft(email, nickname, department, grade, gender, bio, tags, jpeg);
        }

        public boolean hasPhoto() {
            return photoJpeg != null;
        }

        /** 압축한 사진(복사본). 없으면 null. */
        public byte[] photoJpeg() {
            return photoJpeg == null ? null : photoJpeg.clone();
        }

        /** 개인정보가 로그에 남지 않도록 값(사진 바이트 포함)은 보이지 않는다. */
        @Override
        public String toString() {
            return "Draft{tags=" + tags.size() + ", photo=" + hasPhoto() + "}";
        }
    }

    /** 가입 중 프로필 임시 보관소. 하나만 보관한다(마지막에 넣은 값). */
    public static final class Store {
        private Draft draft;

        /** 보관한다. 이메일이 비어 있으면 보관하지 않는다(어느 가입인지 알 수 없다). */
        public synchronized boolean put(Draft value) {
            if (value == null || normalize(value.email) == null) return false;
            draft = value;
            return true;
        }

        /** 이 이메일의 프로필. 이메일이 다르거나 없으면 null(다른 가입 시도의 입력을 섞지 않는다). */
        public synchronized Draft get(String email) {
            String key = normalize(email);
            if (key == null || draft == null || !key.equals(normalize(draft.email))) return null;
            return draft;
        }

        public synchronized boolean has(String email) {
            return get(email) != null;
        }

        public synchronized void clear() {
            draft = null;
        }
    }

    static String normalize(String email) {
        if (email == null) return null;
        String trimmed = email.trim();
        return trimmed.isEmpty() ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    /** 가입 중인지: 가입 이메일이 있어야 한다(기존 TimetableSelectModeActivity 판정과 같음). */
    public static boolean isSignup(String signupEmail) {
        return normalize(signupEmail) != null;
    }

    /** 분석 시작 판정 결과 중 "실제로 분석을 시작했다"에 해당하는 것. */
    public enum AnalyzeStart {
        /** 시작하지 않았다(무시됨) */
        NONE,
        /** 업로드·인식을 시작했다 */
        STARTED,
        /** 이미 올린 이미지로 인식만 다시 시작했다 */
        RECOGNIZING,
        /** 저장된 결과로 검수를 연다(분석 대기 없음) */
        OPEN_REVIEW
    }

    /**
     * 분석이 시작된 직후 프로필 입력 화면(미리 입력)을 열지.
     * 켜져 있고, 가입 중이고, 이번 화면에서 아직 연 적이 없고, 이 이메일의 프로필을 아직 받지 않았고,
     * 실제로 분석(업로드·인식)이 시작됐을 때만 연다.
     */
    public static boolean shouldOpenDeferredProfile(boolean enabled, String signupEmail, boolean alreadyOpened,
                                                    Store store, AnalyzeStart start) {
        if (!enabled || !isSignup(signupEmail) || alreadyOpened) return false;
        if (start != AnalyzeStart.STARTED && start != AnalyzeStart.RECOGNIZING) return false;
        return store == null || !store.has(signupEmail);
    }

    /** 시간표 저장이 끝난 뒤 할 일. */
    public enum AfterTimetable {
        /** 가입이 아니다: 결과만 돌려준다(마이 페이지에서 새로 등록) */
        FINISH,
        /** 보관한 프로필이 없다: 지금처럼 프로필 화면(MODE_CREATE)을 연다 */
        OPEN_PROFILE,
        /** 보관한 프로필을 저장한다 */
        SAVE_DRAFT
    }

    /** 가입 판정은 기존 콜백과 똑같이 "가입 이메일 extra 가 null 이 아님"이다. */
    public static AfterTimetable afterTimetableSaved(boolean enabled, String signupEmail, Store store) {
        if (signupEmail == null) return AfterTimetable.FINISH;
        if (enabled && store != null && store.has(signupEmail)) return AfterTimetable.SAVE_DRAFT;
        return AfterTimetable.OPEN_PROFILE;
    }
}
