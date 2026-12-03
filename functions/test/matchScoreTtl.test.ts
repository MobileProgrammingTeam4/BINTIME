import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

/**
 * BT-028: 만료된 matchScores 는 Firestore TTL(expiresAt)로 지운다(개인정보처리방침 3장, 2026-12-03 SM 결정).
 * TTL 은 Timestamp 필드만 보므로, 설정과 서버 저장 형식이 함께 맞는지 확인한다.
 */
const root = new URL("../../", import.meta.url);
const read = (path: string) => readFileSync(new URL(path, root), "utf8");

describe("BT-028 matchScores TTL", () => {
  it("firestore.indexes.json 에 matchScores.expiresAt TTL 정책이 있다", () => {
    const spec = JSON.parse(read("firestore.indexes.json")) as { fieldOverrides?: Array<Record<string, unknown>> };
    const ttl = (spec.fieldOverrides ?? []).filter((f) => f.ttl === true);
    expect(ttl).toEqual([{ collectionGroup: "matchScores", fieldPath: "expiresAt", ttl: true, indexes: [] }]);
  });

  it("서버는 expiresAt 을 Timestamp 로 저장한다", () => {
    expect(read("functions/src/matching/score.ts")).toMatch(/expiresAt: Timestamp\.fromMillis\(/);
  });
});
