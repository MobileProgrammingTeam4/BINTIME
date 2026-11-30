package com.team4.bintime.review;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 조회·프로필 응답 사이 계정/화면이 바뀌어도 예전 진입 작업이 화면을 열지 못하게 한다. */
final class ReviewEntryGuard {
    private final String uid;
    private final Supplier<String> currentUid;
    private final BooleanSupplier currentView;
    ReviewEntryGuard(Supplier<String> currentUid, BooleanSupplier currentView) {
        this.uid = currentUid.get(); this.currentUid = currentUid; this.currentView = currentView;
    }
    boolean allows() { return Objects.equals(uid, currentUid.get()) && currentView.getAsBoolean(); }
}
