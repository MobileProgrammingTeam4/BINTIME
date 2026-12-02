import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { assertFails, initializeTestEnvironment, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { doc, getDoc, setDoc, serverTimestamp } from "firebase/firestore";
import { beforeAll, beforeEach, afterAll, describe, expect, it, vi } from "vitest";
import { RetentionService, type RetentionCursor } from "../src/retention/service";
import { RETENTION_MS } from "../src/retention/policy";
import { RequestService } from "../src/requests/service";
import { RequestMaintenance } from "../src/requests/maintenance";
import { NotificationService } from "../src/notification/service";
import { key } from "../src/requests/contracts";

const projectId = "demo-bintime-retention", app = initializeApp({ projectId }, randomUUID()), db = getFirestore(app);
const NOW = Date.parse("2026-12-02T12:00:00+09:00"), old = Timestamp.fromMillis(NOW - RETENTION_MS);
let env: RulesTestEnvironment, clock = NOW;
const worker = (mode?: string) => new RetentionService(db, mode, () => new Date(clock));
const requestId = (name: string) => key("retention-test", name);
const seedRequest = (name: string, extra = {}) => db.doc(`matchRequests/${requestId(name)}`).set({
  fromUid: "a", toUid: "b", status: "CANCELED", terminalAt: old, ...extra,
});
const seedPush = (id: string, extra = {}) => db.doc(`notificationPushJobs/${id}`).set({
  uid: "a", status: "SENT", terminalAt: old, nextAttemptAt: null, ...extra,
});
describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST)("#176 retention (demo only)", () => {
  beforeAll(async () => {
    if (!/^(127\.0\.0\.1|localhost):/.test(process.env.FIRESTORE_EMULATOR_HOST || "")) throw new Error("local emulator required");
    env = await initializeTestEnvironment({ projectId, firestore: { rules: readFileSync("../firestore.rules", "utf8") } });
  });
  beforeEach(async () => { await env.clearFirestore(); clock = NOW; });
  afterAll(async () => { await env?.cleanup(); await db.terminate(); await deleteApp(app); });

  it("default/unknown log mode changes nothing, and off does not even read", async () => {
    await seedRequest("old");
    await db.doc("notificationPushJobs/legacy").set({ status: "SENT", createdAt: old });
    const before = (await db.doc("notificationPushJobs/legacy").get()).data();
    const page = await worker().runPage();
    expect(page.counts["request:WOULD_DELETE"]).toBe(1);
    expect((await db.doc("notificationPushJobs/legacy").get()).data()).toEqual(before);
    expect((await db.collection("retiredMatchRequests").get()).empty).toBe(true);
    const spy = vi.spyOn(db, "collection");
    await worker("off").runPage(); expect(spy).not.toHaveBeenCalled(); spy.mockRestore();
  });
  it("deletes only terminal pushes after 30 days; leaves inbox, tokens and ongoing jobs intact", async () => {
    for (const status of ["SENT", "FAILED", "SKIPPED", "PENDING", "SENDING"]) await seedPush(status, { status });
    await seedPush("young", { terminalAt: Timestamp.fromMillis(old.toMillis() + 1) });
    await seedPush("in-flight", { nextAttemptAt: old });
    await db.doc("notifications/a/items/SENT").set({ title: "알림" });
    await db.doc("notificationDevices/device").set({ uid: "a" });
    const page = await worker("delete").runPage();
    expect(page.counts["push:DELETED"]).toBe(3);
    expect((await db.collection("notificationPushJobs").get()).size).toBe(4);
    expect((await db.doc("notifications/a/items/SENT").get()).exists).toBe(true);
    expect((await db.doc("notificationDevices/device").get()).exists).toBe(true);
  });
  it("missing legacy terminal time gets a full grace period; malformed time is never inferred", async () => {
    const push = db.doc("notificationPushJobs/legacy");
    await push.set({ status: "FAILED", createdAt: old, updatedAt: old, nextAttemptAt: null });
    expect(await worker("delete").process("push", "legacy")).toBe("BASELINED");
    expect((await push.get()).get("terminalAt").toMillis()).toBe(NOW);
    clock += RETENTION_MS - 1;
    expect(await worker("delete").process("push", "legacy")).toBe("NOT_DUE");
    clock++;
    expect(await worker("delete").process("push", "legacy")).toBe("DELETED");
    await seedRequest("invalid", { terminalAt: null });
    expect(await worker("delete").process("request", requestId("invalid"))).toBe("INVALID_TIME");
  });
  it("legacy requests get a new baseline and malformed IDs never produce identifying receipts", async () => {
    const id = requestId("legacy");
    await db.doc(`matchRequests/${id}`).set({ status: "REJECTED", fromUid: "a", toUid: "b", updatedAt: old });
    expect(await worker("delete").process("request", id)).toBe("BASELINED");
    expect((await db.doc(`matchRequests/${id}`).get()).get("terminalAt").toMillis()).toBe(NOW);
    await db.doc("matchRequests/legacy-user-identifying-id").set({ status: "REJECTED", fromUid: "a", toUid: "b", terminalAt: old });
    expect(await worker("delete").process("request", "legacy-user-identifying-id")).toBe("INVALID_REQUEST_ID");
    expect((await db.collection("retiredMatchRequests").get()).empty).toBe(true);
  });
  it("request cleanup atomically retains only a hash receipt and blocks a late UUID retry", async () => {
    const input = { candidateId: "b", clientRequestId: randomUUID() }, id = key("a", input.clientRequestId);
    await db.doc(`matchRequests/${id}`).set({ status: "REJECTED", fromUid: "a", toUid: "b", terminalAt: old,
      meetingDate: "2026-11-01", purpose: "스터디", startMinute: 600, endMinute: 660 });
    await db.doc(`matchRequestGuards/${key("a", "b")}`).set({ pendingRequestId: id, fromUid: "a", toUid: "b" });
    await db.doc("requestUserGuards/a").set({ cooldownUntil: old, revision: 7 });
    const result = await Promise.all([worker("delete").process("request", id), worker("delete").process("request", id)]);
    expect(result.sort()).toEqual(["DELETED", "MISSING"]);
    expect((await db.doc(`matchRequests/${id}`).get()).exists).toBe(false);
    expect((await db.doc(`retiredMatchRequests/${id}`).get()).data()).toEqual({ purgedAt: Timestamp.fromMillis(NOW) });
    expect((await db.doc(`matchRequestGuards/${key("a", "b")}`).get()).exists).toBe(false);
    expect((await db.doc("requestUserGuards/a").get()).data()).toEqual({ cooldownUntil: old, revision: 7 });
    const resolve = vi.fn();
    await expect(new RequestService(db, { resolve }).create("a", input)).rejects.toMatchObject({ details: { reason: "REQUEST_RETIRED" } });
    expect(resolve).not.toHaveBeenCalled();
  });
  it("newer pair guards, accepted requests and all matches are retained", async () => {
    await seedRequest("old"); await seedRequest("accepted", { status: "ACCEPTED" });
    await seedRequest("pending", { status: "PENDING" });
    await db.doc(`matchRequestGuards/${key("a", "b")}`).set({ pendingRequestId: "newer" });
    await db.doc(`matches/${requestId("accepted")}`).set({ status: "ENDED", participantUids: ["a", "b"], endedAt: old });
    await worker("delete").runPage();
    expect((await db.doc(`matchRequestGuards/${key("a", "b")}`).get()).get("pendingRequestId")).toBe("newer");
    expect((await db.collection("matchRequests").get()).size).toBe(2);
    expect((await db.collection("matches").get()).size).toBe(1);
  });
  it("holds inconsistent terminal requests that still have a linked match", async () => {
    await seedRequest("linked");
    await db.doc("matches/legacy-link").set({ requestId: requestId("linked"), status: "ENDED" });
    expect(await worker("delete").process("request", requestId("linked"))).toBe("MATCH_HOLD");
  });
  it("holds linked and profile reports in either direction, independent of apparent resolution age", async () => {
    await seedRequest("reported");
    await db.doc("reports/direct").set({ matchId: requestId("reported"), status: "RESOLVED", resolvedAt: old });
    expect(await worker("delete").process("request", requestId("reported"))).toBe("REPORT_HOLD");
    await db.doc("reports/direct").delete();
    for (const [reporterUid, targetUid] of [["a", "b"], ["b", "a"]]) {
      await db.doc("reports/profile").set({ reporterUid, targetUid, matchId: null });
      expect(await worker("delete").process("request", requestId("reported"))).toBe("REPORT_HOLD");
    }
    await db.doc("reports/profile").set({ reporterUid: "a", targetUid: "unrelated", matchId: null });
    expect(await worker("delete").process("request", requestId("reported"))).toBe("DELETED");
  });
  it("cursor pages advance past retained records without restarting a finished collection", async () => {
    for (const id of ["a", "b", "c"]) await seedPush(id, { status: "SENDING" });
    await seedRequest("only");
    let cursor: RetentionCursor = {}, total = 0, done = false;
    for (let n = 0; n < 4 && !done; n++) {
      const page = await worker().runPage(cursor, 1); cursor = page.cursor; done = page.done;
      total += page.counts["request:WOULD_DELETE"] || 0;
    }
    expect(done).toBe(true); expect(total).toBe(1);
    await expect(worker().runPage({}, 26)).rejects.toThrow("1..25");
  });
  it("a stale page candidate is re-read before deletion", async () => {
    await seedPush("raced");
    const cleanup = worker("delete"), process = cleanup.process.bind(cleanup);
    vi.spyOn(cleanup, "process").mockImplementationOnce(async (kind, id) => {
      await db.doc("notificationPushJobs/raced").update({ status: "SENDING" });
      return process(kind, id);
    });
    expect((await cleanup.runPage()).counts["push:NOT_TERMINAL"]).toBe(1);
    expect((await db.doc("notificationPushJobs/raced").get()).exists).toBe(true);
  });
  it("terminal timestamps reflect transition time and do not move on idempotent retries", async () => {
    const request = new RequestService(db, { async resolve() {
      return { toUid: "b", purpose: "스터디", meetingDate: "2026-12-03", startMinute: 600, endMinute: 690 };
    } }, () => new Date(clock));
    const created = await request.create("a", { candidateId: "b", clientRequestId: randomUUID() });
    await request.cancel("a", created.id); clock += 1000; await request.cancel("a", created.id);
    expect((await db.doc(`matchRequests/${created.id}`).get()).get("terminalAt").toMillis()).toBe(NOW);
    const expired = requestId("expired");
    await db.doc(`matchRequests/${expired}`).set({ status: "PENDING", fromUid: "b", toUid: "c", meetingDate: "2026-12-01", startMinute: 600, endMinute: 690 });
    await new RequestMaintenance(db, () => new Date(clock)).expire(expired);
    expect((await db.doc(`matchRequests/${expired}`).get()).get("terminalAt").toMillis()).toBe(clock);
    await db.doc("users/a").set({});
    const notices = new NotificationService(db, { sendEachForMulticast: vi.fn() }, () => new Date(clock));
    const id = await notices.emit("a", "test", { type: "message", targetId: "room" });
    await notices.deliver(id); const terminal = (await db.doc(`notificationPushJobs/${id}`).get()).get("terminalAt");
    clock += 1000; await notices.deliver(id);
    expect((await db.doc(`notificationPushJobs/${id}`).get()).get("terminalAt")).toEqual(terminal);
  });
  it("retirement receipts remain server-only under existing default deny rules", async () => {
    const id = requestId("private"); await db.doc(`retiredMatchRequests/${id}`).set({ purgedAt: old });
    const user = env.authenticatedContext("a").firestore();
    await assertFails(getDoc(doc(user, "retiredMatchRequests", id)));
    await assertFails(setDoc(doc(user, "retiredMatchRequests", id), { purgedAt: serverTimestamp() }));
  });
});
