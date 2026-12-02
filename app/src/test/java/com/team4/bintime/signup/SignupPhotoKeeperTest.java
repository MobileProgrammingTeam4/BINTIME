package com.team4.bintime.signup;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 가입 중 미리 입력: 제출 때 사진을 압축해 바이트로 보관한다. 값은 가짜다. */
public class SignupPhotoKeeperTest {

    private static final SignupProfileFirst.Draft BASE = new SignupProfileFirst.Draft("signup@test.ac.kr", "닉네임",
            "테스트학과", "2학년", "여성", "소개", Collections.singletonList("운동"), null);

    private final List<Runnable> background = new ArrayList<>();
    private final List<Runnable> main = new ArrayList<>();
    private final List<SignupProfileFirst.Draft> drafts = new ArrayList<>();
    private final List<Boolean> failed = new ArrayList<>();

    private void prepare(SignupPhotoKeeper.Compress compress) {
        SignupPhotoKeeper.prepare(BASE, compress, background::add, main::add, (draft, photoFailed) -> {
            drafts.add(draft);
            failed.add(photoFailed);
        });
    }

    private static void run(List<Runnable> queue) {
        while (!queue.isEmpty()) queue.remove(0).run();
    }

    @Test
    public void photo_isCompressedInBackground_andKeptAsBytes() {
        int[] calls = {0};
        prepare(() -> {
            calls[0]++;
            return new byte[]{5, 6, 7};
        });
        // 압축은 background 에서만 한다(메인에서 바로 하지 않음).
        assertEquals(0, calls[0]);
        assertTrue(drafts.isEmpty());
        run(background);
        assertEquals(1, calls[0]);
        assertTrue(drafts.isEmpty()); // 결과는 main 으로 넘긴 뒤에 알린다
        run(main);
        assertEquals(1, drafts.size());
        assertArrayEquals(new byte[]{5, 6, 7}, drafts.get(0).photoJpeg());
        assertFalse(failed.get(0));
        assertEquals("닉네임", drafts.get(0).nickname);
    }

    @Test
    public void compressFailure_keepsWithoutPhoto_andReportsFailure() {
        prepare(() -> {
            throw new java.io.IOException("decode failed");
        });
        run(background);
        run(main);
        assertEquals(1, drafts.size());
        assertNull(drafts.get(0).photoJpeg());
        assertTrue(failed.get(0));
        assertEquals("테스트학과", drafts.get(0).department);
    }

    @Test
    public void emptyOrNullBytes_countAsFailure() {
        prepare(() -> new byte[0]);
        prepare(() -> null);
        run(background);
        run(main);
        assertEquals(2, drafts.size());
        assertFalse(drafts.get(0).hasPhoto());
        assertFalse(drafts.get(1).hasPhoto());
        assertTrue(failed.get(0));
        assertTrue(failed.get(1));
    }

    @Test
    public void noPhotoSelected_keepsWithoutPhoto_noFailure_noBackgroundWork() {
        prepare(null);
        assertTrue(background.isEmpty());
        run(main);
        assertEquals(1, drafts.size());
        assertFalse(drafts.get(0).hasPhoto());
        assertFalse(failed.get(0));
    }
}
