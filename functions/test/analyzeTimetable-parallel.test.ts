import { logger } from "firebase-functions";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AiError } from "../src/ai/errors";
import { runAiTask } from "../src/ai/gateway";
import type { ModelCall, ModelResult } from "../src/ai/gemini";
import {
  PARTIAL_COURSES_WARNING,
  PARTIAL_IMAGES_WARNING,
  PROMPT,
  SINGLE_IMAGE_PROMPT,
  analyzeTimetableTask,
  mergeImageParts,
} from "../src/ai/tasks/analyzeTimetable";
import { ctx, expectReason, makeDeps } from "./helpers";

/** 작업 11: 여러 장을 장별로 동시에 인식한다. 가짜 클라이언트와 가짜 시계만 쓴다. */

const me = "uid-me";
const paths = (count: number) => Array.from({ length: count }, (_, i) => `timetableImages/${me}/batch-1/${i}.jpg`);
/** 이미지 i 는 채움 바이트가 i+1 이라 요청 내용으로 몇 번째 이미지인지 알 수 있다. */
const jpeg = (i: number) => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.alloc(13, i + 1)]);
const TIMEOUT = analyzeTimetableTask.timeoutMs;

const course = (overrides: Record<string, unknown> = {}) => ({
  name: "가나다 과목",
  dayOfWeek: 1,
  startMinute: 540,
  endMinute: 615,
  building: null,
  room: null,
  confidence: 0.9,
  sourceImageIndex: 0,
  ...overrides,
});
const body = (courses: unknown[], warnings: string[] = []) => JSON.stringify({ courses, warnings });

type Reply = { text?: string; error?: AiError; delayMs?: number };

/** 요청이 몇 번째 이미지인지(장별 호출) 또는 -1(여러 장 한 번 호출). */
function imageOf(call: ModelCall): number {
  const parts = (call.contents as Array<{ parts: Array<{ inlineData?: { data: string } }> }>)[0].parts;
  const images = parts.filter((p) => p.inlineData);
  if (images.length !== 1) return -1;
  return Buffer.from(images[0].inlineData!.data, "base64")[3] - 1;
}

/**
 * 시간이 걸리는 가짜 Gemini. reply(이미지 번호, 그 이미지의 몇 번째 시도)로 응답을 정한다.
 * 제한 시간(call.timeoutMs)보다 늦으면 실제 클라이언트처럼 그 시각에 AI_TIMEOUT 으로 끝난다.
 */
class TimedClient {
  readonly calls: Array<{ call: ModelCall; image: number; at: number }> = [];
  private readonly tries = new Map<number, number>();

  constructor(private readonly reply: (image: number, attempt: number) => Reply) {}

  async generate(call: ModelCall): Promise<ModelResult> {
    const image = imageOf(call);
    const attempt = (this.tries.get(image) ?? 0) + 1;
    this.tries.set(image, attempt);
    this.calls.push({ call, image, at: Date.now() });
    const r = this.reply(image, attempt);
    const delay = r.delayMs ?? 10;
    return new Promise((resolve, reject) => {
      if (delay > call.timeoutMs) {
        setTimeout(() => reject(new AiError("AI_TIMEOUT", "fake timeout")), call.timeoutMs);
        return;
      }
      setTimeout(() => {
        if (r.error) reject(r.error);
        else resolve({ text: r.text, finishReason: "STOP", usage: { promptTokens: 100, outputTokens: 20, totalTokens: 150, thoughtsTokens: 30 } });
      }, delay);
    });
  }
}

function setup(count: number, reply: (image: number, attempt: number) => Reply, env: Record<string, string> = {}) {
  const deps = makeDeps({ mode: "live" });
  const client = new TimedClient(reply);
  deps.modelClient = () => client;
  deps.taskModel = (name) => env[name];
  deps.readImage = async (p) => {
    const bytes = jpeg(Number(p.slice(-5, -4)));
    return { contentType: "image/jpeg", size: bytes.length, bytes };
  };
  return { deps, client, run: () => runAiTask(analyzeTimetableTask, { imagePaths: paths(count) }, ctx(me), deps) };
}

