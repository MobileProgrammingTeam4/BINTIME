import { describe, expect, it } from "vitest";
import { AiError } from "../src/ai/errors";
import { runAiTask } from "../src/ai/gateway";
import { PARTIAL_COURSES_WARNING, analyzeTimetableTask } from "../src/ai/tasks/analyzeTimetable";
import { ctx, expectReason, makeDeps, type Step } from "./helpers";

/**
 * BT-057 시간표 인식 사례(A 여러 장, C 잘린 이미지, D AI 응답 오류). 가짜 모델 응답만 쓰고 Gemini 를 부르지 않는다.
 * 이미지 내용은 의미 없는 바이트라 실제 인식 정확도는 확인하지 않는다.
 */

const me = "uid-me";
const paths = (count: number) => Array.from({ length: count }, (_, i) => `timetableImages/${me}/batch-1/${i}.jpg`);

const course = (overrides: Record<string, unknown> = {}) => ({
  name: "과목 A",
  dayOfWeek: 1,
  startMinute: 540,
  endMinute: 615,
  building: null,
  room: null,
  confidence: 0.9,
  sourceImageIndex: 0,
  ...overrides,
});
const without = (key: string) => {
  const copy: Record<string, unknown> = course();
  delete copy[key];
  return copy;
};
const reply = (courses: unknown[], warnings: string[] = []): Step => ({ text: JSON.stringify({ courses, warnings }) });

function liveDeps(steps: Step[]) {
  const deps = makeDeps({ mode: "live", steps });
  // 여러 장을 한 번에 보내는 기존 경로를 검사한다(장별 동시 호출은 analyzeTimetable-parallel.test.ts).
  deps.taskModel = (name) => (name === "ANALYZE_TIMETABLE_PARALLEL" ? "off" : undefined);
  const bytes = Buffer.from([0xff, 0xd8, 0xff, 0x00]);
  deps.readImage = async () => ({ contentType: "image/jpeg", size: bytes.length, bytes });
  return deps;
}

const run = (count: number, deps: ReturnType<typeof liveDeps>) =>
  runAiTask(analyzeTimetableTask, { imagePaths: paths(count) }, ctx(me), deps);

const used = (deps: ReturnType<typeof liveDeps>) => [...deps.usageStore.counts.values()];

describe("BT-057 A: 여러 장", () => {
  it.each([1, 2, 3, 4, 5])("%i장은 한 번 호출하고 1회만 차감하며 장마다 다른 요일을 그대로 돌려준다", async (count) => {
    const courses = Array.from({ length: count }, (_, i) =>
      course({ name: `과목 ${"ABCDE"[i]}`, dayOfWeek: i + 1, sourceImageIndex: i }));
    const deps = liveDeps([reply(courses)]);
    const res = await run(count, deps);
    expect(res.data.courses).toEqual(courses);
    expect(deps.client.calls).toHaveLength(1);
    expect(used(deps)).toEqual([1]);
  });
});

describe("BT-057 C: 잘린 이미지를 가정한 응답", () => {
  it("일부 요일·시간만 있어도 빠진 수업을 만들지 않고 낮은 신뢰도와 안내를 그대로 돌려준다", async () => {
    const data = {
      courses: [course(), course({ name: "과목 B", dayOfWeek: 2, startMinute: 1020, endMinute: 1050, confidence: 0.5 })],
      warnings: ["일부가 잘려 보입니다."],
    };
    const res = await run(1, liveDeps([reply(data.courses, data.warnings)]));
    expect(res.data).toEqual(data);
  });
});

describe("BT-057 D: AI 응답 오류", () => {
  const full = JSON.stringify({ courses: [course(), course({ dayOfWeek: 2 })], warnings: [] });
  const notJson: Array<[string, string | undefined]> = [
    ["중간에 잘린 JSON", full.slice(0, full.length - 30)],
    ["JSON 뒤에 설명이 붙음", `${full}\n설명`],
    ["빈 문자열", ""],
    ["본문 없음", undefined],
  ];
  it.each(notJson)("D1 %s: 한 번 더 시도한 뒤 AI_INVALID_OUTPUT(재시도 가능), 차감은 1회", async (_label, text) => {
    const deps = liveDeps([{ text }, { text }]);
    const error = await expectReason(run(1, deps), "AI_INVALID_OUTPUT");
    expect(error.retryable).toBe(true);
    expect(deps.client.calls).toHaveLength(2);
    expect(used(deps)).toEqual([1]);
  });

  const invalid: Array<[string, unknown]> = [
    ["D2 최상위가 배열", [course()]],
    ["D2 courses 없음", { warnings: [] }],
    ["D2 warnings 없음", { courses: [course()] }],
    ["D2 시각이 문자열", { courses: [course({ startMinute: "09:00" })], warnings: [] }],
    ["D4 요일 없음", { courses: [without("dayOfWeek")], warnings: [] }],
    ["D4 요일 null", { courses: [course({ dayOfWeek: null })], warnings: [] }],
    ["D4 시작 없음", { courses: [without("startMinute")], warnings: [] }],
    ["D4 종료 없음", { courses: [without("endMinute")], warnings: [] }],
    ["D5 종료가 시작보다 빠름", { courses: [course({ startMinute: 615, endMinute: 540 })], warnings: [] }],
    ["D5 24:00 을 넘음", { courses: [course({ endMinute: 1441 })], warnings: [] }],
  ];
  it.each(invalid)("%s: 한 번 더 시도한 뒤 AI_INVALID_OUTPUT", async (_label, body) => {
    const text = JSON.stringify(body);
    const deps = liveDeps([{ text }, { text }]);
    await expectReason(run(1, deps), "AI_INVALID_OUTPUT");
    expect(deps.client.calls).toHaveLength(2);
    expect(used(deps)).toEqual([1]);
  });

  it("D4 정상 수업 사이에 하나만 틀리면 그 수업만 빼고 경고와 함께 돌려준다(작업 5)", async () => {
    const mixed = reply([course(), without("dayOfWeek"), course({ dayOfWeek: 3 })]);
    const deps = liveDeps([mixed, mixed]);
    const res = await run(1, deps);
    expect(res.data.courses.map((c) => c.dayOfWeek)).toEqual([1, 3]);
    expect(res.data.warnings).toEqual([PARTIAL_COURSES_WARNING]);
    expect(deps.client.calls).toHaveLength(1);
  });

  it("D5 30분 단위가 아닌 시각은 정상이며 반올림하지 않는다", async () => {
    const res = await run(1, liveDeps([reply([course({ startMinute: 545, endMinute: 620 })])]));
    expect(res.data.courses[0]).toMatchObject({ startMinute: 545, endMinute: 620 });
  });

  it("D6 AI_TIMEOUT 은 서버가 다시 부르지 않고, 앱에는 재시도 가능으로 알린다(차감 1회)", async () => {
    const deps = liveDeps([new AiError("AI_TIMEOUT"), reply([course()])]);
    const error = await expectReason(run(5, deps), "AI_TIMEOUT");
    expect(error.retryable).toBe(true);
    expect(deps.client.calls).toHaveLength(1);
    expect(used(deps)).toEqual([1]);
  });
});
