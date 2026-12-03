package com.team4.bintime.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.team4.bintime.request.MatchAppointment;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class ChatLeaveNoticeTest {

    private static final String DATE = "2026-11-29";
    /** 2026-11-29 15:00 (Asia/Seoul) */
    private final long now = new MatchAppointment("clock", "room", DATE, 0, 900, "STUDY",
            MatchAppointment.Status.ENDED, true, false).endAtMillis();

    @Test
    public void noActiveAppointment_isNotWaitingAutoEnd() {
        assertFalse(ChatLeaveNotice.waitingAutoEnd(Collections.emptyList(), now));
        assertFalse(ChatLeaveNotice.waitingAutoEnd(null, now));
        // 종료된 약속만 남아 있어도(서버가 새 ACTIVE 를 먼저 본 경우) 자동 종료 대기 문구를 쓰지 않는다.
        assertFalse(ChatLeaveNotice.waitingAutoEnd(Arrays.asList(ended("e1", 600, 700), ended("e2", 800, 840)), now));
    }

    @Test
    public void someActiveStillRunning_isNotWaitingAutoEnd() {
        assertFalse(ChatLeaveNotice.waitingAutoEnd(Arrays.asList(active("a1", 600, 840), active("a2", 840, 960)), now));
        // 종료까지 1분 남은 약속도 진행 중이다.
        assertFalse(ChatLeaveNotice.waitingAutoEnd(Collections.singletonList(active("a3", 840, 901)), now));
    }

    @Test
    public void allActiveEnded_isWaitingAutoEnd() {
        // a2 는 종료 시각 정각(15:00)이라 지난 것으로 본다([start, end)).
        assertTrue(ChatLeaveNotice.waitingAutoEnd(Arrays.asList(active("a1", 600, 840), active("a2", 840, 900),
                ended("e1", 500, 560)), now));
    }

    private static MatchAppointment active(String id, int start, int end) {
        return new MatchAppointment(id, "room", DATE, start, end, "STUDY", MatchAppointment.Status.ACTIVE, null, false);
    }

    private static MatchAppointment ended(String id, int start, int end) {
        return new MatchAppointment(id, "room", DATE, start, end, "STUDY", MatchAppointment.Status.ENDED, true, false);
    }
}
