package com.team4.bintime.profile;

/**
 * 프로필 저장 전 필수 입력값 검증 (BT-004 / Issue #4).
 * 기존 저장소 검증과 신규·수정 화면의 필수 입력 검증을 제공한다.
 */
public final class ProfileValidator {

    public static final int NICKNAME_MAX_LENGTH = 10;
    public static final int BIO_MAX_LENGTH = 150;
    /** 관심 태그 최대 개수. firestore.rules validTags·matchSettings.preferredTags 상한과 같다(#169). */
    public static final int MAX_INTEREST_TAGS = 20;

    public enum Error {
        NICKNAME_REQUIRED("닉네임을 입력해 주세요"),
        NICKNAME_TOO_LONG("닉네임은 " + NICKNAME_MAX_LENGTH + "자 이하로 입력해 주세요"),
        DEPARTMENT_REQUIRED("학과를 선택해 주세요"),
        BIO_REQUIRED("자기소개를 입력해 주세요"),
        TAGS_REQUIRED("관심 태그를 1개 이상 선택해 주세요"),
        TAGS_TOO_MANY("관심 태그는 " + MAX_INTEREST_TAGS + "개까지 선택할 수 있어요"),
        BIO_TOO_LONG("자기소개는 " + BIO_MAX_LENGTH + "자 이하로 입력해 주세요");

        private final String message;

        Error(String message) {
            this.message = message;
        }

        public String getMessage() {
            return message;
        }
    }

    private ProfileValidator() {}

    /** 닉네임 검증. 통과하면 null. */
    public static Error validateNickname(String nickname) {
        String value = nickname != null ? nickname.trim() : "";
        if (value.isEmpty()) return Error.NICKNAME_REQUIRED;
        if (value.length() > NICKNAME_MAX_LENGTH) return Error.NICKNAME_TOO_LONG;
        return null;
    }

    /** 학과 검증. 통과하면 null. */
    public static Error validateDepartment(String department) {
        String value = department != null ? department.trim() : "";
        return value.isEmpty() ? Error.DEPARTMENT_REQUIRED : null;
    }

    /** 자기소개 검증 (선택 입력, 길이만 제한). 통과하면 null. */
    public static Error validateBio(String bio) {
        if (bio != null && bio.trim().length() > BIO_MAX_LENGTH) return Error.BIO_TOO_LONG;
        return null;
    }

    /** 신규·수정 화면에서는 자기소개를 반드시 입력한다. 기존 저장 문서에는 빈 값이 있을 수 있다. */
    public static Error validateRequiredBio(String bio) {
        if (bio == null || bio.trim().isEmpty()) return Error.BIO_REQUIRED;
        return validateBio(bio);
    }

    /** 신규·수정 화면에서 관심 태그는 기본·AI 태그를 합쳐 최소 한 개다. */
    public static Error validateRequiredTags(java.util.List<String> tags) {
        return InterestTags.plain(tags).isEmpty() ? Error.TAGS_REQUIRED : validateTagCount(tags);
    }

    /** 관심 태그는 0~20개. 넘으면 저장하지 않고 안내한다(조용히 자르지 않음, #169 리뷰 D). */
    public static Error validateTagCount(java.util.Collection<String> tags) {
        return InterestTags.plain(tags).size() > MAX_INTEREST_TAGS ? Error.TAGS_TOO_MANY : null;
    }

    /** 프로필 전체 검증. 첫 번째 오류를 반환하고, 모두 통과하면 null. */
    public static Error validate(UserProfile profile) {
        if (profile == null) return Error.NICKNAME_REQUIRED;
        Error error = validateNickname(profile.getNickname());
        if (error != null) return error;
        error = validateDepartment(profile.getDepartment());
        if (error != null) return error;
        error = validateBio(profile.getBio());
        if (error != null) return error;
        return validateTagCount(profile.getInterestTags());
    }
}
