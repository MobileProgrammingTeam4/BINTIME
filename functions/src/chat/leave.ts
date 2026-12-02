import { randomUUID } from "node:crypto";
import type { Database } from "firebase-admin/database";
import { FieldValue, Timestamp, type DocumentReference, type DocumentSnapshot, type Firestore, type Transaction } from "firebase-admin/firestore";
import { HttpsError } from "firebase-functions/v2/https";

/**
 * BT-043 채팅방 나가기. 매칭 종료(BT-038)와 별개 이벤트다.
 *
 * - 방에 연결된 matches 중 ACTIVE 가 하나라도 있으면 거절한다(상단 대표 약속 하나만 보지 않는다).
 * - 잠금은 BT-038 계약을 그대로 쓴다(chatPairs/{pairId}): pendingMatchId(연결 중)·roomStateOwner/roomStateLeaseUntil(120초 lease)
 *   이 있으면 거절하고, 통과하면 같은 트랜잭션에서 stateRevision 을 올리고 lease 를 잡는다.
 * - 멤버 제거·나간 사람 목록 hidden·방 보관(control)·남은 사람 목록 archived 를 한 번의 RTDB update 로 적용한다(BT-034 §4).
 * - 메시지·안읽음은 건드리지 않는다. 메시지 최종 삭제는 신고 담당·SM 후속 합의 전에는 하지 않는다.
 * - 멱등: 이미 나갔으면 성공. RTDB 반영이 실패하면 다시 불러 끝까지 처리할 수 있다.
 * - 복구: lease 를 잡는 트랜잭션에서 서버 전용 chatLeaveJobs/{roomId}_{uid} 를 남긴다. RTDB 반영 뒤 chatRoomLinks 갱신이
 *   실패하면(내 목록이 이미 hidden 이라 앱에서 다시 부를 수 없음) 스케줄러가 retryBatch 로 RTDB 실제 상태를 보고 마저 갱신한다.
 *   멤버가 아직 남아 있으면 나가기가 반영되지 않은 것이므로 대신 나가지 않고 작업을 취소한다.
 */
export const LEAVE_LEASE_MILLIS = 120_000;
export const LEAVE_RETRY_MILLIS = 10_000;
const JOBS = "chatLeaveJobs";
export const leaveJobId = (roomId: string, uid: string) => `${roomId}_${uid}`;
const KEY = /^[a-f0-9]{64}$/;

const failure = (reason: string, details: Record<string, unknown> = {}) =>
  new HttpsError("failed-precondition", "채팅방을 나가지 못했어요.", { reason, ...details });
const denied = () => new HttpsError("permission-denied", "이 채팅방을 나갈 수 없어요.");

export interface LeaveResult {
  chatRoomId: string;
  left: true;
}

interface Claim {
  pairId: string;
  pairUids: string[];
  remaining: string[];
}

export class ChatLeaveService {
  constructor(private readonly db: Firestore, private readonly rtdb: Database,
    private readonly now: () => Date = () => new Date()) {}

