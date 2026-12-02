import { randomUUID } from "node:crypto";
import type { Database } from "firebase-admin/database";
import { FieldValue, Timestamp, type DocumentReference, type DocumentSnapshot, type Firestore } from "firebase-admin/firestore";
import { LEAVE_LEASE_MILLIS, LEAVE_RETRY_MILLIS, leaveJobId } from "../chat/leave";
import { chatPairKey } from "../chat/pair";

/**
 * B · BT-045 회원 탈퇴 (docs/BT-045.md). 팀 결정: 내 개인 데이터는 삭제하고, 상대에게 남는 기록은 UID 만 남긴다(비식별).
 *
 * 순서(각 단계는 멱등이라 중간에 실패해도 같은 사용자가 다시 호출하면 이어서 끝낸다):
 *  1. 검색·신규 요청에서 즉시 빠지도록 matchSettings·publicProfiles 를 먼저 지운다.
 *     기기 토큰(notificationDevices)도 먼저 지워 탈퇴 도중에도 이 기기로 푸시가 가지 않게 한다(#132, BT-039).
 *  2. 대기 요청: 보낸 것 CANCELED, 받은 것 REJECTED, terminalReason = ACCOUNT_DELETED (BT-046 차단 정리와 같은 방식).
 *  3. ACTIVE 확정 매칭: ENDED, endReason = ACCOUNT_DELETED, reviewEligible = false (BT-038 종료 스키마).
 *     BT-038 MatchEndService 와 같이 chatPairs.stateRevision 을 올리고 roomStateJobs 를 등록한다(#132).
 *  4. 채팅방: 나가기와 같게 처리. 내 멤버 권한·목록 항목을 지우고 방은 보관(읽기 전용)한다.
 *     남은 상대는 이전 대화를 읽을 수 있다(BT-034 한 명 이탈). 메시지는 지우지 않는다(신고 검토용, 보관 기간은 후속 합의).
 *     BT-043 나가기와 같은 chatPairs 잠금(roomStateOwner·roomStateLeaseUntil)을 잡고, 서버 전용 chatLeaveJobs 로 복구한다(#132).
 *  5. 개인 데이터 삭제: users(+blockedUsers)·timetables(+courses)·availability·notifications·requestUserGuards·
 *     aiUsage·matchScores(양방향)·notificationSettings·availabilityNotificationJobs·Storage(profileImages·timetableImages)·
 *     RTDB userChatRooms/{uid}. 이 UID 의 대기·전송 중 notificationPushJobs 는 SKIPPED·nextAttemptAt=null 로 끝낸다.
 *     users 를 먼저 지우므로 늦게 도는 알림 이벤트는 새 알림을 만들지 않는다(NotificationService.emit 이 users 를 확인).
 *  6. 마지막에 Auth 계정을 지운다. 같은 학교 이메일로 다시 가입하면 새 UID 의 새 계정이다.
 *     그 직전에 matchScores 를 한 번 더 지운다. 탈퇴 전에 시작된 검색이 5단계 뒤에 점수를 쓸 수 있기 때문이다(#130 A 리뷰).
 *
 * 남기는 것: matchRequests·matches 의 시간 스냅샷(상대 기록 보존, BT-047)과 채팅 메시지(senderId 는 UID 뿐).
 * 상대 화면은 공개 프로필이 없어 "알 수 없는 사용자"로 보인다. 다른 사람의 차단 목록에 남은 내 UID 도 그대로 둔다.
 * 진행 상황은 서버 전용 accountDeletions/{uid} 에 남긴다(Rules 기본 거부).
 */

export interface AccountFiles {
  /** profileImages/{uid}/, timetableImages/{uid}/ 아래 파일을 모두 지운다. 없으면 성공. */
  deleteUserFiles(uid: string): Promise<void>;
}

export interface AccountAuth {
  /** Auth 사용자 삭제. 이미 없으면 성공으로 본다. */
  deleteUser(uid: string): Promise<void>;
}

