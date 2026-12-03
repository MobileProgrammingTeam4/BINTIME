import { existsSync, readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

/**
 * 원스토어 반려 대응(docs/PRIVACY-DECISIONS.md): 처리방침·약관을 Hosting 의 /privacy, /terms 로 게시한다.
 * 파일이 있고, 문서의 「게시 전 확인 목록」 상자와 외부 스크립트가 들어가지 않았는지만 본다.
 * 실제 게시 여부와 주소 응답은 이 테스트로 대신하지 않는다.
 */
const root = new URL("../../", import.meta.url);
const read = (path: string) => readFileSync(new URL(path, root), "utf8");
const hosting = JSON.parse(read("firebase.json")).hosting as { public: string; trailingSlash?: boolean };

const pages = [
  { path: "privacy", source: "docs/PRIVACY-POLICY-DRAFT.md", other: "/terms" },
  { path: "terms", source: "docs/TERMS-OF-SERVICE.md", other: "/privacy" },
];

describe("처리방침·약관 공개 페이지", () => {
  it("/privacy 와 /terms 가 슬래시 없이 디렉터리 index 로 열린다", () => {
    expect(hosting.trailingSlash).toBe(false);
  });

  for (const page of pages) {
    describe(`/${page.path}`, () => {
      const file = `${hosting.public}/${page.path}/index.html`;

      it("index.html 이 있고 한국어 HTML 문서다", () => {
        expect(existsSync(new URL(file, root))).toBe(true);
        const html = read(file);
        expect(html).toMatch(/^<!DOCTYPE html>/);
        expect(html).toContain('<html lang="ko">');
        expect(html).toContain('name="viewport"');
      });

      it("게시 전 확인 목록 상자와 체크 칸이 들어가지 않았다", () => {
        const html = read(file);
        expect(html).not.toContain("게시 전 확인");
        expect(html).not.toContain("[ ]");
        expect(html).not.toContain("<!--");
        // 원문 마크다운에는 상자가 있으므로, 원문과 같은 문장을 옮기다 상자까지 옮기지 않았는지 확인한다.
        expect(read(page.source)).toContain("게시 전 확인 목록");
      });

      it("외부 스크립트·폰트·추적 코드가 없다", () => {
        const html = read(file);
        expect(html).not.toMatch(/<script|<link|<iframe|@import|url\(/i);
      });

      it("다른 문서로 링크하고 연락처와 시행일(방침 게시일 2026-12-03)을 적는다", () => {
        const html = read(file);
        expect(html).toContain(`href="${page.other}"`);
        expect(html).toContain("bin-time@googlegroups.com");
        expect(html).toContain("<code>2026-12-03</code>");
        expect(html).not.toContain("[방침 게시일]");
      });
    });
  }
});
