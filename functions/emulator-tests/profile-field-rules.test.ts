import { readFileSync } from "node:fs";
import { assertFails, assertSucceeds, initializeTestEnvironment, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { doc, serverTimestamp, setDoc, updateDoc, writeBatch } from "firebase/firestore";
import { afterAll, beforeAll, beforeEach, describe, it } from "vitest";

/**
 * #166 리뷰 후속(B): users·publicProfiles 는 앱이 쓰는 필드만 허용하고 크기 상한을 둔다.
 * 공개 프로필은 학교 계정 모두가 읽으므로 본인이 임의 필드·큰 값을 넣지 못하게 한다.
 *   firebase emulators:exec --project demo-bintime --only firestore "npm --prefix functions run test:emulator -- emulator-tests/profile-field-rules.test.ts"
 * 데이터는 모두 합성 fixture 다.
 */
const projectId = "demo-bintime-profile-fields";
const ME = "fixture-me", EMAIL = "me@kookmin.ac.kr";
let env: RulesTestEnvironment;
const me = () => env.authenticatedContext(ME, { email: EMAIL, email_verified: true }).firestore();

/** 앱 ProfileDocuments.toPublicDocument 와 같은 모양. */
const publicDoc = (extra: Record<string, unknown> = {}) => ({
  uid: ME, nickname: "픽스처", department: "소프트웨어융합대학 소프트웨어학부", grade: "3학년", gender: "여성",
  bio: "합성 데이터", interestTags: ["스터디", "카페"], photoPath: null, ...extra,
});
const userDoc = (extra: Record<string, unknown> = {}) =>
  ({ ...publicDoc(), email: EMAIL, profileCompleted: true, ...extra });

describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST)("#166 후속 프로필 필드 제한", () => {
  beforeAll(async () => {
    if (!/^(127\.0\.0\.1|localhost):/.test(process.env.FIRESTORE_EMULATOR_HOST!)) throw new Error("local emulators required");
    env = await initializeTestEnvironment({
      projectId,
      firestore: { rules: readFileSync(new URL("../../firestore.rules", import.meta.url), "utf8") },
    });
  });
  beforeEach(async () => { await env.clearFirestore(); });
  afterAll(async () => { await env?.cleanup(); });

  it("앱이 저장하는 모양(서버 시각·사진 경로 포함)은 그대로 통과한다", async () => {
    const db = me(); // 배치와 문서 참조는 같은 인스턴스여야 한다
    const batch = writeBatch(db);
    batch.set(doc(db, `users/${ME}`), userDoc({ updatedAt: serverTimestamp(), photoPath: `profileImages/${ME}/profile.jpg` }), { merge: true });
    batch.set(doc(db, `publicProfiles/${ME}`), publicDoc({ updatedAt: serverTimestamp() }), { merge: true });
    await assertSucceeds(batch.commit());
    // 필터의 관심 태그만 저장(#164): 병합 결과가 같은 검사를 통과한다. 0개도 허용.
    for (const tags of [["밥"], []]) {
      const tagOnly = writeBatch(db);
      tagOnly.update(doc(db, `users/${ME}`), { interestTags: tags, updatedAt: serverTimestamp() });
      tagOnly.update(doc(db, `publicProfiles/${ME}`), { interestTags: tags, updatedAt: serverTimestamp() });
      await assertSucceeds(tagOnly.commit());
    }
  });

  it("예전 문서처럼 선택 필드(학년·성별·소개·태그·완료 표시)가 없어도 저장된다", async () => {
    await assertSucceeds(setDoc(doc(me(), `publicProfiles/${ME}`), { uid: ME, nickname: "예전", department: "컴퓨터공학과" }));
    await assertSucceeds(setDoc(doc(me(), `users/${ME}`), { uid: ME, nickname: "예전", department: "컴퓨터공학과", email: EMAIL }));
    await assertSucceeds(updateDoc(doc(me(), `users/${ME}`), { grade: null, gender: null }));
  });

  it("앱이 쓰지 않는 필드는 공개·전체 프로필 모두 거부한다", async () => {
    await assertFails(setDoc(doc(me(), `publicProfiles/${ME}`), publicDoc({ phone: "010-0000-0000" })));
    await assertFails(setDoc(doc(me(), `users/${ME}`), userDoc({ blob: "x" })));
    await assertSucceeds(setDoc(doc(me(), `publicProfiles/${ME}`), publicDoc()));
    await assertFails(updateDoc(doc(me(), `publicProfiles/${ME}`), { extra: true }));
  });

  it("학과·학년·성별 길이와 관심 태그 개수에 상한이 있다", async () => {
    const save = (extra: Record<string, unknown>) => setDoc(doc(me(), `publicProfiles/${ME}`), publicDoc(extra));
    await assertSucceeds(save({ department: "가".repeat(50), grade: "가".repeat(10), gender: "가".repeat(10),
      interestTags: Array.from({ length: 20 }, (_, i) => `태그${i}`) }));
    await assertFails(save({ department: "가".repeat(51) }));
    await assertFails(save({ grade: "가".repeat(11) }));
    await assertFails(save({ gender: "가".repeat(11) }));
    await assertFails(save({ interestTags: Array.from({ length: 21 }, (_, i) => `태그${i}`) }));
    await assertFails(save({ grade: 3 }));
  });

  it("관심 태그 한 칸은 1~20자 문자열만 허용한다(생성·수정 모두, #169 리뷰 D)", async () => {
    const save = (tags: unknown[]) => setDoc(doc(me(), `publicProfiles/${ME}`), publicDoc({ interestTags: tags }));
    await assertSucceeds(save(["가".repeat(20), "카페"]));
    await assertFails(save([{ arbitrary: "nested-value" }]));
    await assertFails(save(["가".repeat(100_000)]));
    await assertFails(save(["가".repeat(21)]));
    await assertFails(save([""]));
    await assertFails(save([3]));
    // 20번째 칸까지 검사한다.
    await assertFails(save([...Array.from({ length: 19 }, (_, i) => `태그${i}`), "가".repeat(21)]));
    // 수정에서도 같다(전체·공개 프로필).
    await assertSucceeds(setDoc(doc(me(), `users/${ME}`), userDoc()));
    await assertFails(updateDoc(doc(me(), `users/${ME}`), { interestTags: [{ arbitrary: "nested-value" }] }));
    await assertFails(updateDoc(doc(me(), `publicProfiles/${ME}`), { interestTags: ["가".repeat(100_000)] }));
  });

  it("완료 표시는 true/false, 수정 시각은 시각 값만 허용한다", async () => {
    await assertFails(setDoc(doc(me(), `users/${ME}`), userDoc({ profileCompleted: "yes" })));
    await assertFails(setDoc(doc(me(), `users/${ME}`), userDoc({ updatedAt: "2026-12-01" })));
  });

  it("기존 규칙(이메일·UID·공개 프로필 이메일 금지)은 그대로다", async () => {
    await assertFails(setDoc(doc(me(), `users/${ME}`), userDoc({ email: "other@kookmin.ac.kr" })));
    await assertFails(setDoc(doc(me(), `publicProfiles/${ME}`), publicDoc({ email: EMAIL })));
    await assertFails(setDoc(doc(me(), `publicProfiles/${ME}`), publicDoc({ uid: "someone-else" })));
  });
});
