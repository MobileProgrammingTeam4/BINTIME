import { describe, expect, it } from "vitest";
import { referenceWindow, remainingSlots, type BusyWindow, type Slot } from "../src/matching/eligibility";
import { searchMatches, resolveCandidate, type MatchStore } from "../src/matching/search";

const now = new Date("2026-12-01T12:00:00+09:00");
const date = "2026-12-01";
const slots: Slot[] = [{ dayOfWeek: 2, startMinute: 780, endMinute: 1020 }, { dayOfWeek: 2, startMinute: 1080, endMinute: 1260 }];
const busy: BusyWindow[] = [{ meetingDate: date, startMinute: 840, endMinute: 900 }];
function store(min = 60, theirs = busy): MatchStore {
  return { settings: async () => ({ isMatching: true, minOverlapMinutes: min, purposes: [] }),
    slots: async () => slots, confirmed: async uid => uid === "me" ? busy : theirs,
    blocked: async () => false, matchingUids: async () => ["me", "other"] };
}
describe("#170 subtract confirmed matches before selecting a reference", () => {
  it.each([[60, 780, 840], [90, 900, 1020], [120, 900, 1020], [150, 1080, 1260], [180, 1080, 1260]])(
    "minimum %i selects %i~%i", (min, startMinute, endMinute) => {
      expect(referenceWindow(slots, min, now, busy)).toMatchObject({ meetingDate: date, startMinute, endMinute });
    });
  it("subtracts overlaps/duplicates in any order, preserves half-open edges and source", () => {
    const source = structuredClone(slots);
    const b = [...busy, ...busy, { meetingDate: date, startMinute: 810, endMinute: 870 }];
    expect(remainingSlots(slots, date, b)).toEqual([
      { dayOfWeek: 2, startMinute: 780, endMinute: 810 }, { dayOfWeek: 2, startMinute: 900, endMinute: 1020 }, slots[1],
    ]);
    expect(slots).toEqual(source);
    expect(remainingSlots(slots, "2026-12-08", busy)).toEqual(slots);
  });
  it("skips fully booked blocks and uses another day, not the same weekday's reservation", () => {
    const all = [{ meetingDate: date, startMinute: 0, endMinute: 1440 }];
    expect(referenceWindow(slots, 60, now, all)?.meetingDate).toBe("2026-12-08");
    expect(referenceWindow([], 60, now, all)).toBeNull();
  });
  it("clips today's past minutes before minimum duration; midnight edge is valid", () => {
    expect(referenceWindow(slots, 60, new Date("2026-12-01T13:01:00+09:00"), busy)?.startMinute).toBe(900);
    expect(referenceWindow([{ dayOfWeek: 3, startMinute: 1380, endMinute: 1440 }], 60, now, busy)?.endMinute).toBe(1440);
  });
  it("search and request revalidation compute the same candidate including recipient bookings", async () => {
    const s = store(90, [{ meetingDate: date, startMinute: 900, endMinute: 930 }]);
    const result = await searchMatches(s, "me", now);
    expect(result.status).toBe("OK");
    expect(result.candidates).toHaveLength(1);
    expect(result.candidates[0]).toMatchObject({ startMinute: 930, endMinute: 1020, overlapMinutes: 90 });
    expect(await resolveCandidate(s, "me", "other", now)).toEqual(result.candidates[0]);
  });
  it("does not advance reference because candidates are absent", async () => {
    const s = store(60, [{ meetingDate: date, startMinute: 780, endMinute: 840 }]);
    expect(await searchMatches(s, "me", now)).toMatchObject({ status: "OK", reference: { startMinute: 780 }, candidates: [] });
  });
});
