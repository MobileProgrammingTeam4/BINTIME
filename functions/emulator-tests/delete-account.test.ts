import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { getDatabase } from "firebase-admin/database";
import { assertFails, assertSucceeds, initializeTestEnvironment, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { doc, getDoc } from "firebase/firestore";
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ChatLinkService } from "../src/chat/link";
import { ChatLeaveService, leaveJobId } from "../src/chat/leave";
import { chatPairKey } from "../src/chat/pair";
import { RoomStateService } from "../src/chat/roomState";
import { NotificationService } from "../src/notification/service";
import { AccountDeletionBusy, AccountDeletionService } from "../src/account/deleteAccount";

/**
 * BT-045 회원 탈퇴. 로컬 Firestore·RTDB 에뮬레이터에서만 실행한다. Storage·Auth 는 가짜 구현으로 호출만 확인한다.
 *   firebase emulators:exec --project demo-bintime --only firestore,database "npm --prefix functions run test:emulator"
 */
const projectId = "demo-bintime-delete";
const app = initializeApp({ projectId, databaseURL: `http://${process.env.FIREBASE_DATABASE_EMULATOR_HOST ?? "127.0.0.1:9000"}?ns=${projectId}` }, `delete-${randomUUID()}`);
const db = getFirestore(app), rtdb = getDatabase(app);
const NOW = Date.parse("2026-11-25T03:00:00Z"); // 12:00 KST
const ME = "u0", OTHER = "u1", THIRD = "u2";
const ROOM = "a".repeat(64), PAST = "b".repeat(64);
let env: RulesTestEnvironment;
let deletedFiles: string[], deletedUsers: string[], failAuth: boolean;

const service = (at = NOW) => new AccountDeletionService(db, rtdb,
  { async deleteUserFiles(uid) { deletedFiles.push(uid); } },
  { async deleteUser(uid) { if (failAuth) throw new Error("auth down"); deletedUsers.push(uid); } },
  () => new Date(at));
const LATE = "c".repeat(64);
async function seedLateMatch() {
  await db.doc(`matches/${LATE}`).set({ requestId: LATE, participantUids: [ME, THIRD], purpose: "스터디",
    meetingDate: "2026-11-25", startMinute: 960, endMinute: 1080, status: "ACTIVE", chatReady: false,
    createdAt: Timestamp.fromMillis(NOW) });
}
const message = (uid: string) => ({ senderId: uid, content: "안녕하세요", createdAt: { ".sv": "timestamp" } });
const exists = async (path: string) => (await db.doc(path).get()).exists;

async function seedUser(uid: string) {
  await db.doc(`users/${uid}`).set({ uid, nickname: uid, department: "컴퓨터공학과", email: `${uid}@kookmin.ac.kr`, profileCompleted: true });
  await db.doc(`publicProfiles/${uid}`).set({ uid, nickname: uid, department: "컴퓨터공학과" });
  await db.doc(`timetables/${uid}`).set({ uid, revision: 1 });
  await db.doc(`timetables/${uid}/courses/c1`).set({ courseId: "c1", name: "자료구조" });
  await db.doc(`availability/${uid}`).set({ slots: [], sourceRevision: 1 });
  await db.doc(`matchSettings/${uid}`).set({ isMatching: true, minOverlapMinutes: 60, purposes: [], preferredTags: [] });
  await db.doc(`aiUsage/${uid}_2026-11-25`).set({ uid, date: "2026-11-25", total: 1 });
  await db.doc(`requestUserGuards/${uid}`).set({ revision: 3 });
}

async function seedRequest(id: string, fromUid: string, toUid: string, status = "PENDING") {
  await db.doc(`matchRequests/${id}`).set({ fromUid, toUid, status, purpose: "스터디", meetingDate: "2026-11-25",
    startMinute: 780, endMinute: 900, overlapMinutes: 120, createdAt: Timestamp.fromMillis(NOW - 60_000) });
}

describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST || !process.env.FIREBASE_DATABASE_EMULATOR_HOST)("BT-045 회원 탈퇴", () => {
  beforeAll(async () => {
    for (const host of [process.env.FIRESTORE_EMULATOR_HOST, process.env.FIREBASE_DATABASE_EMULATOR_HOST]) {
      if (!/^(127\.0\.0\.1|localhost):/.test(host ?? "")) throw new Error("local emulators required");
    }
    const [host, port] = process.env.FIREBASE_DATABASE_EMULATOR_HOST!.split(":");
    env = await initializeTestEnvironment({ projectId,
      firestore: { rules: readFileSync(new URL("../../firestore.rules", import.meta.url), "utf8") },
      database: { host, port: Number(port), rules: readFileSync(new URL("../../database.rules.json", import.meta.url), "utf8") } });
  });
  beforeEach(async () => {
    deletedFiles = []; deletedUsers = []; failAuth = false;
    await env.clearFirestore(); await env.clearDatabase();
    for (const uid of [ME, OTHER, THIRD]) await seedUser(uid);
    await db.doc(`users/${ME}/blockedUsers/${THIRD}`).set({ blockedUid: THIRD });
    await db.doc(`users/${OTHER}/blockedUsers/${ME}`).set({ blockedUid: ME });
    await db.doc(`matchScores/${ME}_${OTHER}`).set({ searcherUid: ME, candidateUid: OTHER, score: 80 });
    await db.doc(`matchScores/${OTHER}_${ME}`).set({ searcherUid: OTHER, candidateUid: ME, score: 70 });
    await db.doc(`matchScores/${OTHER}_${THIRD}`).set({ searcherUid: OTHER, candidateUid: THIRD, score: 60 });
    await seedRequest("sent", ME, OTHER);
    await seedRequest("received", THIRD, ME);
    await seedRequest("accepted", ME, OTHER, "ACCEPTED");
    await seedRequest("unrelated", OTHER, THIRD);
    // ACTIVE 매칭 + 채팅방 연결, 이전에 끝난 매칭 하나
    await db.doc(`matches/${ROOM}`).set({ requestId: ROOM, participantUids: [ME, OTHER], purpose: "스터디",
      meetingDate: "2026-11-25", startMinute: 780, endMinute: 900, status: "ACTIVE", chatReady: false,
      createdAt: Timestamp.fromMillis(NOW) });
    await new ChatLinkService(db, rtdb, () => new Date(NOW)).link(ROOM);
    await db.doc(`matches/${PAST}`).set({ requestId: PAST, participantUids: [ME, THIRD], meetingDate: "2026-11-24",
      startMinute: 600, endMinute: 700, status: "ENDED", endReason: "AUTO", reviewEligible: true });
    await env.authenticatedContext(ME).database().ref(`chatRooms/${ROOM}/messages/m1`).set(message(ME));
  });
  afterAll(async () => { await env?.cleanup(); await db.terminate(); await deleteApp(app); });

  it("개인 데이터를 지우고 상대 기록은 UID 만 남긴 채 보존한다", async () => {
    const result = await service().delete(ME);
    expect(result).toEqual({ deleted: true, closedRequests: 2, endedMatches: 1, leftRooms: 1 });

    for (const path of [`users/${ME}`, `users/${ME}/blockedUsers/${THIRD}`, `publicProfiles/${ME}`, `timetables/${ME}`,
      `timetables/${ME}/courses/c1`, `availability/${ME}`, `matchSettings/${ME}`, `aiUsage/${ME}_2026-11-25`,
      `requestUserGuards/${ME}`, `matchScores/${ME}_${OTHER}`, `matchScores/${OTHER}_${ME}`]) {
      expect(await exists(path), path).toBe(false);
    }
    // 다른 사용자의 데이터는 그대로
    for (const path of [`users/${OTHER}`, `publicProfiles/${OTHER}`, `timetables/${OTHER}/courses/c1`,
      `matchScores/${OTHER}_${THIRD}`, `users/${OTHER}/blockedUsers/${ME}`]) {
      expect(await exists(path), path).toBe(true);
    }
    expect(deletedFiles).toEqual([ME]);
    expect(deletedUsers).toEqual([ME]);
    expect((await db.doc(`accountDeletions/${ME}`).get()).data()).toMatchObject({ uid: ME, status: "DONE", attempts: 1 });
  });

  it("대기 요청은 끝내고, 진행 매칭은 후기 없이 종료하며, 확정·지난 기록과 시간 스냅샷은 보존한다", async () => {
    await service().delete(ME);
    expect((await db.doc("matchRequests/sent").get()).data()).toMatchObject({ status: "CANCELED", terminalReason: "ACCOUNT_DELETED", startMinute: 780 });
    expect((await db.doc("matchRequests/received").get()).data()).toMatchObject({ status: "REJECTED", terminalReason: "ACCOUNT_DELETED" });
    expect((await db.doc("matchRequests/accepted").get()).get("status")).toBe("ACCEPTED");
    expect((await db.doc("matchRequests/unrelated").get()).get("status")).toBe("PENDING");
    // 재신청 제한은 만들지 않는다(상대의 잠금 문서는 revision 만 오른다)
    expect((await db.doc(`requestUserGuards/${THIRD}`).get()).data()).toEqual({ revision: 4 });

    expect((await db.doc(`matches/${ROOM}`).get()).data()).toMatchObject({ status: "ENDED", endReason: "ACCOUNT_DELETED",
      reviewEligible: false, endedBy: null, startMinute: 780, endMinute: 900, participantUids: [ME, OTHER] });
    expect((await db.doc(`matches/${PAST}`).get()).data()).toMatchObject({ status: "ENDED", endReason: "AUTO", reviewEligible: true });
  });

  it("채팅방은 나가기처럼 처리한다: 상대는 이전 대화만 읽고, 탈퇴한 계정은 접근할 수 없다", async () => {
    await service().delete(ME);
    expect((await rtdb.ref(`chatRooms/${ROOM}/members`).get()).val()).toEqual({ [OTHER]: expect.anything() });
    expect((await rtdb.ref(`chatRooms/${ROOM}/messages/m1/content`).get()).val()).toBe("안녕하세요"); // 메시지는 보관
    expect((await rtdb.ref(`userChatRooms/${ME}`).get()).exists()).toBe(false);
    expect((await rtdb.ref(`userChatRooms/${OTHER}/${ROOM}`).get()).val()).toMatchObject({ archived: true, chatReady: false, status: "ENDED", otherUid: ME });
    expect((await db.doc(`chatRoomLinks/${ROOM}`).get()).data()).toMatchObject({ participantUids: [OTHER], archived: true });

    const other = env.authenticatedContext(OTHER).database();
    await assertSucceeds(other.ref(`chatRooms/${ROOM}/messages`).get());
    await assertFails(other.ref(`chatRooms/${ROOM}/messages/m2`).set(message(OTHER)));
    const me = env.authenticatedContext(ME).database(); // 토큰이 아직 남아 있어도
    await assertFails(me.ref(`chatRooms/${ROOM}/messages`).get());
    await assertFails(me.ref(`chatRooms/${ROOM}/messages/m3`).set(message(ME)));
  });

  it("중간에 실패해도 다시 호출하면 이어서 끝내고, 이미 끝난 탈퇴를 다시 불러도 안전하다", async () => {
    failAuth = true;
    await expect(service().delete(ME)).rejects.toThrow("auth down");
    expect((await db.doc(`accountDeletions/${ME}`).get()).get("status")).toBe("FAILED");
    expect(await exists(`users/${ME}`)).toBe(false); // 앞 단계는 이미 반영
    failAuth = false;
    expect(await service().delete(ME)).toEqual({ deleted: true, closedRequests: 0, endedMatches: 0, leftRooms: 0 });
    expect(deletedUsers).toEqual([ME]);
    expect((await db.doc(`accountDeletions/${ME}`).get()).data()).toMatchObject({ status: "DONE", attempts: 2 });
    await expect(service().delete(ME)).resolves.toMatchObject({ deleted: true });
  });

  it("탈퇴 진행 기록은 앱이 읽거나 쓸 수 없다", async () => {
    await service().delete(ME);
    await assertFails(getDoc(doc(env.authenticatedContext(ME).firestore(), `accountDeletions/${ME}`)));
    await assertFails(getDoc(doc(env.authenticatedContext(OTHER).firestore(), `accountDeletions/${ME}`)));
  });

  describe("#130 리뷰: 탈퇴와 늦게 도는 채팅 연결", () => {
    it("탈퇴 뒤 늦게 실행된 연결은 거부되어 방·멤버·목록을 다시 만들지 않는다", async () => {
      await seedLateMatch(); // 수락은 됐지만 채팅 연결은 아직 실행되지 않은 매칭
      await service().delete(ME);
      for (const caller of [undefined, THIRD]) {
        await expect(new ChatLinkService(db, rtdb, () => new Date(NOW)).link(LATE, caller))
          .rejects.toMatchObject({ details: { reason: "PARTICIPANT_DELETED" } });
      }
      expect((await rtdb.ref(`chatRooms/${LATE}`).get()).exists()).toBe(false);
      expect((await rtdb.ref(`userChatRooms/${ME}`).get()).exists()).toBe(false);
      expect((await rtdb.ref(`userChatRooms/${THIRD}/${LATE}`).get()).exists()).toBe(false);
      expect((await db.doc(`matches/${LATE}`).get()).data()).toMatchObject({ status: "ENDED", chatReady: false });
    });

    it("lease 가 남은 연결이 있으면 탈퇴를 미루고, 끝난 뒤 다시 부르면 그 방까지 정리한다", async () => {
      await seedLateMatch();
      // 탈퇴 전에 시작해 RTDB 까지 쓴 연결(아직 READY 전)
      await db.doc(`chatLinkJobs/${LATE}`).set({ matchId: LATE, status: "PREPARING", workerId: "w1",
        leaseUntil: Timestamp.fromMillis(NOW + 60_000) });
      await rtdb.ref().update({
        [`chatRooms/${LATE}/control`]: { chatReady: true, writable: true, archived: false },
        [`chatRooms/${LATE}/members`]: { [ME]: { joinedAt: NOW }, [THIRD]: { joinedAt: NOW } },
        [`userChatRooms/${ME}/${LATE}`]: { otherUid: THIRD, status: "ACTIVE", hidden: false, unreadCount: 0 },
        [`userChatRooms/${THIRD}/${LATE}`]: { otherUid: ME, status: "ACTIVE", hidden: false, unreadCount: 0 },
      });
      const busy = await service().delete(ME).catch(e => e);
      expect(busy).toBeInstanceOf(AccountDeletionBusy);
      expect(busy.retryAfterMillis).toBe(60_000);
      expect((await db.doc(`accountDeletions/${ME}`).get()).get("status")).toBe("FAILED");
      expect(deletedUsers).toEqual([]); // 계정은 아직 지우지 않는다

      await expect(service(NOW + 61_000).delete(ME)).resolves.toMatchObject({ deleted: true });
      expect((await rtdb.ref(`chatRooms/${LATE}/members`).get()).val()).toEqual({ [THIRD]: expect.anything() });
      expect((await rtdb.ref(`chatRooms/${LATE}/control/archived`).get()).val()).toBe(true);
      expect((await rtdb.ref(`userChatRooms/${ME}`).get()).exists()).toBe(false);
      expect((await rtdb.ref(`userChatRooms/${THIRD}/${LATE}`).get()).val()).toMatchObject({ archived: true, status: "ENDED" });
      await assertFails(env.authenticatedContext(ME).database().ref(`chatRooms/${LATE}/messages`).get());
    });

    it("연결 도중 탈퇴가 시작되면 연결은 완료되지 않고, 이어지는 탈퇴가 쓰인 항목을 정리한다", async () => {
      await seedLateMatch();
      // 연결이 RTDB 를 쓴 직후(완료 표시 전) 탈퇴가 시작되는 순서를 만든다.
      const racing = new Proxy(rtdb, { get(target, key) {
        if (key !== "ref") return Reflect.get(target, key);
        return (path?: string) => {
          const ref = target.ref(path);
          if (path !== undefined) return ref;
          return new Proxy(ref, { get(r, k) {
            if (k === "update") return async (patch: object) => {
              await r.update(patch);
              await db.doc(`accountDeletions/${ME}`).set({ uid: ME, status: "RUNNING" });
            };
            const value = Reflect.get(r, k);
            return typeof value === "function" ? value.bind(r) : value;
          } });
        };
      } }) as typeof rtdb;
      await expect(new ChatLinkService(db, racing, () => new Date(NOW)).link(LATE))
        .rejects.toMatchObject({ details: { reason: "PARTICIPANT_DELETED" } });
      expect((await db.doc(`chatLinkJobs/${LATE}`).get()).get("status")).toBe("FAILED");
      expect((await db.doc(`chatRoomLinks/${LATE}`).get()).exists).toBe(false);
      expect((await db.doc(`matches/${LATE}`).get()).get("chatReady")).toBe(false);
      expect((await rtdb.ref(`userChatRooms/${ME}/${LATE}`).get()).exists()).toBe(true); // 이미 쓴 항목

      await service().delete(ME);
      expect((await rtdb.ref(`userChatRooms/${ME}`).get()).exists()).toBe(false);
      expect(Object.keys((await rtdb.ref(`chatRooms/${LATE}/members`).get()).val() ?? {})).toEqual([THIRD]);
      await expect(new ChatLinkService(db, rtdb, () => new Date(NOW + 20_000)).link(LATE, THIRD))
        .rejects.toMatchObject({ details: { reason: "PARTICIPANT_DELETED" } });
    });
  });

  describe("#132 BT-038·043 방 상태 잠금과 BT-039 알림 데이터", () => {
    const PAIR = chatPairKey([ME, OTHER]);
    const pair = async () => (await db.doc(`chatPairs/${PAIR}`).get()).data() ?? {};
    const leave = (uid: string, at = NOW) => new ChatLeaveService(db, rtdb, () => new Date(at)).leave(ROOM, uid);

    it("진행 매칭 종료는 BT-038 과 같이 stateRevision 을 올리고 방 상태 반영을 예약하며, 나가기 잠금은 풀고 끝낸다", async () => {
      const before = Number((await pair()).stateRevision ?? 0);
      const generation = Number((await db.doc(`roomStateJobs/${ROOM}`).get()).get("generation") ?? 0);
      await service().delete(ME);
      // 매칭 종료 1 + 방 나가기 잠금 1
      expect(Number((await pair()).stateRevision)).toBe(before + 2);
      expect(await pair()).toMatchObject({ roomStateOwner: null, roomStateLeaseUntil: null });
      expect((await db.doc(`roomStateJobs/${ROOM}`).get()).data()).toMatchObject({ status: "PENDING", generation: generation + 1 });
      expect((await db.doc(`chatLeaveJobs/${leaveJobId(ROOM, ME)}`).get()).data())
        .toMatchObject({ uid: ME, reason: "ACCOUNT_DELETED", status: "DONE", nextAttemptAt: null });

      // 예약된 방 상태 반영은 이미 보관된 방을 되살리지 않는다.
      await new RoomStateService(db, rtdb, () => new Date(NOW)).sync(ROOM, [ME, OTHER]);
      expect((await db.doc(`roomStateJobs/${ROOM}`).get()).get("status")).toBe("DONE");
      expect((await rtdb.ref(`userChatRooms/${OTHER}/${ROOM}`).get()).val()).toMatchObject({ archived: true, status: "ENDED" });
      expect((await rtdb.ref(`userChatRooms/${ME}`).get()).exists()).toBe(false);
    });

    it("방 상태 작업이 잠금(lease)을 쥐고 있으면 탈퇴를 미루고, 풀린 뒤 다시 부르면 끝낸다", async () => {
      await db.doc(`chatPairs/${PAIR}`).set({ roomStateOwner: "room-state-worker",
        roomStateLeaseUntil: Timestamp.fromMillis(NOW + 30_000) }, { merge: true });
      const busy = await service().delete(ME).catch(e => e);
      expect(busy).toBeInstanceOf(AccountDeletionBusy);
      expect(busy.retryAfterMillis).toBe(30_000);
      expect(Object.keys((await rtdb.ref(`chatRooms/${ROOM}/members`).get()).val()).sort()).toEqual([ME, OTHER]); // 방은 그대로
      expect((await pair()).roomStateOwner).toBe("room-state-worker"); // 남의 잠금을 빼앗지 않는다
      expect(deletedUsers).toEqual([]);

      await expect(service(NOW + 31_000).delete(ME)).resolves.toMatchObject({ deleted: true, leftRooms: 1 });
      expect((await rtdb.ref(`chatRooms/${ROOM}/members`).get()).val()).toEqual({ [OTHER]: expect.anything() });
      expect(deletedUsers).toEqual([ME]);
    });

    it("탈퇴와 상대의 나가기가 동시에 실행돼도 둘 다 끝나고, 방은 양쪽 모두 접근할 수 없는 보관 상태가 된다", async () => {
      await db.doc(`matches/${ROOM}`).update({ status: "ENDED", endReason: "MANUAL", reviewEligible: true }); // 나가기가 가능한 방
      const results = await Promise.allSettled([service().delete(ME), leave(OTHER)]);
      // 잠금에서 밀린 쪽은 재시도 가능한 오류로 끝나고, 다시 부르면 마저 처리된다.
      if (results[0].status === "rejected") {
        expect(results[0].reason).toBeInstanceOf(AccountDeletionBusy);
        await service().delete(ME);
      }
      if (results[1].status === "rejected") {
        expect(results[1].reason).toMatchObject({ details: { reason: "RETRY_LATER" } });
        await leave(OTHER);
      }
      expect((await rtdb.ref(`chatRooms/${ROOM}/members`).get()).exists()).toBe(false);
      expect((await rtdb.ref(`chatRooms/${ROOM}/control/archived`).get()).val()).toBe(true);
      expect((await rtdb.ref(`chatRooms/${ROOM}/messages/m1/content`).get()).val()).toBe("안녕하세요"); // 서버에만 보관
      expect((await rtdb.ref(`userChatRooms/${ME}`).get()).exists()).toBe(false);
      expect((await rtdb.ref(`userChatRooms/${OTHER}/${ROOM}/hidden`).get()).val()).toBe(true);
      expect((await db.doc(`chatRoomLinks/${ROOM}`).get()).get("participantUids")).toEqual([]);
      expect(await pair()).toMatchObject({ roomStateOwner: null, roomStateLeaseUntil: null });
      await assertFails(env.authenticatedContext(OTHER).database().ref(`chatRooms/${ROOM}/messages`).get());
      expect(deletedUsers).toEqual([ME]);
    });

    it("상대가 탈퇴한 방도 남은 사람이 BT-043 나가기로 정상적으로 나갈 수 있다", async () => {
      await service().delete(ME);
      await expect(leave(OTHER)).resolves.toEqual({ chatRoomId: ROOM, left: true });
      expect((await rtdb.ref(`chatRooms/${ROOM}/members`).get()).exists()).toBe(false);
      expect((await rtdb.ref(`userChatRooms/${OTHER}/${ROOM}`).get()).val()).toMatchObject({ hidden: true, archived: true });
      expect((await rtdb.ref(`userChatRooms/${ME}`).get()).exists()).toBe(false); // 지운 목록을 다시 만들지 않는다
      expect((await db.doc(`chatRoomLinks/${ROOM}`).get()).get("participantUids")).toEqual([]);
      await expect(leave(OTHER)).resolves.toEqual({ chatRoomId: ROOM, left: true }); // 멱등
    });

    it("기기 토큰·알림 설정·공강 알림 예약을 지우고, 대기·전송 중 푸시는 SKIPPED 로 끝내 탈퇴 뒤 푸시가 가지 않는다", async () => {
      const at = Timestamp.fromMillis(NOW);
      await db.doc("notificationDevices/d-me").set({ uid: ME, token: "token-me", updatedAt: at });
      await db.doc("notificationDevices/d-other").set({ uid: OTHER, token: "token-other", updatedAt: at });
      await db.doc(`notificationSettings/${ME}`).set({ message: true, request: true, popup: true });
      await db.doc(`availabilityNotificationJobs/${ME}`).set({ uid: ME, dueAt: Timestamp.fromMillis(NOW + 3_600_000) });
      await db.doc(`notifications/${ME}/items/n1`).set({ type: "message", targetId: ROOM, readAt: null });
      await db.doc("notificationPushJobs/p-pending").set({ uid: ME, notificationId: "n1", status: "PENDING", attempts: 0, nextAttemptAt: at });
      await db.doc("notificationPushJobs/p-sending").set({ uid: ME, notificationId: "n1", status: "SENDING", attempts: 1, nextAttemptAt: at });
      await db.doc("notificationPushJobs/p-sent").set({ uid: ME, notificationId: "n1", status: "SENT", attempts: 1, nextAttemptAt: null });
      await db.doc("notificationPushJobs/p-other").set({ uid: OTHER, notificationId: "n9", status: "PENDING", attempts: 0, nextAttemptAt: at });

      await service().delete(ME);
      for (const path of ["notificationDevices/d-me", `notificationSettings/${ME}`, `availabilityNotificationJobs/${ME}`, `notifications/${ME}/items/n1`]) {
        expect(await exists(path), path).toBe(false);
      }
      expect(await exists("notificationDevices/d-other")).toBe(true);
      for (const id of ["p-pending", "p-sending"]) {
        expect((await db.doc(`notificationPushJobs/${id}`).get()).data(), id).toMatchObject({ status: "SKIPPED", nextAttemptAt: null, terminalAt: Timestamp.fromMillis(NOW) });
      }
      expect((await db.doc("notificationPushJobs/p-sent").get()).get("status")).toBe("SENT");
      expect((await db.doc("notificationPushJobs/p-other").get()).get("status")).toBe("PENDING");

      // 탈퇴 뒤 늦게 도는 알림 이벤트·재전송: 새 알림을 만들지 않고 FCM 도 호출하지 않는다.
      const send = vi.fn();
      const notices = new NotificationService(db, { sendEachForMulticast: send }, () => new Date(NOW + 1_000));
      await notices.emit(ME, `message:${ROOM}:late`, { type: "message", targetId: ROOM, actorUid: OTHER });
      expect((await db.collection(`notifications/${ME}/items`).get()).empty).toBe(true);
      expect((await db.collection("notificationPushJobs").where("uid", "==", ME).get()).size).toBe(3);
      await notices.deliver("p-pending");
      await notices.deliver("p-sending");
      expect(send).not.toHaveBeenCalled();
      expect((await db.doc("notificationPushJobs/p-pending").get()).get("status")).toBe("SKIPPED");
    });

    describe("#158 리뷰(D) 경합·부분 실패", () => {
      /** RTDB 루트 multi-path update(연결의 마지막 RTDB 쓰기) 직후 탈퇴 시작 표시를 남기는 RTDB. */
      const deletionStartsAfterRootUpdate = () => new Proxy(rtdb, { get(target, key) {
        if (key !== "ref") return Reflect.get(target, key);
        return (path?: string) => {
          const ref = target.ref(path);
          if (path !== undefined) return ref;
          return new Proxy(ref, { get(r, k) {
            if (k === "update") return async (patch: object) => {
              await r.update(patch);
              await db.doc(`accountDeletions/${ME}`).set({ uid: ME, status: "RUNNING" });
            };
            const value = Reflect.get(r, k);
            return typeof value === "function" ? value.bind(r) : value;
          } });
        };
      } }) as typeof rtdb;

      async function seedPush() {
        const at = Timestamp.fromMillis(NOW);
        await db.doc("notificationDevices/d-me").set({ uid: ME, token: "token-me", updatedAt: at });
        await db.doc(`notifications/${ME}/items/n1`).set({ type: "message", targetId: ROOM, title: "새 메시지가 도착했어요", readAt: null, createdAt: at });
        await db.doc("notificationPushJobs/p1").set({ uid: ME, notificationId: "n1", status: "PENDING", attempts: 0, nextAttemptAt: at });
      }
      /** 전송기가 기기 토큰을 읽은 직후(FCM 호출 전)에 hook 을 실행하는 Firestore. */
      const afterDeviceRead = (hook: () => Promise<unknown>) => new Proxy(db, { get(target, key) {
        const value = Reflect.get(target, key);
        if (key !== "collection") return typeof value === "function" ? value.bind(target) : value;
        return (name: string) => {
          const collection = target.collection(name);
          if (name !== "notificationDevices") return collection;
          return { where: (field: string, op: FirebaseFirestore.WhereFilterOp, v: unknown) => ({ limit: (n: number) => ({
            get: async () => { const read = await collection.where(field, op, v).limit(n).get(); await hook(); return read; } }) }) };
        };
      } }) as typeof db;

      it("[P1] 토큰을 읽어 둔 전송기는 그 사이 탈퇴가 끝났으면 FCM 을 부르지 않고 SKIPPED 를 덮어쓰지 않는다", async () => {
        await seedPush();
        const send = vi.fn(async () => ({ responses: [{ success: true }], successCount: 1, failureCount: 0 }));
        await new NotificationService(afterDeviceRead(() => service().delete(ME)), { sendEachForMulticast: send } as never,
          () => new Date(NOW)).deliver("p1");
        expect(deletedUsers).toEqual([ME]);
        expect(send).not.toHaveBeenCalled();
        expect((await db.doc("notificationPushJobs/p1").get()).data()).toMatchObject({ status: "SKIPPED", nextAttemptAt: null });
      });

      it("[P1] 탈퇴가 시작만 됐어도(진행 표시 있음) 전송하지 않고 그 시도를 SKIPPED 로 끝낸다", async () => {
        await seedPush();
        const send = vi.fn();
        await new NotificationService(afterDeviceRead(() => db.doc(`accountDeletions/${ME}`).set({ uid: ME, status: "RUNNING" })),
          { sendEachForMulticast: send } as never, () => new Date(NOW)).deliver("p1");
        expect(send).not.toHaveBeenCalled();
        expect((await db.doc("notificationPushJobs/p1").get()).data())
          .toMatchObject({ status: "SKIPPED", skipReason: "ACCOUNT_DELETED", nextAttemptAt: null, attempts: 1 });
      });

      it("[P1] 탈퇴와 무관한 전송은 그대로 SENT 로 끝난다", async () => {
        await seedPush();
        const send = vi.fn(async () => ({ responses: [{ success: true }], successCount: 1, failureCount: 0 }));
        await new NotificationService(db, { sendEachForMulticast: send } as never, () => new Date(NOW)).deliver("p1");
        expect(send).toHaveBeenCalledTimes(1);
        expect((await db.doc("notificationPushJobs/p1").get()).get("status")).toBe("SENT");
      });

      it("[P2] 연결 완료 전에 탈퇴한 새 방도 pairId 를 갖춘 링크가 남아, 남은 사람이 나갈 수 있다", async () => {
        await seedLateMatch();
        await expect(new ChatLinkService(db, deletionStartsAfterRootUpdate(), () => new Date(NOW)).link(LATE))
          .rejects.toMatchObject({ details: { reason: "PARTICIPANT_DELETED" } });
        await service().delete(ME);
        const latePair = chatPairKey([ME, THIRD]);
        expect((await db.doc(`chatRoomLinks/${LATE}`).get()).data()).toMatchObject({ pairId: latePair, participantUids: [THIRD], archived: true });
        expect((await db.doc(`chatPairs/${latePair}`).get()).get("pendingMatchId")).toBeNull();

        await expect(new ChatLeaveService(db, rtdb, () => new Date(NOW)).leave(LATE, THIRD)).resolves.toEqual({ chatRoomId: LATE, left: true });
        expect((await rtdb.ref(`chatRooms/${LATE}/members`).get()).exists()).toBe(false);
        expect((await rtdb.ref(`userChatRooms/${THIRD}/${LATE}`).get()).val()).toMatchObject({ hidden: true, archived: true });
      });

      it("[P2] 기존 방을 재사용하던 연결이 탈퇴로 실패해도 pendingMatchId 를 비워 상대가 나갈 수 있다", async () => {
        const NEXT = "d".repeat(64); // 같은 두 사람의 다음 약속 → 기존 ROOM 재사용
        await db.doc(`matches/${NEXT}`).set({ requestId: NEXT, participantUids: [ME, OTHER], purpose: "스터디",
          meetingDate: "2026-11-25", startMinute: 960, endMinute: 1080, status: "ACTIVE", chatReady: false, createdAt: Timestamp.fromMillis(NOW) });
        await expect(new ChatLinkService(db, deletionStartsAfterRootUpdate(), () => new Date(NOW)).link(NEXT))
          .rejects.toMatchObject({ details: { reason: "PARTICIPANT_DELETED" } });
        expect((await pair()).pendingMatchId).toBe(NEXT); // 실패한 연결의 흔적

        await service().delete(ME);
        expect(await pair()).toMatchObject({ pendingMatchId: null, roomStateOwner: null, roomStateLeaseUntil: null });
        await expect(leave(OTHER)).resolves.toEqual({ chatRoomId: ROOM, left: true });
        expect((await rtdb.ref(`chatRooms/${ROOM}/members`).get()).exists()).toBe(false);
        // 탈퇴 표시가 남아 있어 실패한 연결을 다시 시도해도 방을 되살리지 않는다.
        await expect(new ChatLinkService(db, rtdb, () => new Date(NOW + 20_000)).link(NEXT, OTHER))
          .rejects.toMatchObject({ details: { reason: "PARTICIPANT_DELETED" } });
      });

      it("[P2] lease 가 살아 있는 연결의 pendingMatchId 는 비우지 않고 탈퇴를 미룬다", async () => {
        await seedLateMatch();
        const latePair = chatPairKey([ME, THIRD]);
        await db.doc(`chatPairs/${latePair}`).set({ participantUids: [ME, THIRD], pendingMatchId: LATE });
        await db.doc(`chatLinkJobs/${LATE}`).set({ matchId: LATE, status: "PREPARING", workerId: "w1", leaseUntil: Timestamp.fromMillis(NOW + 45_000) });
        await rtdb.ref(`userChatRooms/${ME}/${LATE}`).set({ otherUid: THIRD, status: "ACTIVE", hidden: false, unreadCount: 0 });
        const busy = await service().delete(ME).catch(e => e);
        expect(busy).toBeInstanceOf(AccountDeletionBusy);
        expect((await db.doc(`chatPairs/${latePair}`).get()).get("pendingMatchId")).toBe(LATE);
      });
    });

    it("탈퇴 직전에 시작된 검색이 개인 데이터 삭제 뒤에 쓴 점수도 계정 삭제 전에 지운다", async () => {
      const lateScore = new AccountDeletionService(db, rtdb,
        { async deleteUserFiles() { await db.doc(`matchScores/${OTHER}_${ME}`).set({ searcherUid: OTHER, candidateUid: ME, score: 75 }); } },
        { async deleteUser(uid) { deletedUsers.push(uid); } }, () => new Date(NOW));
      await lateScore.delete(ME);
      expect(await exists(`matchScores/${OTHER}_${ME}`)).toBe(false);
      expect(await exists(`matchScores/${OTHER}_${THIRD}`)).toBe(true);
    });
  });
});
