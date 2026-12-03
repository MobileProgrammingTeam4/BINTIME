import { FieldPath, Timestamp, type Firestore } from "firebase-admin/firestore";
import { REPORT_FINAL_STATUSES } from "./reportResolution";

/**
 * B · #178 신고·탈퇴 처리 기록 보관 정리 (docs/BT-051.md·docs/BT-045.md 「보관 정리」).
 *
 * - reports: RESOLVED·DISMISSED 이고 resolvedAt 에서 1년이 지나면 삭제. SUBMITTED(처리 전)는 기간과 상관없이 보존.
 * - accountDeletions: DONE 이고 finishedAt 에서 1년이 지나면 **지우지 않고 최소 표시 {status: "DONE", minimized: true} 로 줄인다**
 *   (#182 안 C, B 결정 2026-12-03). 이 문서는 후기(reviews/review.ts 의 PARTNER_DELETED)·채팅 연결(chat/link.ts 의
 *   assertNoDeletion)·알림 전송(notification/service.ts)의 "탈퇴한 사람" 표시로 쓰인다(모두 문서가 있는지만 본다).
 *   지우면 끝난 매칭에서 탈퇴한 상대에게 후기를 다시 쓸 수 있게 되므로, 시도 횟수·시작·갱신·완료 시각만 지우고 표시는 남긴다.
 *   남는 것은 문서 ID(UID)와 "탈퇴함"뿐이다. RUNNING·FAILED 는 탈퇴 이어하기용이라 그대로 둔다.
 * - 모드: 기본 log(읽기만, 쓰기·삭제 없음). delete·off 는 값을 정확히 줄 때만. 잘못된 값은 log 로 본다(#177 과 같은 규칙).
 * - 배포되는 Function·Scheduler 에 연결하지 않았다. 운영 활성화는 SM 승인 후 별도 작업이다.
 * - 판정에 쓴 문서 내용(사유·직접 입력·UID)은 결과에 담지 않는다. 결과는 개수만 돌려준다.
 */
export type SafetyRetentionMode = "off" | "log" | "delete";
export const safetyRetentionMode = (value?: string): SafetyRetentionMode => value === "off" || value === "delete" ? value : "log";

export type SafetyRetentionDecision = "UNRESOLVED" | "NOT_DONE" | "MINIMIZED" | "UNKNOWN_STATUS" | "INVALID_TIME" | "NOT_DUE" | "DUE";
type Kind = "report" | "deletion";

/** 기준 시각에 달력 기준 1년을 더한 시각(밀리초). 2월 29일은 다음 해 3월 1일로 넘어간다. */
export function oneYearAfter(at: Date): number {
  const due = new Date(at.getTime());
  due.setUTCFullYear(due.getUTCFullYear() + 1);
  return due.getTime();
}

export function safetyRetentionDecision(kind: Kind, row: Record<string, unknown>, now: Date): SafetyRetentionDecision {
  let clock: unknown;
  if (kind === "report") {
    if (row.status === "SUBMITTED") return "UNRESOLVED";
    if (!(REPORT_FINAL_STATUSES as readonly unknown[]).includes(row.status)) return "UNKNOWN_STATUS";
    clock = row.resolvedAt;
  } else {
    if (row.status === "RUNNING" || row.status === "FAILED") return "NOT_DONE";
    if (row.status === "DONE" && row.minimized === true) return "MINIMIZED";
    if (row.status !== "DONE") return "UNKNOWN_STATUS";
    clock = row.finishedAt;
  }
  // 시각이 없거나 깨진 문서는 지우지 않는다(생성 시각 등으로 소급하지 않는다).
  if (!(clock instanceof Timestamp) || !Number.isFinite(now.getTime())) return "INVALID_TIME";
  return now.getTime() >= oneYearAfter(clock.toDate()) ? "DUE" : "NOT_DUE";
}

export type SafetyRetentionCursor = Partial<Record<Kind, string | null>>;
export interface SafetyRetentionPage {
  cursor: SafetyRetentionCursor;
  done: boolean;
  counts: Record<string, number>;
}

const COLLECTION: Record<Kind, string> = { report: "reports", deletion: "accountDeletions" };
export const MAX_PAGE_SIZE = 25;

export class SafetyRetentionService {
  readonly mode: SafetyRetentionMode;
  constructor(private readonly db: Firestore, mode?: string, private readonly now: () => Date = () => new Date()) {
    this.mode = safetyRetentionMode(mode);
  }

  /**
   * 두 컬렉션을 문서 ID 순으로 한 페이지씩 본다. 다음 페이지는 돌려준 cursor 로 이어서 부른다.
   * cursor 값이 null 인 컬렉션은 끝까지 본 것이라 다시 시작하지 않는다. 처리 중 실패하면 cursor 를 넘기지 않고 예외를 던져
   * 같은 페이지를 안전하게 다시 돌릴 수 있게 한다(삭제·판정은 문서마다 트랜잭션에서 다시 확인한다).
   */
  async runPage(cursor: SafetyRetentionCursor = {}, pageSize = MAX_PAGE_SIZE): Promise<SafetyRetentionPage> {
    if (!Number.isInteger(pageSize) || pageSize < 1 || pageSize > MAX_PAGE_SIZE) throw new Error(`page size must be 1..${MAX_PAGE_SIZE}`);
    const next = { ...cursor }, counts: Record<string, number> = {};
    if (this.mode === "off") return { cursor: next, done: false, counts };
    for (const kind of ["report", "deletion"] as const) {
      if (cursor[kind] === null) continue;
      let query = this.db.collection(COLLECTION[kind]).orderBy(FieldPath.documentId()).limit(pageSize);
      if (cursor[kind] !== undefined) query = query.startAfter(cursor[kind]);
      const page = await query.get();
      for (const doc of page.docs) {
        let outcome: string;
        try {
          outcome = await this.process(kind, doc.id);
        } catch {
          throw new Error(`safety retention ${kind} page failed`);
        }
        counts[`${kind}:${outcome}`] = (counts[`${kind}:${outcome}`] || 0) + 1;
      }
      next[kind] = page.size < pageSize ? null : page.docs.at(-1)!.id;
    }
    return { cursor: next, done: next.report === null && next.deletion === null, counts };
  }

  /**
   * 문서 하나를 트랜잭션 안에서 다시 읽어 판정한다. log 모드는 DUE 여도 WOULD_DELETE·WOULD_MINIMIZE 만 돌려준다.
   * 신고는 지우고(DELETED), 탈퇴 처리 기록은 최소 표시로 덮어쓴다(MINIMIZED_NOW, 위 설명).
   */
  async process(kind: Kind, id: string): Promise<string> {
    if (this.mode === "off") return "OFF";
    const ref = this.db.doc(`${COLLECTION[kind]}/${id}`);
    return this.db.runTransaction(async tx => {
      const doc = await tx.get(ref);
      if (!doc.exists) return "MISSING";
      const decision = safetyRetentionDecision(kind, doc.data()!, this.now());
      if (decision !== "DUE") return decision;
      if (kind === "deletion") {
        if (this.mode !== "delete") return "WOULD_MINIMIZE";
        tx.set(ref, { status: "DONE", minimized: true }); // merge 없이 덮어써서 다른 필드를 모두 지운다
        return "MINIMIZED_NOW";
      }
      if (this.mode !== "delete") return "WOULD_DELETE";
      tx.delete(ref);
      return "DELETED";
    });
  }
}
