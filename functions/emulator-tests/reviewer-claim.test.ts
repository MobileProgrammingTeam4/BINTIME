import { randomUUID } from "node:crypto";
import { spawnSync } from "node:child_process";
import { existsSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { deleteApp, initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { REVIEWER_CLAIM, ReviewerClaimError, ReviewerClaimService } from "../src/ai/reviewerClaim";

/**
 * #185 심사용 계정 클레임 붙이기·떼기. 로컬 Auth 에뮬레이터에서만 실행한다. 주소는 가짜 example 주소만 쓴다.
 *   firebase emulators:exec --project demo-bintime --only auth,firestore,database,storage "npm --prefix functions run test:emulator"
 * 스크립트 끝-끝 확인(마지막 describe)은 lib 빌드가 필요하다: npm --prefix functions run build
 */
// Auth 에뮬레이터는 단일 프로젝트 모드라 emulators:exec 의 demo-bintime 을 쓴다(다른 에뮬레이터 테스트는 Auth 를 쓰지 않는다).
// 이 테스트는 demo-bintime Auth 계정을 전부 지우므로, Auth를 쓰는 테스트를 추가하면 프로젝트 ID를 분리할 것(#194 리뷰).
const projectId = "demo-bintime";
const app = initializeApp({ projectId }, `reviewer-claim-${randomUUID()}`);
const auth = getAuth(app);
const service = () => new ReviewerClaimService(auth);

const REVIEW = "reviewer@example.com";
const SCRIPT = fileURLToPath(new URL("../scripts/reviewer-claim.mjs", import.meta.url));
const LIB = fileURLToPath(new URL("../lib/ai/reviewerClaim.js", import.meta.url));

async function createUser(email: string, emailVerified = true, claims?: object) {
  const user = await auth.createUser({ email, emailVerified });
  if (claims) await auth.setCustomUserClaims(user.uid, claims);
  return user.uid;
}
const claimsOf = async (uid: string) => (await auth.getUser(uid)).customClaims ?? {};
async function reason(promise: Promise<unknown>) {
  try {
    await promise;
  } catch (error) {
    if (error instanceof ReviewerClaimError) return error.reason;
    throw error;
  }
  return "OK";
}

const emulatorHost = process.env.FIREBASE_AUTH_EMULATOR_HOST;
describe.skipIf(!emulatorHost)("#185 심사용 계정 클레임", () => {
  beforeAll(() => {
    if (!/^(127\.0\.0\.1|localhost):\d+$/.test(emulatorHost ?? "")) throw new Error("local auth emulator required");
  });
  beforeEach(async () => {
    await fetch(`http://${emulatorHost}/emulator/v1/projects/${projectId}/accounts`, { method: "DELETE" });
  });
  afterAll(async () => {
    await deleteApp(app);
  });

  describe("붙이기(grant)", () => {
    it("ALLOWED_TEST_EMAILS 에 정확히 있는 인증된 계정에 소문자 주소로 붙이고, 다른 클레임은 유지한다", async () => {
      const uid = await createUser(REVIEW, true, { other: 1 });
      expect(await service().grant("  Reviewer@Example.COM ", `someone@example.org, ${REVIEW.toUpperCase()}`)).toBe("GRANTED");
      expect(await claimsOf(uid)).toEqual({ other: 1, [REVIEWER_CLAIM]: REVIEW });
      expect(await service().grant(REVIEW, REVIEW)).toBe("ALREADY_GRANTED");
    });

    it("대문자로 만든 계정도 Rules 가 비교하는 소문자 값으로 붙인다", async () => {
      const uid = await createUser("Reviewer@Example.com");
      expect(await service().grant(REVIEW, REVIEW)).toBe("GRANTED");
      expect((await claimsOf(uid))[REVIEWER_CLAIM]).toBe(REVIEW);
    });

    it("ALLOWED_TEST_EMAILS 가 없거나 비거나 형식이 틀린 항목뿐이면 거부한다", async () => {
      const uid = await createUser(REVIEW);
      for (const allowed of [undefined, "", "  ", " , ", "example.com", "*@example.com"]) {
        expect(await reason(service().grant(REVIEW, allowed)), String(allowed)).toBe("NO_ALLOWED_TEST_EMAILS");
      }
      expect(await claimsOf(uid)).toEqual({});
    });

    it("목록에 없는 주소(별칭·같은 도메인 다른 주소·하위 도메인)에는 붙이지 않는다", async () => {
      for (const email of ["reviewer+1@example.com", "someone@example.com", "reviewer@mail.example.com"]) {
        const uid = await createUser(email);
        expect(await reason(service().grant(email, REVIEW)), email).toBe("NOT_ALLOWED");
        expect(await claimsOf(uid)).toEqual({});
      }
    });

    it("형식이 틀린 주소·쉼표 목록은 INVALID_EMAIL", async () => {
      for (const email of ["", "reviewer", "@example.com", "a@b@example.com", `${REVIEW},other@example.com`]) {
        expect(await reason(service().grant(email, REVIEW)), email).toBe("INVALID_EMAIL");
      }
    });

    it("계정이 없으면 USER_NOT_FOUND, 이메일 인증 전이면 NOT_VERIFIED 로 붙이지 않는다", async () => {
      expect(await reason(service().grant(REVIEW, REVIEW))).toBe("USER_NOT_FOUND");
      const uid = await createUser(REVIEW, false);
      expect(await reason(service().grant(REVIEW, REVIEW))).toBe("NOT_VERIFIED");
      expect(await claimsOf(uid)).toEqual({});
    });
  });

  describe("떼기(revoke)", () => {
    it("클레임만 떼고 다른 클레임은 유지하며 refresh token 을 취소한다. 목록이 비어 있어도 동작한다", async () => {
      const uid = await createUser(REVIEW, true, { other: 1, [REVIEWER_CLAIM]: REVIEW });
      const before = (await auth.getUser(uid)).tokensValidAfterTime;
      await new Promise((resolve) => setTimeout(resolve, 1100)); // validSince 는 초 단위
      expect(await service().revoke(REVIEW.toUpperCase())).toBe("REVOKED");
      const after = await auth.getUser(uid);
      expect(after.customClaims).toEqual({ other: 1 });
      expect(Date.parse(after.tokensValidAfterTime!)).toBeGreaterThan(Date.parse(before ?? "1970-01-01T00:00:00Z"));
    });

    it("클레임이 하나뿐이면 클레임을 비운다. 다시 떼면 NOT_PRESENT 지만 토큰은 또 취소한다", async () => {
      const uid = await createUser(REVIEW, true, { [REVIEWER_CLAIM]: REVIEW });
      expect(await service().revoke(REVIEW)).toBe("REVOKED");
      expect(await claimsOf(uid)).toEqual({});
      const before = (await auth.getUser(uid)).tokensValidAfterTime;
      await new Promise((resolve) => setTimeout(resolve, 1100));
      expect(await service().revoke(REVIEW)).toBe("NOT_PRESENT");
      expect(Date.parse((await auth.getUser(uid)).tokensValidAfterTime!)).toBeGreaterThan(Date.parse(before!));
    });

    it("계정이 없으면 USER_NOT_FOUND", async () => {
      expect(await reason(service().revoke(REVIEW))).toBe("USER_NOT_FOUND");
    });
  });

  describe.skipIf(!existsSync(LIB))("스크립트 끝-끝 (lib 빌드 필요)", () => {
    const run = (args: string[], allowed?: string) => {
      const env: Record<string, string | undefined> = { ...process.env, FIREBASE_AUTH_EMULATOR_HOST: emulatorHost };
      if (allowed === undefined) delete env.ALLOWED_TEST_EMAILS; else env.ALLOWED_TEST_EMAILS = allowed;
      const result = spawnSync(process.execPath, [SCRIPT, "--project", projectId, ...args], { env, encoding: "utf8", timeout: 30_000 });
      return { code: result.status, out: `${result.stdout}${result.stderr}` };
    };

    it("붙이고 떼며, 출력에 UID·주소를 남기지 않는다. 목록이 비면 grant 는 거부한다", async () => {
      const uid = await createUser(REVIEW);
      const outputs: string[] = [];

      let r = run(["--email", REVIEW, "--grant"]);
      outputs.push(r.out);
      expect(r.code, r.out).toBe(1);
      expect(r.out).toContain("NO_ALLOWED_TEST_EMAILS");

      r = run(["--email", REVIEW, "--grant"], REVIEW);
      outputs.push(r.out);
      expect(r.code, r.out).toBe(0);
      expect(r.out).toContain("GRANTED");
      expect((await claimsOf(uid))[REVIEWER_CLAIM]).toBe(REVIEW);

      r = run(["--email", REVIEW, "--revoke"]);
      outputs.push(r.out);
      expect(r.code, r.out).toBe(0);
      expect(r.out).toContain("REVOKED");
      expect(await claimsOf(uid)).toEqual({});

      for (const out of outputs) {
        expect(out).not.toContain(uid);
        expect(out.toLowerCase()).not.toContain(REVIEW);
      }
    });
  });
});
