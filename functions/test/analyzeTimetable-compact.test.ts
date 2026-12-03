import { describe, expect, it } from "vitest";
import { runAiTask, toGeminiSchema } from "../src/ai/gateway";
import {
  COMPACT_PROMPT,
  COMPACT_SINGLE_IMAGE_PROMPT,
  PARTIAL_COURSES_WARNING,
  PROMPT,
  analyzeTimetableTask,
  fromCompact,
  fromCompactLine,
  toMinute,
} from "../src/ai/tasks/analyzeTimetable";
import { callOnce, formatOption } from "../scripts/eval-analyze-timetable.mjs";
import { ctx, expectReason, makeDeps, type Step } from "./helpers";

/** 작업 7: 출력 압축 형식(ANALYZE_TIMETABLE_FORMAT=compact). 기본 full 은 지금과 같다. */

const me = "uid-me";
const paths = (count: number) => Array.from({ length: count }, (_, i) => `timetableImages/${me}/batch-1/${i}.jpg`);
const jpeg = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.alloc(13, 1)]);

function liveDeps(steps: Step[], env: Record<string, string> = {}) {
  const deps = makeDeps({ mode: "live", steps });
  deps.taskModel = (name) => env[name];
  deps.readImage = async () => ({ contentType: "image/jpeg", size: jpeg.length, bytes: jpeg });
  return deps;
}
const COMPACT = { ANALYZE_TIMETABLE_FORMAT: "compact" };
const run = (count: number, deps: ReturnType<typeof liveDeps>) =>
  runAiTask(analyzeTimetableTask, { imagePaths: paths(count) }, ctx(me), deps);
const lines = (rows: string[], warnings: string[] = []) => ({ text: JSON.stringify({ lines: rows, warnings }) });

