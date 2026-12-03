import type { UserRecord } from "firebase-admin/auth";
import { isAllowedTestEmail, parseAllowedTestEmails } from "./emailPolicy";

/**
 * #185 원스토어 심사용 계정 예외의 Rules 쪽 스위치(E). docs/KMU-ONLY.md 7장, 이슈 #185 4장.
 *
 * - Rules `isReviewer()`(B, #192)는 커스텀 클레임 `bintimeReviewer`가 지금 토큰 이메일(소문자)과 같을 때만 통과한다.
 *   이 모듈이 그 클레임을 붙이고 뗀다. 서버 판정(emailPolicy.ts ALLOWED_TEST_EMAILS, #187)과 같은 주소에만 붙이도록
 *   붙일 때는 ALLOWED_TEST_EMAILS 목록에 정확히 있는 주소만 받는다(목록이 비면 거부).
 * - 뗄 때는 목록과 관계없이 동작한다(끄는 순서에서 목록을 먼저 비워도 뗄 수 있게). 떼면서 refresh token 도 취소한다.
 *   이미 발급된 ID 토큰은 Rules 에서 최대 1시간 유효하다.
 * - 배포되는 Function 으로 내보내지 않는다(index.ts 미연결). 담당자 도구 functions/scripts/reviewer-claim.mjs 가 쓴다.
 * - 결과에는 UID·주소를 담지 않는다(스크립트 출력에 남기지 않기 위해).
 */
export const REVIEWER_CLAIM = "bintimeReviewer";

export type GrantOutcome = "GRANTED" | "ALREADY_GRANTED";
export type RevokeOutcome = "REVOKED" | "NOT_PRESENT";

export class ReviewerClaimError extends Error {
  constructor(readonly reason: "INVALID_EMAIL" | "NO_ALLOWED_TEST_EMAILS" | "NOT_ALLOWED" | "USER_NOT_FOUND" | "NOT_VERIFIED" | "EMAIL_MISMATCH") {
    super(reason);
  }
}

/** Admin Auth 중 이 모듈이 쓰는 부분. 테스트는 에뮬레이터의 실제 Auth 를 넘긴다. */
export interface ReviewerClaimAuth {
  getUserByEmail(email: string): Promise<UserRecord>;
  setCustomUserClaims(uid: string, claims: object | null): Promise<void>;
  revokeRefreshTokens(uid: string): Promise<void>;
}

/** 서버 판정과 같은 기준(소문자·앞뒤 공백 제거·형식 검사)으로 주소 하나를 맞춘다. 형식이 틀리면 null. */
export function normalizeReviewerEmail(raw: string): string | null {
  const parsed = parseAllowedTestEmails(raw.includes(",") ? "" : raw);
  return parsed.length === 1 ? parsed[0] : null;
}

export class ReviewerClaimService {
  constructor(private readonly auth: ReviewerClaimAuth) {}

  /** allowedRaw 는 ALLOWED_TEST_EMAILS 값 그대로(쉼표 목록). 그 안에 정확히 있는 주소에만 붙인다. */
  async grant(rawEmail: string, allowedRaw: string | undefined): Promise<GrantOutcome> {
    const email = normalizeReviewerEmail(rawEmail);
    if (email === null) throw new ReviewerClaimError("INVALID_EMAIL");
    const allowed = parseAllowedTestEmails(allowedRaw);
    if (allowed.length === 0) throw new ReviewerClaimError("NO_ALLOWED_TEST_EMAILS");
    if (!isAllowedTestEmail(email, allowed)) throw new ReviewerClaimError("NOT_ALLOWED");

    const user = await this.findUser(email);
    // getUserByEmail 은 대소문자를 무시하지만, Rules 는 토큰 이메일 소문자와 비교하므로 여기서도 같은 값인지 확인한다.
    if (normalizeReviewerEmail(user.email ?? "") !== email) throw new ReviewerClaimError("EMAIL_MISMATCH");
    // Rules·서버 모두 email_verified 를 요구한다. 인증 전 계정에는 붙이지 않는다(이메일 링크 로그인 뒤 붙인다).
    if (user.emailVerified !== true) throw new ReviewerClaimError("NOT_VERIFIED");

    const claims = { ...(user.customClaims ?? {}) };
    if (claims[REVIEWER_CLAIM] === email) return "ALREADY_GRANTED";
    claims[REVIEWER_CLAIM] = email; // 다른 클레임은 그대로 둔다
    await this.auth.setCustomUserClaims(user.uid, claims);
    return "GRANTED";
  }

  /** 클레임을 떼고 refresh token 을 취소한다. 클레임이 없어도 토큰은 취소한다(확실히 끄기 위해). */
  async revoke(rawEmail: string): Promise<RevokeOutcome> {
    const email = normalizeReviewerEmail(rawEmail);
    if (email === null) throw new ReviewerClaimError("INVALID_EMAIL");
    const user = await this.findUser(email);

    const claims = { ...(user.customClaims ?? {}) };
    const present = REVIEWER_CLAIM in claims;
    if (present) {
      delete claims[REVIEWER_CLAIM];
      await this.auth.setCustomUserClaims(user.uid, Object.keys(claims).length > 0 ? claims : null);
    }
    await this.auth.revokeRefreshTokens(user.uid);
    return present ? "REVOKED" : "NOT_PRESENT";
  }

  private async findUser(email: string): Promise<UserRecord> {
    try {
      return await this.auth.getUserByEmail(email);
    } catch (error) {
      if ((error as { code?: unknown })?.code === "auth/user-not-found") throw new ReviewerClaimError("USER_NOT_FOUND");
      throw error;
    }
  }
}
