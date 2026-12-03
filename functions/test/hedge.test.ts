import { logger } from "firebase-functions";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AiError } from "../src/ai/errors";
import { hedgeMsFor, runAiTask } from "../src/ai/gateway";
import { GenAiModelClient, type ModelCall, type ModelResult } from "../src/ai/gemini";
import { analyzeTimetableTask } from "../src/ai/tasks/analyzeTimetable";
import { ctx, makeDeps } from "./helpers";

/** 작업 9: 느린 호출 헤지(ANALYZE_TIMETABLE_HEDGE_MS). 가짜 클라이언트와 가짜 시계만 쓴다. */

const me = "uid-me";
const paths = (count: number) => Array.from({ length: count }, (_, i) => `timetableImages/${me}/batch-1/${i}.jpg`);
const jpeg = (i: number) => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.alloc(13, i + 1)]);
const TIMEOUT = analyzeTimetableTask.timeoutMs;
const body = (name: string, image = 0) => JSON.stringify({
  courses: [{ name, dayOfWeek: 1, startMinute: 540, endMinute: 600, building: null, room: null, confidence: 0.9, sourceImageIndex: image }],
  warnings: [],
});

type Reply = { text?: string; error?: AiError; delayMs: number };

function imageOf(call: ModelCall): number {
  const parts = (call.contents as Array<{ parts: Array<{ inlineData?: { data: string } }> }>)[0].parts;
  const images = parts.filter((p) => p.inlineData);
  return images.length === 1 ? Buffer.from(images[0].inlineData!.data, "base64")[3] - 1 : -1;
}

/** 시간이 걸리는 가짜 Gemini. reply(이미지 번호, 그 이미지의 몇 번째 요청). abortSignal 이 오면 취소된다. */
class TimedClient {
  readonly calls: Array<{ call: ModelCall; image: number; at: number; aborted: () => boolean }> = [];
  private readonly counts = new Map<number, number>();

  constructor(private readonly reply: (image: number, nth: number) => Reply) {}

  generate(call: ModelCall): Promise<ModelResult> {
    const image = imageOf(call);
    const nth = (this.counts.get(image) ?? 0) + 1;
    this.counts.set(image, nth);
    const r = this.reply(image, nth);
    let aborted = false;
    this.calls.push({ call, image, at: Date.now(), aborted: () => aborted });
    return new Promise((resolve, reject) => {
      const late = r.delayMs > call.timeoutMs;
      const timer = setTimeout(() => {
        if (late) reject(new AiError("AI_TIMEOUT", "fake timeout"));
        else if (r.error) reject(r.error);
        else resolve({ text: r.text, usage: { promptTokens: 1, outputTokens: 1, totalTokens: 2 } });
      }, late ? call.timeoutMs : r.delayMs);
      call.abortSignal?.addEventListener("abort", () => {
        aborted = true;
        clearTimeout(timer);
        reject(new AiError("AI_TIMEOUT", "aborted"));
      });
    });
  }
}

function setup(count: number, reply: (image: number, nth: number) => Reply, hedge?: string) {
  const deps = makeDeps({ mode: "live" });
  const client = new TimedClient(reply);
  deps.modelClient = () => client;
  deps.taskModel = (name) => (name === "ANALYZE_TIMETABLE_HEDGE_MS" ? hedge : undefined);
  deps.readImage = async (p) => {
    const bytes = jpeg(Number(p.slice(-5, -4)));
    return { contentType: "image/jpeg", size: bytes.length, bytes };
  };
  return { deps, client, run: () => runAiTask(analyzeTimetableTask, { imagePaths: paths(count) }, ctx(me), deps) };
}

async function settle<T>(promise: Promise<T>) {
  const start = Date.now();
  let end = start;
  const outcome = promise.then((value) => ({ value, error: undefined as unknown }), (error: unknown) => ({ value: undefined, error }))
    .finally(() => { end = Date.now(); });
  await vi.advanceTimersByTimeAsync(TIMEOUT * 2);
  return { ...(await outcome), elapsed: end - start };
}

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