/** 가짜 시계를 끝까지 돌리고 결과(또는 오류)와 걸린 시간을 돌려준다. */
async function settle<T>(promise: Promise<T>): Promise<{ value?: T; error?: unknown; elapsed: number }> {
  const start = Date.now();
  const outcome = promise.then((value) => ({ value }), (error: unknown) => ({ error }));
  await vi.advanceTimersByTimeAsync(TIMEOUT * 2);
  return { ...(await outcome), elapsed: finishedAt - start };
}
/** {@link timed} 가 기록한, 결과가 끝난 가짜 시각 */
let finishedAt = 0;

function aiCall(info: ReturnType<typeof vi.spyOn>): Record<string, unknown> {
  return info.mock.calls.find(([m]) => m === "ai_call")?.[1] as Record<string, unknown>;
}

beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date("2026-11-09T03:00:00Z"));
});
afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

/** 결과가 끝난 시각을 기록하며 실행한다. */
function timed<T>(promise: Promise<T>): Promise<T> {
  return promise.finally(() => {
    finishedAt = Date.now();
  });
}

describe("장별 동시 호출", () => {
  it.each([2, 5])("%i장은 이미지마다 요청 하나를 동시에 보낸다(한 장 지시, 이미지 순서)", async (count) => {
    const { client, run } = setup(count, (i) => ({ text: body([course({ dayOfWeek: i + 1 })]) }));
    const { value } = await settle(timed(run()));
    expect(client.calls).toHaveLength(count);
    expect(new Set(client.calls.map((c) => c.at)).size).toBe(1); // 모두 같은 시각에 출발
    expect(client.calls.map((c) => c.image)).toEqual(Array.from({ length: count }, (_, i) => i));
    for (const { call, image } of client.calls) {
      expect(call.systemInstruction).toBe(SINGLE_IMAGE_PROMPT);
      const parts = (call.contents as Array<{ parts: unknown[] }>)[0].parts;
      expect(parts).toEqual([{ text: "시간표 이미지 1장." }, { inlineData: { mimeType: "image/jpeg", data: jpeg(image).toString("base64") } }]);
      expect(call.timeoutMs).toBe(TIMEOUT);
      expect(call).toMatchObject({ mediaResolution: "ULTRA_HIGH", thinkingLevel: "LOW", temperature: 0, maxOutputTokens: 16_384 });
    }
    expect(value!.data.courses.map((c) => [c.dayOfWeek, c.sourceImageIndex])).toEqual(
      Array.from({ length: count }, (_, i) => [i + 1, i]));
    expect(value!.data.warnings).toEqual([]);
  });

  it("1장은 지금과 같은 한 번 호출(여러 장 지시, 이미지 번호)", async () => {
    const { client, run } = setup(1, () => ({ text: body([course()]) }));
    await settle(timed(run()));
    expect(client.calls).toHaveLength(1);
    const call = client.calls[0].call;
    expect(call.systemInstruction).toBe(PROMPT);
    const parts = (call.contents as Array<{ parts: Array<Record<string, unknown>> }>)[0].parts;
    expect(parts).toHaveLength(3);
    expect(parts[1]).toEqual({ text: "이미지 0:" });
  });

  it("ANALYZE_TIMETABLE_PARALLEL=off 면 여러 장을 지금처럼 한 번에 보낸다", async () => {
    const { client, run } = setup(3, () => ({ text: body([course({ sourceImageIndex: 2 })]) }), { ANALYZE_TIMETABLE_PARALLEL: "off" });
    const { value } = await settle(timed(run()));
    expect(client.calls).toHaveLength(1);
    const call = client.calls[0].call;
    expect(call.systemInstruction).toBe(PROMPT);
    const parts = (call.contents as Array<{ parts: Array<Record<string, unknown>> }>)[0].parts;
    expect(parts).toHaveLength(7);
    expect(parts[0].text).toContain("3장");
    expect(value!.data.courses[0].sourceImageIndex).toBe(2); // 한 번 호출은 모델 값을 그대로 쓴다(지금과 같음)
  });

  it("한 장이 느려도 전체는 가장 느린 한 장의 시간에 끝나고, 로그에 호출 수·가장 긴 시간·토큰 합계를 남긴다", async () => {
    const info = vi.spyOn(logger, "info").mockImplementation(() => undefined);
    const delays = [1_000, 5_000, 2_000];
    const { deps, run } = setup(3, (i) => ({ text: body([course()]), delayMs: delays[i] }));
    const { value, elapsed } = await settle(timed(run()));
    expect(value!.data.courses).toHaveLength(3);
    expect(elapsed).toBe(5_000);
    expect(aiCall(info)).toMatchObject({
      outcome: "ok", parallelCalls: 3, parallelFailed: 0, geminiCallMs: 5_000,
      promptTokens: 300, outputTokens: 60, totalTokens: 450, thoughtsTokenCount: 90, attempts: 1, finishReason: "STOP",
    });
    expect([...deps.usageStore.counts.values()]).toEqual([1]); // 장 수만큼 차감하지 않는다
  });

  it("모델이 준 sourceImageIndex 는 믿지 않고 실제 이미지 번호로 다시 쓴다", async () => {
    const { run } = setup(3, (i) => ({ text: body([course({ sourceImageIndex: 4 - i }), course({ sourceImageIndex: 0, dayOfWeek: 2 })]) }));
    const { value } = await settle(timed(run()));
    expect(value!.data.courses.map((c) => c.sourceImageIndex)).toEqual([0, 0, 1, 1, 2, 2]);
  });

  it("일부 장만 실패하면 성공한 장의 수업과 경고 한 번을 돌려준다", async () => {
    const info = vi.spyOn(logger, "info").mockImplementation(() => undefined);
    const { client, run } = setup(4, (i) =>
      i === 1 || i === 3 ? { error: new AiError("AI_BLOCKED") } : { text: body([course({ dayOfWeek: i + 1 })], ["시간표를 찾을 수 없습니다."]) });
    const { value } = await settle(timed(run()));
    expect(value!.data.courses.map((c) => c.sourceImageIndex)).toEqual([0, 2]);
    expect(value!.data.warnings).toEqual(["시간표를 찾을 수 없습니다.", PARTIAL_IMAGES_WARNING]);
    expect(client.calls).toHaveLength(4); // AI_BLOCKED 는 재시도하지 않는다
    expect(aiCall(info)).toMatchObject({ outcome: "ok", parallelCalls: 4, parallelFailed: 2 });
  });

  it("한 장의 일시적 오류는 그 장만 남은 시간으로 다시 보낸다", async () => {
    const { client, run } = setup(2, (i, attempt) =>
      i === 0 && attempt === 1 ? { text: "not json", delayMs: 1_000 } : { text: body([course()]), delayMs: 1_000 });
    const { value } = await settle(timed(run()));
    expect(value!.data.courses).toHaveLength(2);
    expect(client.calls.map((c) => c.image)).toEqual([0, 1, 0]);
    expect(client.calls[2].call.timeoutMs).toBe(TIMEOUT - 1_000);
  });

  it("장별 응답의 수업이 모두 틀리면 그 장만 재시도한다", async () => {
    const { client, run } = setup(2, (i, attempt) =>
      i === 1 && attempt === 1 ? { text: body([course({ startMinute: 700, endMinute: 600 })]) } : { text: body([course()]) });
    const { value } = await settle(timed(run()));
    expect(value!.data.courses.map((c) => c.sourceImageIndex)).toEqual([0, 1]);
    expect(client.calls.map((c) => c.image)).toEqual([0, 1, 1]);
  });

  it("장별 응답에서 일부 수업만 틀리면 그 수업만 빼고 경고", async () => {
    const { run } = setup(2, (i) => ({ text: body(i === 0 ? [course(), course({ dayOfWeek: 9 })] : [course()]) }));
    const { value } = await settle(timed(run()));
    expect(value!.data.courses).toHaveLength(2);
    expect(value!.data.warnings).toEqual([PARTIAL_COURSES_WARNING]);
  });

  it("모든 장이 실패하면 시간 초과가 하나라도 있으면 AI_TIMEOUT", async () => {
    const { run } = setup(3, (i) =>
      i === 1 ? { delayMs: TIMEOUT + 1 } : { error: new AiError("AI_UNAVAILABLE", "x", { retryable: false }) });
    const { error } = await settle(timed(run()));
    expect((error as AiError).reason).toBe("AI_TIMEOUT");
  });

  it("모든 장이 실패하고 시간 초과가 없으면 마지막 오류", async () => {
    const { deps, run } = setup(2, (i) =>
      i === 0 ? { error: new AiError("AI_UNAVAILABLE", "x", { retryable: false }) } : { error: new AiError("AI_BLOCKED") });
    const { error } = await settle(timed(run()));
    expect((error as AiError).reason).toBe("AI_BLOCKED");
    expect([...deps.usageStore.counts.values()]).toEqual([1]);
  });

  it("모든 호출은 같은 마감을 쓴다: 마감을 넘으면 제한 시간에 AI_TIMEOUT 으로 끝난다", async () => {
    const { client, run } = setup(5, () => ({ delayMs: TIMEOUT * 3 }));
    const promise = timed(run());
    const { error, elapsed } = await settle(promise);
    await expectReason(promise, "AI_TIMEOUT");
    expect((error as AiError).reason).toBe("AI_TIMEOUT");
    expect(elapsed).toBe(TIMEOUT);
    expect(client.calls).toHaveLength(5);
    for (const { call } of client.calls) expect(call.timeoutMs).toBeLessThanOrEqual(TIMEOUT);
  });

  it("마감 절반 이후의 일시적 오류는 다시 보내지 않는다(장별로 지금 규칙)", async () => {
    const { client, run } = setup(2, (i) =>
      i === 0 ? { error: new AiError("AI_UNAVAILABLE", "503", { transient: true }), delayMs: TIMEOUT * 0.6 } : { text: body([course()]) });
    const { value } = await settle(timed(run()));
    expect(client.calls).toHaveLength(2);
    expect(value!.data.courses.map((c) => c.sourceImageIndex)).toEqual([1]);
    expect(value!.data.warnings).toEqual([PARTIAL_IMAGES_WARNING]);
  });
});

