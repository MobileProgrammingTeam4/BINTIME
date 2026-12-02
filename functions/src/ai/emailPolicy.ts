/**
 * 학교 이메일 검사(PR #80 리뷰 1번). 앱(auth/EmailVerificationState.java)의 정규식
 * `^[a-zA-Z0-9._%+-]+@kookmin\.ac\.kr$`(대소문자 무시)과 같은 판단을 하되,
 * 허용 도메인은 코드에 두지 않고 Functions 환경 설정 ALLOWED_EMAIL_SUFFIXES 에서 읽는다(README 3.1).
 * 국민대 한정(2026-12-02 SM 결정): 운영 값은 `kookmin.ac.kr`(정확히 같은 도메인만, 하위 도메인 거부).
 */

export const ALLOWED_EMAIL_SUFFIXES_ENV = "ALLOWED_EMAIL_SUFFIXES";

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

/** Auth 토큰의 email·email_verified 로 판단한다. 통과하면 null, 아니면 거절 원인. */
export function checkSchoolEmail(
  token: { email?: unknown; email_verified?: unknown } | undefined,
  suffixes: readonly string[],
): EmailDenyCause | null {
  if (suffixes.length === 0) return "NO_ALLOWED_SUFFIXES";
  const email = token?.email;
  if (typeof email !== "string" || email.length === 0) return "EMAIL_MISSING";
  if (token?.email_verified !== true) return "EMAIL_NOT_VERIFIED";
  if (!isAllowedSchoolEmail(email, suffixes)) return "EMAIL_DOMAIN_NOT_ALLOWED";
  return null;
}
