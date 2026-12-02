package com.team4.bintime.signup;

import java.util.concurrent.Executor;

/**
 * 가입 중 미리 입력: 제출할 때 고른 사진을 바로 압축해 JPEG 바이트로 보관한다(사진 Uri 읽기 권한은 그 화면이
 * 닫히면 사라질 수 있어서 Uri 를 들고 있지 않는다). 압축은 background 에서, 결과는 main 에서 한 번 알린다.
 * Android 에 의존하지 않아 JVM 단위 테스트로 검증한다.
 */
public final class SignupPhotoKeeper {

    private SignupPhotoKeeper() {
    }

    /** 사진을 JPEG 로 압축한다. 실패하면 예외를 던진다. */
    public interface Compress {
        byte[] run() throws Exception;
    }

    public interface Callback {
        /**
         * @param draft       보관할 값(사진이 있으면 photoJpeg 포함)
         * @param photoFailed 사진을 골랐는데 압축하지 못해 사진 없이 보관하는 경우 true
         */
        void onReady(SignupProfileFirst.Draft draft, boolean photoFailed);
    }

    /**
     * @param base     사진을 뺀 입력값
     * @param compress 고른 사진이 없으면 null(압축 없이 알린다)
     */
    public static void prepare(SignupProfileFirst.Draft base, Compress compress, Executor background, Executor main,
                               Callback callback) {
        if (compress == null) {
            main.execute(() -> callback.onReady(base.withPhoto(null), false));
            return;
        }
        background.execute(() -> {
            byte[] jpeg;
            try {
                jpeg = compress.run();
            } catch (Exception | OutOfMemoryError e) {
                jpeg = null;
            }
            boolean ok = jpeg != null && jpeg.length > 0;
            byte[] photo = ok ? jpeg : null;
            main.execute(() -> callback.onReady(base.withPhoto(photo), !ok));
        });
    }
}
