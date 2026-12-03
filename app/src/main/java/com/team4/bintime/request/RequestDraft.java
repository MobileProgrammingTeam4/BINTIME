package com.team4.bintime.request;

import com.team4.bintime.model.MatchCandidate;
import com.team4.bintime.util.TimeUtils;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

/** 서버가 적격 후보 시간을 계산한다. Firebase의 시간 값은 검색 결과 변경 감지용 비교에만 쓴다(#170). */
public final class RequestDraft {
    public final String candidateId, clientRequestId, toUid, purpose, meetingDate;
    public final int startMinute, endMinute;
    public final boolean mock;

    private RequestDraft(String candidateId, String clientRequestId, String toUid, String purpose,
                         String date, int start, int end, boolean mock) {
        this.candidateId = candidateId;
        this.clientRequestId = clientRequestId;
        this.toUid = toUid;
        this.purpose = purpose;
        meetingDate = date;
        startMinute = start;
        endMinute = end;
        this.mock = mock;
    }

    /** BT-017 계약: candidateId = 상대 UID. BT-018은 실제 검색 후보만 전달하고 재시도 시 UUID를 유지한다. */
    public static RequestDraft verified(String candidateId, String toUid, String clientRequestId) {
        return new RequestDraft(candidateId, clientRequestId, toUid, null, null, 0, 0, false);
    }

    public static RequestDraft verified(MatchCandidate candidate, String clientRequestId) {
        return new RequestDraft(candidate.uid, clientRequestId, candidate.uid, candidate.purpose, candidate.meetingDate,
                TimeUtils.parseMinutes(candidate.overlapStart), TimeUtils.parseMinutes(candidate.overlapEnd), false);
    }

    public static RequestDraft mock(MatchCandidate candidate) {
        return mock(candidate.uid, candidate.purpose, LocalDate.now(ZoneId.of("Asia/Seoul")).toString(),
                TimeUtils.parseMinutes(candidate.overlapStart), TimeUtils.parseMinutes(candidate.overlapEnd));
    }

    public static RequestDraft mock(String toUid, String purpose, String date, int start, int end) {
        return new RequestDraft("mock:" + toUid, UUID.randomUUID().toString(), toUid, purpose,
                date, start, end, true);
    }
}