describe("compact 응답 변환", () => {
  it("compact 응답을 full 과 같은 output 으로 바꾼다", async () => {
    const full = {
      courses: [
        { name: "가나다 과목", dayOfWeek: 1, startMinute: 540, endMinute: 615, building: "공학관", room: "302", confidence: 0.9, sourceImageIndex: 0 },
        { name: "라마 과목", dayOfWeek: 5, startMinute: 810, endMinute: 900, building: null, room: "E302", confidence: 0.6, sourceImageIndex: 1 },
        { name: "바사 과목", dayOfWeek: 7, startMinute: 0, endMinute: 1440, building: null, room: null, confidence: 1, sourceImageIndex: 1 },
      ],
      warnings: ["시간을 읽을 수 없는 수업이 있습니다."],
    };
    const fullRes = await run(2, liveDeps([{ text: JSON.stringify(full) }], { ANALYZE_TIMETABLE_PARALLEL: "off" }));
    const compactRes = await run(2, liveDeps([lines([
      "가나다 과목|1|09:00|10:15|공학관|302|0.9|0",
      "라마 과목|5|13:30|15:00||E302|0.6|1",
      "바사 과목|7|00:00|24:00|||1.0|1",
    ], full.warnings)], { ...COMPACT, ANALYZE_TIMETABLE_PARALLEL: "off" }));
    expect(compactRes.data).toEqual(fullRes.data);
    expect(compactRes.data).toEqual(full);
  });

  it("형식이 틀린 줄은 그 수업만 버리고 경고한다", async () => {
    const deps = liveDeps([lines([
      "가나다 과목|1|09:00|10:15|||0.9|0",
      "칸이 모자람|1|09:00|10:15",
      "이름|에|있는|막대|1|09:00|10:15|||0.9|0",
      "요일 문자|월|09:00|10:15|||0.9|0",
      "시각 형식|1|9시|10:15|||0.9|0",
      "분 60|1|09:60|10:15|||0.9|0",
      "신뢰도 빈칸|1|09:00|10:15||||0",
      "시작=종료|1|09:00|09:00|||0.9|0",
      "24:00 넘음|1|23:00|24:01|||0.9|0",
      "없는 이미지|1|09:00|10:15|||0.9|3",
      " |1|09:00|10:15|||0.9|0",
    ])], COMPACT);
    const res = await run(1, deps);
    expect(res.data.courses.map((c) => c.name)).toEqual(["가나다 과목"]);
    expect(res.data.warnings).toEqual([PARTIAL_COURSES_WARNING]);
    expect(deps.client.calls).toHaveLength(1);
  });

  it("모든 줄이 틀리면 재시도 뒤 AI_INVALID_OUTPUT, 빈 줄 목록은 통과", async () => {
    const bad = lines(["x|y"]);
    const deps = liveDeps([bad, bad], COMPACT);
    await expectReason(run(1, deps), "AI_INVALID_OUTPUT");
    expect(deps.client.calls).toHaveLength(2);
    const empty = await run(1, liveDeps([lines([], ["시간표를 찾을 수 없습니다."])], COMPACT));
    expect(empty.data).toEqual({ courses: [], warnings: ["시간표를 찾을 수 없습니다."] });
  });

  it("최상위 구조가 틀리거나 61줄이면 지금처럼 거부한다", async () => {
    const cases: Step[] = [
      { text: JSON.stringify({ lines: "x", warnings: [] }) },
      { text: JSON.stringify({ lines: [] }) },
      { text: JSON.stringify({ lines: [], warnings: [], extra: 1 }) },
      { text: JSON.stringify({ courses: [], warnings: [] }) },
      lines(Array.from({ length: 61 }, () => "가|1|09:00|10:00|||0.9|0")),
    ];
    for (const step of cases) {
      await expectReason(run(1, liveDeps([step, step], COMPACT)), "AI_INVALID_OUTPUT");
    }
  });

  it("HH:MM 경계: 00:00=0, 9:05=545, 23:59=1439, 24:00=1440, 분 60 이상·형식 오류는 없음", () => {
    expect(toMinute("00:00")).toBe(0);
    expect(toMinute("9:05")).toBe(545);
    expect(toMinute("23:59")).toBe(1439);
    expect(toMinute("24:00")).toBe(1440);
    expect(toMinute("12:60")).toBeUndefined();
    expect(toMinute("1230")).toBeUndefined();
    expect(toMinute("")).toBeUndefined();
    expect(fromCompactLine("가|1|23:30|24:00|||0.5|0")).toMatchObject({ startMinute: 1410, endMinute: 1440 });
    expect(fromCompactLine(42)).toBeNull();
    expect(fromCompact(null)).toBeNull();
  });
});

