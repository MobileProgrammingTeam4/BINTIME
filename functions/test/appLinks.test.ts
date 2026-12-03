import { existsSync, readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

/**
 * #86: 이메일 로그인 링크(https://<project>.firebaseapp.com/__/auth/links)가 앱으로 자동 복귀하도록
 * Hosting 의 assetlinks.json·firebase.json·AndroidManifest·앱 패키지가 서로 맞는지 확인한다.
 * 실제 기기 자동 확인(pm get-app-links)과 게시 여부는 이 테스트로 대신하지 않는다(docs/APP-LINKS-86.md).
 */
const root = new URL("../../", import.meta.url);
const read = (path: string) => readFileSync(new URL(path, root), "utf8");

type Statement = {
  relation: string[];
  target: { namespace: string; package_name: string; sha256_cert_fingerprints: string[] };
};

const firebase = JSON.parse(read("firebase.json"));
const hosting = firebase.hosting as { public: string; ignore?: string[]; headers?: { source: string; headers: { key: string; value: string }[] }[] };
const assetLinksPath = `${hosting.public}/.well-known/assetlinks.json`;
const statements = JSON.parse(read(assetLinksPath)) as Statement[];
const applicationId = read("app/build.gradle.kts").match(/applicationId\s*=\s*"([^"]+)"/)?.[1];
/** BT-053 출시 키 SHA-256(공개 값). 키스토어·비밀번호는 저장소에 두지 않는다(docs/BT-053.md 4장). */
const RELEASE_SHA256 = "DC:BA:84:EE:81:82:5A:6F:5A:EC:5C:9C:7E:48:40:75:5F:8B:00:33:58:88:B2:E3:A4:B3:AC:D4:7B:C5:87:57";

describe("#86 이메일 링크 App Links 설정", () => {
  it("firebase.json 이 Hosting 폴더의 assetlinks.json 을 JSON 으로 게시한다", () => {
    expect(existsSync(new URL(assetLinksPath, root))).toBe(true);
    // 기본 ignore("**/.*")를 쓰면 .well-known 폴더가 게시에서 빠진다.
    for (const pattern of hosting.ignore ?? []) expect(pattern, pattern).not.toMatch(/(^|\/)\.\*|\.well-known/);
    const header = hosting.headers?.find((h) => h.source === "/.well-known/assetlinks.json");
    expect(header?.headers).toContainEqual({ key: "Content-Type", value: "application/json" });
  });

  it("앱 패키지와 링크 처리 권한을 하나만 선언한다", () => {
    expect(applicationId).toBe("com.team4.bintime");
    expect(statements).toHaveLength(1);
    const [s] = statements;
    expect(s.relation).toEqual(["delegate_permission/common.handle_all_urls"]);
    expect(s.target.namespace).toBe("android_app");
    expect(s.target.package_name).toBe(applicationId);
  });

  it("서명 지문은 SHA-256 형식(대문자, 콜론 32바이트)이고 중복이 없다", () => {
    const prints = statements[0].target.sha256_cert_fingerprints;
    expect(prints.length).toBeGreaterThan(0);
    for (const p of prints) expect(p, p).toMatch(/^([0-9A-F]{2}:){31}[0-9A-F]{2}$/);
    expect(new Set(prints).size).toBe(prints.length);
  });

  it("BT-053 출시 키(release) 지문이 들어 있다(설치되는 release 앱의 링크 복귀)", () => {
    expect(statements[0].target.sha256_cert_fingerprints).toContain(RELEASE_SHA256);
  });

  it("Manifest 의 자동 확인 intent-filter 가 Hosting 기본 도메인의 /__/auth/links 를 받는다", () => {
    const manifest = read("app/src/main/AndroidManifest.xml");
    const filter = manifest.match(/<intent-filter android:autoVerify="true">([\s\S]*?)<\/intent-filter>/);
    expect(filter, "autoVerify intent-filter 없음").not.toBeNull();
    expect(filter![1]).toContain('android:scheme="https"');
    expect(filter![1]).toContain('android:host="${authLinkHost}"');
    expect(filter![1]).toContain('android:pathPrefix="/__/auth/links"');
    expect(read("app/build.gradle.kts")).toMatch(/authLinkHost"\]\s*=\s*\n?\s*if \(firebaseProjectId != null\) "\$firebaseProjectId\.firebaseapp\.com"/);
  });
});
