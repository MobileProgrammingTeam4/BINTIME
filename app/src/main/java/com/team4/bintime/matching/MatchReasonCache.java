package com.team4.bintime.matching;

import com.team4.bintime.model.MatchCandidate;
import com.team4.bintime.request.RequestRepository;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/** Display-only, in-memory search reasons. Never re-evaluates AI or changes request snapshots. */
public final class MatchReasonCache {
    public static final long TTL_MILLIS = 24 * 60 * 60 * 1000L;
    private static final MatchReasonCache SHARED = new MatchReasonCache();
    private final LinkedHashMap<List<Object>, Entry> entries = new LinkedHashMap<>();
    public static MatchReasonCache shared() { return SHARED; }

    public synchronized void remember(String viewer, boolean mock, MatchCandidate candidate, long now) {
        if (viewer == null || candidate == null || candidate.meetingDate == null) return;
        try { LocalDate.parse(candidate.meetingDate); } catch (RuntimeException invalid) { return; }
        List<Object> key = key(viewer, mock, candidate.uid, candidate.meetingDate,
                minute(candidate.overlapStart), minute(candidate.overlapEnd), candidate.purpose);
        entries.remove(key);
        List<String> reasons = clean(candidate.reasons);
        if (!reasons.isEmpty()) entries.put(key, new Entry(reasons, now));
        while (entries.size() > 128) entries.remove(entries.keySet().iterator().next());
    }

    public synchronized List<String> reasons(String viewer, boolean mock, RequestRepository.Item item, long now) {
        if (viewer == null || item == null || (!viewer.equals(item.fromUid) && !viewer.equals(item.toUid)))
            return Collections.emptyList();
        List<Object> key = key(viewer, mock, item.profileUid, item.meetingDate,
                item.startMinute, item.endMinute, item.purpose);
        Entry entry = entries.get(key);
        if (entry == null) return Collections.emptyList();
        if (now < entry.savedAt || now - entry.savedAt >= TTL_MILLIS) {
            entries.remove(key); return Collections.emptyList();
        }
        return entry.reasons;
    }

    public synchronized void clear() { entries.clear(); }

    public static List<String> clean(List<String> values) {
        List<String> clean = new ArrayList<>();
        if (values != null) for (String value : values)
            if (value != null && !value.trim().isEmpty()) clean.add(value.trim());
        return Collections.unmodifiableList(clean);
    }

    private static List<Object> key(String viewer, boolean mock, String partner, String date,
                                    int start, int end, String purpose) {
        return java.util.Arrays.asList(viewer, mock, partner, date, start, end, purpose);
    }
    private static int minute(String time) {
        String[] parts = time.split(":");
        return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
    }
    private static final class Entry {
        final List<String> reasons;
        final long savedAt;
        Entry(List<String> reasons, long savedAt) { this.reasons = reasons; this.savedAt = savedAt; }
    }
}