export interface DeletionResult {
  deleted: true;
  closedRequests: number;
  endedMatches: number;
  leftRooms: number;
}

const PAGE = 100;
/** 실제 방·pair 키 형식(chatPairKey·matchId 와 같은 64자리 hex). 옛 테스트 방은 복구 작업을 만들지 않는다. */
const KEY = /^[a-f0-9]{64}$/;
const OPEN_PUSH: unknown[] = ["PENDING", "SENDING"];
const validPair = (uids: unknown): uids is string[] => Array.isArray(uids) && uids.length === 2 && new Set(uids).size === 2
  && uids.every(u => typeof u === "string" && !!u);

/** 진행 중인 채팅 연결이 끝나야 탈퇴를 마칠 수 있다. 잠시 뒤 다시 호출하면 이어서 진행한다. */
export class AccountDeletionBusy extends Error {
  constructor(readonly retryAfterMillis: number) {
    super("chat link in progress");
  }
}

export class AccountDeletionService {
  constructor(private readonly db: Firestore, private readonly rtdb: Database,
    private readonly files: AccountFiles, private readonly auth: AccountAuth,
    private readonly now: () => Date = () => new Date()) {}

  async delete(uid: string): Promise<DeletionResult> {
    const jobRef = this.db.doc(`accountDeletions/${uid}`);
    await this.db.runTransaction(async tx => {
      const job = await tx.get(jobRef);
      tx.set(jobRef, { uid, status: "RUNNING", attempts: FieldValue.increment(1),
        ...(job.exists ? {} : { startedAt: this.timestamp() }), updatedAt: this.timestamp() }, { merge: true });
    });
    try {
      await this.hideFromMatching(uid);
      const closedRequests = await this.closeRequests(uid);
      const endedMatches = await this.endMatches(uid);
      await this.waitForChatLinks(uid);
      const leftRooms = await this.leaveRooms(uid);
      await this.deletePersonalData(uid);
      await this.files.deleteUserFiles(uid);
      await this.deleteMatchScores(uid);
      await this.auth.deleteUser(uid);
      await jobRef.set({ status: "DONE", finishedAt: this.timestamp(), updatedAt: this.timestamp() }, { merge: true });
      return { deleted: true, closedRequests, endedMatches, leftRooms };
    } catch (error) {
      await jobRef.set({ status: "FAILED", updatedAt: this.timestamp() }, { merge: true }).catch(() => undefined);
      throw error;
    }
  }

  private timestamp() {
    return Timestamp.fromDate(this.now());
  }

  /** 검색 후보(matchSettings)와 요청 생성·수락의 공개 프로필 검사에서 바로 빠진다. 푸시를 받을 기기 토큰도 먼저 지운다. */
  private async hideFromMatching(uid: string) {
    const batch = this.db.batch();
    batch.delete(this.db.doc(`matchSettings/${uid}`));
    batch.delete(this.db.doc(`publicProfiles/${uid}`));
    await batch.commit();
    await this.deleteWhere("notificationDevices", "uid", uid);
  }

  private async closeRequests(uid: string): Promise<number> {
    let closed = 0;
    for (const [field, status] of [["fromUid", "CANCELED"], ["toUid", "REJECTED"]] as const) {
      for (;;) {
        const page = await this.db.collection("matchRequests").where(field, "==", uid)
          .where("status", "==", "PENDING").limit(PAGE).get();
        if (page.empty) break;
        for (const doc of page.docs) if (await this.closeRequest(doc.ref, status)) closed++;
        if (page.size < PAGE) break;
      }
    }
    return closed;
  }

