package com.team4.bintime.request;

import org.junit.Test;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class ConfirmedMatchWindowTest {
    @Test public void malformedStatusAndFractionalTimesDoNotBreakOtherMatchRows() {
        java.util.Map<String, Object> d = new java.util.HashMap<>();
        d.put("status", "ACTIVE"); d.put("meetingDate", "2026-12-01"); d.put("startMinute", 780L); d.put("endMinute", 840L);
        assertNotNull(ConfirmedMatchWindow.fromDocument("a", d));
        d.put("status", 123); assertNull(ConfirmedMatchWindow.fromDocument("a", d));
        d.put("status", "ENDED"); assertNull(ConfirmedMatchWindow.fromDocument("a", d));
        d.put("status", "ACTIVE"); d.put("startMinute", 780.5); assertNull(ConfirmedMatchWindow.fromDocument("a", d));
        d.put("startMinute", 780L); d.put("meetingDate", "bad"); assertNull(ConfirmedMatchWindow.fromDocument("a", d));
    }
    @Test public void remainingUsesActualDateAndDoesNotChangeOriginal() {
        ConfirmedMatchWindow busy = new ConfirmedMatchWindow("one", "2026-12-01", 840, 900);
        assertEquals(2, ConfirmedMatchWindow.remaining(780, 1020, busy.date, Collections.singletonList(busy)).size());
        assertArrayEquals(new int[]{780, 1020}, ConfirmedMatchWindow.remaining(780, 1020, busy.date.plusDays(7), Collections.singletonList(busy)).get(0));
        assertTrue(busy.inWeek(LocalDate.parse("2026-12-01")));
        assertFalse(busy.inWeek(LocalDate.parse("2026-12-08")));
    }
    @Test public void minimumSkipsShortRemaindersAndOtherBlocks() {
        long[] cells = new long[7];
        for (int i = 26; i < 34; i++) cells[1] |= 1L << i;
        for (int i = 36; i < 42; i++) cells[1] |= 1L << i;
        long[] before = cells.clone();
        ConfirmedMatchWindow busy = new ConfirmedMatchWindow("one", "2026-12-01", 840, 900);
        for (int[] example : new int[][]{{60, 780, 840}, {90, 900, 1020}, {120, 900, 1020}, {150, 1080, 1260}, {180, 1080, 1260}}) {
            ConfirmedMatchWindow next = ConfirmedMatchWindow.next(cells, LocalDateTime.parse("2026-12-01T12:00"), example[0], Collections.singletonList(busy));
            assertNotNull(next); assertEquals(example[1], next.startMinute); assertEquals(example[2], next.endMinute);
        }
        assertArrayEquals(before, cells);
    }
    @Test public void fingerprintIgnoresListenerOrderButDetectsEndRemoval() {
        ConfirmedMatchWindow a = new ConfirmedMatchWindow("a", "2026-12-01", 600, 660);
        ConfirmedMatchWindow b = new ConfirmedMatchWindow("b", "2026-12-01", 660, 720);
        assertEquals(ConfirmedMatchWindow.fingerprint(Arrays.asList(a, b)), ConfirmedMatchWindow.fingerprint(Arrays.asList(b, a)));
        assertNotEquals(ConfirmedMatchWindow.fingerprint(Collections.singletonList(a)), ConfirmedMatchWindow.fingerprint(Collections.emptyList()));
    }
}
