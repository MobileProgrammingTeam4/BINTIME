import { randomUUID } from "node:crypto";
import type { Database } from "firebase-admin/database";
import { FieldPath, FieldValue, Timestamp, type DocumentSnapshot, type Firestore, type QuerySnapshot } from "firebase-admin/firestore";
import { logger } from "firebase-functions";
import { reportKey } from "../safety/report";
import { leaveJobId } from "./leave";

/**
 * #175 둘 다 나간 채팅방 30일 보관 후 삭제. maintainMatches(BT-038) → RoomStateService.retryBatch 에서 정각마다 한 번 돈다.
 *
 * - 기준 시각: chatRoomLinks.bothLeftAt(두 번째 사람이 나갈 때 leave.ts 가 기록), 없으면 updatedAt
 *   (탈퇴 경로·이전 데이터. 참여자가 0명이 되는 순간 기록되고, 이후 쓰기는 값을 늦출 뿐 앞당기지 않는다).
 * - 제외: 멤버가 남았거나 보관되지 않은 방, ACTIVE 약속, 기준 시각 뒤에 생기거나 바뀐 약속(재사용), 연결·상태 잠금,
 *   두 사람 사이의 신고(방향 무관, 방의 각 matchId + 매칭 없는 신고, reportKey 로 문서를 직접 읽음, #175 B 제안).
 * - 모드(CHAT_PURGE_MODE): log(기본, 값이 없거나 잘못돼도 log) = 읽기만 하고 대상만 로그, delete = 실제 삭제, off = 안 함.
 *   실제 삭제 전환은 로그 결과를 보고 B·A 가 정한다(#175).
 * - 삭제 순서: ① Firestore 트랜잭션에서 다시 판정·chatPairs 잠금·purgeStartedAt ② RTDB 방·두 사람 목록 항목을 한 번에 삭제
 *   ③ Firestore 트랜잭션에서 링크·나가기 작업·방 상태 작업 삭제, chatPairs.roomId 정리, 잠금 해제.
 *   ③이 실패해도 다음 실행이 purgeStartedAt 과 남은 메시지 유무로 이어서 끝낸다.
 * - 로그에는 UID·메시지 본문을 남기지 않고 방 키(해시)만 남긴다.
 * - 시간: 방 하나를 시작하기 전마다 남은 시간을 확인하고, 방 하나를 끝낼 여유가 없으면 멈춘다(#181 D 리뷰).
 *   진행 중인 방의 쓰기를 남겨 두고 먼저 돌아오지 않는다(Promise.race 미사용).
 * - 이어 보기: 멈춘 위치(updatedAt·방 키)를 서버 전용 chatPurgeState/cursor 문서 1개에 남겨 다음 실행이 이어서 본다.
 *   끝까지 보면 위치를 지워 처음부터 다시 본다. log 모드도 채팅 데이터는 바꾸지 않고 이 문서만 쓴다(#181 D 리뷰).
 */
export const PURGE_AFTER_MILLIS = 30 * 24 * 60 * 60 * 1000;
export const PURGE_BATCH_LIMIT = 10;
export const PURGE_LEASE_MILLIS = 120_000;
/** 한 번 실행에서 정리에 쓰는 시간 상한. maintainMatches 실행 시간(60초) 안에서 매칭 자동 종료·상태/나가기 복구와 나눠 쓴다. */
export const PURGE_TIME_BUDGET_MILLIS = 12_000;
/** 방 하나(또는 페이지 조회 하나)를 시작하려면 남아 있어야 하는 시간. 삭제는 트랜잭션 2번과 RTDB 쓰기가 있어 더 길게 잡는다. */
export const PURGE_ROOM_RESERVE_MILLIS = { log: 3_000, delete: 6_000 } as const;
/** RoomStateService.retryBatch 시작부터 정리가 끝나야 하는 시각까지. 앞의 상태/나가기 복구가 오래 걸리면 정리 시간이 그만큼 준다. */
export const PURGE_RETRY_DEADLINE_MILLIS = 35_000;
export const PURGE_CURSOR_DOC = "chatPurgeState/cursor";
const PAGE_SIZE = 20;
const KEY = /^[a-f0-9]{64}$/;

export type PurgeMode = "log" | "delete" | "off";
export type SkipReason = "INVALID_ROOM" | "NOT_DUE" | "MEMBERS" | "ACTIVE_MATCH" | "REUSED" | "LOCKED" | "REPORTED";

