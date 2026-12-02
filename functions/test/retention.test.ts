import { Timestamp } from "firebase-admin/firestore";
import { describe, expect, it } from "vitest";
import { retentionDecision, retentionMode, RETENTION_MS } from "../src/retention/policy";

const now = new Date("2026-12-02T12:00:00+09:00"), due = Timestamp.fromMillis(now.getTime() - RETENTION_MS);
describe("#176 D retention decisions", () => {
  it.each([undefined, "", "typo", "DELETE"])("unknown mode %s is read-only", value => expect(retentionMode(value)).toBe("log"));
  it("only explicit delete/off enables those modes", () => {
    expect(retentionMode("delete")).toBe("delete"); expect(retentionMode("off")).toBe("off");
  });
  it.each(["SENT", "FAILED", "SKIPPED"])("push %s is due exactly 30 days after final processing", status => {
    expect(retentionDecision("push", { status, terminalAt: due, nextAttemptAt: null }, now)).toBe("DUE");
    expect(retentionDecision("push", { status, terminalAt: Timestamp.fromMillis(due.toMillis() + 1) }, now)).toBe("NOT_DUE");
  });
  it.each(["CANCELED", "REJECTED"])("request %s expires at 30 days", status => {
    expect(retentionDecision("request", { status, terminalAt: due }, now)).toBe("DUE");
  });
  it.each(["PENDING", "SENDING", "ACCEPTED", "UNKNOWN"])("nonterminal %s never expires by age", status => {
    for (const kind of ["push", "request"] as const)
      expect(retentionDecision(kind, { status, terminalAt: due }, now)).toBe("NOT_TERMINAL");
  });
  it("push deadline/creation/update times cannot serve as a retention clock", () => {
    expect(retentionDecision("push", { status: "SENT", expiresAt: due, createdAt: due, updatedAt: due }, now)).toBe("NEEDS_BASELINE");
  });
  it("a terminal push with an outstanding retry is held", () => {
    expect(retentionDecision("push", { status: "FAILED", terminalAt: due, nextAttemptAt: due }, now)).toBe("IN_FLIGHT");
  });
  it.each([null, 0, "2026-01-01", {}])("invalid terminal timestamp %j is held", terminalAt => {
    expect(retentionDecision("request", { status: "REJECTED", terminalAt }, now)).toBe("INVALID_TIME");
  });
  it("future terminal timestamps and invalid clocks cannot permit deletion", () => {
    expect(retentionDecision("request", { status: "CANCELED", terminalAt: Timestamp.fromMillis(now.getTime() + 1) }, now)).toBe("NOT_DUE");
    expect(retentionDecision("request", { status: "CANCELED", terminalAt: due }, new Date(NaN))).toBe("INVALID_TIME");
  });
});
