package com.team4.bintime.request;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.time.LocalDateTime;

/** Immutable confirmed time for display/invalidation. The server remains the eligibility authority. */
public final class ConfirmedMatchWindow {
    public final String id;
    public final LocalDate date;
    public final int startMinute, endMinute;

    public ConfirmedMatchWindow(String id, String date, int start, int end) {
        this.id = id;
        this.date = LocalDate.parse(date);
        if (start < 0 || start >= end || end > 1440) throw new IllegalArgumentException("Invalid match time");
        startMinute = start; endMinute = end;
    }

    public static ConfirmedMatchWindow fromDocument(String id, java.util.Map<String, Object> data) {
        if (data == null || !"ACTIVE".equals(data.get("status"))) return null;
        Object rawStart = data.get("startMinute"), rawEnd = data.get("endMinute");
        if (!(rawStart instanceof Number) || !(rawEnd instanceof Number)) return null;
        double start = ((Number) rawStart).doubleValue(), end = ((Number) rawEnd).doubleValue();
        if (!Double.isFinite(start) || !Double.isFinite(end) || start != Math.floor(start) || end != Math.floor(end)
                || start < 0 || start >= end || end > 1440) return null;
        try { return new ConfirmedMatchWindow(id, (String)data.get("meetingDate"), (int)start, (int)end); }
        catch (RuntimeException invalid) { return null; }
    }

    public boolean inWeek(LocalDate today) {
        LocalDate monday = today.minusDays(today.getDayOfWeek().getValue() - 1);
        return !date.isBefore(monday) && date.isBefore(monday.plusDays(7));
    }

    public static String fingerprint(List<ConfirmedMatchWindow> windows) {
        List<String> keys = new ArrayList<>();
        for (ConfirmedMatchWindow w : windows) keys.add(w.id + "|" + w.date + "|" + w.startMinute + "|" + w.endMinute);
        Collections.sort(keys);
        return keys.toString();
    }

    /** Same date subtraction for the timetable status card; never mutates source cells. */
    public static List<int[]> remaining(int start, int end, LocalDate date, List<ConfirmedMatchWindow> windows) {
        List<int[]> parts = new ArrayList<>(); parts.add(new int[]{start, end});
        for (ConfirmedMatchWindow w : windows) {
            if (!w.date.equals(date)) continue;
            List<int[]> next = new ArrayList<>();
            for (int[] p : parts) {
                if (w.endMinute <= p[0] || w.startMinute >= p[1]) next.add(p);
                else {
                    if (p[0] < w.startMinute) next.add(new int[]{p[0], w.startMinute});
                    if (w.endMinute < p[1]) next.add(new int[]{w.endMinute, p[1]});
                }
            }
            parts = next;
        }
        return parts;
    }

    public static ConfirmedMatchWindow next(long[] cells, LocalDateTime now, int minimum, List<ConfirmedMatchWindow> windows) {
        for (int offset = 0; offset < 8; offset++) {
            LocalDate date = now.toLocalDate().plusDays(offset);
            long bits = cells[date.getDayOfWeek().getValue() - 1];
            int slot = 0;
            while (slot < 48) {
                if ((bits & (1L << slot)) == 0) { slot++; continue; }
                int start = slot;
                while (slot < 48 && (bits & (1L << slot)) != 0) slot++;
                for (int[] p : remaining(start * 30, slot * 30, date, windows)) {
                    int from = offset == 0 ? Math.max(p[0], now.getHour() * 60 + now.getMinute()) : p[0];
                    if (p[1] - from >= minimum) return new ConfirmedMatchWindow("", date.toString(), from, p[1]);
                }
            }
        }
        return null;
    }
}