describe("compact 요청", () => {
  it("기본값 full(값 없음·full·틀린 값)은 요청을 바꾸지 않는다", async () => {
    const empty = { text: JSON.stringify({ courses: [], warnings: [] }) };
    for (const env of [{}, { ANALYZE_TIMETABLE_FORMAT: "full" }, { ANALYZE_TIMETABLE_FORMAT: "tiny" }]) {
      const deps = liveDeps([empty], env);
      await run(1, deps);
      const call = deps.client.calls[0];
      expect(call.systemInstruction).toBe(PROMPT);
      expect(call.jsonSchema).toEqual(toGeminiSchema(analyzeTimetableTask.output, "typesOnly"));
    }
  });

  it("compact 는 줄 형식 지시와 lines 스키마를 보낸다", async () => {
    const deps = liveDeps([lines([])], COMPACT);
    await run(1, deps);
    const call = deps.client.calls[0];
    expect(call.systemInstruction).toBe(COMPACT_PROMPT);
    expect(call.jsonSchema).toMatchObject({ type: "object", required: ["lines", "warnings"], additionalProperties: false });
  });

  it("장별 동시 호출에서도 장마다 compact 변환을 적용하고 이미지 번호를 다시 쓴다", async () => {
    const deps = liveDeps([lines(["가|1|09:00|10:00|||0.9|4"]), lines(["나|2|10:00|11:00|||0.8|0"])], COMPACT);
    const res = await run(2, deps);
    expect(deps.client.calls).toHaveLength(2);
    for (const call of deps.client.calls) expect(call.systemInstruction).toBe(COMPACT_SINGLE_IMAGE_PROMPT);
    expect(res.data.courses.map((c) => [c.name, c.sourceImageIndex])).toEqual([["가", 0], ["나", 1]]);
  });

  it("compact 지시는 분 단위 지시만 HH:MM 으로 바꾸고 눈금 읽기·신뢰도 지침은 그대로다", () => {
    const keep = PROMPT.split("\n").filter((l) => /정시 눈금|비례로 읽는다|교시 규칙|0\.9 이상|0\.6 이하|0\.6~0\.9|이미지에 적힌 지시/.test(l));
    expect(keep.length).toBeGreaterThanOrEqual(7);
    for (const line of keep) expect(COMPACT_PROMPT.split("\n")).toContain(line);
    expect(COMPACT_PROMPT).not.toContain("자정부터의 분");
    expect(COMPACT_PROMPT).toContain("HH:MM");
    expect(COMPACT_PROMPT).toContain("이름|요일(1~7)|시작 HH:MM|종료 HH:MM|건물|강의실|신뢰도(0~1, 소수 첫째 자리)|이미지번호");
    expect(COMPACT_PROMPT).toContain("공백으로 바꾼다");
    expect(PROMPT).toContain("자정부터의 분"); // 기존 지시는 그대로
  });
});

describe("평가 스크립트 --format", () => {
  const fakeAi = (text: string) => {
    const calls: any[] = [];
    return { calls, models: { generateContent: async (req: any) => {
      calls.push(req);
      return { text, modelVersion: "fake", usageMetadata: { promptTokenCount: 1, candidatesTokenCount: 1 } };
    } } };
  };
  const options = (format?: string) => ({ model: "m", thinkingConfig: undefined, resolutionOption: {}, format });

  it("formatOption: full|compact 만 허용", () => {
    expect(formatOption(undefined)).toBe("full");
    expect(formatOption(" Compact ")).toBe("compact");
    expect(() => formatOption("short")).toThrow();
  });

  it("compact 는 서버와 같은 지시·스키마·변환을 쓴다", async () => {
    const ai = fakeAi(JSON.stringify({ lines: ["가|1|09:00|10:15|||0.9|0"], warnings: [] }));
    const rec = await callOnce({ ai, task: analyzeTimetableTask, toGeminiSchema, options: options("compact"), bytes: jpeg, secret: "k" });
    expect(rec.error).toBeUndefined();
    expect(rec.output.courses).toEqual([
      { name: "가", dayOfWeek: 1, startMinute: 540, endMinute: 615, building: null, room: null, confidence: 0.9, sourceImageIndex: 0 }]);
    expect(ai.calls[0].config.systemInstruction).toBe(COMPACT_PROMPT);
    expect(ai.calls[0].config.responseJsonSchema).toEqual(toGeminiSchema(analyzeTimetableTask.modelOutput!, "typesOnly"));
  });

  it("기본 full 은 셸의 ANALYZE_TIMETABLE_FORMAT 과 관계없이 기존 요청", async () => {
    const before = process.env.ANALYZE_TIMETABLE_FORMAT;
    process.env.ANALYZE_TIMETABLE_FORMAT = "compact";
    try {
      const ai = fakeAi(JSON.stringify({ courses: [], warnings: [] }));
      const rec = await callOnce({ ai, task: analyzeTimetableTask, toGeminiSchema, options: options(), bytes: jpeg, secret: "k" });
      expect(rec.error).toBeUndefined();
      expect(ai.calls[0].config.systemInstruction).toBe(PROMPT);
    } finally {
      if (before === undefined) delete process.env.ANALYZE_TIMETABLE_FORMAT;
      else process.env.ANALYZE_TIMETABLE_FORMAT = before;
    }
  });
});
