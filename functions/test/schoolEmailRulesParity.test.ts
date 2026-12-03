import { readFileSync, readdirSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { isAllowedSchoolEmail, parseAllowedEmailSuffixes } from "../src/ai/emailPolicy";

/**
 * #135: Rules(isSchoolUser)는 Functions 환경 설정을 읽을 수 없어 학교 도메인을 직접 적는다.
 * firestore.rules·storage.rules·functions/.env.*·앱 정규식이 서로 어긋나지 않는지 확인한다.
 * 국민대 한정(2026-12-02 SM 결정): 네 곳 모두 @kookmin.ac.kr 정확히 같은 도메인만 허용한다.
 */
const root = new URL("../../", import.meta.url);
const read = (path: string) => readFileSync(new URL(path, root), "utf8");

/** Rules 파일의 isSchoolUser() 안 matches('...') 패턴. */
function rulesPattern(file: string): string {
  const body = read(file).match(/function isSchoolUser\(\)\s*\{([\s\S]*?)\n\s*\}/);
  expect(body, `${file}: isSchoolUser() 없음`).not.toBeNull();
  const pattern = body![1].match(/\.matches\('([^']+)'\)/);
  expect(pattern, `${file}: matches() 없음`).not.toBeNull();
  return pattern![1];
}

/**
 * 정규식의 "+@" 뒤 도메인 부분을 ALLOWED_EMAIL_SUFFIXES 형식(점 없는 정확한 도메인)으로 바꾼다.
 * dot 은 Rules 에서 "[.]", 자바 소스에서 "\\." 로 적는다. "(a|b)" 처럼 여러 개도 읽는다.
 * 예: "...+@kookmin[.]ac[.]kr$" → ["kookmin.ac.kr"]
 */
function domainsOf(pattern: string, dot: string): string[] {
  const at = pattern.lastIndexOf("+@");
  expect(at, `"+@" 없음: ${pattern}`).toBeGreaterThan(0);
  const tail = pattern.slice(at + 2);
  expect(tail.endsWith("$"), `"$" 로 끝나지 않음: ${pattern}`).toBe(true);
  const body = tail.slice(0, -1).replace(/^\((.*)\)$/, "$1");
  const domains = body.split("|").map((s) => s.split(dot).join("."));
  for (const d of domains) expect(d, `도메인이 아닌 패턴: ${pattern}`).toMatch(/^[a-z0-9-]+(\.[a-z0-9-]+)+$/);
  return domains.sort();
}

const firestorePattern = rulesPattern("firestore.rules");
const storagePattern = rulesPattern("storage.rules");
const ruleDomains = domainsOf(firestorePattern, "[.]");

describe("#135 학교 이메일 Rules 조건 일치", () => {
  it("firestore.rules 와 storage.rules 의 조건이 같다", () => {
    expect(storagePattern).toBe(firestorePattern);
  });

  it("국민대 이메일(@kookmin.ac.kr)만 허용한다", () => {
    expect(ruleDomains).toEqual(["kookmin.ac.kr"]);
  });

  it("functions/.env.* 의 ALLOWED_EMAIL_SUFFIXES 와 같은 도메인이다", () => {
    const envFiles = readdirSync(new URL("functions/", root)).filter((f) => f.startsWith(".env."));
    expect(envFiles.length).toBeGreaterThan(0);
    for (const file of envFiles) {
      const line = read(`functions/${file}`).match(/^ALLOWED_EMAIL_SUFFIXES=(.*)$/m);
      expect(line, `${file}: ALLOWED_EMAIL_SUFFIXES 없음`).not.toBeNull();
      expect(parseAllowedEmailSuffixes(line![1].trim()).sort(), file).toEqual(ruleDomains);
    }
  });

  it("앱 정규식(EmailVerificationState.java)과 같은 도메인이다", () => {
    const java = read("app/src/main/java/com/team4/bintime/auth/EmailVerificationState.java");
    const literal = java.match(/UNIVERSITY_EMAIL_PATTERN = Pattern\.compile\(\s*"([^"]+)"/);
    expect(literal, "앱 정규식 없음").not.toBeNull();
    expect(domainsOf(literal![1], "\\\\.")).toEqual(ruleDomains);
  });

  it("Rules 정규식은 서버 isAllowedSchoolEmail 과 같은 판단을 한다", () => {
    const rule = new RegExp(firestorePattern);
    const samples = [
      "student@kookmin.ac.kr", "Student@Kookmin.AC.KR", "a.b+c_1%x-y@kookmin.ac.kr",
      // 하위 도메인·다른 학교·비슷한 도메인은 거부
      "x@cs.kookmin.ac.kr", "x@school.ac.kr", "x@snu.ac.kr", "x@mit.edu", "outside@example.net",
      "x@evilkookmin.ac.kr", "x@kookmin-ac.kr", "x@kookminac.kr", "x@kookmin.ac.krx", "x@kookmin.ac.kr.evil.com",
      "x@ac.kr", "x@.kookmin.ac.kr", "a@b@kookmin.ac.kr", "@kookmin.ac.kr",
      "한글@kookmin.ac.kr", "x!@kookmin.ac.kr",
    ];
    for (const email of samples) {
      expect(rule.test(email.toLowerCase()), email).toBe(isAllowedSchoolEmail(email, ruleDomains));
    }
    expect(samples.filter((e) => rule.test(e.toLowerCase()))).toEqual(samples.slice(0, 3));
  });

  // #185 심사용 계정 예외: 주소는 저장소에 남기지 않는다. Rules 는 커스텀 클레임, 서버는 ALLOWED_TEST_EMAILS, 앱은 BuildConfig.
  it("#185 두 Rules 의 심사 계정 예외(isReviewer)가 같고, 학교 이메일 판정에서만 쓰인다", () => {
    const reviewer = (file: string) => {
      const body = read(file).match(/function isReviewer\(\)\s*\{([\s\S]*?)\n\s*\}/);
      expect(body, `${file}: isReviewer() 없음`).not.toBeNull();
      return body![1].replace(/\s+/g, " ").trim();
    };
    expect(reviewer("storage.rules")).toBe(reviewer("firestore.rules"));
    expect(reviewer("firestore.rules")).toBe(
      "return request.auth.token.bintimeReviewer is string && request.auth.token.bintimeReviewer == request.auth.token.email.lower();");
    for (const file of ["firestore.rules", "storage.rules"]) {
      const text = read(file);
      expect(text, `${file}: 주소가 직접 적혀 있음`).not.toMatch(/[a-z0-9._%+-]+@(?!kookmin)[a-z0-9-]+\.[a-z]/i);
      expect((text.match(/isReviewer\(\)/g) ?? []).length, file).toBe(2); // 정의 1 + isSchoolUser 안 1
    }
  });

  it("#185 커밋된 functions/.env.* 의 ALLOWED_TEST_EMAILS 는 항상 비어 있다(실제 심사 주소 커밋 방지)", () => {
    const envFiles = readdirSync(new URL("functions/", root)).filter((f) => f.startsWith(".env.") && !f.endsWith(".local"));
    for (const file of envFiles) {
      const line = read(`functions/${file}`).match(/^ALLOWED_TEST_EMAILS=(.*)$/m);
      if (line) expect(line[1].trim(), `${file}: ALLOWED_TEST_EMAILS 에 값이 있음`).toBe("");
    }
  });

  it("#185 앱 심사 주소는 빌드 때 로컬 값으로만 들어간다(app/build.gradle.kts 에 주소 없음, 기본 빈 값)", () => {
    const gradle = read("app/build.gradle.kts");
    expect(gradle).toMatch(/buildConfigField\("String", "REVIEW_TEST_EMAIL", "\\"\$reviewTestEmail\\""\)/);
    expect(gradle).toMatch(/local\.getProperty\("bintime\.reviewTestEmail"\) \?: ""/);
    expect(gradle, "build.gradle.kts 에 이메일 주소가 적혀 있음").not.toMatch(/[a-z0-9._%+-]+@[a-z0-9-]+\.[a-z]/i);
  });
});
