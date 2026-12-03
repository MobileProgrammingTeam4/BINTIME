import { readFileSync } from "node:fs";
import { assertFails, assertSucceeds, initializeTestEnvironment, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { collection, deleteDoc, doc, getDoc, getDocs, setDoc, updateDoc } from "firebase/firestore";
import { afterAll, beforeAll, beforeEach, describe, it } from "vitest";

/**
 * BT-054 인증·프로필·개인정보 Rules 회귀. 계정마다 자기 데이터만 보고, 다른 계정의 개인정보·서버 전용 기록은
 * 읽거나 쓸 수 없는지 한 파일에서 확인한다. 로컬 Firestore 에뮬레이터에서만 실행한다.
 *   firebase emulators:exec --project demo-bintime --only firestore "npm --prefix functions run test:emulator -- emulator-tests/profile-privacy-rules.test.ts"
 * 데이터는 모두 합성 fixture 다. 운영 프로젝트·실제 계정을 쓰지 않는다.
 */
const projectId = "demo-bintime-privacy";
const ME = "fixture-me", OTHER = "fixture-other", THIRD = "fixture-third";
const MY_EMAIL = "me@kookmin.ac.kr", OTHER_EMAIL = "other@kookmin.ac.kr";
const ID = "a".repeat(64);
let env: RulesTestEnvironment;

const token = (email: string) => ({ email, email_verified: true });
const me = () => env.authenticatedContext(ME, token(MY_EMAIL)).firestore();
const other = () => env.authenticatedContext(OTHER, token(OTHER_EMAIL)).firestore();
const anonymous = () => env.unauthenticatedContext().firestore();
const profile = (uid: string, extra: Record<string, unknown> = {}) =>
  ({ uid, nickname: "픽스처", department: "컴퓨터공학과", bio: "합성 데이터", interestTags: ["스터디"], ...extra });

/** ME 의 개인 문서. 다른 계정은 하나도 읽을 수 없어야 한다(본인 읽기 가능 여부는 owner 로 표시). */
const PERSONAL: Array<{ path: string; data: Record<string, unknown>; owner: boolean }> = [
  { path: `users/${ME}`, data: { ...profile(ME), email: MY_EMAIL }, owner: true },
  { path: `users/${ME}/blockedUsers/${THIRD}`, data: { blockedUid: THIRD }, owner: true },
  { path: `timetables/${ME}`, data: { uid: ME, revision: 1 }, owner: true },
  { path: `timetables/${ME}/courses/c1`, data: { courseId: "c1", name: "자료구조", timeSlots: [] }, owner: true },
  { path: `availability/${ME}`, data: { uid: ME, sourceRevision: 1, slots: [] }, owner: true },
  { path: `matchSettings/${ME}`, data: { isMatching: true, minOverlapMinutes: 60, purposes: [], preferredTags: [] }, owner: true },
  { path: `notificationSettings/${ME}`, data: { message: true }, owner: true },
  { path: `notifications/${ME}/items/${ID}`, data: { type: "request", targetId: "r1", readAt: null }, owner: true },
  // 서버 전용: 본인도 읽지 못한다.
  { path: `accountDeletions/${ME}`, data: { uid: ME, status: "RUNNING" }, owner: false },
  { path: `aiUsage/${ME}_2026-11-30`, data: { uid: ME, total: 1 }, owner: false },
  { path: `matchScores/${ME}_${OTHER}`, data: { searcherUid: ME, candidateUid: OTHER, score: 70 }, owner: false },
  { path: `notificationDevices/${ID}`, data: { uid: ME, token: "fixture-token" }, owner: false },
  { path: `notificationPushJobs/${ID}`, data: { uid: ME, status: "PENDING" }, owner: false },
  { path: `reports/${ID}`, data: { reporterUid: ME, targetUid: OTHER, reasons: ["SPAM"] }, owner: false },
  { path: `reviews/${ID}_${ME}`, data: { matchId: ID, authorUid: ME, targetUid: OTHER }, owner: false },
  { path: `requestUserGuards/${ME}`, data: { uid: ME }, owner: false },
];

describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST)("BT-054 인증·프로필·개인정보 Rules 회귀", () => {
  beforeAll(async () => {
    if (!/^(127\.0\.0\.1|localhost):/.test(process.env.FIRESTORE_EMULATOR_HOST!)) throw new Error("local emulators required");
    env = await initializeTestEnvironment({
      projectId,
      firestore: { rules: readFileSync(new URL("../../firestore.rules", import.meta.url), "utf8") },
    });
  });
  beforeEach(async () => {
    await env.clearFirestore();
    await env.withSecurityRulesDisabled(async (admin) => {
      const db = admin.firestore();
      for (const item of PERSONAL) await setDoc(doc(db, item.path), item.data);
      await setDoc(doc(db, `publicProfiles/${ME}`), profile(ME));
      // 다른 두 사람(OTHER·THIRD) 사이의 요청·매칭·채팅 연결: ME 는 참여자가 아니다.
      await setDoc(doc(db, `matchRequests/${ID}`), { fromUid: OTHER, toUid: THIRD, status: "PENDING" });
      await setDoc(doc(db, `matches/${ID}`), { participantUids: [OTHER, THIRD], status: "ACTIVE" });
      await setDoc(doc(db, `chatRoomLinks/${ID}`), { participantUids: [OTHER, THIRD] });
    });
  });
  afterAll(async () => {
    await env?.cleanup();
  });

  describe("다른 계정 데이터 노출", () => {
    it("본인은 자기 개인 문서를 읽고, 서버 전용 기록은 본인도 읽지 못한다", async () => {
      for (const item of PERSONAL) {
        if (item.owner) await assertSucceeds(getDoc(doc(me(), item.path)));
        else await assertFails(getDoc(doc(me(), item.path)));
      }
    });

    it("다른 학교 계정과 비로그인은 ME 의 개인 문서를 하나도 읽지 못한다", async () => {
      for (const item of PERSONAL) {
        await assertFails(getDoc(doc(other(), item.path)));
        await assertFails(getDoc(doc(anonymous(), item.path)));
      }
    });

    it("다른 계정의 하위 목록(차단·수업·알림)을 목록 조회로도 읽지 못한다", async () => {
      for (const path of [`users/${ME}/blockedUsers`, `timetables/${ME}/courses`, `notifications/${ME}/items`]) {
        await assertSucceeds(getDocs(collection(me(), path)));
        await assertFails(getDocs(collection(other(), path)));
      }
    });

    it("참여하지 않은 요청·매칭·채팅 연결은 읽지 못한다", async () => {
      for (const path of [`matchRequests/${ID}`, `matches/${ID}`, `chatRoomLinks/${ID}`]) {
        await assertFails(getDoc(doc(me(), path)));
        await assertSucceeds(getDoc(doc(other(), path)));
      }
    });

    it("공개 프로필은 학교 계정이 읽지만 이메일 필드는 저장될 수 없다", async () => {
      await assertSucceeds(getDoc(doc(other(), `publicProfiles/${ME}`)));
      await assertFails(getDoc(doc(anonymous(), `publicProfiles/${ME}`)));
      await assertFails(setDoc(doc(me(), `publicProfiles/${ME}`), profile(ME, { email: MY_EMAIL })));
      await assertFails(updateDoc(doc(me(), `publicProfiles/${ME}`), { email: MY_EMAIL }));
    });
  });

  describe("전체 프로필 users/{uid} 쓰기", () => {
    it("본인은 토큰 이메일·자기 UID·자기 사진 경로로만 저장한다", async () => {
      await assertSucceeds(setDoc(doc(me(), `users/${ME}`),
        { ...profile(ME, { photoPath: `profileImages/${ME}/profile.jpg` }), email: MY_EMAIL }));
      await assertSucceeds(setDoc(doc(me(), `users/${ME}`), { ...profile(ME, { photoPath: null }), email: MY_EMAIL }));
    });

    it("다른 이메일·다른 UID·다른 사람 사진 경로로는 저장하지 못한다", async () => {
      await assertFails(setDoc(doc(me(), `users/${ME}`), { ...profile(ME), email: OTHER_EMAIL }));
      await assertFails(setDoc(doc(me(), `users/${ME}`), { ...profile(ME) }));
      await assertFails(setDoc(doc(me(), `users/${ME}`), { ...profile(OTHER), email: MY_EMAIL }));
      await assertFails(setDoc(doc(me(), `users/${ME}`),
        { ...profile(ME, { photoPath: `profileImages/${OTHER}/profile.jpg` }), email: MY_EMAIL }));
    });

    it("다른 계정은 ME 의 전체·공개 프로필을 만들거나 고치지 못한다", async () => {
      await assertFails(setDoc(doc(other(), `users/${ME}`), { ...profile(ME), email: OTHER_EMAIL }));
      await assertFails(updateDoc(doc(other(), `users/${ME}`), { nickname: "바꿈" }));
      await assertFails(setDoc(doc(other(), `publicProfiles/${ME}`), profile(ME)));
      await assertFails(updateDoc(doc(other(), `publicProfiles/${ME}`), { nickname: "바꿈" }));
    });

    it("앱에서는 본인도 프로필을 지우지 못한다(탈퇴는 서버 deleteAccount 만)", async () => {
      await assertFails(deleteDoc(doc(me(), `users/${ME}`)));
      await assertFails(deleteDoc(doc(me(), `publicProfiles/${ME}`)));
      await assertFails(deleteDoc(doc(other(), `users/${ME}`)));
    });

    it("닉네임·학과·소개 길이 제한을 Rules 도 지킨다", async () => {
      const save = (extra: Record<string, unknown>) =>
        setDoc(doc(me(), `users/${ME}`), { ...profile(ME, extra), email: MY_EMAIL });
      await assertSucceeds(save({ nickname: "가".repeat(10), bio: "나".repeat(150) }));
      await assertFails(save({ nickname: "" }));
      await assertFails(save({ nickname: "가".repeat(11) }));
      await assertFails(save({ department: "" }));
      await assertFails(save({ bio: "나".repeat(151) }));
    });
  });

  describe("서버 전용 기록 쓰기", () => {
    it("본인도 서버 전용 기록을 만들거나 고치지 못한다", async () => {
      for (const item of PERSONAL.filter(p => !p.owner)) {
        await assertFails(setDoc(doc(me(), item.path), item.data));
      }
      // 차단 목록·알림 설정도 서버 Callable 로만 바뀐다.
      await assertFails(setDoc(doc(me(), `users/${ME}/blockedUsers/${OTHER}`), { blockedUid: OTHER }));
      await assertFails(deleteDoc(doc(me(), `users/${ME}/blockedUsers/${THIRD}`)));
      await assertFails(setDoc(doc(me(), `notificationSettings/${ME}`), { message: false }));
    });
  });
});
