import { describe, expect, it } from "vitest";
import {
  bestOverlap,
  evaluate,
  parseSettings,
  parseSlots,
  referenceWindow,
  seoulTime,
  VALID_MIN_OVERLAP,
  type MatchSettings,
  type Slot,
} from "../src/matching/eligibility";
import { type MatchStore, searchMatches } from "../src/matching/search";
import { verifiedSlots } from "../src/requests/candidates";

// BT-056: matching.test.ts·request-candidates.test.ts·requests.test.ts 에 없는 경계값만 둔다.
const s = (dayOfWeek: number, startMinute: number, endMinute: number): Slot => ({ dayOfWeek, startMinute, endMinute });
const on = (minOverlapMinutes: number): MatchSettings => ({ isMatching: true, minOverlapMinutes, purposes: [] });
/** 2026-11-16(월) 서울 시각. 1440분은 다음 날 00:00. */
const monday = (minute: number) => new Date(Date.parse("2026-11-16T00:00:00+09:00") + minute * 60_000);
const ref = (startMinute: number, endMinute: number) => ({ meetingDate: "2026-11-16", dayOfWeek: 1, startMinute, endMinute });

const store = (data: Record<string, { settings: MatchSettings; slots: Slot[] }>): MatchStore => ({
  settings: async (uid) => data[uid]?.settings ?? null,
  slots: async (uid) => data[uid]?.slots ?? [],
  blocked: async () => false,
  matchingUids: async () => Object.keys(data),
});

describe("BT-056 최소 겹침 필터 경계", () => {
  it.each(VALID_MIN_OVERLAP)("필터 %i분: 1분 짧으면 제외, 같거나 1분 길면 포함", (min) => {
    const overlap = (length: number) => bestOverlap(ref(600, 840), [s(1, 840 - length, 900)], min);
    expect(overlap(min - 1)).toBeNull();
    expect(overlap(min)).toEqual(ref(840 - min, 840));
    expect(overlap(min + 1)).toEqual(ref(839 - min, 840));
  });

  it.each([0, 30, 59, 60, 89, 90, 119, 120, 149, 150, 179, 180])("겹침 %i분을 다섯 필터로 판정하고 그대로 반환한다", (length) => {
    for (const min of VALID_MIN_OVERLAP) {
      const candidate = evaluate(on(min), ref(600, 840), "you", on(60), [s(1, 840 - length, 900)]);
      expect(candidate?.overlapMinutes ?? null).toBe(length >= min ? length : null);
    }
  });

  it.each(VALID_MIN_OVERLAP)("필터 %i분: 떨어진 겹침은 합산하지 않는다", (min) => {
    const part = min - 30;
    expect(part * 2).toBeGreaterThanOrEqual(min);
    expect(bestOverlap(ref(0, 1440), [s(1, 0, part), s(1, part + 30, part * 2 + 30)], min)).toBeNull();
  });

  it.each(VALID_MIN_OVERLAP)("필터 %i분: 진행 중인 공강은 남은 시간이 정확히 같을 때까지만 쓴다", (min) => {
    const slots = [s(1, 600, 900), s(2, 600, 900)];
    expect(referenceWindow(slots, min, monday(900 - min))).toEqual(ref(900 - min, 900));
    expect(referenceWindow(slots, min, monday(901 - min))).toEqual({ ...s(2, 600, 900), meetingDate: "2026-11-17" });
  });

  it.each(VALID_MIN_OVERLAP)("필터 %i분: 검색도 정확히 같은 길이는 포함하고 30분 짧으면 제외한다", async (min) => {
    const result = await searchMatches(store({
      me: { settings: on(min), slots: [s(1, 600, 840)] },
      exact: { settings: on(60), slots: [s(1, 600, 600 + min)] },
      shorter: { settings: on(60), slots: [s(1, 600, 570 + min)] },
    }), "me", monday(540));
    expect(result.status).toBe("OK");
    expect(result.candidates.map((c) => [c.candidateId, c.overlapMinutes])).toEqual([["exact", min]]);
  });

  it("허용한 다섯 값만 유지하고 나머지는 기본 60분으로 읽는다", () => {
    const read = (minOverlapMinutes: unknown) => parseSettings({ isMatching: true, minOverlapMinutes })?.minOverlapMinutes;
    for (const min of VALID_MIN_OVERLAP) expect(read(min)).toBe(min);
    for (const invalid of [0, 30, 59, 61, 89, 179, 181, 210, "90", null]) expect(read(invalid)).toBe(60);
  });
});