export function parsePurgeMode(raw: string | undefined): PurgeMode {
  const value = (raw ?? "").trim().toLowerCase();
  return value === "delete" || value === "off" ? value : "log";
}

/** maintainMatches 는 1분마다 돈다. 삭제 작업은 서울 시각 정각(분이 0)에만 한다(서울은 UTC 와 분이 같다). */
export const isPurgeMinute = (now: Date) => now.getUTCMinutes() === 0;

/** 판정에 쓰는 사실. Firestore·RTDB 에서 읽은 값을 그대로 담고, 판정은 judgeRoom 이 한다. */
export interface RoomFacts {
  roomId: string;
  linkParticipants: unknown;
  linkArchived: boolean;
  bothLeftAtMs: number | null;
  updatedAtMs: number | null;
  purgeStarted: boolean;
  /** chatPairs.participantUids. 둘 다 나가면 링크 참여자가 비므로 여기서 두 사람을 안다. */
  pairUids: unknown;
  pendingMatchId: unknown;
  leaseUntilMs: number | null;
  members: string[];
  controlArchived: boolean;
  messagesExist: boolean;
  matches: { status: unknown; createdAtMs: number | null; updatedAtMs: number | null }[];
  reported: boolean;
}

export type Judgement = { ok: true; resume: boolean; referenceMs: number } | { ok: false; reason: SkipReason };

const validPair = (uids: unknown): uids is [string, string] =>
  Array.isArray(uids) && uids.length === 2 && uids.every(u => typeof u === "string" && u.length > 0) && uids[0] !== uids[1];

/** 삭제 가능 여부. 순서대로 처음 걸린 이유를 돌려준다. */
export function judgeRoom(f: RoomFacts, nowMs: number): Judgement {
  if (!KEY.test(f.roomId) || !validPair(f.pairUids) || !Array.isArray(f.linkParticipants)
    || f.linkParticipants.length !== 0 || !f.linkArchived) return { ok: false, reason: "INVALID_ROOM" };
  const referenceMs = f.bothLeftAtMs ?? f.updatedAtMs;
  if (referenceMs === null || referenceMs + PURGE_AFTER_MILLIS > nowMs) return { ok: false, reason: "NOT_DUE" };
  if (f.pendingMatchId || (f.leaseUntilMs !== null && f.leaseUntilMs > nowMs)) return { ok: false, reason: "LOCKED" };
  // ① 뒤 ②가 끝났으면(메시지 없음) 남은 정리만 한다. ①에서 이미 모든 조건을 확인했다.
  if (f.purgeStarted && !f.messagesExist) return { ok: true, resume: true, referenceMs };
  if (f.members.length > 0 || !f.controlArchived) return { ok: false, reason: "MEMBERS" };
  if (f.matches.some(m => m.status === "ACTIVE")) return { ok: false, reason: "ACTIVE_MATCH" };
  if (f.matches.some(m => (m.createdAtMs ?? 0) > referenceMs || (m.updatedAtMs ?? 0) > referenceMs)) return { ok: false, reason: "REUSED" };
  if (f.reported) return { ok: false, reason: "REPORTED" };
  return { ok: true, resume: false, referenceMs };
}

/** 두 사람 사이 가능한 모든 신고 문서 ID: 2방향 × (방의 각 matchId + 매칭 없는 신고). */
export function reportIds(uids: readonly [string, string], matchIds: readonly string[]): string[] {
  const ids = new Set<string>();
  for (const matchId of [...new Set(matchIds), null]) {
    ids.add(reportKey(uids[0], uids[1], matchId));
    ids.add(reportKey(uids[1], uids[0], matchId));
  }
  return [...ids];
}

export interface PurgeBatchResult {
  mode: PurgeMode;
  ran: boolean;
  candidates: string[];
  skipped: Record<string, SkipReason>;
  deleted: string[];
  failed: string[];
  /** 끝까지 봤으면 true(다음 실행은 처음부터). false 면 멈춘 위치에서 이어 본다. */
  reachedEnd: boolean;
  /** 시간이 모자라 멈췄으면 true */
  outOfTime: boolean;
}

interface Cursor { updatedAt: Timestamp; roomId: string }

const millis = (value: unknown) => value instanceof Timestamp ? value.toMillis() : null;

