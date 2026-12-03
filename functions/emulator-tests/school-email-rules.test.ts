import { readFileSync } from "node:fs";
import { assertFails, assertSucceeds, initializeTestEnvironment, type RulesTestEnvironment } from "@firebase/rules-unit-testing";
import { doc, getDoc, setDoc } from "firebase/firestore";
import { afterAll, beforeAll, beforeEach, describe, it } from "vitest";

/**
 * #135 1번: 공개 프로필·프로필 사진은 인증된 학교 이메일 계정만 읽는다.
 * 국민대 한정(2026-12-02 SM 결정): @kookmin.ac.kr 만 학교 계정이다. 하위 도메인·다른 학교는 거부.
 * firebase emulators:exec --project demo-bintime --only firestore,storage "npm --prefix functions run test:emulator -- emulator-tests/school-email-rules.test.ts"
 * 데이터는 모두 합성 fixture 다. 운영 프로젝트·실제 계정을 쓰지 않는다.
 */
const projectId = "demo-bintime-school-email";
const PROFILE = "publicProfiles/fixture-student";
const PHOTO = "profileImages/fixture-student/profile.jpg";
const JPEG = { contentType: "image/jpeg" };

type Token = { email?: string; email_verified?: boolean; bintimeReviewer?: unknown };
const accounts: Record<string, Token> = {
  school: { email: "reader@kookmin.ac.kr", email_verified: true },
  schoolUpper: { email: "Reader@Kookmin.AC.KR", email_verified: true },
  schoolUnverified: { email: "reader@kookmin.ac.kr", email_verified: false },
  subdomain: { email: "reader@cs.kookmin.ac.kr", email_verified: true },
  otherSchool: { email: "reader@school.ac.kr", email_verified: true },
  otherSchoolEdu: { email: "reader@uni.edu", email_verified: true },
  external: { email: "outside@example.net", email_verified: false },
  externalVerified: { email: "outside@example.net", email_verified: true },
  lookalike: { email: "x@kookmin.ac.kr.example.com", email_verified: true },
  lookalikePrefix: { email: "x@evilkookmin.ac.kr", email_verified: true },
  noEmail: {},
  // #185 심사용 계정 예외(커스텀 클레임 bintimeReviewer). 주소는 가짜 example 주소만 쓴다.
  reviewer: { email: "reviewer@example.com", email_verified: true, bintimeReviewer: "reviewer@example.com" },
  reviewerUpper: { email: "Reviewer@Example.COM", email_verified: true, bintimeReviewer: "reviewer@example.com" },
  reviewerUnverified: { email: "reviewer@example.com", email_verified: false, bintimeReviewer: "reviewer@example.com" },
  reviewerOtherEmail: { email: "someone@example.com", email_verified: true, bintimeReviewer: "reviewer@example.com" },
  reviewerAlias: { email: "reviewer+1@example.com", email_verified: true, bintimeReviewer: "reviewer@example.com" },
  reviewerClaimNotString: { email: "reviewer@example.com", email_verified: true, bintimeReviewer: true },
};

let env: RulesTestEnvironment;
const ctx = (name: keyof typeof accounts) => env.authenticatedContext(`fixture-${name}`, accounts[name]);

describe.skipIf(!process.env.FIRESTORE_EMULATOR_HOST || !process.env.FIREBASE_STORAGE_EMULATOR_HOST)(
  "#135 학교 인증 읽기 권한", () => {
    beforeAll(async () => {
      const local = /^(127\.0\.0\.1|localhost):/;
      if (!local.test(process.env.FIRESTORE_EMULATOR_HOST!) || !local.test(process.env.FIREBASE_STORAGE_EMULATOR_HOST!)) {
        throw new Error("local emulators required");
      }
      const [host, port] = process.env.FIREBASE_STORAGE_EMULATOR_HOST!.split(":");
      env = await initializeTestEnvironment({
        projectId,
        firestore: { rules: readFileSync(new URL("../../firestore.rules", import.meta.url), "utf8") },
        storage: { host, port: Number(port), rules: readFileSync(new URL("../../storage.rules", import.meta.url), "utf8") },
      });
    });
    beforeEach(async () => {
      await env.clearFirestore();
      await env.clearStorage();
      await env.withSecurityRulesDisabled(async (admin) => {
        await setDoc(doc(admin.firestore(), PROFILE), { uid: "fixture-student", nickname: "fixture", department: "cs" });
        await admin.storage().ref(PHOTO).put(new Uint8Array([0xff, 0xd8, 0xff, 0xd9]), JPEG);
      });
    });
    afterAll(async () => {
      await env?.cleanup();
    });

    const readProfile = (c: ReturnType<typeof ctx>) => getDoc(doc(c.firestore(), PROFILE));
    const readPhoto = (c: ReturnType<typeof ctx>) => c.storage().ref(PHOTO).getMetadata();

    it("인증된 국민대 계정(@kookmin.ac.kr, 대소문자 무관)은 공개 프로필과 사진을 읽는다", async () => {
      for (const name of ["school", "schoolUpper"] as const) {
        await assertSucceeds(readProfile(ctx(name)));
        await assertSucceeds(readPhoto(ctx(name)));
      }
    });

    it("익명·이메일 없음·미인증·하위 도메인·다른 학교·외부·유사 도메인은 거부된다", async () => {
      await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(), PROFILE)));
      await assertFails(env.unauthenticatedContext().storage().ref(PHOTO).getMetadata());
      for (const name of ["noEmail", "schoolUnverified", "subdomain", "otherSchool", "otherSchoolEdu", "external",
        "externalVerified", "lookalike", "lookalikePrefix"] as const) {
        await assertFails(readProfile(ctx(name)));
        await assertFails(readPhoto(ctx(name)));
      }
    });

    it("#185 클레임이 지금 이메일과 같은 인증된 심사 계정만 읽는다", async () => {
      for (const name of ["reviewer", "reviewerUpper"] as const) {
        await assertSucceeds(readProfile(ctx(name)));
        await assertSucceeds(readPhoto(ctx(name)));
      }
      // 미인증, 클레임과 다른 이메일(계정 이메일이 바뀐 경우), 별칭, 문자열이 아닌 클레임, 클레임 없는 같은 도메인은 거부
      for (const name of ["reviewerUnverified", "reviewerOtherEmail", "reviewerAlias", "reviewerClaimNotString",
        "externalVerified"] as const) {
        await assertFails(readProfile(ctx(name)));
        await assertFails(readPhoto(ctx(name)));
      }
    });

    it("쓰기 권한은 바뀌지 않는다: 본인 쓰기 허용, 타인 쓰기 거부", async () => {
      const own = env.authenticatedContext("fixture-student", accounts.school);
      await assertSucceeds(setDoc(doc(own.firestore(), PROFILE), { uid: "fixture-student", nickname: "new", department: "cs" }));
      await assertSucceeds(own.storage().ref(PHOTO).put(new Uint8Array(16), JPEG));
      await assertFails(setDoc(doc(ctx("school").firestore(), PROFILE), { uid: "fixture-student", nickname: "x", department: "cs" }));
      await assertFails(ctx("school").storage().ref(PHOTO).put(new Uint8Array(16), JPEG));
    });
  });
