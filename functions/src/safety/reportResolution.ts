import { Timestamp, type Firestore } from "firebase-admin/firestore";

/**
 * B · #178 신고 처리 (docs/BT-051.md 「신고 처리」).
 *
 * - 팀 결정(SM 동의 2026-12-03): 앱 관리자 화면 없이 담당자가 서버 전용 도구(functions/scripts/resolve-report.mjs)로 처리한다.
 *   배포되는 Function 으로 내보내지 않는다. 일반 사용자는 Rules 기본 거부로 상태를 읽거나 바꿀 수 없다.
 * - 상태: SUBMITTED(접수) → RESOLVED(조치 완료) 또는 DISMISSED(조치 없이 종료). 완료 상태는 바꾸지 않는다.
 * - 완료 시 서버 시각 resolvedAt 과 짧은 처리 코드 resolutionCode 를 남긴다. 처리자 이름·메모 원문은 저장하지 않는다.
 * - resolvedAt + 1년이 지나면 보관 정리(safety/retention.ts)가 신고 문서를 지운다. 신고 문서가 사라지면
 *   #175(채팅방)·#177(요청)의 "신고가 걸린 기록 보존"도 같이 풀린다(두 작업은 신고 문서가 있는지로 판정).
 */
export const REPORT_FINAL_STATUSES = ["RESOLVED", "DISMISSED"] as const;
export type ReportFinalStatus = typeof REPORT_FINAL_STATUSES[number];

/** 처리 코드. RESOLVED 와 DISMISSED 가 쓸 수 있는 값을 나눈다. 값을 추가하면 docs/BT-051.md 도 함께 고친다. */
export const RESOLUTION_CODES: Record<ReportFinalStatus, readonly string[]> = {
  RESOLVED: ["WARNED", "ACCOUNT_RESTRICTED", "OTHER_ACTION"],
  DISMISSED: ["NO_VIOLATION", "INSUFFICIENT_EVIDENCE", "DUPLICATE"],
};

export type ResolveOutcome = "RESOLVED" | "ALREADY_RESOLVED";

export class ReportResolutionError extends Error {
  constructor(readonly reason: "INVALID_REPORT_ID" | "INVALID_STATUS" | "INVALID_CODE" | "NOT_FOUND" | "CONFLICTING_RESOLUTION" | "UNKNOWN_STATUS") {
    super(reason);
  }
}

export class ReportResolutionService {
  constructor(private readonly db: Firestore, private readonly now: () => Date = () => new Date()) {}

  /**
   * 신고를 완료 상태로 바꾼다. 같은 상태·코드로 다시 부르면 아무것도 바꾸지 않고 ALREADY_RESOLVED(멱등).
   * 이미 다른 상태나 코드로 끝난 신고는 CONFLICTING_RESOLUTION 으로 거부한다(완료 시각을 늦춰 보관을 늘리지 않게).
   */
  async resolve(reportId: string, status: string, resolutionCode: string): Promise<ResolveOutcome> {
    if (!/^[a-f0-9]{64}$/.test(reportId)) throw new ReportResolutionError("INVALID_REPORT_ID");
    if (!(REPORT_FINAL_STATUSES as readonly string[]).includes(status)) throw new ReportResolutionError("INVALID_STATUS");
    const final = status as ReportFinalStatus;
    if (!RESOLUTION_CODES[final].includes(resolutionCode)) throw new ReportResolutionError("INVALID_CODE");
    const ref = this.db.doc(`reports/${reportId}`);
    return this.db.runTransaction(async tx => {
      const doc = await tx.get(ref);
      if (!doc.exists) throw new ReportResolutionError("NOT_FOUND");
      const current = doc.get("status");
      if (current === final && doc.get("resolutionCode") === resolutionCode) return "ALREADY_RESOLVED";
      if ((REPORT_FINAL_STATUSES as readonly string[]).includes(current)) throw new ReportResolutionError("CONFLICTING_RESOLUTION");
      if (current !== "SUBMITTED") throw new ReportResolutionError("UNKNOWN_STATUS");
      tx.update(ref, { status: final, resolutionCode, resolvedAt: Timestamp.fromDate(this.now()) });
      return "RESOLVED";
    });
  }
}