  async leave(roomId: string, uid: string): Promise<LeaveResult> {
    const owner = randomUUID();
    const linkRef = this.db.doc(`chatRoomLinks/${roomId}`), jobRef = this.db.doc(`${JOBS}/${leaveJobId(roomId, uid)}`);
    const claim = await this.db.runTransaction<Claim | null>(async tx => {
      const link = await tx.get(linkRef);
      if (!link.exists) throw denied();
      const pairId = link.get("pairId");
      const linked = link.get("participantUids");
      if (typeof pairId !== "string" || !KEY.test(pairId) || !Array.isArray(linked)) throw failure("INVALID_ROOM");
      const pairRef = this.db.doc(`chatPairs/${pairId}`);
      // 단일 필드 조건만 쓴다(복합 인덱스 불필요). 한 방의 약속 수는 적다.
      const [pair, matches] = await Promise.all([tx.get(pairRef), tx.get(this.db.collection("matches").where("chatRoomId", "==", roomId))]);
      const pairUids = pair.get("participantUids");
      if (!Array.isArray(pairUids) || pairUids.length !== 2 || pairUids.some(u => typeof u !== "string")) throw failure("INVALID_ROOM");
      if (!pairUids.includes(uid)) throw denied();
      // 이미 나간 사람(목록 참여자에서 빠짐)은 다시 부르면 성공으로 끝낸다.
      if (!linked.includes(uid)) return null;
      if (matches.docs.some(match => match.get("status") === "ACTIVE")) throw failure("ACTIVE_MATCH");
      const now = this.now().getTime();
      if (pair.get("pendingMatchId")) throw failure("RETRY_LATER", { retryAfterMillis: 10_000 });
      const lease = pair.get("roomStateLeaseUntil");
      if (lease instanceof Timestamp && lease.toMillis() > now) {
        throw failure("RETRY_LATER", { retryAfterMillis: lease.toMillis() - now });
      }
      tx.set(pairRef, { stateRevision: FieldValue.increment(1), roomStateOwner: owner,
        roomStateLeaseUntil: Timestamp.fromMillis(now + LEAVE_LEASE_MILLIS) }, { merge: true });
      // 이 호출이 중간에 끊겨도 lease 만료 뒤 스케줄러가 RTDB 상태를 보고 정리한다.
      tx.set(jobRef, { roomId, uid, pairId, status: "PENDING", owner, nextAttemptAt: Timestamp.fromMillis(now + LEAVE_LEASE_MILLIS),
        createdAt: Timestamp.fromMillis(now), updatedAt: Timestamp.fromMillis(now) });
      return { pairId, pairUids: pairUids as string[], remaining: (linked as string[]).filter(u => u !== uid) };
    });
    if (!claim) return { chatRoomId: roomId, left: true };

    const pairRef = this.db.doc(`chatPairs/${claim.pairId}`);
    try {
      await this.applyRoom(roomId, uid, claim);
      await this.db.runTransaction(async tx => {
        const [pair, link] = await Promise.all([tx.get(pairRef), tx.get(linkRef)]);
        this.finishLink(tx, linkRef, link, uid, jobRef);
        if (pair.get("roomStateOwner") === owner) tx.set(pairRef, { roomStateOwner: null, roomStateLeaseUntil: null }, { merge: true });
      });
      return { chatRoomId: roomId, left: true };
    } catch (error) {
      // lease 를 바로 풀어 다시 시도할 수 있게 하고, 복구 작업을 곧 돌게 앞당긴다. 이 쓰기마저 실패해도
      // lease 는 120초 뒤 만료되고 복구 작업은 claim 때 정한 시각에 돈다.
      try {
        await this.db.runTransaction(async tx => {
          const [pair, job] = await Promise.all([tx.get(pairRef), tx.get(jobRef)]);
          if (pair.get("roomStateOwner") === owner) tx.set(pairRef, { roomStateOwner: null, roomStateLeaseUntil: null }, { merge: true });
          // 복구가 그 사이 먼저 취소했더라도 내 작업이면 다시 예약한다. 복구는 RTDB 실제 상태로 다시 판정한다.
          if (job.get("owner") === owner && job.get("status") !== "DONE") {
            tx.set(jobRef, { status: "PENDING", nextAttemptAt: Timestamp.fromMillis(this.now().getTime() + LEAVE_RETRY_MILLIS),
              updatedAt: Timestamp.fromDate(this.now()) }, { merge: true });
          }
        });
      } catch { /* lease expires, job stays scheduled */ }
      if (error instanceof HttpsError) throw error;
      throw failure("RETRY_LATER", { retryAfterMillis: LEAVE_RETRY_MILLIS });
    }
  }

  /**
   * 스케줄러 복구(BT-038 maintainMatches → RoomStateService.retryBatch). 예정 시각이 지난 작업만 본다.
   * nextAttemptAt 단일 필드 조건이라 복합 인덱스가 필요 없고, 끝난 작업은 nextAttemptAt=null 이라 조회되지 않는다.
   */
  async retryBatch(limit = 20): Promise<{ done: number; canceled: number; skipped: number; failed: number }> {
    const jobs = await this.db.collection(JOBS).where("nextAttemptAt", "<=", Timestamp.fromDate(this.now())).limit(limit).get();
    const result = { done: 0, canceled: 0, skipped: 0, failed: 0 };
    for (const job of jobs.docs) {
      try { result[await this.recover(job.ref)]++; } catch { result.failed++; /* 다음 주기에 다시 */ }
    }
    return result;
  }

