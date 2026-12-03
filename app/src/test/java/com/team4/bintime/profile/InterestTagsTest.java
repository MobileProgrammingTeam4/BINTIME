package com.team4.bintime.profile;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class InterestTagsTest {
    @Test public void normalizesProfileAndFilterTagsWithoutDuplicatingHashesOrBlanks() {
        assertEquals(Arrays.asList("카페", "AI태그"), InterestTags.plain(Arrays.asList(null, " ", "#카페", "카페", " ##AI태그 ", "#")));
        assertEquals(Arrays.asList("#카페", "#AI태그"), InterestTags.chips(Arrays.asList("카페", "#카페", "AI태그")));
    }
    @Test public void updatePatchContainsOnlyTagsAndCopiesTheInput() {
        java.util.ArrayList<String> input = new java.util.ArrayList<>(Arrays.asList("#카페", "스터디"));
        java.util.Map<String, Object> update = ProfileDocuments.interestTagUpdate(input); input.clear();
        assertEquals(Collections.singleton(ProfileDocuments.F_INTEREST_TAGS), update.keySet());
        assertEquals(Arrays.asList("카페", "스터디"), update.get(ProfileDocuments.F_INTEREST_TAGS));
    }
    @Test public void tagOnlySaveUpdatesBothProfilesPreservesOtherFieldsAllowsEmptyAndRejectsOtherOwner() {
        MockProfileRepository repository = new MockProfileRepository();
        UserProfile p = UserProfile.createDefault(); p.setUid("owner"); p.setEmail("private@kookmin.ac.kr");
        p.setNickname("원래 닉네임"); p.setBio("원래 자기소개"); repository.saveProfile(p, null);
        repository.updateInterestTags("owner", Arrays.asList("#카페", "추가태그"), success());
        repository.getProfile("owner", new ProfileRepository.Callback<UserProfile>() {
            @Override public void onSuccess(UserProfile actual) {
                assertEquals("원래 닉네임", actual.getNickname()); assertEquals("원래 자기소개", actual.getBio());
                assertEquals("private@kookmin.ac.kr", actual.getEmail()); assertEquals(Arrays.asList("카페", "추가태그"), actual.getInterestTags());
            }
            @Override public void onError(String message) { fail(message); }
        });
        repository.getPublicProfile("owner", new ProfileRepository.Callback<UserProfile>() {
            @Override public void onSuccess(UserProfile actual) { assertNull(actual.getEmail()); assertEquals(Arrays.asList("카페", "추가태그"), actual.getInterestTags()); }
            @Override public void onError(String message) { fail(message); }
        });
        int[] failures = {0};
        ProfileRepository.Callback<Void> rejected = new ProfileRepository.Callback<Void>() {
            @Override public void onSuccess(Void value) { fail("invalid write"); }
            @Override public void onError(String message) { failures[0]++; }
        };
        repository.updateInterestTags("other", Collections.singletonList("밥"), rejected);
        assertEquals(1, failures[0]);
        // #169: 21개는 저장하지 않는다(Rules 도 거부).
        java.util.List<String> twentyOne = new java.util.ArrayList<>();
        for (int i = 0; i < 21; i++) twentyOne.add("태그" + i);
        repository.updateInterestTags("owner", twentyOne, rejected);
        assertEquals(2, failures[0]);
        // #164 팀 합의: 선호 태그는 강조용이라 0개도 저장한다. 다른 필드는 그대로다.
        repository.updateInterestTags("owner", Collections.emptyList(), success());
        repository.getProfile("owner", new ProfileRepository.Callback<UserProfile>() {
            @Override public void onSuccess(UserProfile actual) {
                assertEquals(Collections.emptyList(), actual.getInterestTags()); assertEquals("원래 자기소개", actual.getBio());
            }
            @Override public void onError(String message) { fail(message); }
        });
    }
    private ProfileRepository.Callback<Void> success() {
        return new ProfileRepository.Callback<Void>() {
            @Override public void onSuccess(Void value) {}
            @Override public void onError(String message) { fail(message); }
        };
    }
}
