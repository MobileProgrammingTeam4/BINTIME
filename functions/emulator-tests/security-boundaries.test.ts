import { readFileSync } from "node:fs";
import { initializeTestEnvironment, assertFails, assertSucceeds, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { doc, getDoc, setDoc, updateDoc, deleteDoc, writeBatch, serverTimestamp } from "firebase/firestore";
import { afterAll, beforeAll, beforeEach, describe, it } from "vitest";

const projectId = "demo-bintime-security-059";
let env: RulesTestEnvironment;
const internal = ["matchRequestGuards", "requestUserGuards", "matchCleanupJobs", "roomStateJobs", "chatLinkJobs",
  "chatLeaveJobs", "chatPairs", "notificationDevices", "notificationPushJobs", "availabilityNotificationJobs",
  "accountDeletions", "aiUsage", "matchScores", "placeRecommendations", "reviews", "reports"];

describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST)("BT-059 server ownership boundaries", () => {
  beforeAll(async () => {
    if (!/^(127\.0\.0\.1|localhost):/.test(process.env.FIRESTORE_EMULATOR_HOST || "")) throw new Error("local emulator required");
    env = await initializeTestEnvironment({ projectId,
      firestore: { rules: readFileSync(new URL("../../firestore.rules", import.meta.url), "utf8") } });
  });
  beforeEach(async () => {
    await env.clearFirestore();
    await env.withSecurityRulesDisabled(async context => {
      const db = context.firestore();
      await Promise.all(internal.map(path => setDoc(doc(db, path, "a"), { uid: "a", status: "PENDING" })));
      await setDoc(doc(db, "matches/m"), { participantUids: ["a", "b"], status: "ACTIVE" });
      await setDoc(doc(db, "matchRequests/r"), { fromUid: "a", toUid: "b", status: "PENDING" });
      await setDoc(doc(db, "chatRoomLinks/room"), { participantUids: ["a", "b"] });
      await setDoc(doc(db, "notificationSettings/a"), { message: true });
      await setDoc(doc(db, "notifications/a/items/n"), { type: "request", targetId: "r", readAt: null });
    });
  });
  afterAll(async () => { await env?.cleanup(); });

  it.each(internal)("%s refuses all client CRUD including a forged owner", async path => {
    for (const context of [env.unauthenticatedContext(), env.authenticatedContext("a"), env.authenticatedContext("outsider")]) {
      const db = context.firestore(), ref = doc(db, path, "a");
      await assertFails(getDoc(ref));
      await assertFails(setDoc(doc(db, path, "new"), { uid: "a" }));
      await assertFails(updateDoc(ref, { status: "DONE" }));
      await assertFails(deleteDoc(ref));
    }
  });
  it.each(["matches/m", "matchRequests/r", "chatRoomLinks/room"])("%s allows participants to read but never change state", async path => {
    for (const uid of ["a", "b"]) {
      const db = env.authenticatedContext(uid).firestore(), ref = doc(db, path);
      await assertSucceeds(getDoc(ref));
      await assertFails(updateDoc(ref, { status: "ENDED", participantUids: [uid] }));
      await assertFails(deleteDoc(ref));
      await assertFails(setDoc(doc(db, path.split("/")[0], "forged"), { fromUid: uid, toUid: "b", participantUids: [uid, "b"] }));
    }
    for (const context of [env.unauthenticatedContext(), env.authenticatedContext("outsider")]) {
      await assertFails(getDoc(doc(context.firestore(), path)));
      await assertFails(updateDoc(doc(context.firestore(), path), { status: "ACCEPTED" }));
    }
  });
  it("notification readAt permission cannot be combined with target/owner changes in a batch", async () => {
    const db = env.authenticatedContext("a").firestore(), ref = doc(db, "notifications/a/items/n");
    await assertSucceeds(updateDoc(ref, { readAt: serverTimestamp() }));
    const batch = writeBatch(db);
    batch.update(ref, { readAt: serverTimestamp(), targetId: "other", uid: "outsider" });
    await assertFails(batch.commit());
    const outsider = env.authenticatedContext("outsider").firestore();
    await assertFails(updateDoc(doc(outsider, "notifications/a/items/n"), { readAt: serverTimestamp() }));
    await assertFails(getDoc(doc(outsider, "notificationSettings/a")));
    await assertSucceeds(getDoc(doc(db, "notificationSettings/a")));
    await assertFails(updateDoc(doc(db, "notificationSettings/a"), { message: false }));
  });
});
