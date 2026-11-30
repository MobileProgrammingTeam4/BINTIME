package com.team4.bintime.review;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class ReviewEntryGuardTest {
    @Test public void lateCallbacksCannotOpenAfterLeavingOriginalVisit() {
        int[] visit = {1}; int started = visit[0];
        ReviewEntryGuard guard = new ReviewEntryGuard(() -> "a", () -> visit[0] == started);
        List<Runnable> replies = new ArrayList<>(); int[] opened = {0};
        replies.add(() -> { if (guard.allows()) opened[0]++; });
        visit[0] = 2; // 다른 탭
        visit[0] = 3; // 같은 탭을 다시 열어도 예전 작업은 무효
        replies.get(0).run();
        assertEquals(0, opened[0]);
    }
    @Test public void accountAndScreenAreRecheckedAfterProfileLookup() {
        String[] uid = {"a"}; boolean[] resumed = {true};
        ReviewEntryGuard guard = new ReviewEntryGuard(() -> uid[0], () -> resumed[0]);
        assertTrue(guard.allows()); // 후기 조회 응답
        resumed[0] = false;
        assertFalse(guard.allows()); // 백그라운드의 프로필 응답
        resumed[0] = true; uid[0] = "b";
        assertFalse(guard.allows()); // 다른 계정의 프로필 응답
        uid[0] = null;
        assertFalse(guard.allows());
    }
}
