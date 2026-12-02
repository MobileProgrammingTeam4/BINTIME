import { describe, expect, it } from "vitest";
import { runAiTask } from "../src/ai/gateway";
import { PARTIAL_COURSES_WARNING, addWarningOnce, analyzeTimetableTask, keepValidCourses } from "../src/ai/tasks/analyzeTimetable";
import type { StoredImage } from "../src/ai/types";
import { ctx, expectReason, makeDeps, type Step } from "./helpers";

/** 작업 5: 수업 하나가 틀려도 응답 전체를 거부하지 않고 유효한 수업만 돌려준다. */

const me = "uid-me";
const path = (i: number) => `timetableImages/${me}/batch-1/${i}.jpg`;
const jpeg = () => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.alloc(13, 1)]);
const image = (): StoredImage => ({ contentType: "image/jpeg", size: 16, bytes: jpeg() });

const course = (overrides: Record<string, unknown> = {}) => ({
  name: "가나다 과목",
  dayOfWeek: 1,
  startMinute: 540,
  endMinute: 615,
  building: null,
  room: "A101",
  confidence: 0.9,
  sourceImageIndex: 0,
  ...overrides,
});
const ok = (courses: unknown[], warnings: string[] = []) => ({ text: JSON.stringify({ courses, warnings }) });

function liveDeps(count: number, steps: Step[]) {
  const deps = makeDeps({ mode: "live", steps });
  // 여러 장을 한 번에 보내는 기존 경로를 검사한다(장별 동시 호출은 analyzeTimetable-parallel.test.ts).
  deps.taskModel = (name) => (name === "ANALYZE_TIMETABLE_PARALLEL" ? "off" : undefined);
  deps.readImage = async () => image();
  return deps;
}
const paths = (count: number) => Array.from({ length: count }, (_, i) => path(i));

describe("analyzeTimetable 수업별 검사", () => {
  it("틀린 수업이 섞이면 유효한 수업만 돌려주고 경고를 한 번 넣는다(재시도 없음)", async () => {
    const good = course();
    const deps = liveDeps(1, [ok([
      good,
      course({ startMinute: 600, endMinute: 600 }),
      course({ sourceImageIndex: 3 }),
      course({ dayOfWeek: 9 }),
      course({ warnings: ["x"] }),
    ])]);
    const res = await runAiTask(analyzeTimetableTask, { imagePaths: paths(1) }, ctx(me), deps);
    expect(res.data.courses).toEqual([good]);
    expect(res.data.warnings).toEqual([PARTIAL_COURSES_WARNING]);
    expect(deps.client.calls).toHaveLength(1);
  });

  it("모델이 같은 경고를 이미 넣었으면 다시 넣지 않는다", async () => {
    const deps = liveDeps(1, [ok([course(), course({ confidence: 2 })], [PARTIAL_COURSES_WARNING])]);
    const res = await runAiTask(analyzeTimetableTask, { imagePaths: paths(1) }, ctx(me), deps);
    expect(res.data.warnings).toEqual([PARTIAL_COURSES_WARNING]);
  });

  it("모든 수업이 틀리면 지금처럼 재시도 뒤 AI_INVALID_OUTPUT", async () => {
    const bad = [course({ startMinute: 700, endMinute: 600 }), course({ name: "" })];
    const deps = liveDeps(1, [ok(bad), ok(bad)]);
    const error = await expectReason(runAiTask(analyzeTimetableTask, { imagePaths: paths(1) }, ctx(me), deps), "AI_INVALID_OUTPUT");
    expect(error.transient).toBe(true);
    expect(deps.client.calls).toHaveLength(2);
  });

  it("모두 틀린 첫 응답 뒤 재시도가 성공하면 그 결과", async () => {
    const deps = liveDeps(2, [ok([course({ sourceImageIndex: 4 })]), ok([course(), course({ sourceImageIndex: 1 })])]);
    const res = await runAiTask(analyzeTimetableTask, { imagePaths: paths(2) }, ctx(me), deps);
    expect(res.data.courses).toHaveLength(2);
    expect(res.data.warnings).toEqual([]);
  });

  it("원래 수업 0개인 응답은 지금처럼 통과한다", async () => {
    const deps = liveDeps(1, [ok([], ["시간표를 찾을 수 없습니다."])]);
    const res = await runAiTask(analyzeTimetableTask, { imagePaths: paths(1) }, ctx(me), deps);
    expect(res.data).toEqual({ courses: [], warnings: ["시간표를 찾을 수 없습니다."] });
  });

  it("수업 61개, JSON 아님, 최상위 구조 오류는 지금처럼 거부한다", async () => {
    const many = Array.from({ length: 61 }, () => course());
    const cases: Step[] = [
      ok(many),
      { text: "not json" },
      { text: JSON.stringify({ courses: {}, warnings: [] }) },
      { text: JSON.stringify({ courses: [course()], warnings: [], extra: 1 }) },
      { text: JSON.stringify({ courses: [course()] }) },
      { text: JSON.stringify([course()]) },
    ];
    for (const step of cases) {
      const deps = liveDeps(1, [step, step]);
      await expectReason(runAiTask(analyzeTimetableTask, { imagePaths: paths(1) }, ctx(me), deps), "AI_INVALID_OUTPUT");
      expect(deps.client.calls).toHaveLength(2);
    }
  });

  it("keepValidCourses: 바꿀 것이 없으면 같은 객체를 돌려준다", () => {
    const raw = { courses: [course()], warnings: [] };
    expect(keepValidCourses(raw, 1)).toBe(raw);
    expect(keepValidCourses(null, 1)).toBeNull();
  });

  it("addWarningOnce: 최대 20개를 넘기지 않는다", () => {
    const full = Array.from({ length: 20 }, (_, i) => `안내 ${i}`);
    const next = addWarningOnce(full, PARTIAL_COURSES_WARNING) as string[];
    expect(next).toHaveLength(20);
    expect(next[19]).toBe(PARTIAL_COURSES_WARNING);
    expect(addWarningOnce(undefined, "x")).toBeUndefined();
  });
});
