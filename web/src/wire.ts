// Mirrors api/openapi.yaml. The server leaves out nulls and defaults, so every
// optional or defaulted field reads as its default when missing.

export interface ActionRef {
  id: string;
  label: string;
  isDefault: boolean;
  /** Open-url actions only: the page opens it itself. */
  url?: string;
  /** Text the user may edit before the action runs; posted back as the request's input. */
  input?: string;
}

export interface TextPart { type: "text"; text: string }

export interface CardPart {
  type: "card";
  workId: string;
  kind: string;
  title: string;
  year?: number;
  subtitle?: string;
  /** Full-size image on its CDN. Loaded directly. */
  imageUrl?: string;
  /** The same image at the requested size. */
  thumbUrl?: string;
  summary?: string;
  facts: Record<string, string>;
  notes: string[];
  actions: ActionRef[];
}

export interface ChoicesPart { type: "choices"; prompt: string; options: CardPart[] }

export interface MediaPart {
  type: "media";
  fileId: string;
  title: string;
  /** Server-relative and signed. */
  streamUrl: string;
  downloadUrl: string;
  mimeType?: string;
  sizeBytes?: number;
}

/** A part type this page doesn't know yet; shown as nothing. */
export interface UnknownPart { type: "unknown"; was: string }

export type MessagePart = TextPart | CardPart | ChoicesPart | MediaPart | UnknownPart;

export interface ActionResult { ok: boolean; parts: MessagePart[] }

/** Server-sent event names on /chat. */
export const ChatEvent = { part: "part", done: "done", error: "error" } as const;

type Json = Record<string, unknown>;

export class WireError extends Error {}

function obj(v: unknown, what: string): Json {
  if (typeof v !== "object" || v === null || Array.isArray(v)) throw new WireError(`${what}: not an object`);
  return v as Json;
}

function str(o: Json, key: string): string {
  const v = o[key];
  if (typeof v !== "string") throw new WireError(`${key}: not a string`);
  return v;
}

function optStr(o: Json, key: string): string | undefined {
  const v = o[key];
  if (v === undefined || v === null) return undefined;
  if (typeof v !== "string") throw new WireError(`${key}: not a string`);
  return v;
}

function optNum(o: Json, key: string): number | undefined {
  const v = o[key];
  if (v === undefined || v === null) return undefined;
  if (typeof v !== "number") throw new WireError(`${key}: not a number`);
  return v;
}

function list<T>(o: Json, key: string, each: (v: unknown) => T): T[] {
  const v = o[key];
  if (v === undefined || v === null) return [];
  if (!Array.isArray(v)) throw new WireError(`${key}: not a list`);
  return v.map(each);
}

export function action(v: unknown): ActionRef {
  const o = obj(v, "action");
  return { id: str(o, "id"), label: str(o, "label"), isDefault: o.isDefault === true, url: optStr(o, "url"), input: optStr(o, "input") };
}

export function card(v: unknown): CardPart {
  const o = obj(v, "card");
  const facts: Record<string, string> = {};
  if (o.facts !== undefined && o.facts !== null) {
    for (const [k, f] of Object.entries(obj(o.facts, "facts"))) {
      if (typeof f !== "string") throw new WireError(`facts.${k}: not a string`);
      facts[k] = f;
    }
  }
  return {
    type: "card",
    workId: str(o, "workId"),
    kind: str(o, "kind"),
    title: str(o, "title"),
    year: optNum(o, "year"),
    subtitle: optStr(o, "subtitle"),
    imageUrl: optStr(o, "imageUrl"),
    thumbUrl: optStr(o, "thumbUrl"),
    summary: optStr(o, "summary"),
    facts,
    notes: list(o, "notes", (n) => { if (typeof n !== "string") throw new WireError("notes: not a string"); return n; }),
    actions: list(o, "actions", action),
  };
}

export function part(v: unknown): MessagePart {
  const o = obj(v, "part");
  const type = str(o, "type");
  switch (type) {
    case "text": return { type, text: str(o, "text") };
    case "card": return card(o);
    case "choices": return { type, prompt: str(o, "prompt"), options: list(o, "options", card) };
    case "media":
      return {
        type, fileId: str(o, "fileId"), title: str(o, "title"), streamUrl: str(o, "streamUrl"),
        downloadUrl: str(o, "downloadUrl"), mimeType: optStr(o, "mimeType"), sizeBytes: optNum(o, "sizeBytes"),
      };
    default: return { type: "unknown", was: type };
  }
}

export function actionResult(v: unknown): ActionResult {
  const o = obj(v, "result");
  if (typeof o.ok !== "boolean") throw new WireError("ok: not a boolean");
  return { ok: o.ok, parts: list(o, "parts", part) };
}

export function me(v: unknown): { username: string } {
  return { username: str(obj(v, "me"), "username") };
}

/** The message of an ErrorBody, if [v] is one. */
export function errorMessage(v: unknown): string | undefined {
  try { return str(obj(v, "error"), "message"); } catch { return undefined; }
}

/** "Title (Year)", or the title alone. */
export function heading(c: { title: string; year?: number }): string {
  return c.year === undefined ? c.title : `${c.title} (${c.year})`;
}
