import { Timestamp } from "firebase-admin/firestore";

export const RETENTION_MS = 30 * 24 * 60 * 60 * 1000;
export type RetentionMode = "off" | "log" | "delete";
export const retentionMode = (value?: string): RetentionMode => value === "off" || value === "delete" ? value : "log";
export type RetentionDecision = "NOT_TERMINAL" | "IN_FLIGHT" | "NEEDS_BASELINE" | "INVALID_TIME" | "NOT_DUE" | "DUE";

/** expiresAt is the push delivery deadline, never the retention clock. No createdAt fallback. */
export function retentionDecision(kind: "push" | "request", row: Record<string, unknown>, now: Date): RetentionDecision {
  const terminal = kind === "push" ? ["SENT", "FAILED", "SKIPPED"] : ["REJECTED", "CANCELED"];
  if (!terminal.includes(String(row.status))) return "NOT_TERMINAL";
  if (kind === "push" && row.nextAttemptAt != null) return "IN_FLIGHT";
  if (row.terminalAt === undefined) return "NEEDS_BASELINE";
  if (!(row.terminalAt instanceof Timestamp) || !Number.isFinite(now.getTime())) return "INVALID_TIME";
  return now.getTime() - row.terminalAt.toMillis() >= RETENTION_MS ? "DUE" : "NOT_DUE";
}
