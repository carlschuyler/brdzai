import { describe, expect, it } from "vitest";
import { BrdzaiClient, ClientError, NOT_BRDZAI } from "../src/client";
import type { MessagePart } from "../src/wire";

const respond = (status: number, body: string, type = "application/json") =>
  async () => new Response(body, { status, headers: { "Content-Type": type } });

const sse = (events: [string, string][]) => events.map(([e, d]) => `event: ${e}\ndata: ${d}\n\n`).join("");

describe("BrdzaiClient", () => {
  it("streams chat parts and asks for the picture size", async () => {
    let sent: RequestInit | undefined;
    const c = new BrdzaiClient(450, async (_url, init) => {
      sent = init;
      return new Response(sse([["part", '{"type":"text","text":"hi"}'], ["done", "{}"]]), { headers: { "Content-Type": "text/event-stream" } });
    });
    const parts: MessagePart[] = [];
    await c.chat("dune", (p) => parts.push(p));
    expect(parts).toEqual([{ type: "text", text: "hi" }]);
    expect(JSON.parse(sent!.body as string)).toEqual({ text: "dune", imageSize: 450 });
    expect(sent!.credentials).toBe("same-origin");
  });
  it("throws the error event's message after the parts before it", async () => {
    const c = new BrdzaiClient(300, respond(200, sse([["part", '{"type":"text","text":"a"}'], ["error", '{"message":"Something went wrong."}']]), "text/event-stream"));
    const parts: MessagePart[] = [];
    await expect(c.chat("x", (p) => parts.push(p))).rejects.toThrow("Something went wrong.");
    expect(parts.length).toBe(1);
  });
  it("says signed out on 401 and try again on 503", async () => {
    await expect(new BrdzaiClient(300, respond(401, "{}")).me()).rejects.toMatchObject({ status: 401, message: "You're signed out. Sign in again in Settings." });
    await expect(new BrdzaiClient(300, respond(503, "{}")).act("a")).rejects.toThrow("The server can't check your sign-in right now. Try again shortly.");
  });
  it("can't reach the server", async () => {
    await expect(new BrdzaiClient(300, async () => { throw new TypeError("Failed to fetch"); }).me()).rejects.toThrow("Can't reach the server.");
  });
  it("signs in, or says why not", async () => {
    expect(await new BrdzaiClient(300, respond(200, '{"username":"alice"}')).signIn("alice", "pw", "web")).toBe("alice");
    await expect(new BrdzaiClient(300, respond(401, '{"message":"Wrong username or password."}')).signIn("a", "b", "web")).rejects.toThrow("Wrong username or password.");
    await expect(new BrdzaiClient(300, respond(404, "<html>")).signIn("a", "b", "web")).rejects.toThrow(NOT_BRDZAI);
    await expect(new BrdzaiClient(300, respond(200, "<html>", "text/html")).signIn("a", "b", "web")).rejects.toBeInstanceOf(ClientError);
  });
});
