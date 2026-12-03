package com.team4.bintime.chat;

import com.team4.bintime.request.MatchAppointment;

import java.util.List;

/** 채팅방 나가기가 막혔을 때 어떤 안내를 보일지 정한다(BT-043). 판정 자체는 서버가 한다. */
final class ChatLeaveNotice {
    private ChatLeaveNotice() {}

    /**
     * 로컬에 ACTIVE 약속이 실제로 있고 그 종료 시각이 모두 지났을 때만 true(서버 자동 종료 반영 대기).
     * ACTIVE 약속이 0건이면 화면이 아직 받지 못한 진행 중 약속 때문에 막힌 것이므로 false.
     */
    static boolean waitingAutoEnd(List<MatchAppointment> appointments, long nowMillis) {
        if (appointments == null) return false;
        boolean anyActive = false;
        for (MatchAppointment appointment : appointments) {
            if (appointment.status != MatchAppointment.Status.ACTIVE) continue;
            if (appointment.endAtMillis() > nowMillis) return false;
            anyActive = true;
        }
        return anyActive;
    }
}
