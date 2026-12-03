import { afterEach, describe, expect, it, vi } from "vitest";
import {
  ALLOWED_TEST_EMAILS_ENV, checkSchoolEmail, isAllowedSchoolEmail, isAllowedTestEmail, parseAllowedEmailSuffixes, parseAllowedTestEmails,
} from "../src/ai/emailPolicy";

const SUFFIXES = parseAllowedEmailSuffixes(".ac.kr,.edu");
/** 운영 값(국민대 한정, 2026-12-02 SM 결정): 정확히 같은 도메인만. */
const KOOKMIN = parseAllowedEmailSuffixes("kookmin.ac.kr");

describe("parseAllowedEmailSuffixes", () => {
  it("쉼표로 나누고 공백·대소문자를 정리한다", () => {
    expect(parseAllowedEmailSuffixes(" .AC.KR , .Edu ,, ")).toEqual([".ac.kr", ".edu"]);
  });

  it("점이 없는 항목은 정확한 도메인으로 두어 'evilac.kr' 같은 도메인이 통과하지 않게 한다", () => {
    const suffixes = parseAllowedEmailSuffixes("ac.kr");
    expect(suffixes).toEqual(["ac.kr"]);
    expect(isAllowedSchoolEmail("a@evilac.kr", suffixes)).toBe(false);
    expect(isAllowedSchoolEmail("a@x.ac.kr", suffixes)).toBe(false);
  });

  it("정확한 도메인과 접미사 항목을 섞어 쓸 수 있다", () => {
    expect(parseAllowedEmailSuffixes(" Kookmin.AC.KR , .edu ")).toEqual(["kookmin.ac.kr", ".edu"]);
  });

  it("비어 있거나 형식이 잘못되면 빈 목록", () => {
    expect(parseAllowedEmailSuffixes(undefined)).toEqual([]);
    expect(parseAllowedEmailSuffixes("")).toEqual([]);
    expect(parseAllowedEmailSuffixes(" , ")).toEqual([]);
    expect(parseAllowedEmailSuffixes(".,..,.a..b,@x.com,a.,-")).toEqual([]);
  });
});

describe("isAllowedSchoolEmail (앱 정규식과 같은 판단)", () => {
  it.each([
    "student@kookmin.ac.kr",
    "Student@Kookmin.AC.KR",
    "a.b+tag_1%x-y@mail.kookmin.ac.kr",
    "someone@mit.edu",
    "SOMEONE@CS.MIT.EDU",
  ])("허용: %s", (email) => {
    expect(isAllowedSchoolEmail(email, SUFFIXES)).toBe(true);
  });

  it.each([
    // 접미사 속임수
    "student@kookmin.ac.kr.evil.com",
    "student@kookmin.edu.evil.com",
    "kookmin.ac.kr@evil.com",
    "student@evil.com?.ac.kr",
    "student@evil.com#.ac.kr",
    "student@evilac.kr",
    "student@evil.ac.kr.",
    // 접미사 자체만 있는 도메인
    "student@ac.kr",
    "student@.ac.kr",
    "student@edu",
    // 형식 오류
    "@kookmin.ac.kr",
    "student",
    "a@b@kookmin.ac.kr",
    "stu dent@kookmin.ac.kr",
    "student@kookmin_x.ac.kr",
    "student@gmail.com",
    "",
  ])("거부: %s", (email) => {
    expect(isAllowedSchoolEmail(email, SUFFIXES)).toBe(false);
  });

  it("허용 목록이 비면 모두 거부", () => {
    expect(isAllowedSchoolEmail("student@kookmin.ac.kr", [])).toBe(false);
  });
});

describe("checkSchoolEmail", () => {
  it("인증된 학교 이메일이면 통과", () => {
    expect(checkSchoolEmail({ email: "s@kookmin.ac.kr", email_verified: true }, SUFFIXES)).toBeNull();
  });

  it("설정이 비면 NO_ALLOWED_SUFFIXES", () => {
    expect(checkSchoolEmail({ email: "s@kookmin.ac.kr", email_verified: true }, [])).toBe("NO_ALLOWED_SUFFIXES");
  });

  it("이메일 없음 / 미인증 / 허용 밖 도메인", () => {
    expect(checkSchoolEmail({}, SUFFIXES)).toBe("EMAIL_MISSING");
    expect(checkSchoolEmail(undefined, SUFFIXES)).toBe("EMAIL_MISSING");
    expect(checkSchoolEmail({ email: "s@kookmin.ac.kr" }, SUFFIXES)).toBe("EMAIL_NOT_VERIFIED");
    expect(checkSchoolEmail({ email: "s@kookmin.ac.kr", email_verified: false }, SUFFIXES)).toBe("EMAIL_NOT_VERIFIED");
    // 문자열 "true" 는 인증으로 보지 않는다
    expect(checkSchoolEmail({ email: "s@kookmin.ac.kr", email_verified: "true" }, SUFFIXES)).toBe("EMAIL_NOT_VERIFIED");
    expect(checkSchoolEmail({ email: "s@kookmin.ac.kr.evil.com", email_verified: true }, SUFFIXES)).toBe(
      "EMAIL_DOMAIN_NOT_ALLOWED",
    );
  });
});

