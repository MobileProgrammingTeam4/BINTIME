#!/usr/bin/env node
// #178 신고 처리 도구(담당자 전용, 수동 실행, CI 제외). docs/BT-051.md 「신고 처리」.
//
// 앱 관리자 화면 없이 Admin SDK 로 reports/{reportId} 의 상태를 SUBMITTED → RESOLVED/DISMISSED 로 바꾼다.
// 처리 로직은 lib/safety/reportResolution.js(서버 코드와 같은 것)를 그대로 쓴다.
//
// 사전 준비: cd functions && npm run build
// 인증: 운영은 Application Default Credentials(gcloud auth application-default login)로 프로젝트 권한이 있는 담당자만.
//       에뮬레이터는 FIRESTORE_EMULATOR_HOST 를 지정하면 그쪽으로만 간다.
// 출력: 신고 ID 앞 8자리·사유 코드·접수 시각·처리 결과만. 신고자·대상 UID, 직접 입력 내용은 출력하지 않는다.
//
// 사용법:
//   node scripts/resolve-report.mjs --project <id> --list
//   node scripts/resolve-report.mjs --project <id> --report <64자리 ID> --status RESOLVED|DISMISSED --code <처리 코드> [--confirm-production]

import { createRequire } from "node:module";
import { parseArgs } from "node:util";

const require = createRequire(import.meta.url);
const USAGE = `사용법:
  node scripts/resolve-report.mjs --project <id> --list
  node scripts/resolve-report.mjs --project <id> --report <ID> --status RESOLVED|DISMISSED --code <코드> [--confirm-production]
처리 코드: RESOLVED = WARNED | ACCOUNT_RESTRICTED | OTHER_ACTION, DISMISSED = NO_VIOLATION | INSUFFICIENT_EVIDENCE | DUPLICATE
에뮬레이터가 아닌 프로젝트(운영)에 쓰려면 --confirm-production 이 필요하다. 목록 보기(--list)는 읽기만 한다.`;

const { values } = parseArgs({
  options: {
    project: { type: "string" }, list: { type: "boolean" }, report: { type: "string" },
    status: { type: "string" }, code: { type: "string" }, "confirm-production": { type: "boolean" }, help: { type: "boolean" },
  },
});
if (values.help || !values.project || (!values.list && !values.report)) {
  console.log(USAGE);
  process.exit(values.help ? 0 : 2);
}

const emulator = process.env.FIRESTORE_EMULATOR_HOST;
if (emulator && !/^(127\.0\.0\.1|localhost):\d+$/.test(emulator)) {
  console.error("FIRESTORE_EMULATOR_HOST 는 로컬 주소만 허용한다.");
  process.exit(2);
}
if (!emulator && values.report && !values["confirm-production"]) {
  console.error(`에뮬레이터가 아닌 ${values.project} 에 쓰려면 --confirm-production 을 붙인다.`);
  process.exit(2);
}

const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { ReportResolutionService, ReportResolutionError } = require("../lib/safety/reportResolution.js");

const db = getFirestore(initializeApp({ projectId: values.project }));
const short = (id) => `${id.slice(0, 8)}…`;

try {
  if (values.list) {
    // 단일 필드 조건만 써서 복합 인덱스 없이 동작하게 하고, 접수 순 정렬은 여기서 한다.
    const page = await db.collection("reports").where("status", "==", "SUBMITTED").limit(200).get();
    const docs = [...page.docs].sort((x, y) => (x.get("createdAt")?.toMillis?.() ?? 0) - (y.get("createdAt")?.toMillis?.() ?? 0));
    console.log(`처리 전 신고 ${docs.length}건${docs.length === 200 ? "(최대 200건만 표시)" : ""} — ${emulator ? "에뮬레이터" : values.project}`);
    for (const doc of docs) {
      const reasons = Array.isArray(doc.get("reasons")) ? doc.get("reasons").join(",") : "";
      const at = doc.get("createdAt")?.toDate?.().toISOString() ?? "?";
      console.log(`${doc.id}  ${at}  ${reasons}${doc.get("matchId") ? "  (매칭 신고)" : "  (프로필 신고)"}`);
    }
  } else {
    const outcome = await new ReportResolutionService(db).resolve(values.report, values.status ?? "", values.code ?? "");
    console.log(`${short(values.report)} → ${values.status}/${values.code}: ${outcome}`);
  }
  process.exit(0);
} catch (error) {
  if (error instanceof ReportResolutionError) {
    console.error(`처리하지 않음: ${error.reason}`);
    process.exit(1);
  }
  // 인증 토큰 등이 섞여 나오지 않게 메시지 첫 줄만, 길이를 제한해 보여 준다.
  console.error(`실패: ${String(error?.message ?? error).split("\n")[0].slice(0, 200)}`);
  process.exit(1);
}
