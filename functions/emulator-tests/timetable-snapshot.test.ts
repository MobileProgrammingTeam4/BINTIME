import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import { deleteApp, initializeApp } from "firebase-admin/app";
import { getDatabase } from "firebase-admin/database";
import { getFirestore } from "firebase-admin/firestore";
import { assertSucceeds, initializeTestEnvironment, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { doc, getDoc, serverTimestamp, writeBatch } from "firebase/firestore";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { ChatLinkService } from "../src/chat/link";
import { RoomStateService } from "../src/chat/roomState";
import { FirestoreMatchStore, searchMatches } from "../src/matching/search";
import { SearchCandidateResolver } from "../src/requests/candidates";
import { MatchEndService } from "../src/requests/endMatch";
import { RequestService } from "../src/requests/service";

// BT-056(BT-047 d·e·f): 시간표는 앱과 같이 Rules를 거쳐 저장하고, 요청·검색·채팅은 실제 서버 코드를 쓴다.
// 다른 파일의 초기화와 겹치지 않는 로컬 demo 프로젝트. 운영 Firebase/Gemini는 호출하지 않는다.
const projectId = "demo-bintime-timetable-snapshot";
const app = initializeApp({ projectId, databaseURL: `http://${process.env.FIREBASE_DATABASE_EMULATOR_HOST ?? "127.0.0.1:9000"}?ns=${projectId}` },
  `timetable-snapshot-${randomUUID()}`);
const db = getFirestore(app), rtdb = getDatabase(app);
const initial = Date.parse("2026-11-11T09:00:00+09:00"); // 수요일. 공강은 다음 날(목요일)에 둔다.
let clock = initial, env: RulesTestEnvironment;
const now = () => new Date(clock);
const requests = new RequestService(db, new SearchCandidateResolver(db), now);
const linker = new ChatLinkService(db, rtdb, now);

interface Slot { dayOfWeek: number; startMinute: number; endMinute: number }
const thursday = (startMinute: number, endMinute: number): Slot => ({ dayOfWeek: 4, startMinute, endMinute });
const OLD = thursday(600, 690), MOVED = thursday(780, 900);
const snapshot = { meetingDate: "2026-11-12", dayOfWeek: 4, startMinute: 600, endMinute: 690, overlapMinutes: 90 };
const uids = ["sender", "receiver", "third"];
const cells = (slots: Slot[]) => {
  const masks = [0, 0, 0, 0, 0, 0, 0];
  for (const s of slots) masks[s.dayOfWeek - 1] += 2 ** (s.endMinute / 30) - 2 ** (s.startMinute / 30);
  return masks;
};
const client = (uid: string) => env.authenticatedContext(uid).firestore();

/** 앱의 시간표 저장과 같은 문서: revision+1·공강 원본·availability(와 추가한 수업)를 한 번에 쓴다. */
async function changeTimetable(uid: string, free: Slot[], course?: Slot) {
  const revision = (await db.doc(`timetables/${uid}`).get()).get("revision") + 1;
  const firestore = client(uid), batch = writeBatch(firestore);
  batch.set(doc(firestore, `timetables/${uid}`), { uid, revision, freeCells: cells(free), updatedAt: serverTimestamp() }, { merge: true });
  batch.set(doc(firestore, `availability/${uid}`), { sourceRevision: revision, slots: free, updatedAt: serverTimestamp() });
  if (course) {
    const courseId = `course-${revision}`;
    batch.set(doc(firestore, `timetables/${uid}/courses/${courseId}`), { courseId, name: "새 수업", timeSlots: [course],
      createdAt: serverTimestamp(), updatedAt: serverTimestamp() });
  }
  await assertSucceeds(batch.commit());
}

const create = (from = "sender", to = "receiver") => requests.create(from, { candidateId: to, clientRequestId: randomUUID() });
const accept = (requestId: string) => requests.respond("receiver", { requestId, action: "ACCEPTED" });
const search = (uid: string) => searchMatches(new FirestoreMatchStore(db), uid, now());
const found = async (uid: string, candidateId: string) => (await search(uid)).candidates.find(c => c.candidateId === candidateId);
/** 문서가 없으면 undefined 끼리 비교해 통과하는 일이 없도록 실패시킨다. */
async function read(path: string) {
  const data = (await db.doc(path).get()).data();
  if (!data) throw new Error(`missing document: ${path}`);
  return data;
}

describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST || !process.env.FIREBASE_DATABASE_EMULATOR_HOST)("BT-056 시간표 변경과 요청·매칭·채팅 스냅샷", () => {
  beforeAll(async () => {
    for (const host of [process.env.FIRESTORE_EMULATOR_HOST, process.env.FIREBASE_DATABASE_EMULATOR_HOST]) {
      if (!/^(127\.0\.0\.1|localhost):\d+$/.test(host ?? "")) throw new Error("local emulators required");
    }
    const [host, port] = process.env.FIREBASE_DATABASE_EMULATOR_HOST!.split(":");
    env = await initializeTestEnvironment({ projectId,
      firestore: { rules: readFileSync(new URL("../../firestore.rules", import.meta.url), "utf8") },
      database: { host, port: Number(port), rules: readFileSync(new URL("../../database.rules.json", import.meta.url), "utf8") } });
  });
  beforeEach(async () => {
    clock = initial;
    await env.clearFirestore(); await env.clearDatabase();
    const batch = db.batch();
    for (const uid of uids) {
      batch.set(db.doc(`users/${uid}`), { profileCompleted: true });
      batch.set(db.doc(`publicProfiles/${uid}`), { uid, nickname: uid });
      batch.set(db.doc(`matchSettings/${uid}`), { isMatching: true, minOverlapMinutes: 60, purposes: [] });
      batch.set(db.doc(`timetables/${uid}`), { uid, revision: 1, freeCells: cells([OLD]) });
      batch.set(db.doc(`availability/${uid}`), { sourceRevision: 1, slots: [OLD] });
    }
    await batch.commit();
  });
  afterAll(async () => { await env?.cleanup(); await db.terminate(); await deleteApp(app); });

  it("d: 수신자가 수업·공강을 바꿔도 대기 요청 문서는 그대로이고 양측이 같은 값을 읽는다", async () => {
    const { id } = await create();
    const before = await read(`matchRequests/${id}`);
    expect(before).toMatchObject({ ...snapshot, status: "PENDING" });

    await changeTimetable("receiver", [MOVED], OLD);

    expect(await read("availability/receiver")).toMatchObject({ sourceRevision: 2, slots: [MOVED] });
    expect(await read(`matchRequests/${id}`)).toEqual(before);
    for (const uid of ["sender", "receiver"]) {
      const seen = await assertSucceeds(getDoc(doc(client(uid), "matchRequests", id)));
      expect(seen.data()).toMatchObject({ ...snapshot, status: "PENDING" });
    }
  });

  it("e: 요청 시간에 양측이 수업을 넣은 뒤 수락해도 매칭 시간은 요청 스냅샷과 같다", async () => {
    const { id } = await create();
    for (const uid of ["sender", "receiver"]) await changeTimetable(uid, [], OLD);

    expect(await accept(id)).toMatchObject({ ...snapshot, status: "ACCEPTED" });

    expect(await read(`matchRequests/${id}`)).toMatchObject({ ...snapshot, status: "ACCEPTED" });
    expect(await read(`matches/${id}`)).toMatchObject({ ...snapshot, requestId: id, status: "ACTIVE",
      participantUids: ["sender", "receiver"] });
    expect(await search("sender")).toEqual({ status: "NO_FREE_SLOT", candidates: [] });
  });

  it("f: 매칭 후 시간표를 바꾸고 채팅을 처음 연결해도 매칭 시간은 그대로다", async () => {
    const { id } = await create();
    await accept(id);
    const before = await read(`matches/${id}`);
    for (const uid of ["sender", "receiver"]) await changeTimetable(uid, [MOVED], OLD);
    expect(await read(`matches/${id}`)).toEqual(before);

    expect(await linker.link(id, "sender")).toEqual({ matchId: id, chatRoomId: id, chatReady: true });

    // 연결은 채팅 상태와 수정 시각만 바꾼다.
    expect(await read(`matches/${id}`)).toEqual({ ...before, chatRoomId: id, chatReady: true, updatedAt: expect.anything() });
    expect((await rtdb.ref(`chatRooms/${id}/members`).get()).numChildren()).toBe(2);
  });

  it("f: 연결된 채팅의 메시지·안읽음·권한은 시간표를 바꿔도 유지된다", async () => {
    const { id } = await create();
    await accept(id);
    await linker.link(id);
    const send = (uid: string, key: string) => assertSucceeds(env.authenticatedContext(uid).database()
      .ref(`chatRooms/${id}/messages/${key}`).set({ senderId: uid, content: "테스트 메시지", createdAt: { ".sv": "timestamp" } }));
    await send("sender", "before");
    await rtdb.ref(`userChatRooms/receiver/${id}`).update({ unreadCount: 3, lastMessage: "테스트 메시지" });
    const matchBefore = await read(`matches/${id}`), chatBefore = (await rtdb.ref().get()).val();
    expect(chatBefore.chatRooms[id].messages.before).toMatchObject({ senderId: "sender" });
    expect(chatBefore.userChatRooms.receiver[id]).toMatchObject({ status: "ACTIVE", unreadCount: 3 });

    for (const uid of ["sender", "receiver"]) await changeTimetable(uid, [MOVED], OLD);

    expect(await read(`matches/${id}`)).toEqual(matchBefore);
    expect((await rtdb.ref().get()).val()).toEqual(chatBefore);
    for (const uid of ["sender", "receiver"]) await send(uid, `after-${uid}`);
  });

  it("f: 자동 종료는 바뀐 공강이 아니라 매칭 스냅샷의 종료 시각을 따른다", async () => {
    const { id } = await create();
    await accept(id);
    for (const uid of ["sender", "receiver"]) await changeTimetable(uid, [MOVED], OLD);
    const ender = new MatchEndService(db, new RoomStateService(db, rtdb, now), now);
    const end = Date.parse("2026-11-12T11:30:00+09:00");

    clock = end - 1;
    expect((await ender.end(id)).status).toBe("ACTIVE");
    clock = end;
    expect((await ender.end(id)).status).toBe("ENDED");

    const ended = await read(`matches/${id}`);
    expect(ended).toMatchObject({ ...snapshot, status: "ENDED", endReason: "AUTO" });
    expect(ended.endedAt.toMillis()).toBe(end);
  });

  it("새 검색과 새 요청만 바뀐 공강을 쓰고 기존 요청은 원래 시간을 유지한다", async () => {
    expect(await found("sender", "receiver")).toMatchObject({ startMinute: 600, endMinute: 690, overlapMinutes: 90 });
    const old = await create();
    const before = await read(`matchRequests/${old.id}`);

    for (const uid of uids) await changeTimetable(uid, [MOVED], OLD);

    const moved = { meetingDate: "2026-11-12", startMinute: 780, endMinute: 900, overlapMinutes: 120 };
    expect(await found("sender", "receiver")).toMatchObject(moved);
    const fresh = await create("third");
    expect(await read(`matchRequests/${fresh.id}`)).toMatchObject(moved);
    expect(await read(`matchRequests/${old.id}`)).toEqual(before);
  });

  it("수신자가 공강을 모두 지우면 새 검색·새 요청에서만 빠지고 기존 요청은 남는다", async () => {
    const { id } = await create();
    const before = await read(`matchRequests/${id}`);
    expect(await found("third", "receiver")).toBeDefined();

    await changeTimetable("receiver", []);

    expect(await search("receiver")).toEqual({ status: "NO_FREE_SLOT", candidates: [] });
    const result = await search("third");
    expect(result.status).toBe("OK");
    expect(result.candidates.map(c => c.candidateId)).toEqual(["sender"]);
    await expect(create("third")).rejects.toMatchObject({ details: { reason: "INVALID_CANDIDATE" } });
    expect(await read(`matchRequests/${id}`)).toEqual(before);
  });

  it("revision만 올라 availability가 오래되면 새 검색에서 빠지고 기존 요청은 남는다", async () => {
    const { id } = await create();
    const before = await read(`matchRequests/${id}`);
    expect(await found("third", "receiver")).toBeDefined();
    const firestore = client("receiver"), batch = writeBatch(firestore);
    batch.set(doc(firestore, "timetables/receiver"), { revision: 2, updatedAt: serverTimestamp() }, { merge: true });
    await assertSucceeds(batch.commit());

    expect(await found("third", "receiver")).toBeUndefined();
    expect(await found("third", "sender")).toBeDefined();
    expect(await read(`matchRequests/${id}`)).toEqual(before);
  });

  it("공강을 옮겼다가 되돌려도 새 검색은 확정 매칭의 원래 시간을 계속 피한다", async () => {
    const { id } = await create();
    expect(await found("third", "receiver")).toBeDefined();
    await accept(id);
    const before = await read(`matches/${id}`);
    expect(await found("third", "receiver")).toBeUndefined();
    // #170: the booked searcher skips its fully occupied block; an unbooked searcher's
    // valid reference still does not advance merely because this recipient is unavailable.
    // At Wednesday 11/11 the next Thursday 11/19 is outside the 8-day search range.
    expect(await search("receiver")).toEqual({ status: "NO_FREE_SLOT", candidates: [] });
    clock = initial + 24 * 60 * 60 * 1000;
    expect(await search("receiver")).toMatchObject({ status: "OK", reference: {
      meetingDate: "2026-11-19", startMinute: 600, endMinute: 690,
    } });
    clock = initial;

    for (const uid of uids) await changeTimetable(uid, [MOVED]);
    expect(await found("third", "receiver")).toMatchObject({ startMinute: 780, endMinute: 900 });
    for (const uid of uids) await changeTimetable(uid, [OLD]);
    expect(await found("third", "receiver")).toBeUndefined();

    expect(await read(`matches/${id}`)).toEqual(before);
  });
});
