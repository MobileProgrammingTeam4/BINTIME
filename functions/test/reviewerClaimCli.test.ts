import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

/**
 * #185 클레임 도구 functions/scripts/reviewer-claim.mjs 의 실행 전 관문. Admin SDK 를 만들기 전에 끝나는 경로만 본다
 * (네트워크·운영 접속 없음, lib 빌드 불필요). 실제 붙이기·떼기는 emulator-tests/reviewer-claim.test.ts.
 */
const SCRIPT = fileURLToPath(new URL("../scripts/reviewer-claim.mjs", import.meta.url));
const ADDRESS = "reviewer@example.com";

function run(args: string[], env: Record<string, string | undefined> = {}) {
  const base = { ...process.env };
  delete base.FIREBASE_AUTH_EMULATOR_HOST;
  delete base.ALLOWED_TEST_EMAILS;
  const result = spawnSync(process.execPath, [SCRIPT, ...args], { env: { ...base, ...env }, encoding: "utf8", timeout: 20_000 });
  return { code: result.status, out: `${result.stdout}${result.stderr}` };
}

describe("#185 reviewer-claim.mjs 실행 전 관문", () => {
  it("에뮬레이터가 아니면 --confirm-production 없이는 붙이지도 떼지도 않는다", () => {
    for (const mode of ["--grant", "--revoke"]) {
      const { code, out } = run(["--project", "bintime-mobile", "--email", ADDRESS, mode], { ALLOWED_TEST_EMAILS: ADDRESS });
      expect(code, out).toBe(2);
      expect(out).toContain("--confirm-production");
      expect(out).not.toContain(ADDRESS);
    }
  });

  it("에뮬레이터 주소는 로컬만 허용한다(원격 주소면 --confirm-production 이 있어도 멈춘다)", () => {
    const { code, out } = run(["--project", "demo-bintime", "--email", ADDRESS, "--grant", "--confirm-production"],
      { FIREBASE_AUTH_EMULATOR_HOST: "example.com:9099", ALLOWED_TEST_EMAILS: ADDRESS });
    expect(code, out).toBe(2);
    expect(out).toContain("로컬 주소만");
  });

  it("인자가 모자라거나 --grant·--revoke 를 함께/둘 다 빼면 사용법만 보이고 멈춘다", () => {
    for (const args of [
      ["--project", "demo-bintime", "--grant"],
      ["--email", ADDRESS, "--grant"],
      ["--project", "demo-bintime", "--email", ADDRESS],
      ["--project", "demo-bintime", "--email", ADDRESS, "--grant", "--revoke"],
      ["--project", "demo-bintime", "--email", ADDRESS, "--grant", "--unknown"],
    ]) {
      const { code, out } = run(args, { FIREBASE_AUTH_EMULATOR_HOST: "127.0.0.1:9099" });
      expect(code, args.join(" ")).toBe(2);
      expect(out).toContain("사용법");
      expect(out).not.toContain(ADDRESS);
    }
  });

  it("--help 는 성공으로 끝난다", () => {
    expect(run(["--help"]).code).toBe(0);
  });
});
