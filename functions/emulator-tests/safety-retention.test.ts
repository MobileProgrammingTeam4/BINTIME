import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import { deleteApp, initializeApp } from "firebase-admin/app";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { assertFails, initializeTestEnvironment, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { doc, getDoc, setDoc, updateDoc } from "firebase/firestore";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { reportKey, ReportService } from "../src/safety/report";
import { ReportResolutionError, ReportResolutionService } from "../src/safety/reportResolution";
import { SafetyRetentionService } from "../src/safety/retention";
import { ReviewService } from "../src/reviews/review";

/**
 * #178 신고 처리와 신고·탈퇴 처리 기록 보관 정리. 로컬 Firestore 에뮬레이터에서만 실행한다.
 *   firebase emulators:exec --project demo-bintime --only firestore,database "npm --prefix functions run test:emulator"
 * 데이터는 모두 합성 fixture 다.
 */
const projectId = "demo-bintime-safety-retention";
const app = initializeApp({ projectId }, `safety-retention-${randomUUID()}`);
const db = getFirestore(app);
const SUBMITTED_AT = Date.parse("2026-12-03T00:00:00.000Z");
const RESOLVED_AT = Date.parse("2026-12-05T00:00:00.000Z");
const ONE_YEAR_LATER = Date.parse("2027-12-05T00:00:00.000Z");
const ME = "u0", OTHER = "u1";
let env: RulesTestEnvironment;

const id = (n: number) => n.toString(16).padStart(64, "0");
const report = (status: string, extra: Record<string, unknown> = {}) => ({
  reporterUid: ME, targetUid: OTHER, matchId: null, reasons: ["SPAM"], detail: "fixture", alsoBlock: false,
  status, createdAt: Timestamp.fromMillis(SUBMITTED_AT), ...extra,
});
const resolved = (status = "RESOLVED", at = RESOLVED_AT) =>
  report(status, { resolutionCode: status === "RESOLVED" ? "WARNED" : "NO_VIOLATION", resolvedAt: Timestamp.fromMillis(at) });
const deletion = (status: string, finishedAt?: number) => ({
  uid: "gone", status, attempts: 1, startedAt: Timestamp.fromMillis(SUBMITTED_AT),
  ...(finishedAt === undefined ? {} : { finishedAt: Timestamp.fromMillis(finishedAt) }),
});
const exists = async (path: string) => (await db.doc(path).get()).exists;

describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST)("#178 신고 처리·보관 정리", () => {
  beforeAll(async () => {
    if (!/^(127\.0\.0\.1|localhost):/.test(process.env.FIRESTORE_EMULATOR_HOST ?? "")) throw new Error("local emulator required");
    env = await initializeTestEnvironment({ projectId,
      firestore: { rules: readFileSync(new URL("../../firestore.rules", import.meta.url), "utf8") } });
  });
  beforeEach(async () => { await env.clearFirestore(); });
  afterAll(async () => { await env?.cleanup(); await deleteApp(app); });

  describe("신고 처리", () => {
    const service = (at = RESOLVED_AT) => new ReportResolutionService(db, () => new Date(at));

    it("접수된 신고를 완료로 바꾸고 서버 시각·처리 코드만 남긴다", async () => {
      await db.doc(`users/${OTHER}`).set({ uid: OTHER }); // 매칭 밖 신고는 대상 사용자 문서가 있어야 한다.
      const reportId = await new ReportService(db, () => new Date(SUBMITTED_AT)).submit(ME, {
        targetUid: OTHER, matchId: null, reasons: ["SPAM"], detail: null, alsoBlock: false });
      expect(reportId).toBe(reportKey(ME, OTHER, null));
      expect(await service().resolve(reportId, "RESOLVED", "WARNED")).toBe("RESOLVED");
      const row = (await db.doc(`reports/${reportId}`).get()).data()!;
      expect(row.status).toBe("RESOLVED");
      expect(row.resolutionCode).toBe("WARNED");
      expect(row.resolvedAt.toMillis()).toBe(RESOLVED_AT);
      expect(Object.keys(row).sort()).toEqual(["alsoBlock", "createdAt", "detail", "matchId", "reasons", "reporterUid",
        "resolutionCode", "resolvedAt", "status", "targetUid"]);
    });

    it("같은 처리를 다시 하면 그대로 두고, 다른 결론으로 바꾸거나 완료 시각을 늦추지 못한다", async () => {
      await db.doc(`reports/${id(1)}`).set(report("SUBMITTED"));
      expect(await service().resolve(id(1), "DISMISSED", "NO_VIOLATION")).toBe("RESOLVED");
      expect(await service(RESOLVED_AT + 86_400_000).resolve(id(1), "DISMISSED", "NO_VIOLATION")).toBe("ALREADY_RESOLVED");
      expect((await db.doc(`reports/${id(1)}`).get()).get("resolvedAt").toMillis()).toBe(RESOLVED_AT);
      await expect(service().resolve(id(1), "DISMISSED", "DUPLICATE")).rejects.toMatchObject({ reason: "CONFLICTING_RESOLUTION" });
      await expect(service().resolve(id(1), "RESOLVED", "WARNED")).rejects.toMatchObject({ reason: "CONFLICTING_RESOLUTION" });
    });

    it("잘못된 입력·없는 신고·모르는 상태는 바꾸지 않는다", async () => {
      await db.doc(`reports/${id(2)}`).set(report("UNDER_REVIEW"));
      const cases: [string, string, string, string][] = [
        ["not-hex", "RESOLVED", "WARNED", "INVALID_REPORT_ID"],
        [id(2), "SUBMITTED", "WARNED", "INVALID_STATUS"],
        [id(2), "RESOLVED", "NO_VIOLATION", "INVALID_CODE"],
        [id(3), "RESOLVED", "WARNED", "NOT_FOUND"],
        [id(2), "RESOLVED", "WARNED", "UNKNOWN_STATUS"],
      ];
      for (const [reportId, status, code, reason] of cases) {
        const error = await service().resolve(reportId, status, code).catch((e) => e);
        expect(error, reason).toBeInstanceOf(ReportResolutionError);
        expect(error.reason).toBe(reason);
      }
      expect((await db.doc(`reports/${id(2)}`).get()).get("status")).toBe("UNDER_REVIEW");
    });

    it("앱 사용자는 신고자여도 처리 상태를 읽거나 바꾸지 못하고, 탈퇴 처리 기록도 읽지 못한다", async () => {
      await env.withSecurityRulesDisabled(async (admin) => {
        await setDoc(doc(admin.firestore(), `reports/${id(4)}`), { ...report("SUBMITTED"), createdAt: new Date(SUBMITTED_AT) });
        await setDoc(doc(admin.firestore(), `accountDeletions/${ME}`), { uid: ME, status: "DONE" });
      });
      const client = env.authenticatedContext(ME, { email: `${ME}@kookmin.ac.kr`, email_verified: true }).firestore();
      await assertFails(getDoc(doc(client, `reports/${id(4)}`)));
      await assertFails(updateDoc(doc(client, `reports/${id(4)}`), { status: "DISMISSED" }));
      await assertFails(getDoc(doc(client, `accountDeletions/${ME}`)));
    });
  });

  describe("보관 정리", () => {
    const seed = async () => {
      await Promise.all([
        db.doc(`reports/${id(10)}`).set(resolved("RESOLVED")),                       // 1년 지남 → 대상
        db.doc(`reports/${id(11)}`).set(resolved("DISMISSED")),                      // 1년 지남 → 대상
        db.doc(`reports/${id(12)}`).set(resolved("RESOLVED", RESOLVED_AT + 1)),      // 1ms 모자람 → 보존
        db.doc(`reports/${id(13)}`).set(report("SUBMITTED")),                        // 처리 전 → 보존
        db.doc(`reports/${id(14)}`).set(report("RESOLVED")),                         // 완료 시각 없음 → 보존
        db.doc("accountDeletions/done-old").set(deletion("DONE", RESOLVED_AT)),      // 1년 지남 → 최소 표시로 줄임(#182)
        db.doc("accountDeletions/done-new").set(deletion("DONE", RESOLVED_AT + 1)),  // 보존
        db.doc("accountDeletions/running").set(deletion("RUNNING")),                 // 보존
        db.doc("accountDeletions/failed").set(deletion("FAILED")),                   // 보존
      ]);
    };
    const run = (mode?: string) => new SafetyRetentionService(db, mode, () => new Date(ONE_YEAR_LATER)).runPage();

    it("기본(log) 모드는 대상만 세고 아무것도 지우거나 바꾸지 않는다", async () => {
      await seed();
      const before = (await db.doc(`reports/${id(10)}`).get()).updateTime;
      const page = await run(undefined);
      expect(page.done).toBe(true);
      expect(page.counts).toEqual({
        "report:WOULD_DELETE": 2, "report:NOT_DUE": 1, "report:UNRESOLVED": 1, "report:INVALID_TIME": 1,
        "deletion:WOULD_MINIMIZE": 1, "deletion:NOT_DUE": 1, "deletion:NOT_DONE": 2,
      });
      expect((await db.doc(`reports/${id(10)}`).get()).updateTime?.isEqual(before!)).toBe(true);
      expect((await db.doc("accountDeletions/done-old").get()).get("attempts")).toBe(1); // log 모드는 줄이지 않는다
    });

    it("delete 모드는 1년이 지난 처리 완료 신고는 지우고, 탈퇴 처리 기록은 최소 표시로 줄인다. 다시 돌려도 결과가 같다", async () => {
      await seed();
      const first = await run("delete");
      expect(first.counts["report:DELETED"]).toBe(2);
      expect(first.counts["deletion:DELETED"] ?? 0).toBe(0);
      expect(first.counts["deletion:MINIMIZED_NOW"]).toBe(1);
      // 시도 횟수·시각·uid 필드는 지우고 "탈퇴함" 표시만 남긴다(#182 안 C)
      expect((await db.doc("accountDeletions/done-old").get()).data()).toEqual({ status: "DONE", minimized: true });
      expect((await db.doc("accountDeletions/done-new").get()).get("attempts")).toBe(1);
      expect(await exists(`reports/${id(10)}`)).toBe(false);
      expect(await exists(`reports/${id(11)}`)).toBe(false);
      for (const kept of [`reports/${id(12)}`, `reports/${id(13)}`, `reports/${id(14)}`, "accountDeletions/done-new",
        "accountDeletions/running", "accountDeletions/failed", "accountDeletions/done-old"]) expect(await exists(kept), kept).toBe(true);
      const second = await run("delete");
      expect(second.counts["report:DELETED"] ?? 0).toBe(0);
      expect(second.counts["deletion:DELETED"] ?? 0).toBe(0);
      expect(second.counts["deletion:MINIMIZED_NOW"] ?? 0).toBe(0);
      expect(second.counts["deletion:MINIMIZED"]).toBe(1);
    });

    it("#182 회귀: 끝난 매칭 → 상대 탈퇴 완료 → 1년 뒤 정리 → 후기 조회·작성이 계속 PARTNER_DELETED", async () => {
      const matchId = "e".repeat(64);
      await db.doc(`matches/${matchId}`).set({ requestId: matchId, participantUids: ["u0", "u1"], purpose: "스터디",
        meetingDate: "2026-11-27", startMinute: 600, endMinute: 690, status: "ENDED", endReason: "AUTO", reviewEligible: true,
        createdAt: Timestamp.fromMillis(SUBMITTED_AT) });
      await db.doc("accountDeletions/u1").set(deletion("DONE", RESOLVED_AT));
      const page = await new SafetyRetentionService(db, "delete", () => new Date(ONE_YEAR_LATER)).runPage();
      expect(page.counts["deletion:MINIMIZED_NOW"]).toBe(1);
      expect((await db.doc("accountDeletions/u1").get()).data()).toEqual({ status: "DONE", minimized: true });
      const reviews = new ReviewService(db, () => new Date(ONE_YEAR_LATER));
      expect((await reviews.get("u0", matchId)).canWrite).toBe(false);
      await expect(reviews.submit("u0", { matchId, satisfaction: "GREAT", keywords: ["ON_TIME"], comment: null }))
        .rejects.toMatchObject({ details: expect.objectContaining({ reason: "PARTNER_DELETED" }) });
    });

    it("off 모드는 읽지도 않는다", async () => {
      await seed();
      expect(await run("off")).toEqual({ cursor: {}, done: false, counts: {} });
    });

    it("페이지 크기만큼 나눠 이어서 보고, 끝난 컬렉션은 다시 시작하지 않는다", async () => {
      await seed();
      const service = new SafetyRetentionService(db, "log", () => new Date(ONE_YEAR_LATER));
      let cursor = {}, pages = 0, seen = 0;
      for (;;) {
        const page = await service.runPage(cursor, 2);
        pages += 1;
        seen += Object.values(page.counts).reduce((a, b) => a + b, 0);
        cursor = page.cursor;
        if (page.done) break;
        expect(pages).toBeLessThan(10);
      }
      expect(seen).toBe(9);
      await expect(service.runPage({}, 26)).rejects.toThrow();
    });

    it("delete 모드여도 처리 전 신고는 지우지 않고, 이미 없는 문서는 MISSING", async () => {
      await db.doc(`reports/${id(20)}`).set(report("SUBMITTED"));
      const service = new SafetyRetentionService(db, "delete", () => new Date(ONE_YEAR_LATER));
      expect(await service.process("report", id(20))).toBe("UNRESOLVED");
      expect(await service.process("report", id(21))).toBe("MISSING");
      expect(await exists(`reports/${id(20)}`)).toBe(true);
    });
  });
});
