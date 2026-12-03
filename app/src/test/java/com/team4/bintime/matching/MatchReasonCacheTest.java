package com.team4.bintime.matching;

import com.team4.bintime.model.MatchCandidate;
import com.team4.bintime.request.RequestRepository;
import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class MatchReasonCacheTest {
    private final MatchReasonCache cache = new MatchReasonCache();
    private final long now = 1000;
    private MatchCandidate candidate() {
        MatchCandidate c = new MatchCandidate("partner", "", "", 1, "", 0, "", "14:00", "15:30",
                "스터디", Collections.emptyList(), Arrays.asList(" ", null, " 같은 관심사예요 "), "");
        c.meetingDate = "2026-12-01"; return c;
    }
    private RequestRepository.Item item(String viewer, String date, int start, int end, String purpose) {
        return new RequestRepository.Item("request", "owner", "partner", viewer, purpose, date, start, end,
                RequestRepository.Status.ACCEPTED, RequestRepository.MatchStatus.ENDED, 0);
    }
    private RequestRepository.Item item() { return item("owner", "2026-12-01", 840, 930, "스터디"); }

    @Test public void exactRequestKeepsOnlyActualNonBlankReasons() {
        cache.remember("owner", false, candidate(), now);
        assertEquals(Collections.singletonList("같은 관심사예요"), cache.reasons("owner", false, item(), now));
        assertThrows(UnsupportedOperationException.class, () -> cache.reasons("owner", false, item(), now).add("다른 이유"));
    }
    @Test public void accountsModesAndOtherParticipantCannotShareReasons() {
        cache.remember("owner", false, candidate(), now);
        assertTrue(cache.reasons("someone", false, item(), now).isEmpty());
        assertTrue(cache.reasons("owner", true, item(), now).isEmpty());
        assertTrue(cache.reasons("partner", false, item("partner", "2026-12-01", 840, 930, "스터디"), now).isEmpty());
    }
    @Test public void changedDateTimePurposeOrPartnerCannotReuse() {
        cache.remember("owner", false, candidate(), now);
        assertTrue(cache.reasons("owner", false, item("owner", "2026-12-02", 840, 930, "스터디"), now).isEmpty());
        assertTrue(cache.reasons("owner", false, item("owner", "2026-12-01", 870, 930, "스터디"), now).isEmpty());
        assertTrue(cache.reasons("owner", false, item("owner", "2026-12-01", 840, 960, "스터디"), now).isEmpty());
        assertTrue(cache.reasons("owner", false, item("owner", "2026-12-01", 840, 930, "밥"), now).isEmpty());
        RequestRepository.Item other = new RequestRepository.Item("other", "owner", "someone", "owner", "스터디",
                "2026-12-01", 840, 930, RequestRepository.Status.PENDING, null, 0);
        assertTrue(cache.reasons("owner", false, other, now).isEmpty());
    }
    @Test public void expiryClockRollbackAndClearFallBackToEmpty() {
        cache.remember("owner", false, candidate(), now);
        assertFalse(cache.reasons("owner", false, item(), now + MatchReasonCache.TTL_MILLIS - 1).isEmpty());
        assertTrue(cache.reasons("owner", false, item(), now + MatchReasonCache.TTL_MILLIS).isEmpty());
        cache.remember("owner", false, candidate(), now);
        assertTrue(cache.reasons("owner", false, item(), now - 1).isEmpty());
        cache.remember("owner", false, candidate(), now); cache.clear();
        assertTrue(cache.reasons("owner", false, item(), now).isEmpty());
    }
    @Test public void emptyNewResultReplacesOldReasonsAndMissingDateIsIgnored() {
        MatchCandidate c = candidate(); cache.remember("owner", false, c, now);
        MatchCandidate empty = new MatchCandidate(c.uid, "", "", 1, "", -1, "", c.overlapStart,
                c.overlapEnd, c.purpose, Collections.emptyList(), Collections.emptyList(), "");
        empty.meetingDate = c.meetingDate; cache.remember("owner", false, empty, now);
        assertTrue(cache.reasons("owner", false, item(), now).isEmpty());
        empty.meetingDate = null; cache.remember("owner", false, empty, now);
        assertTrue(cache.reasons("owner", false, item(), now).isEmpty());
    }
}
