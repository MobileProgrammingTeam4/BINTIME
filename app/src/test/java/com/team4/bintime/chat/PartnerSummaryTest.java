package com.team4.bintime.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

public class PartnerSummaryTest {

    /** 매칭 스냅샷을 아직 못 받은 방(채팅방 준비 중)에서 신고를 열어도 죽지 않고 시간 박스만 비운다. */
    @Test
    public void from_roomWithoutMeetingDate_omitsTimeInsteadOfCrashing() {
        ChatRoom room = new ChatRoom("match", Arrays.asList("me", "other"), ChatRoom.Status.ACTIVE, null,
                0, 0, false, "other", "김지민", "컴퓨터공학과 3학년", true, "", 0, 0, null);

        // 시간이 없으면 문자열 리소스를 읽기 전에 돌아오므로 Context 가 필요 없다.
        PartnerSummary partner = PartnerSummary.from(null, room, 0L);

        assertEquals("other", partner.uid);
        assertEquals("김지민", partner.name);
        assertEquals("컴퓨터공학과 3학년", partner.info);
        assertTrue(partner.hasPhoto);
        assertNull(partner.timeLabel);
        assertNull(partner.durationLabel);
    }
}