describe("헤지 설정", () => {
  it("기본 0(끔), 양의 정수만 켠다", () => {
    const deps = makeDeps();
    for (const [raw, ms] of [[undefined, 0], ["", 0], ["0", 0], ["-5", 0], ["abc", 0], ["1.5", 0], [" 2000 ", 2000]] as const) {
      deps.taskModel = () => raw;
      expect(hedgeMsFor(analyzeTimetableTask, deps), String(raw)).toBe(ms);
    }
  });
});

describe("헤지 동작(한 장)", () => {
  it("꺼져 있으면 느려도 요청 1회이고 로그에 hedged 가 없다", async () => {
    const info = vi.spyOn(logger, "info").mockImplementation(() => undefined);
    const { client, run } = setup(1, () => ({ text: body("가"), delayMs: 30_000 }));
    const { value } = await settle(run());
    expect(value!.data.courses[0].name).toBe("가");
    expect(client.calls).toHaveLength(1);
    expect(client.calls[0].call.abortSignal).toBeUndefined(); // 끄면 요청이 지금과 같다
    expect(aiCall(info).hedged).toBeUndefined();
  });

  it("첫 응답이 헤지 시간 안에 오면 요청 1회", async () => {
    const info = vi.spyOn(logger, "info").mockImplementation(() => undefined);
    const { client, run } = setup(1, () => ({ text: body("가"), delayMs: 500 }), "1000");
    const { value } = await settle(run());
    expect(value!.data.courses[0].name).toBe("가");
    expect(client.calls).toHaveLength(1);
    expect(aiCall(info)).toMatchObject({ hedged: 1, hedgeWon: 0 });
  });

  it("느리면 같은 요청을 한 번 더 보내고, 두 번째가 먼저 오면 그 결과를 쓰고 첫 요청을 취소한다", async () => {
    const info = vi.spyOn(logger, "info").mockImplementation(() => undefined);
    const { deps, client, run } = setup(1, (_i, nth) => (nth === 1 ? { text: body("첫"), delayMs: 10_000 } : { text: body("둘"), delayMs: 500 }), "1000");
    const { value, elapsed } = await settle(run());
    expect(value!.data.courses[0].name).toBe("둘");
    expect(elapsed).toBe(1_500);
    expect(client.calls).toHaveLength(2);
    expect(client.calls[1].at - client.calls[0].at).toBe(1_000);
    expect(client.calls[1].call.timeoutMs).toBe(TIMEOUT - 1_000); // 마감은 그대로
    expect(client.calls[1].call.contents).toEqual(client.calls[0].call.contents);
    expect(client.calls[0].aborted()).toBe(true);
    expect(aiCall(info)).toMatchObject({ hedged: 2, hedgeWon: 1, outcome: "ok" });
    expect([...deps.usageStore.counts.values()]).toEqual([1]); // 차감 1회
  });

  it("헤지를 보냈어도 첫 요청이 먼저 오면 첫 결과를 쓰고 두 번째를 취소한다", async () => {
    const info = vi.spyOn(logger, "info").mockImplementation(() => undefined);
    const { client, run } = setup(1, (_i, nth) => (nth === 1 ? { text: body("첫"), delayMs: 1_200 } : { text: body("둘"), delayMs: 2_000 }), "1000");
    const { value } = await settle(run());
    expect(value!.data.courses[0].name).toBe("첫");
    expect(client.calls).toHaveLength(2);
    expect(client.calls[1].aborted()).toBe(true);
    expect(aiCall(info)).toMatchObject({ hedged: 2, hedgeWon: 0 });
  });

  it("헤지 전에 첫 요청이 실패하면 지금 규칙대로(재시도 안 하는 오류는 바로 실패)", async () => {
    const { client, run } = setup(1, () => ({ error: new AiError("AI_BLOCKED"), delayMs: 100 }), "1000");
    const { error } = await settle(run());
    expect((error as AiError).reason).toBe("AI_BLOCKED");
    expect(client.calls).toHaveLength(1);
  });

  it("둘 다 실패하면 첫 요청의 오류를 지금 규칙대로 처리한다(재시도 안 하는 오류)", async () => {
    const { client, run } = setup(1, (_i, nth) => (nth === 1
      ? { error: new AiError("AI_BLOCKED", "first"), delayMs: 3_000 }
      : { error: new AiError("AI_UNAVAILABLE", "second", { retryable: false }), delayMs: 500 }), "1000");
    const { error, elapsed } = await settle(run());
    expect((error as AiError).reason).toBe("AI_BLOCKED");
    expect(elapsed).toBe(3_000); // 첫 요청이 끝날 때까지 기다린다
    expect(client.calls).toHaveLength(2);
  });

  it("둘 다 일시적 오류면 지금처럼 한 번 재시도하고, 재시도에도 헤지를 쓴다", async () => {
    const { client, run } = setup(1, (_i, nth) => (nth <= 2
      ? { error: new AiError("AI_UNAVAILABLE", "503", { transient: true }), delayMs: 1_500 }
      : { text: body("셋"), delayMs: 100 }), "1000");
    const { value } = await settle(run());
    expect(value!.data.courses[0].name).toBe("셋");
    expect(client.calls).toHaveLength(3);
  });

  it("제한 시간을 넘기면 AI_TIMEOUT 이고 전체 시간은 그대로다", async () => {
    const { client, run } = setup(1, () => ({ text: body("가"), delayMs: TIMEOUT * 3 }), "1000");
    const { error, elapsed } = await settle(run());
    expect((error as AiError).reason).toBe("AI_TIMEOUT");
    expect(elapsed).toBe(TIMEOUT);
    expect(client.calls).toHaveLength(2);
  });

  it("헤지 시간이 제한 시간보다 길면 헤지를 보내지 않는다", async () => {
    const { client, run } = setup(1, () => ({ text: body("가"), delayMs: TIMEOUT * 3 }), String(TIMEOUT * 2));
    const { error } = await settle(run());
    expect((error as AiError).reason).toBe("AI_TIMEOUT");
    expect(client.calls).toHaveLength(1);
  });
});

