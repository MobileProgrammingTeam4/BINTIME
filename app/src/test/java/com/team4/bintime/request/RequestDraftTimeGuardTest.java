package com.team4.bintime.request;

import com.team4.bintime.model.MatchCandidate;
import org.junit.Test;
import java.util.Collections;
import static org.junit.Assert.*;

public class RequestDraftTimeGuardTest {
    @Test public void displayedServerTimeIsPreservedOnlyAsAComparisonGuard() {
        MatchCandidate candidate = new MatchCandidate("other", "fixture", "test", 1, "여성", -1, "",
                "13:00", "14:00", "스터디", Collections.emptyList(), Collections.emptyList(), "");
        candidate.meetingDate = "2026-12-01";
        RequestDraft draft = RequestDraft.verified(candidate, "same-attempt");
        assertFalse(draft.mock); assertEquals("other", draft.candidateId);
        assertEquals(candidate.meetingDate, draft.meetingDate);
        assertEquals(780, draft.startMinute); assertEquals(840, draft.endMinute);
        assertEquals("same-attempt", draft.clientRequestId);
        assertNull(RequestDraft.verified("other", "other", "old-client").meetingDate);
    }
}
