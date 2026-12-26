import { describe, expect, it } from "vitest";
import { actionResult, heading, part, WireError } from "../src/wire";

describe("part", () => {
  it("fills in what the server leaves out", () => {
    expect(part({ type: "card", workId: "w1", kind: "movie", title: "Dune" })).toEqual({
      type: "card", workId: "w1", kind: "movie", title: "Dune", year: undefined, subtitle: undefined, imageUrl: undefined,
      thumbUrl: undefined, summary: undefined, facts: {}, notes: [], actions: [],
    });
  });
  it("reads choices with actions", () => {
    const p = part({ type: "choices", prompt: "Which?", options: [{ type: "card", workId: "w", kind: "movie", title: "Dune", year: 2021,
      actions: [{ id: "show:w", label: "Show", isDefault: true }, { id: "imdb", label: "IMDb", url: "https://imdb.com" }] }] });
    expect(p.type === "choices" && p.options[0].actions).toEqual([
      { id: "show:w", label: "Show", isDefault: true, url: undefined, input: undefined },
      { id: "imdb", label: "IMDb", isDefault: false, url: "https://imdb.com", input: undefined },
    ]);
  });
  it("shows unknown part types as nothing, and refuses broken ones", () => {
    expect(part({ type: "map", where: 1 })).toEqual({ type: "unknown", was: "map" });
    expect(() => part({ type: "card", title: "x" })).toThrow(WireError);
  });
  it("reads action results without parts", () => {
    expect(actionResult({ ok: true })).toEqual({ ok: true, parts: [] });
  });
  it("puts the year in headings when known", () => {
    expect(heading({ title: "Dune", year: 1984 })).toBe("Dune (1984)");
    expect(heading({ title: "Dune" })).toBe("Dune");
  });
});
