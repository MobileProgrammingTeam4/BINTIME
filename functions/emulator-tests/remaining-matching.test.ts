import { readFileSync } from "node:fs";
import { randomUUID } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getFirestore } from "firebase-admin/firestore";
import { initializeTestEnvironment, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { beforeAll, beforeEach, afterAll, describe, it, expect } from "vitest";
import { FirestoreMatchStore, searchMatches } from "../src/matching/search";
import { SearchCandidateResolver } from "../src/requests/candidates";
import { RequestService } from "../src/requests/service";

const projectId = "demo-bintime-remaining-170";
const app = initializeApp({ projectId }, randomUUID()), db = getFirestore(app);
const now = () => new Date("2026-12-01T12:00:00+09:00");
const service = () => new RequestService(db, new SearchCandidateResolver(db), now);
const search = () => searchMatches(new FirestoreMatchStore(db), "a", now());
let env: RulesTestEnvironment;
const busy = (uid: string, startMinute = 840, endMinute = 900) => db.doc("matches/booked").set({
  participantUids: [uid, "third"], status: "ACTIVE", meetingDate: "2026-12-01", startMinute, endMinute,
});
describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST)("#170 actual search and request transactions", () => {
  beforeAll(async () => {
    if (!/^(127\.0\.0\.1|localhost):/.test(process.env.FIRESTORE_EMULATOR_HOST || "")) throw Error("local emulator required");
    env = await initializeTestEnvironment({ projectId, firestore: { rules: readFileSync("../firestore.rules", "utf8") } });
  });
  beforeEach(async () => {
    await env.clearFirestore();
    let bits = 0; for (let slot = 26; slot < 34; slot++) bits += 2 ** slot;
    for (let slot = 36; slot < 42; slot++) bits += 2 ** slot;
    for (const uid of ["a", "b"]) {
      await db.doc(`users/${uid}`).set({ profileCompleted: true });
      await db.doc(`publicProfiles/${uid}`).set({ uid, nickname: uid });
      await db.doc(`matchSettings/${uid}`).set({ isMatching: true, minOverlapMinutes: 60, purposes: [] });
      await db.doc(`timetables/${uid}`).set({ uid, revision: 1, freeCells: [0, bits, 0, 0, 0, 0, 0] });
      await db.doc(`availability/${uid}`).set({ sourceRevision: 1, slots: [
        { dayOfWeek: 2, startMinute: 780, endMinute: 1020 }, { dayOfWeek: 2, startMinute: 1080, endMinute: 1260 },
      ] });
    }
    await busy("a");
  });
  afterAll(async () => { await env?.cleanup(); await db.terminate(); await deleteApp(app); });
  it.each([[60, 780, 840], [90, 900, 1020], [120, 900, 1020], [150, 1080, 1260], [180, 1080, 1260]])(
    "minimum %i uses the same %i~%i in search and creation", async (minimum, startMinute, endMinute) => {
      await db.doc("matchSettings/a").update({ minOverlapMinutes: minimum });
      const before = (await db.doc("availability/a").get()).data();
      const result = await search();
      expect(result.candidates[0]).toMatchObject({ startMinute, endMinute });
      const created = await service().create("a", { candidateId: "b", clientRequestId: randomUUID() });
      expect(created).toMatchObject({ startMinute, endMinute });
      expect((await db.doc("availability/a").get()).data()).toEqual(before);
      expect((await db.doc("matches/booked").get()).data()).toMatchObject({ startMinute: 840, endMinute: 900, status: "ACTIVE" });
    });
  it("acceptance reserves another segment, ending releases it without rewriting weekly sources", async () => {
    const created = await service().create("a", { candidateId: "b", clientRequestId: randomUUID() });
    await service().respond("b", { requestId: created.id, action: "ACCEPTED" });
    expect((await search()).candidates[0]).toMatchObject({ startMinute: 900, endMinute: 1020 });
    // A synthetic ENDED state models the result of the separately tested end service, not a client write.
    await db.doc(`matches/${created.id}`).update({ status: "ENDED" });
    expect((await search()).candidates[0]).toMatchObject({ startMinute: 780, endMinute: 840 });
    expect((await db.doc(`matchRequests/${created.id}`).get()).data()).toMatchObject({ startMinute: 780, endMinute: 840, status: "ACCEPTED" });
  });
  it("recipient occupancy is subtracted before overlap, and empty candidate results do not advance my reference", async () => {
    await busy("b", 780, 810);
    const result = await search();
    expect(result).toMatchObject({ status: "OK", reference: { startMinute: 780, endMinute: 1020 } });
    expect(result.candidates[0]).toMatchObject({ startMinute: 810, endMinute: 1020 });
    await busy("a");
    await db.doc("matches/recipient").set({ participantUids: ["b", "third"], status: "ACTIVE", meetingDate: "2026-12-01", startMinute: 780, endMinute: 840 });
    expect(await search()).toMatchObject({ status: "OK", reference: { startMinute: 780, endMinute: 840 }, candidates: [] });
  });
  it("a stale displayed time cannot silently create a different appointment, but UUID retries keep their first result", async () => {
    const s = service();
    const draft = { candidateId: "b", clientRequestId: randomUUID(), expectedTime: {
      meetingDate: "2026-12-01", startMinute: 780, endMinute: 840,
    } };
    await db.doc("matches/recipient").set({ participantUids: ["b", "third"], status: "ACTIVE", meetingDate: "2026-12-01", startMinute: 780, endMinute: 810 });
    // The old reference now has only 30 minutes for this candidate, so no new request is made.
    await expect(s.create("a", draft)).rejects.toBeDefined();
    expect((await db.collection("matchRequests").get()).empty).toBe(true);
    await db.doc("matches/recipient").delete();
    await db.doc("matchSettings/a").update({ minOverlapMinutes: 90 });
    await expect(s.create("a", draft)).rejects.toMatchObject({ details: { reason: "CANDIDATE_CHANGED" } });
    expect((await db.collection("matchRequests").get()).empty).toBe(true);
    await db.doc("matchSettings/a").update({ minOverlapMinutes: 60 });
    const first = await s.create("a", draft);
    await busy("a", 780, 1020);
    expect(await s.create("a", draft)).toEqual(first);
  });
  it.each(["840", 840.5, -1, 900, 1441])(
    "corrupt candidate occupancy (%s) excludes only that candidate and cannot create a request", async startMinute => {
      for (const collection of ["users", "publicProfiles", "matchSettings", "timetables", "availability"]) {
        const source = (await db.doc(`${collection}/b`).get()).data()!;
        await db.doc(`${collection}/c`).set({ ...source, ...(collection === "timetables" ? { uid: "c" } : {}) });
      }
      await db.doc("matches/corrupt").set({ participantUids: ["b", "third"], status: "ACTIVE",
        meetingDate: "2026-12-01", startMinute, endMinute: 900 });
      const result = await search();
      expect(result.status).toBe("OK");
      expect(result.candidates.map(candidate => candidate.candidateId)).toEqual(["c"]);
      await expect(service().create("a", { candidateId: "b", clientRequestId: randomUUID() })).rejects.toThrow("Invalid confirmed match time");
      expect((await db.collection("matchRequests").get()).empty).toBe(true);
    });
  it("corrupt own occupancy still fails closed instead of treating booked time as free", async () => {
    await busy("a", 900, 840);
    await expect(search()).rejects.toThrow("Invalid confirmed match time");
    await expect(service().create("a", { candidateId: "b", clientRequestId: randomUUID() })).rejects.toThrow("Invalid confirmed match time");
    expect((await db.collection("matchRequests").get()).empty).toBe(true);
  });
  it("ENDED rows read through the existing index do not occupy time or trigger ACTIVE validation", async () => {
    await db.doc("matches/booked").update({ status: "ENDED", startMinute: "legacy" });
    expect(await search()).toMatchObject({ status: "OK", reference: { startMinute: 780, endMinute: 1020 } });
    expect(await service().create("a", { candidateId: "b", clientRequestId: randomUUID() }))
      .toMatchObject({ startMinute: 780, endMinute: 1020 });
  });
  it("Firestore failures are not converted to a successful empty candidate result", async () => {
    const backing = new FirestoreMatchStore(db);
    const confirmed = backing.confirmed.bind(backing);
    backing.confirmed = async (uid, time) => {
      if (uid === "b") throw new Error("Firestore unavailable");
      return confirmed(uid, time);
    };
    await expect(searchMatches(backing, "a", now())).rejects.toThrow("Firestore unavailable");
  });
  it("acceptance rejects corrupt ACTIVE time and preserves the PENDING snapshot", async () => {
    const created = await service().create("a", { candidateId: "b", clientRequestId: randomUUID() });
    const before = (await db.doc(`matchRequests/${created.id}`).get()).data();
    await db.doc("matches/corrupt").set({ participantUids: ["b", "third"], status: "ACTIVE",
      meetingDate: "2026-12-01", startMinute: "bad", endMinute: 900 });
    await expect(service().respond("b", { requestId: created.id, action: "ACCEPTED" }))
      .rejects.toMatchObject({ code: "data-loss", details: { reason: "INVALID_MATCH" } });
    expect((await db.doc(`matchRequests/${created.id}`).get()).data()).toEqual(before);
    expect((await db.doc(`matches/${created.id}`).get()).exists).toBe(false);
  });
});