  /** 요청 하나를 트랜잭션으로 끝낸다. 그 사이 상대가 수락·취소했으면 건드리지 않는다. */
  private async closeRequest(ref: DocumentReference, status: "CANCELED" | "REJECTED"): Promise<boolean> {
    return this.db.runTransaction(async tx => {
      const doc = await tx.get(ref);
      if (doc.get("status") !== "PENDING") return false;
      const parties = [doc.get("fromUid"), doc.get("toUid")].filter((u): u is string => typeof u === "string" && !!u);
      // 요청 생성·수락(BT-031)과 같은 사용자 잠금 문서에서 경합하게 한다. 재신청 제한(cooldownUntil)은 만들지 않는다.
      await Promise.all(parties.map(u => tx.get(this.db.doc(`requestUserGuards/${u}`))));
      const at = this.timestamp();
      tx.update(ref, { status, terminalReason: "ACCOUNT_DELETED", updatedAt: at, terminalAt: at });
      for (const u of parties) tx.set(this.db.doc(`requestUserGuards/${u}`), { revision: FieldValue.increment(1) }, { merge: true });
      return true;
    });
  }

  private async endMatches(uid: string): Promise<number> {
    const matches = await this.db.collection("matches").where("participantUids", "array-contains", uid).get();
    let ended = 0;
    for (const match of matches.docs) {
      if (match.get("status") !== "ACTIVE") continue;
      const changed = await this.db.runTransaction(async tx => {
        const doc = await tx.get(match.ref);
        if (doc.get("status") !== "ACTIVE") return false;
        const at = this.timestamp();
        // BT-038 종료 스키마. 상대가 남긴 매칭은 후기 대상이 아니다.
        tx.update(match.ref, { status: "ENDED", endedAt: at, endReason: "ACCOUNT_DELETED", endedBy: null,
          endProcessedAt: at, reviewEligible: false, updatedAt: at });
        // BT-038 MatchEndService 와 같은 계약: 연결·나가기와의 직렬화 지점(stateRevision)을 올리고 방 상태 반영을 예약한다.
        const participants = doc.get("participantUids"), roomId = doc.get("chatRoomId");
        if (validPair(participants)) {
          tx.set(this.db.doc(`chatPairs/${chatPairKey(participants)}`), { stateRevision: FieldValue.increment(1) }, { merge: true });
          if (typeof roomId === "string" && roomId) {
            tx.set(this.db.doc(`roomStateJobs/${roomId}`), { roomId, participantUids: participants,
              generation: FieldValue.increment(1), status: "PENDING", nextAttemptAt: at }, { merge: true });
          }
        }
        return true;
      });
      if (changed) ended++;
    }
    return ended;
  }

  /**
   * #130 리뷰(D): 탈퇴 시작(accountDeletions) 뒤에는 ChatLinkService 가 새 연결을 거부한다. 그 전에 시작해 아직 lease 가
   * 남은 연결은 RTDB 에 멤버·목록을 쓸 수 있으므로, 끝날 때까지 탈퇴를 미룬다(재시도 가능한 오류). 연결이 끝나거나
   * lease 가 지나면 다시 호출했을 때 그 방까지 아래 leaveRooms 가 정리한다.
   */
  private async waitForChatLinks(uid: string) {
    const matches = await this.db.collection("matches").where("participantUids", "array-contains", uid).get();
    const now = this.now().getTime();
    for (const match of matches.docs) {
      const job = await this.db.doc(`chatLinkJobs/${match.id}`).get();
      const lease = job.get("leaseUntil");
      if (job.get("status") === "PREPARING" && lease instanceof Timestamp && lease.toMillis() > now) {
        throw new AccountDeletionBusy(lease.toMillis() - now);
      }
    }
  }

