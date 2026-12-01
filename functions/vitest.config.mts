import { defineConfig } from "vitest/config";

// Storage 에뮬레이터는 프로젝트 ID와 관계없이 Rules 를 하나만 올려 둔다. Storage 를 쓰는 테스트 파일이
// 동시에 돌면 서로의 Rules 를 덮어써 가끔 실패하므로(BT-054 §3), 그 파일들만 한 묶음에서 차례로 실행한다.
// Storage 를 쓰는 에뮬레이터 테스트를 새로 만들면 이 목록에 더한다.
const storageSuites = ["emulator-tests/storage-rules.test.ts", "emulator-tests/school-email-rules.test.ts"];

// projects 를 쓰면 명령줄 --testTimeout/--hookTimeout 이 각 프로젝트에 전달되지 않는다(#167 리뷰 A).
// 에뮬레이터 테스트는 준비(beforeAll)가 10초를 넘을 수 있어 develop 의 test:emulator 와 같은 30초를 프로젝트에 직접 둔다.
const emulatorTimeouts = { testTimeout: 30_000, hookTimeout: 30_000 };

// Ignore old review checkouts and generated files, even when stored under .gradle: 아래 include 밖은 모으지 않는다.
export default defineConfig({
  test: {
    projects: [
      { extends: true, test: { name: "unit", include: ["test/**/*.test.ts"] } },
      { extends: true, test: { name: "emulator", include: ["emulator-tests/**/*.test.ts"], exclude: storageSuites, ...emulatorTimeouts } },
      { extends: true, test: { name: "storage-serial", include: storageSuites, fileParallelism: false, ...emulatorTimeouts } },
    ],
  },
});