export class ChatRoomPurgeService {
  constructor(private readonly db: Firestore, private readonly rtdb: Database,
    private readonly now: () => Date = () => new Date(),
    private readonly mode: PurgeMode = parsePurgeMode(process.env.CHAT_PURGE_MODE),
    /** 실행 시간 측정용 시계(밀리초). 테스트에서 바꾼다. 판정 기준 시각은 now 를 쓴다. */
    private readonly clock: () => number = () => Date.now()) {}

  /** 스케줄러 진입점: 정각이 아니거나 off 면 아무것도 하지 않는다. deadlineMs 는 clock 기준 마감 시각. */
  async runIfDue(deadlineMs?: number): Promise<PurgeBatchResult> {
    if (this.mode === "off" || !isPurgeMinute(this.now())) return this.empty(false);
    return this.runBatch(deadlineMs);
  }

  async runBatch(deadlineMs?: number): Promise<PurgeBatchResult> {
    const result = this.empty(true);
    if (this.mode === "off") return { ...result, ran: false };
    const stopAt = Math.min(this.clock() + PURGE_TIME_BUDGET_MILLIS, deadlineMs ?? Number.POSITIVE_INFINITY);
    const reserve = PURGE_ROOM_RESERVE_MILLIS[this.mode];
    const enoughTime = () => stopAt - this.clock() >= reserve;
    const cutoff = Timestamp.fromMillis(this.now().getTime() - PURGE_AFTER_MILLIS);
    const saved = await this.readCursor();
    let position = saved.cursor;
    let moved = false;
    // 건너뛴 방(신고 등)이 앞에 쌓여도 뒤의 방을 볼 수 있게, 멈춘 위치에서 이어서 페이지를 넘긴다.
    scan: while (result.candidates.length < PURGE_BATCH_LIMIT) {
      if (!enoughTime()) { result.outOfTime = true; break; }
      let query = this.db.collection("chatRoomLinks").where("participantUids", "==", []).where("updatedAt", "<=", cutoff)
        .orderBy("updatedAt").orderBy(FieldPath.documentId()).limit(PAGE_SIZE);
      if (position) query = query.startAfter(position.updatedAt, position.roomId);
      const page: QuerySnapshot = await query.get();
      for (const link of page.docs) {
        if (result.candidates.length >= PURGE_BATCH_LIMIT) break scan;
        // 방 하나를 끝낼 시간이 없으면 시작하지 않는다. 이 방은 다음 실행이 이 위치부터 다시 본다.
        if (!enoughTime()) { result.outOfTime = true; break scan; }
        position = { updatedAt: link.get("updatedAt") as Timestamp, roomId: link.id };
        moved = true;
        await this.examine(link, result);
      }
      if (page.size < PAGE_SIZE) { result.reachedEnd = true; break; }
    }
    await this.saveCursor(result.reachedEnd ? null : position, saved.exists, moved);
    logger.info("chat_purge_batch", { mode: this.mode, candidates: result.candidates.length,
      skipped: Object.keys(result.skipped).length, deleted: result.deleted.length, failed: result.failed.length,
      reachedEnd: result.reachedEnd, outOfTime: result.outOfTime, resumed: saved.cursor !== null });
    return result;
  }

  /** 방 하나를 판정하고, delete 모드면 지운다. 오류는 이 방만 실패로 남긴다. */
  private async examine(link: DocumentSnapshot, result: PurgeBatchResult): Promise<void> {
    try {
      const facts = await this.facts(link.id, link);
      const verdict = judgeRoom(facts, this.now().getTime());
      if (!verdict.ok) {
        result.skipped[link.id] = verdict.reason;
        logger.info("chat_purge_skipped", { roomId: link.id, reason: verdict.reason, mode: this.mode });
        return;
      }
      result.candidates.push(link.id);
      logger.info("chat_purge_candidate", { roomId: link.id, mode: this.mode, resume: verdict.resume,
        ageDays: Math.floor((this.now().getTime() - verdict.referenceMs) / 86_400_000), matchCount: facts.matches.length });
      if (this.mode !== "delete") return;
      const outcome = await this.purge(link.id, facts);
      if (outcome === true) {
        result.deleted.push(link.id);
        logger.info("chat_purge_done", { roomId: link.id });
      } else {
        result.skipped[link.id] = outcome;
        logger.info("chat_purge_skipped", { roomId: link.id, reason: outcome, mode: this.mode, stage: "transaction" });
      }
    } catch (error) {
      result.failed.push(link.id);
      logger.warn("chat_purge_failed", { roomId: link.id, error: error instanceof Error ? error.name : "unknown" });
    }
  }