describe("BT-056 시각 경계", () => {
  const read = (slots: unknown[]) => parseSlots({ slots, sourceRevision: 1 }, { revision: 1 });

  it("00:00 시작과 24:00 끝 슬롯을 유지하고 범위를 벗어나면 버린다", () => {
    expect(read([s(1, 0, 60), s(1, 1380, 1440), s(7, 0, 1440)])).toEqual([s(1, 0, 60), s(1, 1380, 1440), s(7, 0, 1440)]);
    expect(read([s(1, -30, 60), s(1, 1380, 1470), s(1, 1440, 1440), s(0, 0, 60)])).toEqual([]);
  });

  it("23:30~24:00 과 다음 날 00:00~00:30 을 합치지 않는다", () => {
    expect(read([s(1, 1410, 1440), s(2, 0, 30), s(7, 1410, 1440), s(1, 0, 30)])).toEqual([]);
  });

  it.each([s(1, 1, 120), s(1, 600, 689), s(1, 600, 691), s(1, 1320, 1439)])("30분 경계에서 1분 어긋난 슬롯을 버린다 (%o)", (bad) => {
    expect(read([bad])).toEqual([]);
  });

  it("마지막 한 시간은 23:00까지 오늘, 23:01부터는 다음 공강을 쓴다", () => {
    const slots = [s(1, 1380, 1440), s(2, 0, 60)];
    const tuesday = { ...s(2, 0, 60), meetingDate: "2026-11-17" };
    expect(referenceWindow(slots, 60, monday(1380))).toEqual(ref(1380, 1440));
    expect(referenceWindow(slots, 60, monday(1381))).toEqual(tuesday);
    // 24:00 은 다음 날 00:00 이다.
    expect(seoulTime(monday(1440))).toEqual({ date: "2026-11-17", dayOfWeek: 2, minute: 0 });
    expect(referenceWindow(slots, 60, monday(1440))).toEqual(tuesday);
  });

  it("하루의 첫 시간과 마지막 시간 겹침을 같은 요일에서만 계산한다", () => {
    expect(bestOverlap(ref(0, 1440), [s(1, 0, 60)], 60)).toEqual(ref(0, 60));
    expect(bestOverlap(ref(0, 1440), [s(1, 1380, 1440)], 60)).toEqual(ref(1380, 1440));
    expect(bestOverlap(ref(1380, 1440), [s(2, 0, 60)], 60)).toBeNull();
  });
});

describe("BT-056 수업 중복과 공강 원본 재검증", () => {
  const mask = (start: number, end: number) => 2 ** (end / 30) - 2 ** (start / 30);
  const verify = (mondayCells: number, slots: Slot[], courses: { timeSlots: Slot[] }[]) =>
    verifiedSlots("me", { uid: "me", revision: 1, freeCells: [mondayCells, 0, 0, 0, 0, 0, 0] }, { sourceRevision: 1, slots }, courses);
  const invalid = expect.objectContaining({ details: expect.objectContaining({ reason: "INVALID_CANDIDATE" }) });

  it("하루 전체 공강을 손실 없이 확인하고 처음·마지막 1분 수업과 겹치면 거절한다", () => {
    const day = s(1, 0, 1440);
    expect(verify(mask(0, 1440), [day], [])).toEqual([day]);
    for (const course of [s(1, 0, 1), s(1, 1439, 1440)]) {
      expect(() => verify(mask(0, 1440), [day], [{ timeSlots: [course] }])).toThrow(invalid);
    }
    expect(verify(mask(0, 1440), [day], [{ timeSlots: [s(2, 0, 1440)] }])).toEqual([day]);
  });

  it("수업 여러 개와 여러 시간대 중 하나만 겹쳐도 거절하고 모두 맞닿으면 허용한다", () => {
    const free = s(1, 600, 690);
    const touching = [{ timeSlots: [s(1, 540, 600), s(3, 600, 690)] }, { timeSlots: [s(1, 690, 750)] }];
    expect(verify(mask(600, 690), [free], touching)).toEqual([free]);
    expect(() => verify(mask(600, 690), [free], [...touching, { timeSlots: [s(5, 600, 690), s(1, 540, 601)] }])).toThrow(invalid);
  });

  it("서로 겹친 수업이 저장돼 있어도 수업이 없는 공강만 허용한다", () => {
    const overlapping = [{ timeSlots: [s(1, 540, 630)] }, { timeSlots: [s(1, 600, 690)] }];
    expect(verify(mask(690, 750), [s(1, 690, 750)], overlapping)).toEqual([s(1, 690, 750)]);
    expect(() => verify(mask(660, 750), [s(1, 660, 750)], overlapping)).toThrow(invalid);
  });
});

describe("BT-056 공강 없음", () => {
  it("선택 원본이 비었거나 없으면 빈 공강이고, 이때 슬롯이 남아 있으면 거절한다", () => {
    for (const timetable of [{ uid: "me", revision: 1 }, { uid: "me", revision: 1, freeCells: [0, 0, 0, 0, 0, 0, 0] }]) {
      expect(verifiedSlots("me", timetable, { sourceRevision: 1, slots: [] }, [])).toEqual([]);
      expect(() => verifiedSlots("me", timetable, { sourceRevision: 1, slots: [s(1, 600, 660)] }, [])).toThrow();
    }
  });

  it("빈 목록이거나 떨어진 30분 칸만 있으면 매칭용 공강이 없다", () => {
    for (const slots of [[], [s(1, 600, 630), s(1, 660, 690)]]) {
      expect(parseSlots({ slots, sourceRevision: 1 }, { revision: 1 })).toEqual([]);
    }
  });

  it.each(VALID_MIN_OVERLAP)("필터 %i분: 내 공강이 없거나 30분 짧으면 NO_FREE_SLOT", async (min) => {
    const you = { settings: on(60), slots: [s(1, 0, 1440)] };
    for (const slots of [[], [s(1, 600, 570 + min)]]) {
      expect(await searchMatches(store({ me: { settings: on(min), slots }, you }), "me", monday(540)))
        .toEqual({ status: "NO_FREE_SLOT", candidates: [] });
    }
  });

  it("상대만 공강이 없으면 OK와 빈 후보로 구분한다", async () => {
    const result = await searchMatches(store({
      me: { settings: on(60), slots: [s(1, 600, 660)] }, you: { settings: on(60), slots: [] },
    }), "me", monday(540));
    expect(result).toEqual({ status: "OK", reference: ref(600, 660), candidates: [] });
  });
});
