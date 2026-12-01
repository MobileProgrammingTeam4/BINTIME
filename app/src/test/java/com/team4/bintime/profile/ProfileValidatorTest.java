package com.team4.bintime.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class ProfileValidatorTest {

    @Test
    public void nickname_requiredAndLengthLimited() {
        assertEquals(ProfileValidator.Error.NICKNAME_REQUIRED, ProfileValidator.validateNickname(null));
        assertEquals(ProfileValidator.Error.NICKNAME_REQUIRED, ProfileValidator.validateNickname(""));
        assertEquals(ProfileValidator.Error.NICKNAME_REQUIRED, ProfileValidator.validateNickname("   "));
        assertNull(ProfileValidator.validateNickname("김"));
        assertNull(ProfileValidator.validateNickname("가나다라마바사아자")); // 9자
        assertNull(ProfileValidator.validateNickname("가나다라마바사아자차")); // 10자
        assertEquals(ProfileValidator.Error.NICKNAME_TOO_LONG,
                ProfileValidator.validateNickname("가나다라마바사아자차카")); // 11자
    }

    @Test
    public void department_required() {
        assertEquals(ProfileValidator.Error.DEPARTMENT_REQUIRED, ProfileValidator.validateDepartment(null));
        assertEquals(ProfileValidator.Error.DEPARTMENT_REQUIRED, ProfileValidator.validateDepartment(""));
        assertEquals(ProfileValidator.Error.DEPARTMENT_REQUIRED, ProfileValidator.validateDepartment(" \t "));
        assertNull(ProfileValidator.validateDepartment("컴퓨터공학과"));
    }

    @Test
    public void bio_optionalButLengthLimited() {
        assertNull(ProfileValidator.validateBio(null));
        assertNull(ProfileValidator.validateBio(""));
        assertNull(ProfileValidator.validateBio(repeat(ProfileValidator.BIO_MAX_LENGTH)));
        assertEquals(ProfileValidator.Error.BIO_TOO_LONG,
                ProfileValidator.validateBio(repeat(ProfileValidator.BIO_MAX_LENGTH + 1)));
    }

    @Test
    public void validate_returnsFirstErrorInFieldOrder() {
        UserProfile profile = UserProfile.empty();
        assertEquals(ProfileValidator.Error.NICKNAME_REQUIRED, ProfileValidator.validate(profile));

        profile.setNickname("지민");
        assertEquals(ProfileValidator.Error.DEPARTMENT_REQUIRED, ProfileValidator.validate(profile));

        profile.setDepartment("컴퓨터공학과");
        assertNull(ProfileValidator.validate(profile));

        assertEquals(ProfileValidator.Error.NICKNAME_REQUIRED, ProfileValidator.validate(null));
    }

    @Test public void createAndEditRequireNonBlankBioWithinLimit() {
        assertEquals(ProfileValidator.Error.BIO_REQUIRED, ProfileValidator.validateRequiredBio(null));
        assertEquals(ProfileValidator.Error.BIO_REQUIRED, ProfileValidator.validateRequiredBio(" \n\t "));
        assertNull(ProfileValidator.validateRequiredBio("같이 공부해요"));
        assertNull(ProfileValidator.validateRequiredBio(repeat(150)));
        assertEquals(ProfileValidator.Error.BIO_TOO_LONG, ProfileValidator.validateRequiredBio(repeat(151)));
    }

    @Test public void createAndEditRequireAtLeastOneActualInterestTag() {
        assertEquals(ProfileValidator.Error.TAGS_REQUIRED, ProfileValidator.validateRequiredTags(null));
        assertEquals(ProfileValidator.Error.TAGS_REQUIRED, ProfileValidator.validateRequiredTags(java.util.Collections.emptyList()));
        assertEquals(ProfileValidator.Error.TAGS_REQUIRED, ProfileValidator.validateRequiredTags(java.util.Arrays.asList(null, " ", "", "#")));
        assertNull(ProfileValidator.validateRequiredTags(java.util.Collections.singletonList("스터디")));
        assertNull(ProfileValidator.validateRequiredTags(java.util.Arrays.asList("스터디", "카페")));
    }

    /** #169: 관심 태그는 20개까지(Rules validTags 와 같음). 넘으면 자르지 않고 오류. */
    @Test public void interestTagsAreLimitedToTwenty() {
        java.util.List<String> twenty = tags(20), twentyOne = tags(21);
        assertNull(ProfileValidator.validateTagCount(twenty));
        assertNull(ProfileValidator.validateTagCount(java.util.Collections.emptyList()));
        assertEquals(ProfileValidator.Error.TAGS_TOO_MANY, ProfileValidator.validateTagCount(twentyOne));
        assertNull(ProfileValidator.validateRequiredTags(twenty));
        assertEquals(ProfileValidator.Error.TAGS_TOO_MANY, ProfileValidator.validateRequiredTags(twentyOne));
        // 같은 태그(# 유무·공백)는 하나로 센다.
        java.util.List<String> duplicated = new java.util.ArrayList<>(twenty); duplicated.add("#" + twenty.get(0));
        assertNull(ProfileValidator.validateTagCount(duplicated));
        UserProfile profile = UserProfile.createDefault(); profile.setNickname("태그"); profile.setInterestTags(twentyOne);
        assertEquals(ProfileValidator.Error.TAGS_TOO_MANY, ProfileValidator.validate(profile));
    }

    private static java.util.List<String> tags(int count) {
        java.util.List<String> result = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) result.add("태그" + i);
        return result;
    }

    private static String repeat(int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) sb.append('가');
        return sb.toString();
    }
}
