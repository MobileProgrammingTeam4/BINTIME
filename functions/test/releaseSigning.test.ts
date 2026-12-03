import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

/**
 * BT-053 release 서명: 키스토어 경로·비밀번호는 local.properties(또는 -P)로만 넣고 저장소에 남기지 않는다.
 * 실제 서명 결과(apksigner)는 이 테스트로 대신하지 않는다(docs/BT-053.md 4장).
 */
const root = new URL("../../", import.meta.url);
const read = (path: string) => readFileSync(new URL(path, root), "utf8");
const gradle = read("app/build.gradle.kts");

describe("BT-053 release 서명 설정", () => {
  it("서명 값은 bintime.release.* 로만 읽고 build.gradle.kts 에 직접 적지 않는다", () => {
    expect(gradle).toMatch(/val name = "bintime\.release\.\$key"/);
    expect(gradle).toMatch(/findProperty\(name\) as String\?\) \?: local\.getProperty\(name\)/);
    for (const field of ["storeFile", "storePassword", "keyAlias", "keyPassword"]) {
      // 문자열 값을 바로 넣지 않는다(= "..." 금지). releaseSigning 에서만 가져온다.
      expect(gradle, field).not.toMatch(new RegExp(`\\b${field}\\s*=\\s*(file\\()?"`));
      expect(gradle, field).toContain(`releaseSigning.getValue("${field}")`);
    }
    expect(gradle, "키스토어 파일 이름이 적혀 있음").not.toMatch(/\.(jks|keystore|p12)"/i);
  });

  it("서명 값은 BuildConfig·리소스·로그로 나가지 않는다", () => {
    const buildConfigLines = gradle.split("\n").filter((l) => /buildConfigField|resValue|println|logger\./.test(l));
    for (const line of buildConfigLines) expect(line, line).not.toMatch(/releaseSigning|bintime\.release/);
  });

  it("값이 없으면 release 패키징 작업에서만 멈춘다(debug·CI 는 그대로)", () => {
    expect(gradle).toMatch(/releaseSigningProblem\?\.let/);
    expect(gradle).toMatch(/"packageRelease", "packageReleaseBundle", "bundleRelease"/);
    expect(gradle).toMatch(/doFirst \{ throw GradleException\(problem\) \}/);
  });

  it("키스토어·local.properties 는 Git 에서 제외된다", () => {
    const ignore = read(".gitignore").split(/\r?\n/).map((l) => l.trim());
    for (const pattern of ["local.properties", "*.jks", "*.keystore"]) expect(ignore, pattern).toContain(pattern);
  });
});