  /** 내 목록과 참여 기록에 있는 모든 방에서 나간다. 남은 사람은 보관된 방을 읽기만 한다. */
  private async leaveRooms(uid: string): Promise<number> {
    const [entries, links] = await Promise.all([
      this.rtdb.ref(`userChatRooms/${uid}`).get(),
      this.db.collection("chatRoomLinks").where("participantUids", "array-contains", uid).get(),
    ]);
    const others = new Map<string, string | undefined>(links.docs.map(doc => [doc.id, undefined]));
    entries.forEach(child => {
      const other = child.child("otherUid").val();
      if (child.key) others.set(child.key, typeof other === "string" && other ? other : others.get(child.key));
    });
    for (const [roomId, other] of others) await this.leaveRoom(uid, roomId, other);
    return others.size;
  }

  /**
   * 방 하나에서 나간다(#132). BT-043 ChatLeaveService 와 같은 잠금 계약:
   *  - chatPairs/{pairId} 의 roomStateLeaseUntil 이 남아 있으면(방 상태 반영·다른 나가기 진행 중) 재시도 가능한 오류로 미룬다.
   *  - 잠금을 잡는 트랜잭션에서 stateRevision 을 올리고 chatLeaveJobs/{roomId}_{uid} 를 남긴다. RTDB 반영 뒤
   *    chatRoomLinks 갱신이 끊기면 스케줄러(RoomStateService.retryBatch → ChatLeaveService.retryBatch)가 마저 처리한다.
   *  - pendingMatchId: 그 연결 작업(chatLinkJobs)이 PREPARING 이고 lease 가 살아 있을 때만 기다리고(재시도 가능한 오류),
   *    아니면 같은 잠금 트랜잭션에서 비운다. 탈퇴 시작 뒤에는 새 연결이 거부되므로(assertNoDeletion) 남은 값은 실패한 연결의
   *    흔적이고, 비우지 않으면 상대의 BT-043 나가기가 RETRY_LATER 로 계속 막힌다(#158 리뷰 D).
   *  - 진행 매칭은 3단계에서 이미 종료했다(BT-043 의 ACTIVE 거절 조건에 걸리지 않는다).
   */
  private async leaveRoom(uid: string, roomId: string, entryOther?: string) {
    const linkRef = this.db.doc(`chatRoomLinks/${roomId}`);
    const [link, membersSnap] = await Promise.all([linkRef.get(), this.rtdb.ref(`chatRooms/${roomId}/members`).get()]);
    const members = Object.keys(membersSnap.val() ?? {});
    const linked = link.get("participantUids");
    const other = entryOther ?? members.find(member => member !== uid)
      ?? (Array.isArray(linked) ? linked.find((member: unknown) => typeof member === "string" && member !== uid) : undefined);
    const linkPairId = link.get("pairId");
    const pairId = typeof linkPairId === "string" && KEY.test(linkPairId) ? linkPairId : other ? chatPairKey([uid, other]) : null;

    const owner = randomUUID();
    const pairRef = pairId ? this.db.doc(`chatPairs/${pairId}`) : null;
    const jobRef = KEY.test(roomId) ? this.db.doc(`chatLeaveJobs/${leaveJobId(roomId, uid)}`) : null;
    let locked = false;
    if (pairRef) {
      locked = await this.db.runTransaction(async tx => {
        const pair = await tx.get(pairRef);
        if (!pair.exists) return false; // 잠금 문서가 없는 옛 방은 다른 작업도 잠그지 않는다
        const now = this.now().getTime(), lease = pair.get("roomStateLeaseUntil");
        if (lease instanceof Timestamp && lease.toMillis() > now) throw new AccountDeletionBusy(lease.toMillis() - now);
        // #158 리뷰(D): 실패한 연결이 남긴 pendingMatchId 는 상대의 BT-043 나가기를 계속 막는다(RETRY_LATER).
        // 탈퇴가 시작되면 그 연결은 다시 완료될 수 없으므로(assertNoDeletion), lease 가 살아 있는 연결만 기다리고
        // 나머지는 같은 잠금 안에서 비운다. 연결 작업 문서는 그대로 둔다(재시도해도 PARTICIPANT_DELETED 로 거부된다).
        const pending = pair.get("pendingMatchId");
        if (typeof pending === "string" && pending) {
          const linkJob = await tx.get(this.db.doc(`chatLinkJobs/${pending}`));
          const linkLease = linkJob.get("leaseUntil");
          if (linkJob.get("status") === "PREPARING" && linkLease instanceof Timestamp && linkLease.toMillis() > now) {
            throw new AccountDeletionBusy(linkLease.toMillis() - now);
          }
        }
        tx.set(pairRef, { stateRevision: FieldValue.increment(1), roomStateOwner: owner,
          roomStateLeaseUntil: Timestamp.fromMillis(now + LEAVE_LEASE_MILLIS),
          ...(typeof pending === "string" && pending ? { pendingMatchId: null } : {}) }, { merge: true });
        if (jobRef) {
          tx.set(jobRef, { roomId, uid, pairId, reason: "ACCOUNT_DELETED", status: "PENDING", owner,
            nextAttemptAt: Timestamp.fromMillis(now + LEAVE_LEASE_MILLIS), createdAt: this.timestamp(), updatedAt: this.timestamp() });
        }
        return true;
      });
    }

    try {
      const patch: Record<string, unknown> = {
        [`chatRooms/${roomId}/members/${uid}`]: null,
        // 남은 사람은 과거 기록만 읽는다(BT-034 보관 방). 보관 방은 새 매칭에 다시 쓰이지 않는다.
        [`chatRooms/${roomId}/control`]: { archived: true, writable: false, chatReady: false },
      };
      for (const member of members.filter(member => member !== uid)) {
        const entry = await this.rtdb.ref(`userChatRooms/${member}/${roomId}/otherUid`).get();
        if (!entry.exists()) continue; // 지워진 목록 항목을 부분 필드로 다시 만들지 않는다
        patch[`userChatRooms/${member}/${roomId}/archived`] = true;
        patch[`userChatRooms/${member}/${roomId}/chatReady`] = false;
        patch[`userChatRooms/${member}/${roomId}/status`] = "ENDED";
      }
      // 한 번의 multi-path update 로 멤버 제거·보관을 함께 적용한다(BT-034 §4). 내 목록은 5단계에서 통째로 지운다.
      await this.rtdb.ref().update(patch);
      await this.db.runTransaction(async tx => {
        const [current, pair] = await Promise.all([tx.get(linkRef), pairRef && locked ? tx.get(pairRef) : Promise.resolve(null)]);
        // 상대가 먼저 나간 경우를 덮어쓰지 않도록 지금 참여자 목록에서 나만 뺀다(BT-043 finishLink 와 같다).
        // #158 리뷰(D): 연결 완료 전에 탈퇴해 링크가 없던 방은 RTDB 실제 멤버로 만들고, pairId 가 없으면 채운다.
        // 그래야 남은 사람이 BT-043 나가기(링크의 pairId·participantUids 로 판정)로 이 방을 나갈 수 있다.
        const participants = current.get("participantUids");
        const remaining = Array.isArray(participants) ? participants.filter(u => u !== uid) : members.filter(member => member !== uid);
        const currentPairId = current.get("pairId");
        tx.set(linkRef, { participantUids: remaining, archived: true, chatReady: false, updatedAt: this.timestamp(),
          ...(locked && pairId && !(typeof currentPairId === "string" && KEY.test(currentPairId)) ? { pairId } : {}) }, { merge: true });
        if (pair && pair.get("roomStateOwner") === owner) tx.set(pairRef!, { roomStateOwner: null, roomStateLeaseUntil: null }, { merge: true });
        if (jobRef && locked) tx.set(jobRef, { status: "DONE", nextAttemptAt: null, updatedAt: this.timestamp() }, { merge: true });
      });
    } catch (error) {
      if (locked && pairRef) {
        // 잠금을 바로 풀어 다시 호출할 수 있게 하고, 복구 작업을 앞당긴다. 이 쓰기마저 실패하면 lease 는 만료된다.
        await this.db.runTransaction(async tx => {
          const [pair, job] = await Promise.all([tx.get(pairRef), jobRef ? tx.get(jobRef) : Promise.resolve(null)]);
          if (pair.get("roomStateOwner") === owner) tx.set(pairRef, { roomStateOwner: null, roomStateLeaseUntil: null }, { merge: true });
          if (jobRef && job?.get("owner") === owner && job.get("status") !== "DONE") {
            tx.set(jobRef, { status: "PENDING", nextAttemptAt: Timestamp.fromMillis(this.now().getTime() + LEAVE_RETRY_MILLIS),
              updatedAt: this.timestamp() }, { merge: true });
          }
        }).catch(() => undefined);
      }
      throw error;
    }
  }

