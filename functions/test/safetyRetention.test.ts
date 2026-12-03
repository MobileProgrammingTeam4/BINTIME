import { Timestamp } from "firebase-admin/firestore";
import { describe, expect, it } from "vitest";
import { RESOLUTION_CODES } from "../src/safety/reportResolution";
import { oneYearAfter, safetyRetentionDecision, safetyRetentionMode } from "../src/safety/retention";

/** #178 신고·탈퇴 처리 기록 보관 판정(순수 함수). */
const at = (iso: string) => Timestamp.fromDate(new Date(iso));
const RESOLVED_AT = "2026-12-03T00:00:00.000Z";

describe("#178 보관 판정", () => {
  it("모드는 기본 log, off·delete 는 정확한 값일 때만", () => {
    expect(safetyRetentionMode(undefined)).toBe("log");
    expect(safetyRetentionMode("")).toBe("log");
    expect(safetyRetentionMode("DELETE")).toBe("log");
    expect(safetyRetentionMode("delete")).toBe("delete");
    expect(safetyRetentionMode("off")).toBe("off");
  });

  it("1년은 달력 기준이고 윤일은 다음 해 3월 1일", () => {
    expect(new Date(oneYearAfter(new Date(RESOLVED_AT))).toISOString()).toBe("2027-12-03T00:00:00.000Z");
    expect(new Date(oneYearAfter(new Date("2028-02-29T09:00:00.000Z"))).toISOString()).toBe("2029-03-01T09:00:00.000Z");
  });

  it.each(["RESOLVED", "DISMISSED"])("%s 신고는 1년 직전 보존, 1년이 되는 순간부터 대상", (status) => {
    const row = { status, resolvedAt: at(RESOLVED_AT) };
    expect(safetyRetentionDecision("report", row, new Date("2027-12-02T23:59:59.999Z"))).toBe("NOT_DUE");
    expect(safetyRetentionDecision("report", row, new Date("2027-12-03T00:00:00.000Z"))).toBe("DUE");
  });

  it("처리 전(SUBMITTED) 신고는 오래돼도 보존", () => {
    expect(safetyRetentionDecision("report", { status: "SUBMITTED", createdAt: at("2020-01-01T00:00:00Z") },
      new Date("2030-01-01T00:00:00Z"))).toBe("UNRESOLVED");
  });

  it("상태·시각이 이상하면 지우지 않는다(생성 시각으로 소급하지 않음)", () => {
    const later = new Date("2030-01-01T00:00:00Z");
    expect(safetyRetentionDecision("report", { status: "CLOSED", resolvedAt: at(RESOLVED_AT) }, later)).toBe("UNKNOWN_STATUS");
    expect(safetyRetentionDecision("report", { status: "RESOLVED", createdAt: at("2020-01-01T00:00:00Z") }, later)).toBe("INVALID_TIME");
    expect(safetyRetentionDecision("report", { status: "RESOLVED", resolvedAt: "2020-01-01" }, later)).toBe("INVALID_TIME");
    expect(safetyRetentionDecision("report", { status: "RESOLVED", resolvedAt: at(RESOLVED_AT) }, new Date(NaN))).toBe("INVALID_TIME");
  });

  it("탈퇴 기록: DONE 만 finishedAt 기준 1년, RUNNING·FAILED 는 보존", () => {
    const later = new Date("2030-01-01T00:00:00Z");
    expect(safetyRetentionDecision("deletion", { status: "DONE", finishedAt: at(RESOLVED_AT) }, new Date("2027-12-02T23:59:59.999Z"))).toBe("NOT_DUE");
    expect(safetyRetentionDecision("deletion", { status: "DONE", finishedAt: at(RESOLVED_AT) }, new Date("2027-12-03T00:00:00.000Z"))).toBe("DUE");
    expect(safetyRetentionDecision("deletion", { status: "RUNNING", startedAt: at("2020-01-01T00:00:00Z") }, later)).toBe("NOT_DONE");
    expect(safetyRetentionDecision("deletion", { status: "FAILED" }, later)).toBe("NOT_DONE");
    expect(safetyRetentionDecision("deletion", { status: "DONE" }, later)).toBe("INVALID_TIME");
    expect(safetyRetentionDecision("deletion", { status: "WEIRD", finishedAt: at(RESOLVED_AT) }, later)).toBe("UNKNOWN_STATUS");
    // #182: 이미 최소 표시로 줄인 기록은 다시 처리하지 않는다
    expect(safetyRetentionDecision("deletion", { status: "DONE", minimized: true }, later)).toBe("MINIMIZED");
  });

  it("처리 코드는 상태별로 나뉘고 겹치지 않는다", () => {
    const resolved = new Set(RESOLUTION_CODES.RESOLVED);
    expect(RESOLUTION_CODES.DISMISSED.some((c) => resolved.has(c))).toBe(false);
  });
});
