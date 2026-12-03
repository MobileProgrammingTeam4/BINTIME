/**
 * 학교 이메일 검사(PR #80 리뷰 1번). 앱(auth/EmailVerificationState.java)의 정규식
 * `^[a-zA-Z0-9._%+-]+@kookmin\.ac\.kr$`(대소문자 무시)과 같은 판단을 하되,
 * 허용 도메인은 코드에 두지 않고 Functions 환경 설정 ALLOWED_EMAIL_SUFFIXES 에서 읽는다(README 3.1).
 * 국민대 한정(2026-12-02 SM 결정): 운영 값은 `kookmin.ac.kr`(정확히 같은 도메인만, 하위 도메인 거부).
 *
 * #185 원스토어 심사용 예외: ALLOWED_TEST_EMAILS 에 적은 **정확한 주소**만 추가로 허용한다(도메인 단위 허용 없음).
 * email_verified 조건은 그대로다. 커밋하는 .env.* 에는 빈 값만 두고(공개 저장소), 실제 주소는 심사 기간에만
 * 배포 담당이 로컬에서 넣어 배포한다. 비우고 다시 배포하면 꺼진다. Rules·앱 쪽 예외는 별도(B, #185).
 */

export const ALLOWED_EMAIL_SUFFIXES_ENV = "ALLOWED_EMAIL_SUFFIXES";
export const ALLOWED_TEST_EMAILS_ENV = "ALLOWED_TEST_EMAILS";

/** 거절 원인. 로그에만 남기고 앱에는 PERMISSION_DENIED 하나로 보낸다. 이메일 원문은 담지 않는다. */
export type EmailDenyCause = "NO_ALLOWED_SUFFIXES" | "EMAIL_MISSING" | "EMAIL_NOT_VERIFIED" | "EMAIL_DOMAIN_NOT_ALLOWED";

const LOCAL_PART = /^[a-z0-9._%+-]+$/;
const DOMAIN = /^[a-z0-9.-]+$/;
/** ".ac.kr" 처럼 점으로 시작하면 하위 도메인 접미사, "kookmin.ac.kr" 처럼 점이 없으면 정확한 도메인. */
const LABEL = "[a-z0-9](?:[a-z0-9-]*[a-z0-9])?";
const ENTRY = new RegExp(`^\\.?${LABEL}(?:\\.${LABEL})*$`);

/**
 * "ALLOWED_EMAIL_SUFFIXES=kookmin.ac.kr" 를 ["kookmin.ac.kr"] 로 바꾼다(쉼표로 여러 개).
 * 항목 종류(국민대 한정 때 정확한 도메인 추가):
 * - "kookmin.ac.kr"(점으로 시작하지 않음): 도메인이 정확히 같을 때만 허용. "evilkookmin.ac.kr"·"cs.kookmin.ac.kr" 거부.
 * - ".ac.kr"(점으로 시작): 그 하위 도메인만 허용. "x.ac.kr" 허용, "ac.kr"·"evilac.kr" 거부.
 * 소문자로 맞추고 형식이 잘못된 항목은 버린다. 결과가 비면 모든 이메일을 거부한다.
 */
export function parseAllowedEmailSuffixes(raw: string | undefined): string[] {
  const entries = (raw ?? "")
    .split(",")
    .map((item) => item.trim().toLowerCase())
    .filter((item) => item.length > 0 && ENTRY.test(item));
  return [...new Set(entries)];
}

/** 이메일을 소문자·앞뒤 공백 제거로 맞추고, 형식(로컬@도메인, 앱 정규식과 같은 문자)이 맞으면 [로컬, 도메인]. */
function splitEmail(email: string): [string, string] | null {
  const normalized = email.trim().toLowerCase();
  const at = normalized.indexOf("@");
  if (at <= 0 || at !== normalized.lastIndexOf("@")) return null;
  const local = normalized.slice(0, at);
  const domain = normalized.slice(at + 1);
  if (!LOCAL_PART.test(local) || !DOMAIN.test(domain) || !ENTRY.test(domain) || domain.startsWith(".")) return null;
  return [local, domain];
}

/**
 * #185 "ALLOWED_TEST_EMAILS=a@b.com,c@d.com" 을 소문자 정확한 주소 목록으로 바꾼다.
 * 형식이 잘못된 항목(도메인만, 와일드카드, @ 여러 개 등)은 버린다. 비어 있으면 예외가 꺼진다.
 */
export function parseAllowedTestEmails(raw: string | undefined): string[] {
  const entries = (raw ?? "")
    .split(",")
    .map((item) => splitEmail(item))
    .filter((parts): parts is [string, string] => parts !== null)
    .map(([local, domain]) => `${local}@${domain}`);
  return [...new Set(entries)];
}

/** 도메인 하나가 허용 항목 하나와 맞는지. 위 항목 종류 설명 참고. */
function matchesEntry(domain: string, entry: string): boolean {
  if (!entry.startsWith(".")) return domain === entry;
  return domain.length > entry.length && domain.endsWith(entry);
}

/** 앱 정규식과 같은 판단. 정확한 도메인 항목은 도메인 전체가, 접미사 항목은 도메인 끝이 일치해야 한다. */
export function isAllowedSchoolEmail(email: string, suffixes: readonly string[]): boolean {
  const normalized = email.trim().toLowerCase();
  const at = normalized.indexOf("@");
  if (at <= 0 || at !== normalized.lastIndexOf("@")) return false;
  const local = normalized.slice(0, at);
  const domain = normalized.slice(at + 1);
  if (!LOCAL_PART.test(local) || !DOMAIN.test(domain)) return false;
  return suffixes.some((entry) => matchesEntry(domain, entry));
}

/** #185 심사용 예외 주소와 정확히 같은지(대소문자·앞뒤 공백 무시). 별칭(+)·같은 도메인의 다른 주소는 다르다. */
export function isAllowedTestEmail(email: string, testEmails: readonly string[]): boolean {
  const parts = splitEmail(email);
  return parts !== null && testEmails.includes(`${parts[0]}@${parts[1]}`);
}

/**
 * Auth 토큰의 email·email_verified 로 판단한다. 통과하면 null, 아니면 거절 원인.
 * testEmails 는 기본으로 ALLOWED_TEST_EMAILS 를 읽으므로 호출하는 Callable 은 고치지 않는다(#185).
 * 인증(email_verified)은 예외 주소에도 똑같이 요구한다.
 */
export function checkSchoolEmail(
  token: { email?: unknown; email_verified?: unknown } | undefined,
  suffixes: readonly string[],
  testEmails: readonly string[] = parseAllowedTestEmails(process.env[ALLOWED_TEST_EMAILS_ENV]),
): EmailDenyCause | null {
  if (suffixes.length === 0) return "NO_ALLOWED_SUFFIXES";
  const email = token?.email;
  if (typeof email !== "string" || email.length === 0) return "EMAIL_MISSING";
  if (token?.email_verified !== true) return "EMAIL_NOT_VERIFIED";
  if (!isAllowedSchoolEmail(email, suffixes) && !isAllowedTestEmail(email, testEmails)) return "EMAIL_DOMAIN_NOT_ALLOWED";
  return null;
}
