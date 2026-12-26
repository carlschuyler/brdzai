import type { BrdzaiClient } from "./client";
import type { ActionRef, MessagePart } from "./wire";

/** One turn in the transcript. */
export interface ChatEntry {
  id: number;
  role: "user" | "assistant" | "problem";
  parts: MessagePart[];
  text?: string;
}

/** The exchange shown on screen, for this page only. */
export class ChatStore {
  entries: ChatEntry[] = [];
  busy = false;
  private nextId = 1;
  private readonly listeners: (() => void)[] = [];

  constructor(private readonly client: BrdzaiClient) {}

  onChange(f: () => void): void { this.listeners.push(f); }

  newConversation(): void {
    this.entries = [];
    this.changed();
  }

  async send(raw: string): Promise<void> {
    const text = raw.trim();
    if (text === "" || this.busy) return;
    this.add({ role: "user", parts: [], text });
    this.setBusy(true);
    const entry = this.add({ role: "assistant", parts: [] });
    try {
      await this.client.chat(text, (p) => { entry.parts.push(p); this.changed(); });
      if (entry.parts.length === 0) this.remove(entry);
    } catch (e) {
      if (entry.parts.length === 0) this.remove(entry);
      this.problem(e);
    } finally {
      this.setBusy(false);
    }
  }

  /** Runs a server action (not an open-url one); its result joins the transcript. */
  async run(action: ActionRef, input?: string): Promise<void> {
    if (this.busy) return;
    this.setBusy(true);
    try {
      const r = await this.client.act(action.id, input);
      this.add({ role: "assistant", parts: r.parts });
    } catch (e) {
      this.problem(e);
    } finally {
      this.setBusy(false);
    }
  }

  private add(e: Omit<ChatEntry, "id">): ChatEntry {
    const entry = { ...e, id: this.nextId++ };
    this.entries.push(entry);
    this.changed();
    return entry;
  }

  private remove(e: ChatEntry): void {
    this.entries = this.entries.filter((x) => x !== e);
    this.changed();
  }

  private problem(e: unknown): void {
    this.add({ role: "problem", parts: [], text: e instanceof Error ? e.message : "Something went wrong." });
  }

  private setBusy(b: boolean): void {
    this.busy = b;
    this.changed();
  }

  private changed(): void { this.listeners.forEach((f) => f()); }
}
