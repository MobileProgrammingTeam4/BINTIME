package com.team4.bintime.request;

import java.io.Serializable;
import java.util.List;

/** BT-019/020 공통 요청 계약. 날짜와 분 단위 시간은 생성 후 변경하지 않는다. */
public interface RequestRepository {
    enum Status { PENDING, ACCEPTED, REJECTED, CANCELED }
    enum MatchStatus { ACTIVE, ENDED }
    enum Tab { SENT, RECEIVED, COMPLETED }

    final class Item implements Serializable {
        private static final long serialVersionUID = 2L;
        public final String id, fromUid, toUid, profileUid, purpose, meetingDate;
        public final boolean sent;
        public final int startMinute, endMinute, overlapMinutes;
        public final long createdAt;
        Status status;
        MatchStatus matchStatus;

        Item(String id, String uid, boolean sent, String date, int start, int end,
             Status status, MatchStatus matchStatus) {
            this(id, sent ? "mock-me" : uid, sent ? uid : "mock-me", "mock-me", "스터디",
                    date, start, end, status, matchStatus, 0);
        }

        public Item(String id, String fromUid, String toUid, String viewerUid, String purpose,
                    String date, int start, int end, Status status, MatchStatus matchStatus, long createdAt) {
            this.id = id;
            this.fromUid = fromUid;
            this.toUid = toUid;
            sent = fromUid.equals(viewerUid);
            profileUid = sent ? toUid : fromUid;
            this.purpose = purpose;
            meetingDate = date;
            startMinute = start;
            endMinute = end;
            overlapMinutes = end - start;
            this.status = status;
            this.matchStatus = matchStatus;
            this.createdAt = createdAt;
        }
        public Status status() { return status; }
        public MatchStatus matchStatus() { return matchStatus; }
    }

    interface Callback {
        void onSuccess(Item item);
        void onError(String message);
        default void onSearchChanged(String message) { onError(message); }
    }
    interface Registration { void remove(); }

    List<Item> list(Tab tab);
    Item find(String id);
    /** ACTIVE matches; Firebase implementation reads matches directly, independently of request arrival. */
    default List<ConfirmedMatchWindow> activeMatches() {
        List<ConfirmedMatchWindow> windows = new java.util.ArrayList<>();
        for (Item item : list(Tab.COMPLETED)) {
            if (item.matchStatus() != MatchStatus.ACTIVE) continue;
            try { windows.add(new ConfirmedMatchWindow(item.id, item.meetingDate, item.startMinute, item.endMinute)); }
            catch (RuntimeException invalid) { /* invalid snapshot is never displayed as a confirmed time */ }
        }
        return windows;
    }
    void create(RequestDraft draft, Callback callback);
    void cancel(String requestId, Callback callback);
    boolean hasPendingRequest(String toUid);
    boolean isSubmitting(String toUid);
    boolean isMock();
    Registration observe(Runnable listener);
    boolean isLoading();
    String error();
    default boolean isLoading(Tab tab) { return isLoading(); }
    default String error(Tab tab) { return error(); }
    /** 개별 매칭 상태 형식 오류. 다른 요청·매칭 카드는 계속 사용할 수 있다. */
    default String matchError(String matchId) { return null; }
    void retry();
    boolean isUpdating(String requestId);

    /** 기존 BT-007 수락/거절 시연용. 실제 상태 변경은 BT-031 서버 API에서 연결한다. */
    boolean respond(String id, Status next);

    /** BT-031 실제 수락/거절. Mock의 동기 시연 경로도 같은 콜백으로 감싼다. */
    default void respond(String id, Status next, Callback callback) {
        if (respond(id, next)) callback.onSuccess(find(id));
        else callback.onError("이미 처리되었거나 처리할 수 없는 요청이에요.");
    }
}