  private async deletePersonalData(uid: string) {
    // users 를 가장 먼저 지운다. 알림 생성(NotificationService.emit)은 같은 트랜잭션에서 users 를 확인하므로
    // 이 뒤로는 늦게 도는 메시지·요청·공강 이벤트가 새 알림·푸시 작업을 만들지 않는다.
    for (const path of [`users/${uid}`, `timetables/${uid}`, `notifications/${uid}`]) {
      await this.db.recursiveDelete(this.db.doc(path)); // 하위 컬렉션(blockedUsers·courses·items)까지
    }
    const batch = this.db.batch();
    for (const path of [`availability/${uid}`, `requestUserGuards/${uid}`, `matchSettings/${uid}`, `publicProfiles/${uid}`,
      `notificationSettings/${uid}`, `availabilityNotificationJobs/${uid}`]) {
      batch.delete(this.db.doc(path));
    }
    await batch.commit();
    await this.deleteWhere("notificationDevices", "uid", uid); // 1단계 뒤 다시 등록된 토큰까지
    await this.skipPushJobs(uid);
    await this.deleteWhere("aiUsage", "uid", uid);
    await this.deleteMatchScores(uid);
    await this.rtdb.ref(`userChatRooms/${uid}`).remove();
  }

  private async deleteMatchScores(uid: string) {
    await this.deleteWhere("matchScores", "searcherUid", uid);
    await this.deleteWhere("matchScores", "candidateUid", uid);
  }

