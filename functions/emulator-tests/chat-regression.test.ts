import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import { deleteApp, initializeApp } from "firebase-admin/app";
import { getDatabase } from "firebase-admin/database";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { assertFails, assertSucceeds, initializeTestEnvironment, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { fanOutMessage, type RootRef } from "../src/chat/fanout";
import { ChatLeaveService } from "../src/chat/leave";
import { ChatLinkService } from "../src/chat/link";
import { RoomStateService } from "../src/chat/roomState";
import { MatchEndService } from "../src/requests/endMatch";
import { ReviewService } from "../src/reviews/review";

/**
 * BT-060·061 회귀: 기능별 테스트(chat-rules·chat-fanout·end-match·chat-leave·reviews)를 실제 서비스로 한 흐름에 잇는다.
 * 매칭 연결(BT-033) → 실시간 송수신(BT-022) → 종료(BT-038) → 종료 후 송수신·나가기(BT-043) → 후기(BT-044).
 * 메시지 트리거는 에뮬레이터에서 돌지 않으므로 같은 본문(fanOutMessage)을 직접 부른다. 로컬 에뮬레이터 전용.
 */
const projectId = "demo-bintime-regression";
const app = initializeApp({ projectId, databaseURL: `http://${process.env.FIREBASE_DATABASE_EMULATOR_HOST ?? "127.0.0.1:9000"}?ns=${projectId}` },
  `regression-${randomUUID()}`);
const db = getFirestore(app), rtdb = getDatabase(app);
// 약속 16:30~19:00(KST). 기본 시각은 시작 뒤인 16:40.
const START = 990, END = 1140, DATE = "2026-12-02";
let clock = Date.parse(`${DATE}T16:40:00+09:00`);
const now = () => new Date(clock);
const first = "a".repeat(64), second = "b".repeat(64);
let env: RulesTestEnvironment;

const linker = () => new ChatLinkService(db, rtdb, now);
const ender = () => new MatchEndService(db, new RoomStateService(db, rtdb, now), now);
const leaver = () => new ChatLeaveService(db, rtdb, now);
const reviews = () => new ReviewService(db, now);
const root = () => rtdb.ref() as unknown as RootRef;
const val = async (path: string) => (await rtdb.ref(path).get()).val();
const reason = (r: string) => ({ code: "failed-precondition", details: expect.objectContaining({ reason: r }) });

/** 확정 매칭을 만들고 실제 연결 함수로 방을 연결한 뒤 방 키를 돌려준다. */
async function matchAndLink(id: string, startMinute = START, endMinute = END): Promise<string> {
  await db.doc(`matches/${id}`).set({ requestId: id, participantUids: ["u0", "u1"], purpose: "카페", meetingDate: DATE,
    startMinute, endMinute, status: "ACTIVE", chatReady: false, createdAt: Timestamp.fromMillis(clock) });
  await linker().link(id);
  const roomId = (await db.doc(`matches/${id}`).get()).get("chatRoomId") as string;
  expect(roomId).toMatch(/^[0-9a-f]{64}$/);
  return roomId;
}

/** 앱처럼 Rules 를 거쳐 보내고(서버 시각), 트리거 본문으로 목록·안읽음을 반영한다. 반환값은 메시지 키. */
async function send(uid: string, roomId: string, content: string): Promise<string> {
  const ref = env.authenticatedContext(uid).database().ref(`chatRooms/${roomId}/messages`).push();
  await assertSucceeds(ref.set({ senderId: uid, content, createdAt: { ".sv": "timestamp" } }));
  const stored = await val(`chatRooms/${roomId}/messages/${ref.key}`);
  await fanOutMessage(root(), roomId, ref.key!, stored);
  return ref.key!;
}

/** 각 참여자가 앱과 같은 쿼리(createdAt 정렬)로 읽은 본문 목록. 같은 시각은 키 순서(앱 ChatRtdbMapper 와 같음). */
async function readAs(uid: string, roomId: string): Promise<string[]> {
  const snap = await env.authenticatedContext(uid).database().ref(`chatRooms/${roomId}/messages`).orderByChild("createdAt").get();
  const rows: { key: string; createdAt: number; content: string }[] = [];
  snap.forEach(child => { rows.push({ key: child.key!, ...child.val() }); });
  return rows.sort((a, b) => a.createdAt - b.createdAt || (a.key < b.key ? -1 : a.key > b.key ? 1 : 0)).map(r => r.content);
}

describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST || !process.env.FIREBASE_DATABASE_EMULATOR_HOST)("BT-060·061 채팅·종료·나가기·후기 회귀", () => {
  beforeAll(async () => {
    for (const host of [process.env.FIRESTORE_EMULATOR_HOST, process.env.FIREBASE_DATABASE_EMULATOR_HOST]) if (!/^(127\.0\.0\.1|localhost):/.test(host ?? "")) throw new Error("local emulators required");
    const [host, port] = process.env.FIREBASE_DATABASE_EMULATOR_HOST!.split(":");
    env = await initializeTestEnvironment({ projectId, firestore: { rules: readFileSync(new URL("../../firestore.rules", import.meta.url), "utf8") },
      database: { host, port: Number(port), rules: readFileSync(new URL("../../database.rules.json", import.meta.url), "utf8") } });
  });
  beforeEach(async () => { await env.clearFirestore(); await env.clearDatabase(); clock = Date.parse(`${DATE}T16:40:00+09:00`); });
  afterAll(async () => { await env?.cleanup(); await db.terminate(); await deleteApp(app); });

  it("번갈아 보낸 메시지를 양쪽이 같은 순서로 한 번씩 읽고, 같은 키 재전송·재전달은 중복을 만들지 않는다", async () => {
    const room = await matchAndLink(first);
    const sent: string[] = [], keys: string[] = [];
    for (let i = 1; i <= 5; i++) {
      const uid = i % 2 === 1 ? "u0" : "u1", content = `E2E-${i}-${uid}`;
      keys.push(await send(uid, room, content)); sent.push(content);
    }
    expect(await readAs("u0", room)).toEqual(sent);
    expect(await readAs("u1", room)).toEqual(sent);

    // 응답을 못 받은 앱이 같은 키로 다시 쓰면(ChatSendAttempt) Rules 가 덮어쓰기를 거부하고, 트리거 재전달도 다시 세지 않는다.
    const first0 = await val(`chatRooms/${room}/messages/${keys[0]}`);
    await assertFails(env.authenticatedContext("u0").database().ref(`chatRooms/${room}/messages/${keys[0]}`)
      .set({ senderId: "u0", content: "E2E-1-u0", createdAt: { ".sv": "timestamp" } }));
    await fanOutMessage(root(), room, keys[0], first0);
    await fanOutMessage(root(), room, keys[4], await val(`chatRooms/${room}/messages/${keys[4]}`));
    expect(await readAs("u1", room)).toEqual(sent);
    expect(await val(`userChatRooms/u1/${room}/unreadCount`)).toBe(3); // u0 이 보낸 1·3·5
    expect(await val(`userChatRooms/u0/${room}/unreadCount`)).toBe(2); // u1 이 보낸 2·4
    expect(await val(`userChatRooms/u0/${room}/lastMessage`)).toBe("E2E-5-u0");

    // 읽음 처리 뒤 새 메시지는 1부터 센다.
    await assertSucceeds(env.authenticatedContext("u1").database().ref(`userChatRooms/u1/${room}/unreadCount`).set(0));
    await send("u0", room, "E2E-6-u0");
    expect(await val(`userChatRooms/u1/${room}/unreadCount`)).toBe(1);
  });

  it("진행 중 나가기 거절 → 수동 종료 → 종료 후 양방향 송수신 → 첫 이탈(남은 사람 읽기만) → 둘째 이탈(서버 보관)", async () => {
    const room = await matchAndLink(first);
    await send("u0", room, "before-end");

    await expect(leaver().leave(room, "u0")).rejects.toMatchObject(reason("ACTIVE_MATCH"));
    expect(Object.keys(await val(`chatRooms/${room}/members`)).sort()).toEqual(["u0", "u1"]);

    await expect(ender().end(first, "u0")).resolves.toMatchObject({ status: "ENDED" });
    expect((await db.doc(`matches/${first}`).get()).data()).toMatchObject({ status: "ENDED", endReason: "MANUAL", endedBy: "u0",
      reviewEligible: true, startMinute: START, endMinute: END, meetingDate: DATE });
    // 종료는 차단이 아니다: 둘 다 계속 보내고 읽는다.
    await send("u0", room, "after-end-u0");
    await send("u1", room, "after-end-u1");
    const all = ["before-end", "after-end-u0", "after-end-u1"];
    expect(await readAs("u0", room)).toEqual(all);
    expect(await readAs("u1", room)).toEqual(all);
    expect(await val(`userChatRooms/u0/${room}/status`)).toBe("ENDED");

    await expect(leaver().leave(room, "u0")).resolves.toEqual({ chatRoomId: room, left: true });
    expect(await val(`userChatRooms/u0/${room}/hidden`)).toBe(true);
    expect(await val(`userChatRooms/u1/${room}`)).toMatchObject({ hidden: false, archived: true });
    await assertFails(readAs("u0", room));
    await assertFails(env.authenticatedContext("u0").database().ref(`chatRooms/${room}/messages`)
      .push({ senderId: "u0", content: "x", createdAt: { ".sv": "timestamp" } }));
    expect(await readAs("u1", room)).toEqual(all); // 남은 사람은 이전 대화를 그대로 본다
    await assertFails(env.authenticatedContext("u1").database().ref(`chatRooms/${room}/messages`)
      .push({ senderId: "u1", content: "x", createdAt: { ".sv": "timestamp" } }));

    await expect(leaver().leave(room, "u1")).resolves.toEqual({ chatRoomId: room, left: true });
    await assertFails(readAs("u1", room));
    expect(await val(`chatRooms/${room}/members`)).toBeNull();
    expect(Object.keys(await val(`chatRooms/${room}/messages`))).toHaveLength(3); // 기록은 서버에 보관
  });

  it("실제 endMatch 가 정한 후기 자격: 시작 뒤 수동 종료는 작성 → LOCKED → VISIBLE, 시작 전 종료는 NOT_ELIGIBLE", async () => {
    await matchAndLink(first);
    await ender().end(first, "u0");

    await reviews().submit("u0", { matchId: first, satisfaction: "GREAT", keywords: ["ON_TIME", "GOOD_CONVERSATION"], comment: "E2E review by u0" });
    await expect(reviews().submit("u0", { matchId: first, satisfaction: "BAD", keywords: [], comment: null }))
      .rejects.toMatchObject(reason("ALREADY_REVIEWED"));
    const locked = await reviews().get("u1", first);
    expect(locked).toMatchObject({ canWrite: true, mine: null, received: { visibility: "LOCKED", review: null } });
    expect(JSON.stringify(locked)).not.toContain("E2E review by u0");
    expect((await reviews().get("u0", first)).received).toEqual({ visibility: "NOT_YET", review: null });

    await reviews().submit("u1", { matchId: first, satisfaction: "GOOD", keywords: ["KIND_MANNER"], comment: "E2E review by u1" });
    expect((await reviews().get("u1", first)).received).toMatchObject({ visibility: "VISIBLE",
      review: { satisfaction: "GREAT", keywords: ["ON_TIME", "GOOD_CONVERSATION"], comment: "E2E review by u0" } });
    expect((await reviews().get("u0", first)).received).toMatchObject({ visibility: "VISIBLE",
      review: { satisfaction: "GOOD", keywords: ["KIND_MANNER"], comment: "E2E review by u1" } });

    // 같은 두 사람의 20:00 약속을 16:40 에 종료하면(시작 전) 후기 대상이 아니다.
    await matchAndLink(second, 1200, 1260);
    await ender().end(second, "u1");
    expect((await db.doc(`matches/${second}`).get()).get("reviewEligible")).toBe(false);
    await expect(reviews().submit("u0", { matchId: second, satisfaction: "GOOD", keywords: [], comment: null }))
      .rejects.toMatchObject(reason("NOT_ELIGIBLE"));
    expect((await reviews().get("u0", second)).canWrite).toBe(false);
  });
});