describe("국민대 한정(ALLOWED_EMAIL_SUFFIXES=kookmin.ac.kr)", () => {
  it.each(["student@kookmin.ac.kr", "Student@Kookmin.AC.KR", " a.b+tag_1%x-y@kookmin.ac.kr "])("허용: %s", (email) => {
    expect(isAllowedSchoolEmail(email, KOOKMIN)).toBe(true);
  });

  it.each([
    "student@cs.kookmin.ac.kr", // 하위 도메인
    "student@mail.kookmin.ac.kr",
    "student@evilkookmin.ac.kr",
    "student@kookmin.ac.kr.evil.com",
    "kookmin.ac.kr@evil.com",
    "student@school.ac.kr", // 다른 학교
    "student@snu.ac.kr",
    "student@mit.edu",
    "student@ac.kr",
    "student@gmail.com",
  ])("거부: %s", (email) => {
    expect(isAllowedSchoolEmail(email, KOOKMIN)).toBe(false);
  });

  it("다른 학교의 인증된 이메일은 EMAIL_DOMAIN_NOT_ALLOWED", () => {
    expect(checkSchoolEmail({ email: "s@kookmin.ac.kr", email_verified: true }, KOOKMIN)).toBeNull();
    expect(checkSchoolEmail({ email: "s@snu.ac.kr", email_verified: true }, KOOKMIN)).toBe("EMAIL_DOMAIN_NOT_ALLOWED");
  });
});

describe("#185 심사용 예외 주소(ALLOWED_TEST_EMAILS)", () => {
  const REVIEWER = "reviewer.test@example.com"; // 테스트용 가짜 주소(실제 심사 주소 아님)
  const TEST = parseAllowedTestEmails(` ${REVIEWER.toUpperCase()} `);
  const verified = (email: string) => ({ email, email_verified: true });
  afterEach(() => { vi.unstubAllEnvs(); });

  it("정확한 주소만 소문자로 남기고, 도메인·와일드카드·형식 오류는 버린다", () => {
    expect(TEST).toEqual([REVIEWER]);
    expect(parseAllowedTestEmails(`${REVIEWER}, ${REVIEWER} ,b@x.org`)).toEqual([REVIEWER, "b@x.org"]);
    expect(parseAllowedTestEmails("example.com,.example.com,@example.com,*@example.com,a@b@c.com,a@.com,a@example.,a b@c.com"))
      .toEqual([]);
    expect(parseAllowedTestEmails(undefined)).toEqual([]);
    expect(parseAllowedTestEmails("")).toEqual([]);
    expect(parseAllowedTestEmails(" , ")).toEqual([]);
  });

  it("목록의 주소와 정확히 같을 때만 통과(대소문자·앞뒤 공백 무시)", () => {
    expect(isAllowedTestEmail(REVIEWER, TEST)).toBe(true);
    expect(isAllowedTestEmail(" Reviewer.Test@Example.COM ", TEST)).toBe(true);
  });

  it.each([
    "reviewer.test+1@example.com", // 별칭
    "reviewertest@example.com", // 점 다름
    "other@example.com", // 같은 도메인의 다른 주소
    "reviewer.test@sub.example.com",
    "reviewer.test@example.com.evil.com",
    "reviewer.test@example.co",
    "x" + REVIEWER,
    "",
  ])("거부: %s", (email) => {
    expect(isAllowedTestEmail(email, TEST)).toBe(false);
    expect(checkSchoolEmail(verified(email), KOOKMIN, TEST)).not.toBeNull();
  });

  it("인증된 예외 주소는 통과, 미인증이면 그대로 EMAIL_NOT_VERIFIED", () => {
    expect(checkSchoolEmail(verified(REVIEWER), KOOKMIN, TEST)).toBeNull();
    expect(checkSchoolEmail({ email: REVIEWER }, KOOKMIN, TEST)).toBe("EMAIL_NOT_VERIFIED");
    expect(checkSchoolEmail({ email: REVIEWER, email_verified: false }, KOOKMIN, TEST)).toBe("EMAIL_NOT_VERIFIED");
    expect(checkSchoolEmail({ email: REVIEWER, email_verified: "true" }, KOOKMIN, TEST)).toBe("EMAIL_NOT_VERIFIED");
  });

  it("예외 목록이 비면 지금과 같다(국민대만 통과)", () => {
    expect(checkSchoolEmail(verified(REVIEWER), KOOKMIN, [])).toBe("EMAIL_DOMAIN_NOT_ALLOWED");
    expect(checkSchoolEmail(verified("s@kookmin.ac.kr"), KOOKMIN, [])).toBeNull();
    expect(checkSchoolEmail(verified("s@kookmin.ac.kr"), KOOKMIN, TEST)).toBeNull();
  });

  it("허용 도메인 설정이 비면 예외 주소가 있어도 NO_ALLOWED_SUFFIXES(설정 오류에서 열리지 않음)", () => {
    expect(checkSchoolEmail(verified(REVIEWER), [], TEST)).toBe("NO_ALLOWED_SUFFIXES");
  });

  it("세 번째 인자를 안 주면 환경 변수를 읽는다(호출하는 Callable 수정 없이 켜고 끔)", () => {
    vi.stubEnv(ALLOWED_TEST_EMAILS_ENV, "");
    expect(checkSchoolEmail(verified(REVIEWER), KOOKMIN)).toBe("EMAIL_DOMAIN_NOT_ALLOWED");
    vi.stubEnv(ALLOWED_TEST_EMAILS_ENV, REVIEWER);
    expect(checkSchoolEmail(verified(REVIEWER), KOOKMIN)).toBeNull();
    expect(checkSchoolEmail(verified("other@example.com"), KOOKMIN)).toBe("EMAIL_DOMAIN_NOT_ALLOWED");
    vi.stubEnv(ALLOWED_TEST_EMAILS_ENV, "");
    expect(checkSchoolEmail(verified(REVIEWER), KOOKMIN)).toBe("EMAIL_DOMAIN_NOT_ALLOWED");
  });
});
