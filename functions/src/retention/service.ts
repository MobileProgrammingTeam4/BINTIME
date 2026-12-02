import { FieldPath, Timestamp, type Firestore } from "firebase-admin/firestore";
import { key } from "../requests/contracts";
import { retentionDecision, retentionMode, type RetentionMode } from "./policy";

type Kind = "push" | "request";
export type RetentionCursor = Partial<Record<Kind, string | null>>;
export interface RetentionPage {
  cursor: RetentionCursor;
  done: boolean;
  counts: Record<string, number>;
}

/** #176: bounded server-only worker, deliberately not exported as a deployed Function.
 * log mode is read-only; the caller must persist the returned opaque cursor between pages.
 * Matches/ACCEPTED requests are never deleted until B/E/SM finalize dependency retention.
 */
export class RetentionService {
  readonly mode: RetentionMode;
  constructor(private readonly db: Firestore, mode?: string, private readonly now: () => Date = () => new Date()) {
    this.mode = retentionMode(mode);
  }

  async runPage(cursor: RetentionCursor = {}, pageSize = 25): Promise<RetentionPage> {
    if (!Number.isInteger(pageSize) || pageSize < 1 || pageSize > 25) throw new Error("retention page size must be 1..25");
    const next = { ...cursor }, counts: Record<string, number> = {};
    if (this.mode === "off") return { cursor: next, done: false, counts };
    for (const kind of ["push", "request"] as const) {
      if (cursor[kind] === null) continue; // This collection has finished; don't restart it while the other advances.
      const collection = kind === "push" ? "notificationPushJobs" : "matchRequests";
      let query = this.db.collection(collection).orderBy(FieldPath.documentId()).limit(pageSize);
      if (cursor[kind] !== undefined) query = query.startAfter(cursor[kind]);
      const page = await query.get();
      for (const doc of page.docs) {
        try {
          const outcome = await this.process(kind, doc.id);
          const name = `${kind}:${outcome}`;
          counts[name] = (counts[name] || 0) + 1;
        } catch {
          // Do not advance beyond failures: a caller can retry the whole page safely.
          throw new Error(`retention ${kind} page failed`);
        }
      }
      next[kind] = page.size < pageSize ? null : page.docs.at(-1)!.id;
    }
    return { cursor: next, done: next.push === null && next.request === null, counts };
  }

  async process(kind: Kind, id: string): Promise<string> {
    if (this.mode === "off") return "OFF";
    const collection = kind === "push" ? "notificationPushJobs" : "matchRequests";
    return this.db.runTransaction(async tx => {
      const ref = this.db.doc(`${collection}/${id}`), doc = await tx.get(ref);
      if (!doc.exists) return "MISSING";
      const now = this.now(), row = doc.data()!, decision = retentionDecision(kind, row, now);
      if (decision === "NEEDS_BASELINE") {
        // Unknown legacy processing time: start a full 30-day grace period, never backdate it.
        if (this.mode === "delete") tx.update(ref, { terminalAt: Timestamp.fromDate(now) });
        return this.mode === "delete" ? "BASELINED" : decision;
      }
      if (decision !== "DUE") return decision;
      if (kind === "push") {
        if (this.mode === "delete") tx.delete(ref);
        return this.mode === "delete" ? "DELETED" : "WOULD_DELETE";
      }
      if (!/^[a-f0-9]{64}$/.test(id)) return "INVALID_REQUEST_ID";
      const { fromUid, toUid } = row;
      if (typeof fromUid !== "string" || typeof toUid !== "string" || !fromUid || !toUid || fromUid === toUid
          || fromUid.includes("/") || toUid.includes("/")) return "INVALID_PARTICIPANTS";
      const guardRef = this.db.doc(`matchRequestGuards/${key(fromUid, toUid)}`);
      const retiredRef = this.db.doc(`retiredMatchRequests/${id}`);
      const [match, linked, report, pairReports, guard, retired] = await Promise.all([
        tx.get(this.db.doc(`matches/${id}`)),
        tx.get(this.db.collection("matches").where("requestId", "==", id).limit(1)),
        tx.get(this.db.collection("reports").where("matchId", "==", id).limit(1)),
        Promise.all([[fromUid, toUid], [toUid, fromUid]].map(([reporter, target]) => tx.get(this.db.collection("reports")
          .where("reporterUid", "==", reporter).where("targetUid", "==", target).where("matchId", "==", null).limit(1)))),
        tx.get(guardRef), tx.get(retiredRef),
      ]);
      // Reports have no agreed resolution timestamp yet. A report's mere age/status is not a deletion permit.
      if (!report.empty || pairReports.some(p => !p.empty)) return "REPORT_HOLD";
      if (match.exists || !linked.empty) return "MATCH_HOLD";
      if (this.mode !== "delete") return "WOULD_DELETE";
      // Same transaction as deletion: old UUID retries cannot create another business request.
      // Only hash doc ID + cleanup time remain; no UID, counterpart, status, or appointment snapshot.
      if (!retired.exists) tx.create(retiredRef, { purgedAt: Timestamp.fromDate(now) });
      tx.delete(ref);
      // Never remove a newer request's pair guard, or touch user cooldown/revision documents.
      if (guard.get("pendingRequestId") === id) tx.delete(guardRef);
      return "DELETED";
    });
  }
}
