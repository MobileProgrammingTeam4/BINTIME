import { describe, expect, it } from "vitest";
import { isPurgeMinute, judgeRoom, parsePurgeMode, PURGE_AFTER_MILLIS, reportIds, type RoomFacts } from "../src/chat/purge";
import { reportKey } from "../src/safety/report";

/** #175 판정 순수 함수. 실제 Firestore·RTDB 동작은 emulator-tests/chat-purge.test.ts 에서 확인한다. */
const room = "a".repeat(64), left = Date.parse("2026-11-01T00:00:00Z"), due = left + PURGE_AFTER_MILLIS;
const facts = (patch: Partial<RoomFacts> = {}): RoomFacts => ({
  roomId: room, linkParticipants: [], linkArchived: true, bothLeftAtMs: left, updatedAtMs: left, purgeStarted: false,
  pairUids: ["u0", "u1"], pendingMatchId: null, leaseUntilMs: null, members: [], controlArchived: true, messagesExist: true,
  matches: [{ status: "ENDED", createdAtMs: left - 60_000, updatedAtMs: left - 60_000 }], reported: false, ...patch,
});

describe("#175 채팅방 정리 판정", () => {
  it("모드: delete·off 만 그대로, 없거나 잘못된 값은 log", () => {
    expect(parsePurgeMode("delete")).toBe("delete");
    expect(parsePurgeMode(" OFF ")).toBe("off");
    expect(parsePurgeMode("log")).toBe("log");
    expect(parsePurgeMode(undefined)).toBe("log");
    expect(parsePurgeMode("true")).toBe("log");
  });

  it("정각(서울)에만 돈다", () => {
    expect(isPurgeMinute(new Date("2026-12-03T03:00:30Z"))).toBe(true);
    expect(isPurgeMinute(new Date("2026-12-03T03:05:00Z"))).toBe(false);
  });

  it("둘 다 나간 지 정확히 30일이면 대상, 1ms 전이면 NOT_DUE", () => {
    expect(judgeRoom(facts(), due)).toEqual({ ok: true, resume: false, referenceMs: left });
    expect(judgeRoom(facts(), due - 1)).toEqual({ ok: false, reason: "NOT_DUE" });
  });

  it("bothLeftAt 이 없으면 updatedAt(탈퇴 경로·이전 데이터), 둘 다 없으면 NOT_DUE", () => {
    expect(judgeRoom(facts({ bothLeftAtMs: null, updatedAtMs: left + 1000 }), due)).toEqual({ ok: false, reason: "NOT_DUE" });
    expect(judgeRoom(facts({ bothLeftAtMs: null }), due)).toMatchObject({ ok: true, referenceMs: left });
    expect(judgeRoom(facts({ bothLeftAtMs: null, updatedAtMs: null }), due + 1)).toEqual({ ok: false, reason: "NOT_DUE" });
  });

  it("한 명이라도 남았거나 보관되지 않았거나 키·참여자가 잘못된 방은 INVALID_ROOM / MEMBERS", () => {
    expect(judgeRoom(facts({ linkParticipants: ["u1"] }), due)).toEqual({ ok: false, reason: "INVALID_ROOM" });
    expect(judgeRoom(facts({ linkArchived: false }), due)).toEqual({ ok: false, reason: "INVALID_ROOM" });
    expect(judgeRoom(facts({ roomId: "old-test-room" }), due)).toEqual({ ok: false, reason: "INVALID_ROOM" });
    expect(judgeRoom(facts({ pairUids: ["u0"] }), due)).toEqual({ ok: false, reason: "INVALID_ROOM" });
    expect(judgeRoom(facts({ members: ["u1"] }), due)).toEqual({ ok: false, reason: "MEMBERS" });
    expect(judgeRoom(facts({ controlArchived: false }), due)).toEqual({ ok: false, reason: "MEMBERS" });
  });

  it("ACTIVE 약속, 기준 시각 뒤에 생기거나 바뀐 약속, 잠금, 신고는 건너뛴다", () => {
    expect(judgeRoom(facts({ matches: [{ status: "ACTIVE", createdAtMs: left - 1, updatedAtMs: left - 1 }] }), due))
      .toEqual({ ok: false, reason: "ACTIVE_MATCH" });
    expect(judgeRoom(facts({ matches: [{ status: "ENDED", createdAtMs: left + 1, updatedAtMs: left + 1 }] }), due))
      .toEqual({ ok: false, reason: "REUSED" });
    expect(judgeRoom(facts({ matches: [{ status: "ENDED", createdAtMs: left - 1, updatedAtMs: left + 1 }] }), due))
      .toEqual({ ok: false, reason: "REUSED" });
    expect(judgeRoom(facts({ pendingMatchId: "m2" }), due)).toEqual({ ok: false, reason: "LOCKED" });
    expect(judgeRoom(facts({ leaseUntilMs: due + 1 }), due)).toEqual({ ok: false, reason: "LOCKED" });
    expect(judgeRoom(facts({ leaseUntilMs: due - 1 }), due)).toMatchObject({ ok: true });
    expect(judgeRoom(facts({ reported: true }), due)).toEqual({ ok: false, reason: "REPORTED" });
  });

  it("시작 표시가 있고 메시지가 이미 지워졌으면 남은 정리만(resume). 잠금은 그래도 지킨다", () => {
    const gone = facts({ purgeStarted: true, messagesExist: false, controlArchived: false, reported: true });
    expect(judgeRoom(gone, due)).toEqual({ ok: true, resume: true, referenceMs: left });
    expect(judgeRoom({ ...gone, pendingMatchId: "m2" }, due)).toEqual({ ok: false, reason: "LOCKED" });
    // 메시지가 남아 있으면(②가 안 됨) 처음부터 다시 판정한다.
    expect(judgeRoom(facts({ purgeStarted: true, reported: true }), due)).toEqual({ ok: false, reason: "REPORTED" });
  });

  it("신고 문서 ID: 2방향 × (각 matchId + 매칭 없는 신고)", () => {
    const ids = reportIds(["u0", "u1"], ["m1", "m2", "m1"]);
    expect(ids).toHaveLength(6);
    for (const m of ["m1", "m2", null]) {
      expect(ids).toContain(reportKey("u0", "u1", m));
      expect(ids).toContain(reportKey("u1", "u0", m));
    }
  });
});
