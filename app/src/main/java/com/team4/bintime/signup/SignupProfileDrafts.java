package com.team4.bintime.signup;

import com.team4.bintime.profile.UserProfile;

import java.util.ArrayList;

/** 보관한 가입 프로필을 저장할 프로필로 바꾼다. ProfileSetupActivity(MODE_CREATE) 가 만드는 값과 같게 맞춘다. */
public final class SignupProfileDrafts {

    private SignupProfileDrafts() {
    }

    /**
     * @param uid       로그인 사용자 UID(AuthRepositories.get(context).getCurrentUid())
     * @param authEmail 인증된 계정 이메일. 없으면(Mock) 보관할 때 쓴 가입 이메일을 쓴다(initCreateProfile 과 같음)
     */
    public static UserProfile toProfile(SignupProfileFirst.Draft draft, String uid, String authEmail) {
        UserProfile profile = UserProfile.empty();
        profile.setUid(uid);
        profile.setEmail(authEmail != null ? authEmail : draft.email);
        profile.setNickname(draft.nickname);
        profile.setDepartment(draft.department);
        profile.setGrade(draft.grade);
        profile.setGender(draft.gender);
        profile.setBio(draft.bio);
        profile.setInterestTags(new ArrayList<>(draft.tags));
        return profile;
    }
}