  private async recover(jobRef: DocumentReference): Promise<"done" | "canceled" | "skipped"> {
    const job = await jobRef.get();
    const roomId = job.get("roomId"), uid = job.get("uid"), owner = job.get("owner");
    if (typeof roomId !== "string" || !KEY.test(roomId) || typeof uid !== "string" || !uid) {
      await jobRef.set({ status: "CANCELED", nextAttemptAt: null, updatedAt: Timestamp.fromDate(this.now()) }, { merge: true });
      return "canceled";
    }
    // RTDB multi-path update 는 원자적이다. 멤버가 빠져 있으면 나가기 반영이 끝난 것이다.
    const applied = !(await this.rtdb.ref(`chatRooms/${roomId}/members/${uid}`).get()).exists();
    const linkRef = this.db.doc(`chatRoomLinks/${roomId}`);
    return this.db.runTransaction<"done" | "canceled" | "skipped">(async tx => {
      const [current, link] = await Promise.all([tx.get(jobRef), tx.get(linkRef)]);
      if (current.get("status") !== "PENDING") return current.get("status") === "DONE" ? "done" : "canceled";
      // 사용자가 다시 불러 새 작업(새 owner·미래 예정 시각)이 되었으면 그 호출에 맡긴다.
      const due = current.get("nextAttemptAt");
      if (current.get("owner") !== owner || !(due instanceof Timestamp) || due.toMillis() > this.now().getTime()) return "skipped";
      if (!applied) {
        tx.set(jobRef, { status: "CANCELED", nextAttemptAt: null, updatedAt: Timestamp.fromDate(this.now()) }, { merge: true });
        return "canceled";
      }
      this.finishLink(tx, linkRef, link, uid, jobRef);
      return "done";
    });
  }

  /** 지금 참여자 목록에서 나간 사람만 뺀다(상대가 먼저 나간 경우를 덮어쓰지 않도록 스냅샷을 쓰지 않는다). */
  private finishLink(tx: Transaction, linkRef: DocumentReference, link: DocumentSnapshot, uid: string, jobRef: DocumentReference) {
    const now = Timestamp.fromDate(this.now());
    if (link.exists) {
      const linked = link.get("participantUids");
      const remaining = Array.isArray(linked) ? linked.filter(u => u !== uid) : [];
      // #175: 두 번째 사람이 나간 시각을 한 번만 기록한다(30일 보관 기준). 다시 불려도 덮어쓰지 않는다.
      const bothLeft = remaining.length === 0 && !(link.get("bothLeftAt") instanceof Timestamp) ? { bothLeftAt: now } : {};
      tx.set(linkRef, { participantUids: remaining, archived: true, chatReady: false, updatedAt: now, ...bothLeft }, { merge: true });
    }
    tx.set(jobRef, { status: "DONE", nextAttemptAt: null, updatedAt: now }, { merge: true });
  }

  /** 멤버 제거·hidden·보관을 한 번의 multi-path update 로. 이미 지워진 목록 항목은 부분 필드로 다시 만들지 않는다. */
  private async applyRoom(roomId: string, uid: string, claim: Claim) {
    const members = Object.keys((await this.rtdb.ref(`chatRooms/${roomId}/members`).get()).val() ?? {});
    // 제3자 멤버가 있는 잘못된 방은 바꾸지 않는다(link.ts 와 같은 기준).
    if (members.some(member => !claim.pairUids.includes(member))) throw failure("INVALID_ROOM");
    const patch: Record<string, unknown> = {
      [`chatRooms/${roomId}/members/${uid}`]: null,
      [`chatRooms/${roomId}/control`]: { archived: true, writable: false, chatReady: false },
    };
    for (const member of claim.pairUids) {
      const entry = (await this.rtdb.ref(`userChatRooms/${member}/${roomId}`).get()).val();
      if (entry === null) continue;
      patch[`userChatRooms/${member}/${roomId}/archived`] = true;
      patch[`userChatRooms/${member}/${roomId}/chatReady`] = false;
      patch[`userChatRooms/${member}/${roomId}/status`] = "ENDED";
      // 나간 사람(이번 호출자와 이미 나간 사람)만 목록에서 숨긴다. 남은 사람은 이전 대화로 계속 본다.
      if (!claim.remaining.includes(member)) patch[`userChatRooms/${member}/${roomId}/hidden`] = true;
    }
    await this.rtdb.ref().update(patch);
  }
}