  /**
   * #122 D 합의: 이 UID 의 대기·전송 중 푸시 작업은 SKIPPED·nextAttemptAt=null 로 끝낸다(문서는 남긴다).
   * uid 단일 필드 조건만 쓴다(복합 인덱스 불필요). 상태는 트랜잭션 안에서 다시 확인해 이미 끝난 작업은 바꾸지 않는다.
   */
  private async skipPushJobs(uid: string) {
    let after: DocumentSnapshot | undefined;
    for (;;) {
      let query = this.db.collection("notificationPushJobs").where("uid", "==", uid).limit(PAGE);
      if (after) query = query.startAfter(after);
      const page = await query.get();
      for (const job of page.docs) {
        if (!OPEN_PUSH.includes(job.get("status"))) continue;
        await this.db.runTransaction(async tx => {
          const current = await tx.get(job.ref);
          if (!OPEN_PUSH.includes(current.get("status"))) return;
          tx.update(job.ref, { status: "SKIPPED", skipReason: "ACCOUNT_DELETED", nextAttemptAt: null, terminalAt: this.timestamp() });
        });
      }
      if (page.size < PAGE) return;
      after = page.docs[page.docs.length - 1];
    }
  }

  private async deleteWhere(collection: string, field: string, uid: string) {
    for (;;) {
      const page = await this.db.collection(collection).where(field, "==", uid).limit(PAGE).get();
      if (page.empty) return;
      const batch = this.db.batch();
      page.docs.forEach(doc => batch.delete(doc.ref));
      await batch.commit();
      if (page.size < PAGE) return;
    }
  }
}
