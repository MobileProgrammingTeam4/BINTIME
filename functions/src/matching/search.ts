import type { DocumentReference, DocumentSnapshot, Firestore, Query, QuerySnapshot } from "firebase-admin/firestore";
import { canReceive, type RequestTime } from "../requests/policy";
import {
  type Candidate,
  type MatchSettings,
  type Slot,
  type Window,
  evaluate,
  parseSettings,
  parseSlots,
  referenceWindow,
  remainingSlots,
  seoulTime,
  type BusyWindow,
} from "./eligibility";

/** 검색·요청 재검증이 읽는 데이터. 테스트는 메모리 구현, D 의 요청 트랜잭션은 tx.get 구현을 쓴다. */
export interface MatchStore {
  settings(uid: string): Promise<MatchSettings | null>;
  slots(uid: string): Promise<Slot[]>;
  /** a 가 b 를 차단했는지 (B · BT-046 users/{a}/blockedUsers/{b}) */
  blocked(a: string, b: string): Promise<boolean>;
  /** 매칭 스위치 ON 사용자 UID 목록 */
  matchingUids(limit: number): Promise<string[]>;
  requestEligible?(fromUid: string, toUid: string, now: Date, time?: RequestTime): Promise<boolean>;
  confirmed?(uid: string, now: Date): Promise<BusyWindow[]>;
}

/** shortcut: 후보를 최대 200명만 본다, 사용자가 늘면 공강 요일 색인 쿼리로 바꾼다. */
const CANDIDATE_LIMIT = 200;

/** Distinguish corrupt occupancy from an unavailable Firestore query; never hide infrastructure errors. */
class InvalidConfirmedMatchError extends Error {
  constructor() { super("Invalid confirmed match time"); }
}

export class FirestoreMatchStore implements MatchStore {
  /** get 에 (ref) => tx.get(ref) 를 넘기면 같은 트랜잭션 안에서 읽는다. */
  constructor(
    private readonly db: Firestore,
    private readonly get: (ref: DocumentReference) => Promise<DocumentSnapshot> = (ref) => ref.get(),
    private readonly query: (ref: Query) => Promise<QuerySnapshot> = ref => ref.get(),
  ) {}

  async settings(uid: string) {
    return parseSettings((await this.get(this.db.doc(`matchSettings/${uid}`))).data());
  }

  async slots(uid: string) {
    const [availability, timetable] = await Promise.all([
      this.get(this.db.doc(`availability/${uid}`)),
      this.get(this.db.doc(`timetables/${uid}`)),
    ]);
    return parseSlots(availability.data(), timetable.data());
  }

  async blocked(a: string, b: string) {
    return (await this.get(this.db.doc(`users/${a}/blockedUsers/${b}`))).exists;
  }

  async matchingUids(limit: number) {
    const snapshot = await this.db.collection("matchSettings").where("isMatching", "==", true).limit(limit).get();
    return snapshot.docs.map((doc) => doc.id);
  }

  requestEligible(fromUid: string, toUid: string, now: Date, time?: RequestTime) { return canReceive(this.db, fromUid, toUid, now, time); }

  async confirmed(uid: string, now: Date): Promise<BusyWindow[]> {
    const snapshot = await this.query(this.db.collection("matches").where("participantUids", "array-contains", uid)
      .where("meetingDate", ">=", seoulTime(now).date)
      .where("meetingDate", "<=", seoulTime(now, 7).date));
    // Reuse the existing participant/date index. ENDED rows are read, but never occupy a slot.
    return snapshot.docs.filter(doc => doc.get("status") === "ACTIVE").map(doc => {
      const d = doc.data();
      if (typeof d.meetingDate !== "string" || !Number.isInteger(d.startMinute) || !Number.isInteger(d.endMinute)
          || d.startMinute < 0 || d.startMinute >= d.endMinute || d.endMinute > 1440) throw new InvalidConfirmedMatchError();
      return { meetingDate: d.meetingDate, startMinute: d.startMinute, endMinute: d.endMinute };
    });
  }
}