describe("합치기와 장별 지시", () => {
  it("합친 수업이 60개를 넘으면 앞의 60개와 경고", () => {
    const part = { courses: Array.from({ length: 13 }, () => course()), warnings: [] };
    const merged = mergeImageParts([part, part, part, part, part]);
    expect(merged.courses).toHaveLength(60);
    expect(merged.warnings).toEqual([PARTIAL_COURSES_WARNING]);
  });

  it("같은 안내 문장은 한 번만, 실패한 장이 있으면 경고", () => {
    const a = { courses: [course()], warnings: ["x", PARTIAL_COURSES_WARNING] };
    const b = { courses: [], warnings: [PARTIAL_COURSES_WARNING] };
    expect(mergeImageParts([a, undefined, b]).warnings).toEqual(["x", PARTIAL_COURSES_WARNING, PARTIAL_IMAGES_WARNING]);
  });

  it("한 장 지시는 기존 지시와 sourceImageIndex 줄만 다르고 눈금·신뢰도 지침은 같다", () => {
    const before = PROMPT.split("\n");
    const after = SINGLE_IMAGE_PROMPT.split("\n");
    expect(after).toHaveLength(before.length);
    const changed = before.map((line, i) => (line === after[i] ? null : i)).filter((i) => i !== null);
    expect(changed).toHaveLength(1);
    expect(before[changed[0]!]).toContain("이미지 N:");
    expect(after[changed[0]!]).toContain("이미지가 1장");
    expect(SINGLE_IMAGE_PROMPT).toContain("12시간제 정시 눈금");
    expect(SINGLE_IMAGE_PROMPT).toContain("0.9 이상");
  });
});
