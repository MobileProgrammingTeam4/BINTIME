package com.team4.bintime.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 프로필 화면 모드 규칙. 마이 페이지 수정(MODE_EDIT)·가입(MODE_CREATE)은 미리 입력 모드 추가 전과 같아야 한다. */
public class ProfileSetupModeTest {

    @Test
    public void modeValuesAreUnchanged() {
        assertEquals(0, ProfileSetupActivity.MODE_CREATE);
        assertEquals(1, ProfileSetupActivity.MODE_EDIT);
        assertEquals(2, ProfileSetupActivity.MODE_CREATE_DEFERRED);
    }

    @Test
    public void editMode_unchanged_optionalFields_andSavesNow() {
        assertFalse(ProfileSetupActivity.requiresSignupFields(ProfileSetupActivity.MODE_EDIT));
        assertTrue(ProfileSetupActivity.savesNow(ProfileSetupActivity.MODE_EDIT));
    }

    @Test
    public void createMode_unchanged_requiredFields_andSavesNow() {
        assertTrue(ProfileSetupActivity.requiresSignupFields(ProfileSetupActivity.MODE_CREATE));
        assertTrue(ProfileSetupActivity.savesNow(ProfileSetupActivity.MODE_CREATE));
    }

    @Test
    public void deferredMode_sameValidationAsCreate_butDoesNotSave() {
        assertTrue(ProfileSetupActivity.requiresSignupFields(ProfileSetupActivity.MODE_CREATE_DEFERRED));
        assertFalse(ProfileSetupActivity.savesNow(ProfileSetupActivity.MODE_CREATE_DEFERRED));
    }
}