export type SearchResult =
  | { status: "MATCHING_OFF"; candidates: [] }
  | { status: "NO_FREE_SLOT"; candidates: [] }
  | { status: "OK"; reference: Window; candidates: Candidate[] };

async function eitherBlocked(store: MatchStore, a: string, b: string) {
  const [ab, ba] = await Promise.all([store.blocked(a, b), store.blocked(b, a)]);
  return ab || ba;
}

/**
 * 후보 1명 재판정. 검색과 요청 생성(D · BT-019 CandidateResolver)이 같은 규칙을 쓰도록 공유한다.
 * 최소 겹침은 검색자 설정 기준(README "검색자가 고른 최소 겹침 시간 이상"). revision·30분 경계는 parseSlots 가 본다.
 * #170: ACTIVE 점유를 뺀 구간을 공통 사용한다. D의 요청 트랜잭션은 confirmed 쿼리도 tx.get으로 주입한다.
 */
export async function resolveCandidate(
  store: MatchStore,
  uid: string,
  candidateId: string,
  now: Date,
): Promise<Candidate | null> {
  if (candidateId === uid) return null;
  const [me, mySlots, theirs, theirSlots, mineBusy, theirBusy] = await Promise.all([
    store.settings(uid),
    store.slots(uid),
    store.settings(candidateId),
    store.slots(candidateId),
    store.confirmed?.(uid, now) ?? [],
    store.confirmed?.(candidateId, now) ?? [],
  ]);
  if (!me?.isMatching) return null;
  const ref = referenceWindow(mySlots, me.minOverlapMinutes, now, mineBusy);
  if (!ref) return null;
  const candidate = evaluate(me, ref, candidateId, theirs, remainingSlots(theirSlots, ref.meetingDate, theirBusy));
  if (!candidate || (await eitherBlocked(store, uid, candidateId))) return null;
  return candidate;
}

/** 검색 결과는 UID·겹침·목적만 돌려준다. 이름·사진은 앱이 publicProfiles 에서 읽는다(원시 시간표 비노출). */
export async function searchMatches(store: MatchStore, uid: string, now: Date): Promise<SearchResult> {
  const me = await store.settings(uid);
  if (!me?.isMatching) return { status: "MATCHING_OFF", candidates: [] };
  const [slots, mineBusy] = await Promise.all([store.slots(uid), store.confirmed?.(uid, now) ?? []]);
  const reference = referenceWindow(slots, me.minOverlapMinutes, now, mineBusy);
  if (!reference) return { status: "NO_FREE_SLOT", candidates: [] };

  const uids = (await store.matchingUids(CANDIDATE_LIMIT + 1)).filter((id) => id !== uid).slice(0, CANDIDATE_LIMIT);
  const results = await Promise.all(
    uids.map(async (id) => {
      let data;
      try {
        data = await Promise.all([store.settings(id), store.slots(id), store.confirmed?.(id, now) ?? []] as const);
      } catch (error) {
        // Unknown occupancy excludes this candidate, not every other candidate. Creation remains strict.
        if (error instanceof InvalidConfirmedMatchError) return null;
        throw error;
      }
      const [theirs, theirSlots, busy] = data;
      const candidate = evaluate(me, reference, id, theirs, remainingSlots(theirSlots, reference.meetingDate, busy));
      if (!candidate || (await eitherBlocked(store, uid, id))) return null;
      if (store.requestEligible && !(await store.requestEligible(uid, id, now, candidate))) return null;
      return candidate;
    }),
  );
  // 겹침이 긴 순, 같으면 이른 순. AI 점수 순위는 score.ts rankByScore(BT-028)가 상위 5명 안에서 다시 매긴다.
  const candidates = results
    .filter((c): c is Candidate => c !== null)
    .sort((a, b) => b.overlapMinutes - a.overlapMinutes || a.startMinute - b.startMinute);
  return { status: "OK", reference, candidates };
}