describe("5장 장별 병렬에서의 헤지", () => {
  it("느린 장에만 헤지를 보내고, 장마다 결과를 이미지 순서로 합친다", async () => {
    const info = vi.spyOn(logger, "info").mockImplementation(() => undefined);
    const { deps, client, run } = setup(5, (image, nth) => {
      if (image === 2 && nth === 1) return { text: body("느림", 0), delayMs: 20_000 };
      if (image === 4 && nth === 1) return { text: body("느림4", 0), delayMs: 9_000 };
      return { text: body(`장${image}-${nth}`, 0), delayMs: 300 };
    }, "2000");
    const { value, elapsed } = await settle(run());
    expect(value!.data.courses.map((c) => [c.name, c.sourceImageIndex])).toEqual([
      ["장0-1", 0], ["장1-1", 1], ["장2-2", 2], ["장3-1", 3], ["장4-2", 4]]);
    expect(client.calls).toHaveLength(7);
    expect(elapsed).toBe(2_300);
    expect(aiCall(info)).toMatchObject({ parallelCalls: 5, hedged: 7, hedgeWon: 2 });
    expect([...deps.usageStore.counts.values()]).toEqual([1]);
  });
});

describe("GenAiModelClient abortSignal", () => {
  it("abortSignal 이 오면 SDK 호출을 취소하고 AI_TIMEOUT 으로 끝난다", async () => {
    vi.useRealTimers();
    const client = new GenAiModelClient("test-key");
    let sdkSignal: AbortSignal | undefined;
    (client as unknown as { ai: unknown }).ai = {
      models: {
        generateContent: (params: { config: { abortSignal: AbortSignal } }) => new Promise((_resolve, reject) => {
          sdkSignal = params.config.abortSignal;
          sdkSignal.addEventListener("abort", () => reject(Object.assign(new Error("aborted"), { name: "AbortError" })));
        }),
      },
    };
    const outer = new AbortController();
    const pending = client.generate({ model: "m", contents: [], jsonSchema: {}, timeoutMs: 60_000, abortSignal: outer.signal });
    outer.abort();
    await expect(pending).rejects.toMatchObject({ reason: "AI_TIMEOUT" });
    expect(sdkSignal?.aborted).toBe(true);
  });
});
