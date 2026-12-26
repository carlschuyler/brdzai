import { SSEParser, readLines } from "./sse";
import { ChatEvent, actionResult, errorMessage, me, part, type ActionResult, type MessagePart } from "./wire";

export class ClientError extends Error {
  /** [status]: the HTTP status that caused it, if any. */
  constructor(message: string, readonly status?: number) { super(message); }
}

/** What answered isn't brdzai (a web page, say). */
export const NOT_BRDZAI = "That address isn't a brdzai server.";

/**
 * Talks to the brdzai server this page came from. The sign-in is a cookie the page can't read,
 * which the browser sends with every call; images and media links load without it.
 */
export class BrdzaiClient {
  /** [imageSize]: longest side, in pixels, wanted for card pictures. */
  constructor(private readonly imageSize: number, private readonly fetcher: typeof fetch = (i, o) => fetch(i, o)) {}

  /** Sends [text]; calls [onPart] as parts arrive. */
  async chat(text: string, onPart: (p: MessagePart) => void): Promise<void> {
    const r = await this.call("chat", {
      method: "POST",
      headers: { "Content-Type": "application/json", Accept: "text/event-stream" },
      body: JSON.stringify({ text, imageSize: this.imageSize }),
    });
    check(r);
    if (!r.body) throw new ClientError("No answer from the server.");
    let error: string | undefined;
    const events: [string, string][] = [];
    const parser = new SSEParser((e, d) => events.push([e, d]));
    await readLines(r.body, parser, () => {
      for (const [event, data] of events.splice(0)) {
        if (event === ChatEvent.part) onPart(part(JSON.parse(data)));
        else if (event === ChatEvent.error) error = errorMessage(parseOrNull(data)) ?? "Something went wrong.";
      }
    });
    if (error !== undefined) throw new ClientError(error);
  }

  async act(actionId: string, input?: string): Promise<ActionResult> {
    const r = await this.call("actions/" + encodeURIComponent(actionId), {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ input, imageSize: this.imageSize }),
    });
    check(r);
    return actionResult(await r.json());
  }

  /** Who is signed in; throws if the server doesn't answer or the sign-in is no good. */
  async me(): Promise<string> {
    const r = await this.call("auth/me", { method: "GET" });
    check(r);
    return reply(r, me).then((m) => m.username);
  }

  /** Revokes the sign-in on the server; the browser drops the cookie. */
  async signOut(): Promise<void> {
    check(await this.call("auth/sign-out", { method: "POST" }));
  }

  /** Signs in with username and password; returns the username. */
  async signIn(username: string, password: string, device: string): Promise<string> {
    const r = await this.call("auth/web-sign-in", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ username, password, device }),
    });
    switch (r.status) {
      case 200: return reply(r, me).then((m) => m.username);
      case 404: case 405: throw new ClientError(NOT_BRDZAI);
      case 400: case 401: case 503:
        throw new ClientError(errorMessage(await r.json().catch(() => null)) ?? `Couldn't sign in (${r.status}).`);
      default: throw new ClientError(`The server answered with an error (${r.status}).`);
    }
  }

  private async call(path: string, init: RequestInit): Promise<Response> {
    try {
      return await this.fetcher("/" + path, { ...init, credentials: "same-origin" });
    } catch {
      throw new ClientError("Can't reach the server.");
    }
  }
}

function check(r: Response): void {
  if (r.ok) return;
  switch (r.status) {
    case 401: throw new ClientError("You're signed out. Sign in again in Settings.", r.status);
    case 503: throw new ClientError("The server can't check your sign-in right now. Try again shortly.", r.status);
    default: throw new ClientError(`The server answered with an error (${r.status}).`, r.status);
  }
}

/** brdzai's JSON reply; anything else means what answered isn't brdzai. */
async function reply<T>(r: Response, read: (v: unknown) => T): Promise<T> {
  try { return read(await r.json()); } catch { throw new ClientError(NOT_BRDZAI); }
}

function parseOrNull(s: string): unknown {
  try { return JSON.parse(s); } catch { return null; }
}
