package com.team4.bintime.signup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.team4.bintime.profile.UserProfile;

import org.junit.Test;

import java.util.Arrays;

/** 보관한 가입 프로필 → 저장할 프로필. 값은 가짜다. */
public class SignupProfileDraftsTest {

    private static SignupProfileFirst.Draft draft() {
        return new SignupProfileFirst.Draft("signup@test.ac.kr", "닉네임", "테스트학과", "3학년", "남성", "소개입니다",
                Arrays.asList("운동", "카페"), "content://test/photo/1");
    }

    @Test
    public void copiesAllFields_andUsesAuthEmailFirst() {
        UserProfile p = SignupProfileDrafts.toProfile(draft(), "uid-1", "auth@test.ac.kr");
        assertEquals("uid-1", p.getUid());
        assertEquals("auth@test.ac.kr", p.getEmail());
        assertEquals("닉네임", p.getNickname());
        assertEquals("테스트학과", p.getDepartment());
        assertEquals("3학년", p.getGrade());
        assertEquals("남성", p.getGender());
        assertEquals("소개입니다", p.getBio());
        assertEquals(Arrays.asList("운동", "카페"), p.getInterestTags());
        // 사진은 저장 경로가 업로드 뒤 정한다.
        assertNull(p.getPhotoPath());
    }

    @Test
    public void fallsBackToSignupEmail_whenNoAuthEmail() {
        assertEquals("signup@test.ac.kr", SignupProfileDrafts.toProfile(draft(), "uid-1", null).getEmail());
    }
}
