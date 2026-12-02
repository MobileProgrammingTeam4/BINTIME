package com.team4.bintime.profile;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * 프로필 저장의 사진 출처. 기존 Uri 경로(프로필 화면 MODE_CREATE·MODE_EDIT)는 그대로이고,
 * 가입 중 미리 입력은 이미 압축한 바이트를 그대로 올린다.
 */
public class ProfileSaveViewModelPhotoTest {

    /** 올린 바이트를 기록하는 저장소. */
    private static final class RecordingRepository extends MockProfileRepository {
        final List<byte[]> uploads = new ArrayList<>();

        @Override
        public void uploadProfilePhoto(String uid, byte[] jpegBytes, Callback<String> callback) {
            uploads.add(jpegBytes);
            callback.onSuccess(ProfileDocuments.photoPath(uid));
        }
    }

    private static UserProfile draft() {
        UserProfile p = UserProfile.empty();
        p.setUid("uid1");
        p.setNickname("닉네임");
        p.setDepartment("테스트학과");
        p.setGrade("2학년");
        p.setGender("여성");
        return p;
    }

    @Test
    public void uriPath_unchanged_noUriMeansNoPhoto() {
        // 사진을 고르지 않았으면 지금처럼 사진 없이 저장한다(압축기 호출 없음).
        assertNull(ProfileSaveViewModel.photoFromUri(null, null));
    }

    @Test
    public void bytes_areUploadedAsIs() throws Exception {
        byte[] jpeg = {1, 2, 3, 4};
        ProfileSaver.PhotoSource source = ProfileSaveViewModel.photoFromBytes(jpeg);
        assertNotNull(source);
        jpeg[0] = 0; // 넘긴 뒤 원본이 바뀌어도 올리는 값은 그대로
        assertArrayEquals(new byte[]{1, 2, 3, 4}, source.readJpeg());

        RecordingRepository repo = new RecordingRepository();
        List<UserProfile> saved = new ArrayList<>();
        new ProfileSaver(repo, Runnable::run, Runnable::run).save(draft(), source, "사진 실패",
                new ProfileSaver.Listener() {
                    @Override
                    public void onSaved(UserProfile profile) {
                        saved.add(profile);
                    }

                    @Override
                    public void onFailed(String message) {
                        throw new AssertionError(message);
                    }
                });
        assertEquals(1, repo.uploads.size());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, repo.uploads.get(0));
        assertEquals(1, saved.size());
        assertEquals(ProfileDocuments.photoPath("uid1"), saved.get(0).getPhotoPath());
    }

    @Test
    public void noOrEmptyBytes_meansSaveWithoutPhoto() {
        assertNull(ProfileSaveViewModel.photoFromBytes(null));
        assertNull(ProfileSaveViewModel.photoFromBytes(new byte[0]));
    }
}
