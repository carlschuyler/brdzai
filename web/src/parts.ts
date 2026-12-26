import { h, icons } from "./dom";
import type { ChatStore } from "./store";
import { heading, type ActionRef, type CardPart, type ChoicesPart, type MediaPart, type MessagePart } from "./wire";

/** Card picture height in CSS pixels; the server is asked for this many device pixels. */
export const IMAGE_HEIGHT = 150;

/** Asks for an action's text before it runs (e.g. "Title (Year)"); resolves to null on Cancel. */
export type AskInput = (label: string, text: string) => Promise<string | null>;

export interface PartContext { store: ChatStore; askInput: AskInput }

export function partView(p: MessagePart, ctx: PartContext): HTMLElement | null {
  switch (p.type) {
    case "text": return h("p", { class: "text" }, p.text);
    case "card": return cardView(p, ctx);
    case "choices": return choicesView(p, ctx);
    case "media": return mediaView(p);
    default: return null;
  }
}

/** A picture loaded straight from its CDN, or a placeholder. */
function poster(url: string | undefined, size: "card" | "choice"): HTMLElement {
  const box = h("div", { class: `poster ${size}` }, icons.film());
  if (url) {
    const img = h("img", { src: url, alt: "", loading: "lazy" }) as HTMLImageElement;
    img.addEventListener("load", () => box.classList.add("loaded"));
    box.append(img);
  }
  return box;
}

function cardView(c: CardPart, ctx: PartContext): HTMLElement {
  return h("div", { class: "card" },
    h("div", { class: "card-top" },
      c.thumbUrl !== undefined && poster(c.thumbUrl, "card"),
      h("div", { class: "card-info" },
        h("div", { class: "card-title" }, heading(c)),
        c.subtitle !== undefined && h("div", { class: "subtitle" }, c.subtitle),
        ...Object.keys(c.facts).sort().map((k) => h("div", { class: "caption" }, `${k}: ${c.facts[k]}`)),
        ...c.notes.map((n) => h("div", { class: "caption secondary" }, n)),
      ),
    ),
    c.summary !== undefined && h("p", { class: "summary" }, c.summary),
    actionButtons(c.actions, ctx),
  );
}

function choicesView(ch: ChoicesPart, ctx: PartContext): HTMLElement {
  return h("div", { class: "choices" },
    h("div", { class: "prompt" }, ch.prompt),
    ...ch.options.map((o) => h("button", {
      class: "choice",
      onclick: () => {
        const a = o.actions.find((x) => x.isDefault) ?? o.actions[0];
        if (a) void ctx.store.run(a);
      },
    },
      poster(o.thumbUrl, "choice"),
      h("span", { class: "choice-text" },
        h("span", {}, heading(o)),
        o.notes[0] !== undefined && h("span", { class: "caption secondary" }, o.notes[0]),
      ),
      h("span", { class: "chevron" }, icons.chevron()),
    )),
  );
}

/** A card's actions: links open in a new tab; ones with input let you edit it first; the rest run on the server. */
function actionButtons(actions: ActionRef[], ctx: PartContext): HTMLElement | null {
  if (actions.length === 0) return null;
  const perform = async (a: ActionRef) => {
    if (a.url) { window.open(a.url, "_blank", "noopener"); return; }
    if (a.input !== undefined) {
      const text = await ctx.askInput(a.label, a.input);
      if (text !== null && text.trim() !== "") void ctx.store.run(a, text);
      return;
    }
    void ctx.store.run(a);
  };
  return h("div", { class: "actions" },
    ...actions.map((a) => h("button", { class: a.isDefault ? "prominent" : "bordered", onclick: () => void perform(a) }, a.label)));
}

function mediaView(m: MediaPart): HTMLElement {
  return h("div", { class: "media" },
    h("span", { class: "media-title" }, m.title),
    h("a", { href: m.streamUrl, target: "_blank", rel: "noopener" }, "Play"),
    h("a", { href: m.downloadUrl }, "Download"),
  );
}
