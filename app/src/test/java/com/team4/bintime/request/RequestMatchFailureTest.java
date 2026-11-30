package com.team4.bintime.request;

import org.junit.Test;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;
import static com.team4.bintime.request.RequestRepository.*;

public class RequestMatchFailureTest {
    @Test public void delayedOrFailedMatchesDoNotBlockPendingTabsAndRetryRecovers() {
        RequestMatchLoad state = new RequestMatchLoad();
        state.start();
        assertFalse(state.isLoading(Tab.SENT, false));
        assertFalse(state.isLoading(Tab.RECEIVED, false));
        assertTrue(state.isLoading(Tab.COMPLETED, false));
        state.fail("denied");
        assertNull(state.error(Tab.SENT, null));
        assertNull(state.error(Tab.RECEIVED, null));
        assertEquals("denied", state.error(Tab.COMPLETED, null));
        assertEquals("requests failed", state.error(Tab.SENT, "requests failed"));
        state.start(); state.success();
        assertNull(state.error(Tab.COMPLETED, null));
        assertFalse(state.isLoading(Tab.COMPLETED, false));
    }

    @Test public void malformedDocumentsAreIsolatedAndCorrectedSnapshotRecovers() {
        Map<String, Object> values = new HashMap<>();
        values.put("good", "ENDED"); values.put("active", "ACTIVE");
        values.put("missing", null); values.put("wrongType", 1); values.put("unknown", "OTHER");
        RequestMatchSnapshot result = RequestMatchSnapshot.parse(values);
        assertEquals(Map.of("good", MatchStatus.ENDED, "active", MatchStatus.ACTIVE), result.statuses);
        assertEquals(3, result.invalidIds.size());
        assertTrue(result.invalidIds.contains("missing"));
        assertFalse(result.invalidIds.contains("good"));
        result = RequestMatchSnapshot.parse(Map.of("missing", "ENDED"));
        assertTrue(result.invalidIds.isEmpty());
        assertEquals(MatchStatus.ENDED, result.statuses.get("missing"));
    }
}
