import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { FieldValue, getFirestore, Timestamp } from "firebase-admin/firestore";
import { getDatabase } from "firebase-admin/database";
import { assertFails, initializeTestEnvironment, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { ChatLeaveService } from "../src/chat/leave";
import { ChatLinkService, chatPairKey } from "../src/chat/link";
import { ChatRoomPurgeService, PURGE_AFTER_MILLIS, PURGE_BATCH_LIMIT, PURGE_CURSOR_DOC, PURGE_ROOM_RESERVE_MILLIS, PURGE_TIME_BUDGET_MILLIS, type PurgeMode } from "../src/chat/purge";
import { reportKey } from "../src/safety/report";

/** #175: 실제 연결(BT-033)·나가기(BT-043)로 만든 방에서 30일 보관 후 정리를 확인한다. */
const projectId = "demo-bintime-purge";
const app = initializeApp({ projectId, databaseURL: `http://${process.env.FIREBASE_DATABASE_EMULATOR_HOST ?? "127.0.0.1:9000"}?ns=${projectId}` }, `purge-${randomUUID()}`);
const db = getFirestore(app), rtdb = getDatabase(app);
const T0 = Date.parse("2026-11-01T00:00:00Z"); // 두 번째 사람이 나간 시각
const DUE = T0 + PURGE_AFTER_MILLIS + 60_000; // 30일 + 1분
let env: RulesTestEnvironment;

const hex = (n: number) => n.toString(16).padStart(64, "0");
const val = async (path: string) => (await rtdb.ref(path).get()).val();
const purger = (at: number, mode: PurgeMode = "delete") => new ChatRoomPurgeService(db, rtdb, () => new Date(at), mode);
const exists = async (path: string) => (await db.doc(path).get()).exists;

/** 매칭(들)을 같은 방에 연결하고 메시지를 남긴 뒤 둘 다(또는 한 명만) 나간다. 첫 매칭 ID 가 방 키가 된다. */
async function leftRoom(matchIds: string[], uids: [string, string] = ["u0", "u1"], who: string[] = uids, leaveAt = T0) {
  for (const id of matchIds) {
    await db.doc(`matches/${id}`).set({ requestId: id, participantUids: uids, purpose: "스터디", meetingDate: "2026-10-30",
      startMinute: 600, endMinute: 690, status: "ACTIVE", chatReady: false,
      createdAt: Timestamp.fromMillis(leaveAt - 86_400_000), updatedAt: Timestamp.fromMillis(leaveAt - 86_400_000) });
    await new ChatLinkService(db, rtdb, () => new Date(leaveAt - 86_400_000)).link(id);
    await db.doc(`matches/${id}`).update({ status: "ENDED", updatedAt: Timestamp.fromMillis(leaveAt - 3_600_000) });
  }
  const room = matchIds[0];
  await rtdb.ref(`chatRooms/${room}/messages`).push({ senderId: uids[0], content: "안녕하세요", createdAt: leaveAt - 3_600_000 });
  for (const uid of who) await new ChatLeaveService(db, rtdb, () => new Date(leaveAt)).leave(room, uid);
  return room;
}

const report = (from: string, to: string, matchId: string | null) =>
  db.doc(`reports/${reportKey(from, to, matchId)}`).set({ reporterUid: from, targetUid: to, matchId, reasons: ["SPAM"],
    detail: null, alsoBlock: false, status: "SUBMITTED", createdAt: Timestamp.fromMillis(T0) });

/** 방과 관련 기록이 하나도 바뀌지 않았는지 비교할 스냅샷 */
async function snapshot(room: string, uids: [string, string] = ["u0", "u1"]) {
  return {
    rtdb: await val(`chatRooms/${room}`),
    lists: await Promise.all(uids.map(u => val(`userChatRooms/${u}/${room}`))),
    link: (await db.doc(`chatRoomLinks/${room}`).get()).data(),
    pair: (await db.doc(`chatPairs/${chatPairKey(uids)}`).get()).data(),
    jobs: await Promise.all(uids.map(u => exists(`chatLeaveJobs/${room}_${u}`))),
  };
}

describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST || !process.env.FIREBASE_DATABASE_EMULATOR_HOST)("#175 둘 다 나간 채팅방 30일 보관 후 정리", () => {
  beforeAll(async () => {
    for (const host of [process.env.FIRESTORE_EMULATOR_HOST, process.env.FIREBASE_DATABASE_EMULATOR_HOST]) if (!/^(127\.0\.0\.1|localhost):/.test(host ?? "")) throw new Error("local emulators required");
    const [host, port] = process.env.FIREBASE_DATABASE_EMULATOR_HOST!.split(":");
    env = await initializeTestEnvironment({ projectId, firestore: { rules: readFileSync(new URL("../../firestore.rules", import.meta.url), "utf8") },
      database: { host, port: Number(port), rules: readFileSync(new URL("../../database.rules.json", import.meta.url), "utf8") } });
  });
  beforeEach(async () => { await env.clearFirestore(); await env.clearDatabase(); });
  afterAll(async () => { await env?.cleanup(); await db.terminate(); await deleteApp(app); });

  it("① 30일 + 1분: 방·두 사람 목록·링크·나가기 작업·방 상태 작업을 지우고 chatPairs.roomId 를 비운다. 매칭은 남긴다", async () => {
    const room = await leftRoom([hex(1)]);
    const link = (await db.doc(`chatRoomLinks/${room}`).get()).data()!;
    expect(link.bothLeftAt.toMillis()).toBe(T0); // 두 번째 사람이 나간 시각
    expect(await exists(`roomStateJobs/${room}`)).toBe(true);

    const result = await purger(DUE).runBatch();
    expect(result).toMatchObject({ mode: "delete", candidates: [room], deleted: [room], failed: [] });
    expect(await val(`chatRooms/${room}`)).toBeNull();
    expect(await val(`userChatRooms/u0/${room}`)).toBeNull();
    expect(await val(`userChatRooms/u1/${room}`)).toBeNull();
    for (const path of [`chatRoomLinks/${room}`, `chatLeaveJobs/${room}_u0`, `chatLeaveJobs/${room}_u1`, `roomStateJobs/${room}`]) {
      expect(await exists(path), path).toBe(false);
    }
    const pair = (await db.doc(`chatPairs/${chatPairKey(["u0", "u1"])}`).get()).data()!;
    expect(pair).toMatchObject({ roomId: null, roomStateOwner: null, roomStateLeaseUntil: null, participantUids: ["u0", "u1"] });
    expect((await db.doc(`matches/${room}`).get()).get("chatRoomId")).toBe(room);
  });

  it("② 29일 23시간: 후보가 아니고 아무것도 바뀌지 않는다", async () => {
    const room = await leftRoom([hex(2)]);
    const before = await snapshot(room);
    const result = await purger(T0 + PURGE_AFTER_MILLIS - 3_600_000).runBatch();
    expect(result).toMatchObject({ candidates: [], deleted: [], skipped: {} });
    expect(await snapshot(room)).toEqual(before);
  });

  it("③ log 모드: 대상은 나오지만 Firestore·RTDB 를 하나도 바꾸지 않는다", async () => {
    const room = await leftRoom([hex(3)]);
    const before = await snapshot(room);
    const result = await purger(DUE, "log").runBatch();
    expect(result).toMatchObject({ mode: "log", ran: true, candidates: [room], deleted: [] });
    expect(await snapshot(room)).toEqual(before);
    expect((await db.doc(`chatRoomLinks/${room}`).get()).get("purgeStartedAt")).toBeUndefined();
  });

  it("④ off 모드: 실행하지 않는다", async () => {
    const room = await leftRoom([hex(4)]);
    const before = await snapshot(room);
    expect(await purger(DUE, "off").runBatch()).toMatchObject({ mode: "off", ran: false, candidates: [] });
    expect(await purger(T0 + PURGE_AFTER_MILLIS + 3_600_000, "off").runIfDue()).toMatchObject({ ran: false }); // 정각이어도
    expect(await snapshot(room)).toEqual(before);
  });

  it("⑤ 한 명만 나간 방은 후보가 아니다(남은 사람은 계속 읽는다)", async () => {
    const room = await leftRoom([hex(5)], ["u0", "u1"], ["u0"]);
    const result = await purger(DUE).runBatch();
    expect(result.candidates).toEqual([]);
    expect(Object.keys(await val(`chatRooms/${room}/members`))).toEqual(["u1"]);
    expect(await exists(`chatRoomLinks/${room}`)).toBe(true);
  });

  it("⑥ 방의 매칭이 신고됐으면 REPORTED 로 남긴다", async () => {
    const room = await leftRoom([hex(6)]);
    await report("u0", "u1", room);
    const result = await purger(DUE).runBatch();
    expect(result.skipped).toEqual({ [room]: "REPORTED" });
    expect(await val(`chatRooms/${room}/messages`)).not.toBeNull();
  });

  it("⑦ 새 매칭 연결 중(pendingMatchId)이면 LOCKED, 기준 시각 뒤 이 방을 가리키는 매칭이 있으면 REUSED", async () => {
    const room = await leftRoom([hex(7)]);
    const pairRef = db.doc(`chatPairs/${chatPairKey(["u0", "u1"])}`);
    await pairRef.set({ pendingMatchId: hex(70) }, { merge: true });
    expect((await purger(DUE).runBatch()).skipped).toEqual({ [room]: "LOCKED" });

    await pairRef.set({ pendingMatchId: null }, { merge: true });
    await db.doc(`matches/${hex(71)}`).set({ participantUids: ["u0", "u1"], chatRoomId: room, status: "ENDED",
      createdAt: Timestamp.fromMillis(T0 + 1000), updatedAt: Timestamp.fromMillis(T0 + 1000) });
    expect((await purger(DUE).runBatch()).skipped).toEqual({ [room]: "REUSED" });
    expect(await val(`chatRooms/${room}/messages`)).not.toBeNull();
  });

  it("⑧ bothLeftAt 이 없는 방(탈퇴 경로·이전 데이터)은 updatedAt 기준으로 30일 뒤 지운다", async () => {
    const room = await leftRoom([hex(8)]);
    await db.doc(`chatRoomLinks/${room}`).update({ bothLeftAt: FieldValue.delete() });
    expect((await purger(T0 + PURGE_AFTER_MILLIS - 60_000).runBatch()).candidates).toEqual([]);
    expect((await purger(DUE).runBatch()).deleted).toEqual([room]);
    expect(await val(`chatRooms/${room}`)).toBeNull();
  });

  it("⑨ 지운 뒤 같은 두 사람이 다시 매칭되면 새 방이 연결되고, 지운 방의 control·링크는 다시 생기지 않는다", async () => {
    const room = await leftRoom([hex(9)]);
    await purger(DUE).runBatch();
    const next = hex(90);
    await db.doc(`matches/${next}`).set({ requestId: next, participantUids: ["u0", "u1"], purpose: "밥", meetingDate: "2026-12-05",
      startMinute: 720, endMinute: 780, status: "ACTIVE", chatReady: false, createdAt: Timestamp.fromMillis(DUE) });
    expect(await new ChatLinkService(db, rtdb, () => new Date(DUE + 1000)).link(next)).toEqual({ matchId: next, chatRoomId: next, chatReady: true });
    expect(await val(`chatRooms/${room}`)).toBeNull();
    expect(await exists(`chatRoomLinks/${room}`)).toBe(false);
    expect(Object.keys(await val(`chatRooms/${next}/members`)).sort()).toEqual(["u0", "u1"]);
    expect((await db.doc(`chatPairs/${chatPairKey(["u0", "u1"])}`).get()).get("roomId")).toBe(next);
  });

  it("⑩ ②까지 끝나고 ③이 실패한 상태에서 다음 실행이 마저 끝내고, 다시 돌려도 결과가 같다", async () => {
    const room = await leftRoom([hex(10)]);
    // ①(시작 표시)·②(RTDB 삭제)만 된 상태를 만든다.
    await db.doc(`chatRoomLinks/${room}`).update({ purgeStartedAt: Timestamp.fromMillis(DUE) });
    await rtdb.ref().update({ [`chatRooms/${room}`]: null, [`userChatRooms/u0/${room}`]: null, [`userChatRooms/u1/${room}`]: null });
    await report("u1", "u0", null); // 메시지가 이미 지워졌으므로 남은 정리만 한다
    const first = await purger(DUE + 3_600_000).runBatch();
    expect(first.deleted).toEqual([room]);
    expect(await exists(`chatRoomLinks/${room}`)).toBe(false);
    expect((await db.doc(`chatPairs/${chatPairKey(["u0", "u1"])}`).get()).get("roomId")).toBeNull();
    const again = await purger(DUE + 7_200_000).runBatch();
    expect(again).toMatchObject({ candidates: [], deleted: [], failed: [], skipped: {} });
  });

  it(`⑪ 한 번에 ${PURGE_BATCH_LIMIT}개까지, 정각이 아니면 runIfDue 는 실행하지 않는다`, async () => {
    const rooms: string[] = [];
    for (let i = 0; i < PURGE_BATCH_LIMIT + 2; i++) rooms.push(await leftRoom([hex(1100 + i)], [`a${i}`, `b${i}`]));
    const onTheHour = T0 + PURGE_AFTER_MILLIS + 3_600_000; // 정각
    expect(await purger(onTheHour + 5 * 60_000).runIfDue()).toMatchObject({ ran: false, deleted: [] });
    const first = await purger(onTheHour).runIfDue();
    expect(first.ran).toBe(true);
    expect(first.deleted).toHaveLength(PURGE_BATCH_LIMIT);
    const second = await purger(onTheHour + 3_600_000).runIfDue();
    expect(second.deleted).toHaveLength(2);
    expect(new Set([...first.deleted, ...second.deleted])).toEqual(new Set(rooms));
  });

  it("⑫ 지운 방은 옛 멤버도 Rules 로 읽기·쓰기 모두 거부된다", async () => {
    const room = await leftRoom([hex(12)]);
    await purger(DUE).runBatch();
    for (const uid of ["u0", "u1"]) {
      const ref = env.authenticatedContext(uid).database().ref(`chatRooms/${room}/messages`);
      await assertFails(ref.get());
      await assertFails(ref.push({ senderId: uid, content: "다시", createdAt: { ".sv": "timestamp" } }));
    }
  });

  it("⑬ 매칭 없이 한 신고(matchId: null)도 REPORTED", async () => {
    const room = await leftRoom([hex(13)]);
    await report("u0", "u1", null);
    expect((await purger(DUE).runBatch()).skipped).toEqual({ [room]: "REPORTED" });
  });

  it("⑭ 반대 방향 신고(u1 → u0)도 REPORTED", async () => {
    const room = await leftRoom([hex(14)]);
    await report("u1", "u0", room);
    expect((await purger(DUE).runBatch()).skipped).toEqual({ [room]: "REPORTED" });
  });

  it("⑮ 방에 매칭이 여러 개이고 그중 하나만 신고돼도 REPORTED", async () => {
    const room = await leftRoom([hex(15), hex(150)]);
    expect((await db.doc(`matches/${hex(150)}`).get()).get("chatRoomId")).toBe(room); // 같은 방 재사용
    await report("u0", "u1", hex(150));
    expect((await purger(DUE).runBatch()).skipped).toEqual({ [room]: "REPORTED" });
    expect(await val(`chatRooms/${room}/messages`)).not.toBeNull();
  });

  it("⑯ log 모드에서 대상이 10개를 넘어도 다음 실행이 이어서 보고, 채팅 데이터는 그대로이며 진행 위치 문서 하나만 쓴다", async () => {
    const rooms: string[] = [];
    for (let i = 0; i < PURGE_BATCH_LIMIT + 2; i++) rooms.push(await leftRoom([hex(1600 + i)], [`c${i}`, `d${i}`], undefined, T0 + i * 1000));
    const before = await Promise.all(rooms.map((r, i) => snapshot(r, [`c${i}`, `d${i}`])));
    const first = await purger(DUE, "log").runBatch();
    expect(first.candidates).toEqual(rooms.slice(0, PURGE_BATCH_LIMIT));
    expect(first.reachedEnd).toBe(false);
    expect((await db.doc(PURGE_CURSOR_DOC).get()).get("roomId")).toBe(rooms[PURGE_BATCH_LIMIT - 1]);
    // 진행 위치 문서는 서버 전용: 로그인한 사용자도 읽기·쓰기 모두 거부
    const client = env.authenticatedContext("c0", { email: "c0@kookmin.ac.kr", email_verified: true }).firestore();
    await assertFails(client.doc(PURGE_CURSOR_DOC).get());
    await assertFails(client.doc(PURGE_CURSOR_DOC).set({ roomId: "x" }));
    const second = await purger(DUE, "log").runBatch();
    expect(second.candidates).toEqual(rooms.slice(PURGE_BATCH_LIMIT));
    expect(second.reachedEnd).toBe(true);
    expect(new Set([...first.candidates, ...second.candidates])).toEqual(new Set(rooms));
    expect((await db.doc(PURGE_CURSOR_DOC).get()).exists).toBe(false); // 끝까지 보면 위치를 지워 처음부터
    expect(await Promise.all(rooms.map((r, i) => snapshot(r, [`c${i}`, `d${i}`])))).toEqual(before);
    for (const r of rooms) expect((await db.doc(`chatRoomLinks/${r}`).get()).get("purgeStartedAt")).toBeUndefined();
    // 처음부터 다시 돌면 앞의 10개를 다시 본다
    expect((await purger(DUE, "log").runBatch()).candidates).toEqual(rooms.slice(0, PURGE_BATCH_LIMIT));
  });

  it("⑰ 신고로 건너뛰는 방이 앞에 쌓여도 방마다 남은 시간을 보고 멈추고, 다음 실행이 이어서 뒤의 대상까지 간다", async () => {
    const skipped: string[] = [];
    for (let i = 0; i < 8; i++) {
      skipped.push(await leftRoom([hex(1700 + i)], [`e${i}`, `f${i}`], undefined, T0 + i * 1000));
      await report(`e${i}`, `f${i}`, null);
    }
    const target = await leftRoom([hex(1799)], ["e9", "f9"], undefined, T0 + 20_000);
    const ROOM_COST = 4_000; // 방 하나 조회에 4초가 걸린다고 가정
    const run = async (deadlineMs?: number) => {
      let t = 0;
      const svc = new ChatRoomPurgeService(db, rtdb, () => new Date(DUE), "log", () => t);
      const seen: string[] = [];
      const facts = (svc as unknown as { facts: (id: string, link: unknown) => Promise<unknown> }).facts.bind(svc);
      (svc as unknown as { facts: unknown }).facts = async (id: string, link: unknown) => { seen.push(id); t += ROOM_COST; return facts(id, link); };
      const result = await svc.runBatch(deadlineMs);
      // 마지막 방을 시작할 때 남은 시간이 예약 시간 이상이었으므로, 예산을 넘는 것은 방 하나 비용까지다
      expect(t).toBeLessThanOrEqual(PURGE_TIME_BUDGET_MILLIS - PURGE_ROOM_RESERVE_MILLIS.log + ROOM_COST);
      return { result, seen };
    };
    // 마감 시각을 주면 그 안에서만 본다(4초 남으면 1개 시작, 그 뒤 0초라 멈춤)
    const tight = await run(5_000);
    expect(tight.seen).toEqual(skipped.slice(0, 1));
    expect(tight.result.outOfTime).toBe(true);
    const all: string[] = [...tight.seen];
    let last;
    for (let i = 0; i < 5 && !all.includes(target); i++) {
      last = await run();
      expect(last.seen.length).toBeLessThanOrEqual(Math.ceil(PURGE_TIME_BUDGET_MILLIS / ROOM_COST));
      all.push(...last.seen);
    }
    expect(all).toEqual([...skipped, target]); // 빠짐·중복 없이 순서대로
    expect(last!.result.candidates).toEqual([target]);
    expect(Object.values(last!.result.skipped).every(r => r === "REPORTED")).toBe(true);
  });
});
