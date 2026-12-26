import { describe, expect, it } from "vitest";
import { SSEParser, readLines } from "../src/sse";

const parse = (lines: string[]) => {
  const out: [string, string][] = [];
  const p = new SSEParser((e, d) => out.push([e, d]));
  lines.forEach((l) => p.line(l));
  p.finish();
  return out;
};

describe("SSEParser", () => {
  it("reads events split by blank lines", () => {
    expect(parse(["event: part", 'data: {"a":1}', "", "event: done", "data: {}", ""])).toEqual([["part", '{"a":1}'], ["done", "{}"]]);
  });
  it("joins data lines, drops CR and comments, ends an event at the next event line", () => {
    expect(parse([": hi", "event: part\r", "data: a", "data: b", "event: done", "data:{}"])).toEqual([["part", "a\nb"], ["done", "{}"]]);
  });
});

describe("readLines", () => {
  it("reads lines split across chunks", async () => {
    const chunks = ["event: pa", "rt\ndata: x\n", "\nevent: done\ndata: {}"].map((s) => new TextEncoder().encode(s));
    const body = new ReadableStream<Uint8Array>({ start(c) { chunks.forEach((x) => c.enqueue(x)); c.close(); } });
    const out: [string, string][] = [];
    await readLines(body, new SSEParser((e, d) => out.push([e, d])), () => {});
    expect(out).toEqual([["part", "x"], ["done", "{}"]]);
  });
});
