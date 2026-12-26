/**
 * Server-sent events, fed one line at a time. An event ends at a blank line,
 * or when the next `event:` line starts, or at [finish].
 */
export class SSEParser {
  private event: string | undefined;
  private data: string[] = [];

  constructor(private readonly emit: (event: string, data: string) => void) {}

  line(raw: string): void {
    const line = raw.endsWith("\r") ? raw.slice(0, -1) : raw;
    if (line === "") { this.flush(); return; }
    if (line.startsWith(":")) return; // comment
    const colon = line.indexOf(":");
    const field = colon < 0 ? line : line.slice(0, colon);
    let value = colon < 0 ? "" : line.slice(colon + 1);
    if (value.startsWith(" ")) value = value.slice(1);
    if (field === "event") { this.flush(); this.event = value; }
    else if (field === "data") this.data.push(value);
  }

  finish(): void { this.flush(); }

  private flush(): void {
    if (this.event !== undefined || this.data.length > 0) this.emit(this.event ?? "message", this.data.join("\n"));
    this.event = undefined;
    this.data = [];
  }
}

/** Feeds [body]'s lines to [parser] as they arrive, then finishes it. */
export async function readLines(body: ReadableStream<Uint8Array>, parser: SSEParser, after: () => Promise<void> | void): Promise<void> {
  const reader = body.getReader();
  const decoder = new TextDecoder();
  let rest = "";
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    rest += decoder.decode(value, { stream: true });
    const lines = rest.split("\n");
    rest = lines.pop()!;
    for (const l of lines) parser.line(l);
    await after();
  }
  rest += decoder.decode();
  if (rest !== "") parser.line(rest);
  parser.finish();
  await after();
}
