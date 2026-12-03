#!/usr/bin/env node
// #185 원스토어 심사용 계정 클레임 도구(E, 담당자 전용, 수동 실행, CI 제외). docs/KMU-ONLY.md 7장, 이슈 #185 4장.
//
// 심사용 계정 하나에만 커스텀 클레임 bintimeReviewer(= 그 계정 이메일 소문자)를 붙이거나 뗀다.
// Firestore·Storage Rules 의 isReviewer()(#192)가 이 클레임을 지금 토큰 이메일과 비교한다.
// 처리 로직은 lib/ai/reviewerClaim.js(서버 코드와 같은 주소 판정 emailPolicy)를 그대로 쓴다.
//
// 사전 준비: cd functions && npm run build
// 인증: 운영은 Application Default Credentials(gcloud auth application-default login 등)로 프로젝트 권한이 있는 담당자만.
//       에뮬레이터는 FIREBASE_AUTH_EMULATOR_HOST(로컬 주소만)를 지정하면 그쪽으로만 간다.
// 주소: 실제 심사 주소는 실행할 때 --email 과 셸 환경 변수 ALLOWED_TEST_EMAILS 로만 넣는다. 파일·커밋·이슈에 적지 않는다.
//       --grant 는 ALLOWED_TEST_EMAILS(배포한 Callable 에 넣은 것과 같은 값)에 정확히 있는 주소에만 붙이고, 값이 비면 거부한다.
//       --revoke 는 목록 없이 동작한다(클레임을 떼고 refresh token 을 취소한다).
// 출력: 결과 코드와 대상(에뮬레이터/프로젝트 ID)만. UID·주소는 출력하지 않는다.
//
// 사용법 (functions 폴더에서):
//   ALLOWED_TEST_EMAILS=<심사 주소> node scripts/reviewer-claim.mjs --project <id> --email <심사 주소> --grant [--confirm-production]
//   node scripts/reviewer-claim.mjs --project <id> --email <심사 주소> --revoke [--confirm-production]
//   (PowerShell: $env:ALLOWED_TEST_EMAILS='<심사 주소>'; node scripts/reviewer-claim.mjs ... ; Remove-Item Env:ALLOWED_TEST_EMAILS)
//   셸 기록에 주소가 남으므로 실행 뒤 그 줄을 지우거나 새 셸을 닫는다.
//
// 언제 쓰나 (#185 4장 켜는 순서 중):
//   Callable 에 ALLOWED_TEST_EMAILS 를 넣어 배포하고 .env 를 되돌린 뒤, 심사용 APK 로 그 주소로 한 번 로그인해
//   Auth 계정이 생긴 다음에 --grant 한다(계정이 없으면 USER_NOT_FOUND, 이메일 인증 전이면 NOT_VERIFIED).
//
// 붙인 뒤 확인 (심사 계정으로, 실제 심사 전에 팀이 한 번):
//   1. 앱에서 로그아웃 뒤 다시 로그인한다(새 토큰에 클레임이 들어간다. 그대로 두면 최대 1시간 뒤 반영).
//   2. 서버 판정: AI 호출(채팅 답장 추천 또는 AI 자기소개)이 PERMISSION_DENIED 없이 되는지. 안 되면 Callable 쪽 ALLOWED_TEST_EMAILS 배포 확인.
//   3. Rules 판정: 매칭 검색 결과나 채팅 상대의 프로필(닉네임·사진)이 보이는지. 안 되면 클레임·재로그인 확인.
//   4. 국민대 계정이 그대로 되는지 한 번 확인한다.
// 끈 뒤 확인: --revoke → ALLOWED_TEST_EMAILS 비우고 Callable 재배포 → 1시간 뒤(또는 재로그인 시) 같은 계정의 AI 호출·상대 프로필 읽기가 거부되는지.

import { createRequire } from "node:module";
import { parseArgs } from "node:util";

const require = createRequire(import.meta.url);
const USAGE = `사용법:
  ALLOWED_TEST_EMAILS=<주소> node scripts/reviewer-claim.mjs --project <id> --email <주소> --grant [--confirm-production]
  node scripts/reviewer-claim.mjs --project <id> --email <주소> --revoke [--confirm-production]
에뮬레이터(FIREBASE_AUTH_EMULATOR_HOST)가 아닌 프로젝트(운영)에 쓰려면 --confirm-production 이 필요하다.`;

let values;
try {
  ({ values } = parseArgs({
    options: {
      project: { type: "string" }, email: { type: "string" }, grant: { type: "boolean" }, revoke: { type: "boolean" },
      "confirm-production": { type: "boolean" }, help: { type: "boolean" },
    },
  }));
} catch {
  console.log(USAGE);
  process.exit(2);
}
if (values.help || !values.project || !values.email || values.grant === values.revoke) {
  console.log(USAGE);
  process.exit(values.help ? 0 : 2);
}

const emulator = process.env.FIREBASE_AUTH_EMULATOR_HOST;
if (emulator && !/^(127\.0\.0\.1|localhost):\d+$/.test(emulator)) {
  console.error("FIREBASE_AUTH_EMULATOR_HOST 는 로컬 주소만 허용한다.");
  process.exit(2);
}
if (!emulator && !values["confirm-production"]) {
  console.error(`에뮬레이터가 아닌 ${values.project} 에 쓰려면 --confirm-production 을 붙인다.`);
  process.exit(2);
}

const { initializeApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { ReviewerClaimService, ReviewerClaimError } = require("../lib/ai/reviewerClaim.js");

const target = emulator ? "에뮬레이터" : values.project;
const service = new ReviewerClaimService(getAuth(initializeApp({ projectId: values.project })));

try {
  const outcome = values.grant
    ? await service.grant(values.email, process.env.ALLOWED_TEST_EMAILS)
    : await service.revoke(values.email);
  console.log(`${values.grant ? "grant" : "revoke"} (${target}): ${outcome}`);
  process.exit(0);
} catch (error) {
  if (error instanceof ReviewerClaimError) {
    console.error(`처리하지 않음 (${target}): ${error.reason}`);
    process.exit(1);
  }
  // 인증 토큰·주소·UID 가 섞여 나오지 않게 첫 줄만, 이메일 모양과 긴 식별자는 가리고, 길이를 제한한다.
  const line = String(error?.message ?? error).split("\n")[0]
    .replace(/[^\s@"'<>()]+@[^\s@"'<>()]+/g, "<email>")
    .replace(/[A-Za-z0-9_-]{20,}/g, "<id>")
    .slice(0, 200);
  console.error(`실패 (${target}): ${line}`);
  process.exit(1);
}