  /** 지난 실행이 멈춘 위치. 문서가 없거나 값이 깨졌으면 처음부터 본다. */
  private async readCursor(): Promise<{ cursor: Cursor | null; exists: boolean }> {
    try {
      const doc = await this.db.doc(PURGE_CURSOR_DOC).get();
      const updatedAt = doc.get("updatedAt"), roomId = doc.get("roomId");
      const cursor = updatedAt instanceof Timestamp && typeof roomId === "string" && roomId.length > 0 && !roomId.includes("/")
        ? { updatedAt, roomId } : null;
      return { cursor, exists: doc.exists };
    } catch {
      logger.warn("chat_purge_cursor_read_failed");
      return { cursor: null, exists: false };
    }
  }

  /**
   * 이번에 마지막으로 본 방 위치를 남긴다(끝까지 봤으면 지운다). 채팅 데이터가 아니라 이 문서 하나만 쓴다.
   * 실패해도 정리 결과에는 영향이 없고, 다음 실행이 앞 위치부터 다시 볼 뿐이다.
   */
  private async saveCursor(cursor: Cursor | null, existed: boolean, moved: boolean): Promise<void> {
    try {
      if (cursor === null) {
        if (existed) await this.db.doc(PURGE_CURSOR_DOC).delete();
      } else if (moved) {
        await this.db.doc(PURGE_CURSOR_DOC).set({ updatedAt: cursor.updatedAt, roomId: cursor.roomId, savedAt: Timestamp.fromDate(this.now()) });
      }
    } catch {
      logger.warn("chat_purge_cursor_save_failed");
    }
  }

  private empty(ran: boolean): PurgeBatchResult {
    return { mode: this.mode, ran, candidates: [], skipped: {}, deleted: [], failed: [], reachedEnd: false, outOfTime: false };
  }

  /** 판정용 사실을 읽는다(트랜잭션 밖). RTDB 값은 ①의 트랜잭션에서도 그대로 쓴다. */
  private async facts(roomId: string, link: DocumentSnapshot): Promise<RoomFacts> {
    const pairId = link.get("pairId");
    const pair = typeof pairId === "string" && KEY.test(pairId) ? await this.db.doc(`chatPairs/${pairId}`).get() : null;
    const valid = KEY.test(roomId);
    const [members, control, messages, matches] = await Promise.all([
      valid ? this.rtdb.ref(`chatRooms/${roomId}/members`).get() : null,
      valid ? this.rtdb.ref(`chatRooms/${roomId}/control/archived`).get() : null,
      valid ? this.rtdb.ref(`chatRooms/${roomId}/messages`).limitToFirst(1).get() : null,
      this.db.collection("matches").where("chatRoomId", "==", roomId).get(),
    ]);
    const pairUids = pair?.get("participantUids");
    let reported = false;
    if (validPair(pairUids)) {
      const docs = await Promise.all(reportIds(pairUids, matches.docs.map(m => m.id)).map(id => this.db.doc(`reports/${id}`).get()));
      reported = docs.some(d => d.exists);
    }
    return {
      roomId,
      linkParticipants: link.get("participantUids"),
      linkArchived: link.get("archived") === true,
      bothLeftAtMs: millis(link.get("bothLeftAt")),
      updatedAtMs: millis(link.get("updatedAt")),
      purgeStarted: link.get("purgeStartedAt") instanceof Timestamp,
      pairUids,
      pendingMatchId: pair?.get("pendingMatchId"),
      leaseUntilMs: millis(pair?.get("roomStateLeaseUntil")),
      members: Object.keys(members?.val() ?? {}),
      controlArchived: control?.val() === true,
      messagesExist: messages?.exists() ?? false,
      matches: matches.docs.map(m => ({ status: m.get("status"), createdAtMs: millis(m.get("createdAt")), updatedAtMs: millis(m.get("updatedAt")) })),
      reported,
    };
  }

