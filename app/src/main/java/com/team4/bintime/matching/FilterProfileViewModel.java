package com.team4.bintime.matching;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.model.MatchFilter;
import com.team4.bintime.profile.InterestTags;
import com.team4.bintime.profile.ProfileRepository;

/** A tag write survives rotation; apply only the successfully saved snapshot once. */
public final class FilterProfileViewModel extends ViewModel {
    private boolean saving;
    private final MutableLiveData<Result> result = new MutableLiveData<>();
    public boolean isSaving() { return saving; }
    public LiveData<Result> result() { return result; }
    public void save(String uid, MatchFilter selection, ProfileRepository repository) {
        if (saving) return;
        saving = true;
        MatchFilter snapshot = selection.copy();
        repository.updateInterestTags(uid, InterestTags.plain(snapshot.tags), new ProfileRepository.Callback<Void>() {
            @Override public void onSuccess(Void ignored) {
                complete(new Result(snapshot, uid != null && uid.equals(AuthRepositories.currentUid())
                        ? null : "다시 로그인해 주세요"));
            }
            @Override public void onError(String message) { complete(new Result(snapshot, message == null ? "관심 태그를 저장하지 못했어요" : message)); }
        });
    }
    private void complete(Result value) { saving = false; result.setValue(value); }
    public static final class Result {
        public final MatchFilter filter;
        public final String error;
        private boolean consumed;
        Result(MatchFilter filter, String error) { this.filter = filter; this.error = error; }
        public boolean consume() { if (consumed) return false; consumed = true; return true; }
    }
}
