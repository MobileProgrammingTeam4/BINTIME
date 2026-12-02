import { logger } from "firebase-functions";
import { afterEach, describe, expect, it, vi } from "vitest";
import { inlineImageBytes, runAiTask } from "../src/ai/gateway";
import { GenAiModelClient, type ModelCall, type ModelResult } from "../src/ai/gemini";
import { analyzeTimetableTask } from "../src/ai/tasks/analyzeTimetable";
import { aiPingTask } from "../src/ai/tasks/aiPing";
import { ctx, makeDeps } from "./helpers";

/** 작업 4: ai_call 로그 보강(시간·이미지 크기·생각 토큰·종료 사유·실제 보낸 옵션). 응답·차감·재시도는 그대로다. */

const me = "uid-me";
const path = (i: number) => `timetableImages/${me}/batch-1/${i}.jpg`;
const jpeg = (size: number) => Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.alloc(size - 3, 1)]);
const okText = JSON.stringify({ courses: [], warnings: [] });

function aiCallEntry(info: ReturnType<typeof vi.spyOn>): Record<string, unknown> {
  const found = info.mock.calls.find(([message]) => message === "ai_call");
  return found?.[1] as Record<string, unknown>;
}

afterEach(() => vi.restoreAllMocks());

describe("ai_call 로그 보강", () => {
  it("analyzeTimetable: 단계별 시간·이미지 바이트·생각 토큰·종료 사유·thinking·해상도를 남긴다", async () => {
    const info = vi.spyOn(logger, "info").mockImplementation(() => undefined);
    const deps = makeDeps({ mode: "live" });
    deps.taskModel = (name) => (name === "ANALYZE_TIMETABLE_PARALLEL" ? "off" : undefined);
    const images: Record<string, Buffer> = { [path(0)]: jpeg(100), [path(1)]: jpeg(301) };
    deps.readImage = async (p) => ({ contentType: "image/jpeg", size: images[p].length, bytes: images[p] });
    let t = 1_000;
    deps.clockMs = () => t;
    const calls: ModelCall[] = [];
    deps.modelClient = () => ({
      generate: async (call: ModelCall): Promise<ModelResult> => {
        calls.push(call);
        t += 1_234;
        return {
          text: okText,
          finishReason: "STOP",
          usage: { promptTokens: 10, outputTokens: 5, totalTokens: 40, thoughtsTokens: 25 },
        };
      },
    });

    const res = await runAiTask(analyzeTimetableTask, { imagePaths: [path(0), path(1)] }, ctx(me), deps);
    expect(res.data).toEqual({ courses: [], warnings: [] });
    const entry = aiCallEntry(info);
    expect(entry).toMatchObject({
      outcome: "ok",
      attempts: 1,
      geminiCallMs: 1_234,
      imageBytes: 401,
      thoughtsTokenCount: 25,
      finishReason: "STOP",
      thinkingLevel: calls[0].thinkingLevel,
      mediaResolution: calls[0].mediaResolution,
    });
    expect(entry.thinkingLevel).toBeDefined();
    expect(entry.mediaResolution).toBeDefined();
    expect(typeof entry.storageReadMs).toBe("number");
    expect(typeof entry.quotaMs).toBe("number");
    // 프롬프트·이미지 내용은 남기지 않는다
    const serialized = JSON.stringify(entry);
    expect(serialized).not.toContain(images[path(0)].toString("base64"));
    expect(serialized).not.toContain("시간표");
  });

  it("마지막 시도 시간만 geminiCallMs 로 남기고 차감은 1회", async () => {
    const info = vi.spyOn(logger, "info").mockImplementation(() => undefined);
    const deps = makeDeps({ mode: "live" });
    let t = 0;
    deps.clockMs = () => t;
    const durations = [700, 300];
    const texts = ["not json", '{"reply":"pong"}'];
    deps.modelClient = () => ({
      generate: async (): Promise<ModelResult> => {
        t += durations.shift()!;
        return { text: texts.shift() };
      },
    });
    await runAiTask(aiPingTask, {}, ctx(), deps);
    const entry = aiCallEntry(info);
    expect(entry).toMatchObject({ attempts: 2, geminiCallMs: 300 });
    expect(entry.imageBytes).toBeUndefined();
    expect(entry.thinkingLevel).toBeUndefined();
    expect([...deps.usageStore.counts.values()]).toEqual([1]);
  });

  it("Gemini 호출이 실패해도 그 시도 시간을 남긴다", async () => {
    const info = vi.spyOn(logger, "info").mockImplementation(() => undefined);
    const deps = makeDeps({ mode: "live" });
    let t = 0;
    deps.clockMs = () => t;
    deps.modelClient = () => ({
      generate: async (): Promise<ModelResult> => {
        t += 50;
        throw new Error("boom");
      },
    });
    await expect(runAiTask(aiPingTask, {}, ctx(), deps)).rejects.toThrow();
    expect(aiCallEntry(info).geminiCallMs).toBe(50);
  });

  it("inlineImageBytes: base64 길이로 원본 크기를 구한다", () => {
    const parts = [1, 2, 3, 10].map((n) => ({ inlineData: { mimeType: "image/jpeg", data: Buffer.alloc(n).toString("base64") } }));
    expect(inlineImageBytes([{ role: "user", parts: [{ text: "x" }, ...parts] }])).toBe(16);
    expect(inlineImageBytes([{ role: "user", parts: [{ text: "x" }] }])).toBeUndefined();
    expect(inlineImageBytes("text only")).toBeUndefined();
  });

  it("GenAiModelClient 는 thoughtsTokenCount 와 finishReason 을 돌려준다", async () => {
    const client = new GenAiModelClient("test-key");
    (client as unknown as { ai: unknown }).ai = {
      models: {
        generateContent: async () => ({
          text: "{}",
          candidates: [{ finishReason: "MAX_TOKENS" }],
          usageMetadata: { promptTokenCount: 1, candidatesTokenCount: 2, totalTokenCount: 10, thoughtsTokenCount: 7 },
        }),
      },
    };
    const result = await client.generate({ model: "m", contents: [], jsonSchema: {}, timeoutMs: 1000 });
    expect(result.finishReason).toBe("MAX_TOKENS");
    expect(result.usage).toMatchObject({ promptTokens: 1, outputTokens: 2, totalTokens: 10, thoughtsTokens: 7 });
  });
});