  /** ①②③. true 면 삭제 완료, 아니면 ①에서 다시 판정해 건너뛴 이유. */
  private async purge(roomId: string, before: RoomFacts): Promise<true | SkipReason> {
    const owner = randomUUID();
    const linkRef = this.db.doc(`chatRoomLinks/${roomId}`);
    const pairUids = before.pairUids as [string, string];
    // ① 트랜잭션 안에서 Firestore 값을 다시 읽어 판정하고 잠근다. 신고도 여기서 다시 확인한다.
    const claim = await this.db.runTransaction<true | SkipReason>(async tx => {
      const link = await tx.get(linkRef);
      if (!link.exists) return "INVALID_ROOM";
      const pairRef = this.db.doc(`chatPairs/${link.get("pairId")}`);
      const [pair, matches] = await Promise.all([tx.get(pairRef), tx.get(this.db.collection("matches").where("chatRoomId", "==", roomId))]);
      const reports = await Promise.all(reportIds(pairUids, matches.docs.map(m => m.id)).map(id => tx.get(this.db.doc(`reports/${id}`))));
      const verdict = judgeRoom({
        ...before,
        linkParticipants: link.get("participantUids"),
        linkArchived: link.get("archived") === true,
        bothLeftAtMs: millis(link.get("bothLeftAt")),
        updatedAtMs: millis(link.get("updatedAt")),
        purgeStarted: link.get("purgeStartedAt") instanceof Timestamp,
        pairUids: pair.get("participantUids"),
        pendingMatchId: pair.get("pendingMatchId"),
        leaseUntilMs: millis(pair.get("roomStateLeaseUntil")),
        matches: matches.docs.map(m => ({ status: m.get("status"), createdAtMs: millis(m.get("createdAt")), updatedAtMs: millis(m.get("updatedAt")) })),
        reported: reports.some(r => r.exists),
      }, this.now().getTime());
      if (!verdict.ok) {
        // 시작했다가 이번에 막혔고 메시지가 아직 남아 있으면 시작 표시를 지워 다음에 처음부터 판정하게 한다.
        if (link.get("purgeStartedAt") instanceof Timestamp && before.messagesExist) tx.update(linkRef, { purgeStartedAt: FieldValue.delete() });
        return verdict.reason;
      }
      const at = Timestamp.fromDate(this.now());
      tx.set(pairRef, { roomStateOwner: owner, roomStateLeaseUntil: Timestamp.fromMillis(at.toMillis() + PURGE_LEASE_MILLIS) }, { merge: true });
      if (!(link.get("purgeStartedAt") instanceof Timestamp)) tx.update(linkRef, { purgeStartedAt: at });
      return true;
    });
    if (claim !== true) return claim;

    const pairRef = this.db.doc(`chatPairs/${(await linkRef.get()).get("pairId")}`);
    try {
      // ② 방 전체(메시지·멤버·control·blocks)와 두 사람의 숨긴 목록 항목을 한 번에 지운다(multi-path update 는 원자적).
      await this.rtdb.ref().update({
        [`chatRooms/${roomId}`]: null,
        [`userChatRooms/${pairUids[0]}/${roomId}`]: null,
        [`userChatRooms/${pairUids[1]}/${roomId}`]: null,
      });
      // ③ 서버 기록 정리. 매칭·후기·신고·장소 추천은 남긴다.
      await this.db.runTransaction(async tx => {
        const pair = await tx.get(pairRef);
        tx.delete(linkRef);
        for (const uid of pairUids) tx.delete(this.db.doc(`chatLeaveJobs/${leaveJobId(roomId, uid)}`));
        tx.delete(this.db.doc(`roomStateJobs/${roomId}`));
        const patch: Record<string, unknown> = {};
        // 다음 매칭이 지운 방을 previousRoomId 로 보고 control·링크를 조각만 다시 만들지 않게 한다.
        if (pair.get("roomId") === roomId) patch.roomId = null;
        if (pair.get("roomStateOwner") === owner) Object.assign(patch, { roomStateOwner: null, roomStateLeaseUntil: null });
        if (Object.keys(patch).length) tx.set(pairRef, patch, { merge: true });
      });
      return true;
    } catch (error) {
      // 잠금을 바로 풀어 다른 작업을 막지 않는다. 실패해도 lease 는 120초 뒤 만료되고, 다음 실행이 이어서 처리한다.
      try {
        await this.db.runTransaction(async tx => {
          const pair = await tx.get(pairRef);
          if (pair.get("roomStateOwner") === owner) tx.set(pairRef, { roomStateOwner: null, roomStateLeaseUntil: null }, { merge: true });
        });
      } catch { /* lease expires */ }
      throw error;
    }
  }
}
