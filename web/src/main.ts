import "./style.css";
import { BrdzaiClient, ClientError } from "./client";
import { h, icons } from "./dom";
import { IMAGE_HEIGHT, partView, type PartContext } from "./parts";
import { ChatStore, type ChatEntry } from "./store";

const client = new BrdzaiClient(Math.round(IMAGE_HEIGHT * (window.devicePixelRatio || 1)));
const store = new ChatStore(client);

const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const transcript = $<HTMLElement>("transcript");
const form = $<HTMLFormElement>("input");
const search = $<HTMLInputElement>("search");
const sendButton = $<HTMLButtonElement>("send");
const newButton = $<HTMLButtonElement>("new");
const settingsButton = $<HTMLButtonElement>("open-settings");

newButton.append(icons.compose());
settingsButton.append(icons.gear());
sendButton.append(icons.send());

// --- Transcript ---------------------------------------------------------------------------------

const ctx: PartContext = { store, askInput };
/** Rendered entries by id, with how many of their parts are shown. */
const shown = new Map<number, { el: HTMLElement; parts: number }>();
const empty = h("p", { class: "empty" }, "Type a title, a name, or an IMDb, ISBN or Amazon id.");
const spinner = h("div", { class: "spinner", role: "progressbar", "aria-label": "Working" });

function entryView(e: ChatEntry): HTMLElement {
  switch (e.role) {
    case "user": return h("div", { class: "entry user" }, h("span", { class: "bubble" }, e.text ?? ""));
    case "problem": return h("div", { class: "entry problem" }, icons.warning(), h("span", {}, e.text ?? ""));
    case "assistant": return h("div", { class: "entry assistant" });
  }
}

function render(): void {
  const ids = new Set(store.entries.map((e) => e.id));
  for (const [id, s] of shown) if (!ids.has(id)) { s.el.remove(); shown.delete(id); }
  let added: HTMLElement | undefined;
  for (const e of store.entries) {
    let s = shown.get(e.id);
    if (!s) {
      s = { el: entryView(e), parts: 0 };
      shown.set(e.id, s);
      transcript.insertBefore(s.el, spinner.isConnected ? spinner : null);
      added = s.el;
    }
    for (; s.parts < e.parts.length; s.parts++) {
      const v = partView(e.parts[s.parts], ctx);
      if (v) s.el.append(v);
    }
  }
  if (store.entries.length === 0) transcript.prepend(empty); else empty.remove();
  if (store.busy) transcript.append(spinner); else spinner.remove();
  transcript.querySelectorAll("button").forEach((b) => { b.disabled = store.busy; });
  newButton.disabled = store.entries.length === 0;
  updateSend();
  added?.scrollIntoView({ behavior: "smooth", block: "start" });
}

function updateSend(): void {
  sendButton.disabled = search.value.trim() === "" || store.busy;
}

store.onChange(render);
search.addEventListener("input", updateSend);
form.addEventListener("submit", (e) => {
  e.preventDefault();
  if (sendButton.disabled) return;
  const text = search.value;
  search.value = "";
  void store.send(text);
});
newButton.addEventListener("click", () => store.newConversation());

// --- An action's text, edited before it runs -------------------------------------------------------

const inputDialog = $<HTMLDialogElement>("action-input");
const inputTitle = $<HTMLElement>("action-input-title");
const inputText = $<HTMLInputElement>("action-input-text");

function askInput(label: string, text: string): Promise<string | null> {
  inputTitle.textContent = label;
  inputText.value = text;
  inputDialog.returnValue = "";
  inputDialog.showModal();
  inputText.select();
  return new Promise((resolve) => {
    inputDialog.addEventListener("close", () => resolve(inputDialog.returnValue === "add" ? inputText.value : null), { once: true });
  });
}

// --- Settings ------------------------------------------------------------------------------------

const settings = $<HTMLDialogElement>("settings");
const account = $<HTMLElement>("account");
const status = $<HTMLElement>("status");
let username: string | null = null;
let busy = false;

settingsButton.addEventListener("click", () => settings.showModal());
$<HTMLButtonElement>("close-settings").addEventListener("click", () => settings.close());
// A click on the backdrop (outside the panel) closes it, as a tap outside a sheet does.
settings.addEventListener("click", (e) => { if (e.target === settings) settings.close(); });

function setStatus(text: string | null): void {
  status.textContent = text ?? "";
  status.hidden = text === null;
}

function renderAccount(): void {
  account.replaceChildren();
  if (username !== null) {
    account.append(
      h("p", {}, `Signed in as ${username}.`),
      h("div", { class: "row" },
        h("button", { class: "bordered", disabled: busy, onclick: () => void check() }, busy ? "Checking…" : "Check connection"),
        h("button", { class: "bordered destructive", disabled: busy, onclick: () => void signOut() }, "Sign out"),
      ),
    );
    return;
  }
  const user = h("input", { type: "text", name: "username", autocomplete: "username", autocapitalize: "off", autocorrect: "off", spellcheck: "false", required: true, placeholder: "Username", "aria-label": "Username" }) as HTMLInputElement;
  const pw = h("input", { type: "password", name: "password", autocomplete: "current-password", required: true, placeholder: "Password", "aria-label": "Password" }) as HTMLInputElement;
  const submit = h("button", { type: "submit", class: "prominent", disabled: true }, busy ? "Signing in…" : "Sign in") as HTMLButtonElement;
  const ready = () => { submit.disabled = busy || user.value.trim() === "" || pw.value === ""; };
  user.addEventListener("input", ready);
  pw.addEventListener("input", ready);
  const f = h("form", { class: "sign-in" }, user, pw, submit) as HTMLFormElement;
  f.addEventListener("submit", (e) => { e.preventDefault(); if (!submit.disabled) void signIn(user.value.trim(), pw.value); });
  account.append(f);
}

async function withBusy(f: () => Promise<void>): Promise<void> {
  if (busy) return;
  busy = true;
  renderAccount();
  try { await f(); } finally { busy = false; renderAccount(); }
}

const message = (e: unknown) => (e instanceof ClientError ? e.message : "Something went wrong.");

/** Sign in; on a phone, close Settings once signed in. */
function signIn(name: string, password: string): Promise<void> {
  return withBusy(async () => {
    try {
      username = await client.signIn(name, password, "brdzai on the web");
      setStatus(null);
      if (window.matchMedia("(max-width: 899px)").matches) settings.close();
      search.focus();
    } catch (e) {
      setStatus(message(e));
    }
  });
}

function signOut(): Promise<void> {
  return withBusy(async () => {
    try { await client.signOut(); } catch { /* signed out here either way */ }
    username = null;
    setStatus("Signed out.");
  });
}

function check(): Promise<void> {
  return withBusy(async () => {
    try { setStatus(`Connected as ${await client.me()}.`); } catch (e) { setStatus(message(e)); }
  });
}

// --- Start ---------------------------------------------------------------------------------------

render();
renderAccount();
client.me().then(
  (who) => { username = who; renderAccount(); search.focus(); },
  (e) => {
    // Not signed in: Settings opens, as the app does on first launch. Anything else: say so there.
    if (!(e instanceof ClientError && e.status === 401)) setStatus(message(e));
    renderAccount();
    settings.showModal();
  },
);
