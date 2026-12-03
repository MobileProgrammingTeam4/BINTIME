package com.team4.bintime.profile;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.team4.bintime.signup.SignupPhotoKeeper;
import com.team4.bintime.signup.SignupProfileFirst;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 프로필 저장(사진 압축·업로드·프로필 저장)을 화면 회전 뒤에도 이어 가기 위한 ViewModel (BT-014, #79 리뷰 반영).
 * <p>
 * 이전에는 Activity 가 저장을 진행해, 업로드 중 회전하면 이전 Activity 의 {@code isDestroyed()} 검사에서 멈춰
 * 사진만 올라가고 프로필은 저장되지 않았다. 이제 작업은 ViewModel 이 끝까지 진행하고,
 * Activity 는 결과(LiveData)를 받아 화면만 갱신한다. 결과는 {@link Result#consume()} 로 한 번만 처리한다.
 */
public class ProfileSaveViewModel extends ViewModel {

    public static final class Result {
        /** 성공 시 저장된 프로필, 실패 시 null. */
        public final UserProfile saved;
        public final String message;
        private boolean consumed;

        private Result(UserProfile saved, String message) {
            this.saved = saved;
            this.message = message;
        }

        static Result success(UserProfile saved) {
            return new Result(saved, null);
        }

        static Result failure(String message) {
            return new Result(null, message);
        }

        public boolean isSuccess() {
            return saved != null;
        }

        /** 처음 부르면 true, 이미 처리한 결과면 false. */
        public boolean consume() {
            if (consumed) return false;
            consumed = true;
            return true;
        }
    }

    /** 사진 압축(디코딩)은 UI 스레드 밖에서 한다. ViewModel 이 정리될 때만 종료한다. */
    private final ExecutorService photoExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final MutableLiveData<Result> result = new MutableLiveData<>();
    private boolean saving;
    private final MutableLiveData<Prepared> prepared = new MutableLiveData<>();
    private boolean preparing;

    public LiveData<Result> getResult() {
        return result;
    }

    public boolean isSaving() {
        return saving;
    }

    /**
     * 저장을 시작한다. 이미 저장 중이면 무시한다(중복 저장 방지). 메인 스레드에서 호출한다.
     *
     * @param resolver Application 의 ContentResolver (Activity 를 붙잡지 않도록)
     * @param photoUri 새로 고른 사진. 없으면 null
     */
    public void save(ProfileRepository repository, ContentResolver resolver, UserProfile draft,
                     Uri photoUri, String photoFailedMessage) {
        start(repository, draft, photoFromUri(resolver, photoUri), photoFailedMessage);
    }

    /**
     * 이미 압축한 JPEG 로 저장한다(가입 중 미리 입력한 프로필). 바이트가 없으면 사진 없이 저장한다.
     * 이미 저장 중이면 무시한다. 메인 스레드에서 호출한다.
     */
    public void save(ProfileRepository repository, UserProfile draft, byte[] photoJpeg, String photoFailedMessage) {
        start(repository, draft, photoFromBytes(photoJpeg), photoFailedMessage);
    }

    /** 새로 고른 사진 Uri 는 저장할 때 압축한다(기존 경로). 사진이 없으면 null. */
    static ProfileSaver.PhotoSource photoFromUri(ContentResolver resolver, Uri photoUri) {
        return photoUri == null ? null : () -> ProfilePhotoCompressor.compress(resolver, photoUri);
    }

    /** 이미 압축한 바이트. 없거나 비었으면 null(사진 없이 저장). */
    static ProfileSaver.PhotoSource photoFromBytes(byte[] photoJpeg) {
        if (photoJpeg == null || photoJpeg.length == 0) return null;
        byte[] copy = photoJpeg.clone();
        return () -> copy;
    }

    /** 가입 중 미리 입력: 고른 사진을 지금 압축한다(화면 회전 뒤에도 결과를 받도록 여기서 진행). 메인 스레드에서 호출. */
    public void prepareDeferred(SignupProfileFirst.Draft base, ContentResolver resolver, Uri photoUri) {
        if (preparing) return;
        preparing = true;
        SignupPhotoKeeper.prepare(base,
                photoUri == null ? null : () -> ProfilePhotoCompressor.compress(resolver, photoUri),
                photoExecutor, mainHandler::post, (draft, photoFailed) -> {
                    preparing = false;
                    prepared.setValue(new Prepared(draft, photoFailed));
                });
    }

    public boolean isPreparing() {
        return preparing;
    }

    public LiveData<Prepared> getPrepared() {
        return prepared;
    }

    /** 미리 입력 압축 결과. {@link #consume()} 로 한 번만 처리한다. */
    public static final class Prepared {
        public final SignupProfileFirst.Draft draft;
        public final boolean photoFailed;
        private boolean consumed;

        Prepared(SignupProfileFirst.Draft draft, boolean photoFailed) {
            this.draft = draft;
            this.photoFailed = photoFailed;
        }

        public boolean consume() {
            if (consumed) return false;
            consumed = true;
            return true;
        }
    }

    private void start(ProfileRepository repository, UserProfile draft, ProfileSaver.PhotoSource photo,
                       String photoFailedMessage) {
        if (saving) return;
        saving = true;
        new ProfileSaver(repository, photoExecutor, mainHandler::post)
                .save(draft, photo, photoFailedMessage, new ProfileSaver.Listener() {
                    @Override
                    public void onSaved(UserProfile saved) {
                        saving = false;
                        result.setValue(Result.success(saved));
                    }

                    @Override
                    public void onFailed(String message) {
                        saving = false;
                        result.setValue(Result.failure(message));
                    }
                });
    }

    @Override
    protected void onCleared() {
        photoExecutor.shutdownNow();
    }
}
