/* Add recipe: one card for ideas, recipe links, and reels. Every link typed
 * on the card is pinned under it as a slip, sorted the way the server sorts
 * them (ai::route_prompt): a Facebook or Instagram video is read from the
 * video, and its slip names the parts ticked under Video options; any other
 * link is a page for the recipe model. The slips only mirror the textarea,
 * which stays the one field posted, so "remove" edits the text. The video
 * options and the button's import wording show only while the card links a
 * video. Without JavaScript no slips appear and the video options always
 * show. */
namespace Recipes {
  interface CardLink {
    /** The link as typed, without the punctuation around it. */
    text: string;
    host: string;
    path: string;
    video: boolean;
  }

  const FACEBOOK = /^(www\.|m\.)?facebook\.com$/;
  const FB_WATCH = /^(www\.)?fb\.watch$/;
  const INSTAGRAM = /^(www\.|m\.)?instagram\.com$/;

  interface ParsedLink {
    host: string;
    path: string;
    video: boolean;
    canonical: string;
  }

  function scalarCount(text: string): number {
    let n = 0;
    for (let i = 0; i < text.length; i += 1) {
      const c = text.charCodeAt(i);
      if (c >= 0xd800 && c <= 0xdbff && i + 1 < text.length) {
        const next = text.charCodeAt(i + 1);
        if (next >= 0xdc00 && next <= 0xdfff) i += 1;
      }
      n += 1;
    }
    return n;
  }

  function hexByte(byte: number): string {
    const hex = "0123456789ABCDEF";
    return "%" + hex.charAt((byte >> 4) & 15) + hex.charAt(byte & 15);
  }

  function utf8Bytes(code: number): string {
    if (code < 0x80) return hexByte(code);
    if (code < 0x800) return hexByte(0xc0 | (code >> 6)) + hexByte(0x80 | (code & 0x3f));
    if (code < 0x10000) {
      return hexByte(0xe0 | (code >> 12)) + hexByte(0x80 | ((code >> 6) & 0x3f)) + hexByte(0x80 | (code & 0x3f));
    }
    return hexByte(0xf0 | (code >> 18)) + hexByte(0x80 | ((code >> 12) & 0x3f))
      + hexByte(0x80 | ((code >> 6) & 0x3f)) + hexByte(0x80 | (code & 0x3f));
  }

  /** The WHATWG URL path bytes Rust's url crate keeps for a social link. */
  function encodePath(path: string): string {
    let out = "";
    for (let i = 0; i < path.length; i += 1) {
      let code = path.charCodeAt(i);
      if (code >= 0xd800 && code <= 0xdbff && i + 1 < path.length) {
        const next = path.charCodeAt(i + 1);
        if (next >= 0xdc00 && next <= 0xdfff) {
          code = 0x10000 + ((code - 0xd800) << 10) + (next - 0xdc00);
          i += 1;
        }
      }
      if (code > 0x7f) {
        out += utf8Bytes(code);
      } else if (code <= 0x20 || code === 0x7f || "\"#<>?`{}".indexOf(String.fromCharCode(code)) >= 0) {
        out += hexByte(code);
      } else {
        out += String.fromCharCode(code);
      }
    }
    return out;
  }

  function queryBytes(text: string): number[] {
    const out: number[] = [];
    for (let i = 0; i < text.length; i += 1) {
      const ch = text.charAt(i);
      if (ch === "+") {
        out.push(32);
        continue;
      }
      if (ch === "%" && i + 2 < text.length && /^[0-9a-fA-F]{2}$/.test(text.substring(i + 1, i + 3))) {
        out.push(parseInt(text.substring(i + 1, i + 3), 16));
        i += 2;
        continue;
      }
      let code = text.charCodeAt(i);
      if (code >= 0xd800 && code <= 0xdbff && i + 1 < text.length) {
        const next = text.charCodeAt(i + 1);
        if (next >= 0xdc00 && next <= 0xdfff) {
          code = 0x10000 + ((code - 0xd800) << 10) + (next - 0xdc00);
          i += 1;
        }
      }
      if (code < 0x80) {
        out.push(code);
      } else {
        const encoded = utf8Bytes(code).split("%");
        for (let at = 1; at < encoded.length; at += 1) out.push(parseInt(encoded[at], 16));
      }
    }
    return out;
  }

  function bytesMatch(bytes: number[], expected: string): boolean {
    if (bytes.length !== expected.length) return false;
    for (let i = 0; i < bytes.length; i += 1) {
      if (bytes[i] !== expected.charCodeAt(i)) return false;
    }
    return true;
  }

  /** The `?v=` id Rust keeps on a Facebook /watch link, or "". */
  function watchId(clsHost: string, path: string, query: string): string {
    if (!FACEBOOK.test(clsHost) || path.toLowerCase().indexOf("/watch") < 0) return "";
    const pairs = query.split("&");
    for (let i = 0; i < pairs.length; i += 1) {
      const pair = pairs[i];
      const eq = pair.indexOf("=");
      const key = eq >= 0 ? pair.substring(0, eq) : pair;
      const value = eq >= 0 ? pair.substring(eq + 1) : "";
      if (!bytesMatch(queryBytes(key), "v")) continue;
      const bytes = queryBytes(value);
      if (bytes.length < 1 || bytes.length > 100) continue;
      let okay = true;
      let id = "";
      for (let j = 0; j < bytes.length; j += 1) {
        const b = bytes[j];
        const allowed = (b >= 48 && b <= 57) || (b >= 65 && b <= 90) || (b >= 97 && b <= 122) || b === 45 || b === 95;
        if (!allowed) {
          okay = false;
          break;
        }
        id += String.fromCharCode(b);
      }
      if (okay) return "?v=" + id;
    }
    return "";
  }

  /** Parses a video link the way `mediatext.canonical_social_url` accepts it. */
  function parseSocial(raw: string): ParsedLink | null {
    if (scalarCount(raw) > 2000 || raw.indexOf("https://") !== 0) return null;
    let rest = raw.substring(8);
    let authEnd = 0;
    while (authEnd < rest.length) {
      const ch = rest.charAt(authEnd);
      if (ch === "/" || ch === "\\" || ch === "?" || ch === "#") break;
      authEnd += 1;
    }
    const auth = rest.substring(0, authEnd);
    let tail = rest.substring(authEnd);
    let hostPort = auth;
    const at = auth.lastIndexOf("@");
    if (at >= 0) {
      const userinfo = auth.substring(0, at);
      if (userinfo !== "" && userinfo !== ":") return null;
      hostPort = auth.substring(at + 1);
    }
    let host = hostPort;
    const colon = hostPort.indexOf(":");
    if (colon >= 0) {
      const port = hostPort.substring(colon + 1);
      if (port.indexOf(":") >= 0) return null;
      host = hostPort.substring(0, colon);
      if (port !== "") {
        if (!/^[0-9]+$/.test(port)) return null;
        const trimmed = port.replace(/^0+/, "");
        const value = trimmed === "" ? 0 : (trimmed.length > 5 ? 999999 : parseInt(trimmed, 10));
        if (value > 65535 || value !== 443) return null;
      }
    }
    const hostLower = host.toLowerCase();
    if (!hostLower) return null;
    let query = "";
    let qpos = -1;
    let fpos = -1;
    for (let i = 0; i < tail.length; i += 1) {
      const ch = tail.charAt(i);
      if (ch === "?") { qpos = i; break; }
      if (ch === "#") { fpos = i; break; }
    }
    if (fpos >= 0 && (qpos < 0 || fpos < qpos)) {
      tail = tail.substring(0, fpos);
    } else if (qpos >= 0) {
      query = tail.substring(qpos + 1);
      tail = tail.substring(0, qpos);
      const hash = query.indexOf("#");
      if (hash >= 0) query = query.substring(0, hash);
    }
    let path = tail.replace(/\\/g, "/");
    if (!path) path = "/";
    else if (path.charAt(0) !== "/") path = "/" + path;
    const encPath = encodePath(path);
    const clsHost = hostLower.replace(/\.+$/, "");
    const lower = encPath.toLowerCase();
    let valid = false;
    if (FACEBOOK.test(clsHost)) {
      valid = lower.indexOf("/reel/") >= 0 || lower.indexOf("/reels/") >= 0 || lower.indexOf("/watch") >= 0
        || lower.indexOf("/videos/") >= 0 || lower.indexOf("/share/") >= 0;
    } else if (FB_WATCH.test(clsHost)) {
      valid = lower.replace(/\//g, "") !== "";
    } else if (INSTAGRAM.test(clsHost)) {
      valid = lower.indexOf("/p/") >= 0 || lower.indexOf("/reel/") >= 0 || lower.indexOf("/reels/") >= 0 || lower.indexOf("/tv/") >= 0;
    }
    if (!valid) return null;
    const watch = watchId(clsHost, encPath, query);
    return { host: clsHost, path: encPath, video: true, canonical: "https://" + hostLower + encPath + watch };
  }

  /** The word without the punctuation around it, as `ai::prompt_link` reads it. */
  function stripLink(word: string): string {
    return word.replace(/^[(<"']+/, "").replace(/[,.);>"'!?]+$/, "");
  }

  /** The links in `text`, in order, each once. */
  function cardLinks(text: string): CardLink[] {
    const links: CardLink[] = [];
    const seen: { [key: string]: boolean } = {};
    each(text.split(/\s+/), (word) => {
      const link = stripLink(word);
      if (link.indexOf("http://") !== 0 && link.indexOf("https://") !== 0) return;
      const parsed = parseSocial(link);
      if (parsed) {
        if (seen[parsed.canonical]) return;
        seen[parsed.canonical] = true;
        links.push({ text: link, host: parsed.host, path: parsed.path, video: true });
        return;
      }
      if (seen[link]) return;
      seen[link] = true;
      const parts = /^(https?):\/\/([^\/?#]*)([^?#]*)/.exec(link);
      const authority = parts ? parts[2] : "";
      const host = authority.toLowerCase().replace(/^.*@/, "").replace(/:\d*$/, "").replace(/\.+$/, "");
      const path = parts ? parts[3].replace(/\\/g, "/") : "";
      links.push({ text: link, host: host, path: path, video: false });
    });
    return links;
  }

  function site(host: string): string {
    return INSTAGRAM.test(host) ? "Instagram" : "Facebook";
  }

  function shorten(text: string): string {
    return text.length > 60 ? text.slice(0, 59) + "…" : text;
  }

  function slipButton(label: string, attribute: string, value: string): HTMLButtonElement {
    const button = el("button", null, label) as HTMLButtonElement;
    button.type = "button";
    button.setAttribute(attribute, value);
    return button;
  }

  /** The ticked Video options, by name. */
  function channels(card: HTMLElement): string[] {
    const ticked: string[] = [];
    each(card.querySelectorAll("[data-channel]"), (box) => {
      if ((box as HTMLInputElement).checked) ticked.push(box.getAttribute("data-channel") || "");
    });
    return ticked;
  }

  function slip(link: CardLink, what: string, refused: boolean): HTMLElement {
    const node = el("div", "link-slip" + (link.video ? " is-video" : " is-page") + (refused ? " is-refused" : ""));
    const path = link.path.replace(/\/+$/, "");
    if (link.video) {
      const kind = /\/reels?\//i.test(link.path) ? "Reel" : "Video";
      node.appendChild(el("span", "link-slip-kind", kind + " · " + site(link.host)));
      node.appendChild(el("span", "link-slip-url", shorten(path || link.host)));
    } else {
      node.appendChild(el("span", "link-slip-kind", "Page · " + link.host.replace(/^www\./, "")));
      node.appendChild(el("span", "link-slip-url", shorten(path || "/")));
    }
    node.appendChild(el("span", "link-slip-what", what));
    const actions = el("span", "link-slip-actions");
    if (link.video) actions.appendChild(slipButton("change", "data-slip-options", ""));
    const remove = slipButton("remove", "data-slip-remove", link.text);
    remove.setAttribute("aria-label", "Remove " + link.text + " from the card");
    actions.appendChild(remove);
    node.appendChild(actions);
    return node;
  }

  function update(card: HTMLElement): void {
    const input = card.querySelector("textarea[name=prompt]") as HTMLTextAreaElement | null;
    const slips = card.querySelector("[data-link-slips]") as HTMLElement | null;
    const options = card.querySelector("[data-video-options]") as HTMLElement | null;
    const form = card.querySelector("form");
    const submit = card.querySelector("[data-add-submit]") as HTMLElement | null;
    if (!input || !slips || !options || !form || !submit) return;
    const links = cardLinks(input.value);
    const ticked = channels(card);
    let videos = 0;
    each(links, (link) => { if (link.video) videos += 1; });
    // Rebuild only when something shown changed, so the live region stays
    // quiet while the cook types prose.
    const shown = ticked.join(",") + "\n" + links.map((link) => link.text).join("\n");
    if (slips.getAttribute("data-shown") !== shown) {
      slips.setAttribute("data-shown", shown);
      clear(slips);
      const pageNote = slips.getAttribute("data-page-note") || "";
      each(links, (link) => {
        if (!link.video) slips.appendChild(slip(link, pageNote, false));
        else if (videos > 1) slips.appendChild(slip(link, "one video per recipe: keep one", true));
        else if (!ticked.length) slips.appendChild(slip(link, "nothing ticked to read", true));
        else slips.appendChild(slip(link, ticked.join(" · "), false));
      });
      slips.hidden = links.length === 0;
    }
    options.hidden = videos === 0;
    // The button and busy wording follow what the card starts.
    if (!submit.getAttribute("data-research-label")) submit.setAttribute("data-research-label", submit.textContent || "");
    if (!form.getAttribute("data-research-busy-label")) form.setAttribute("data-research-busy-label", form.getAttribute("data-busy-label") || "");
    const mode = videos ? "data-video-" : "data-research-";
    submit.textContent = submit.getAttribute(mode + "label");
    form.setAttribute("data-busy-label", form.getAttribute(mode + "busy-label") || "");
  }

  /** Drops every word that is the link `text`, and nothing else: a longer
   * link that starts with the same text stays whole. */
  function removeLink(card: HTMLElement, text: string): void {
    const input = card.querySelector("textarea[name=prompt]") as HTMLTextAreaElement | null;
    if (!input || !text) return;
    // Split keeping the whitespace, so lines and spacing elsewhere survive.
    const words = input.value.split(/(\s+)/);
    each(words, (word, index) => { if (stripLink(word) === text) words[index] = ""; });
    input.value = words.join("").replace(/[ \t]{2,}/g, " ").replace(/^[ \t]+|[ \t]+$/g, "");
    update(card);
    input.focus();
  }

  function openOptions(card: HTMLElement): void {
    const details = card.querySelector("[data-video-options] details") as HTMLElement | null;
    if (!details) return;
    details.setAttribute("open", "");
    const summary = details.querySelector("summary");
    if (summary) {
      summary.focus();
      if (summary.scrollIntoView) summary.scrollIntoView(false);
    }
  }

  onPage((root) => {
    each(within(root, "[data-add-recipe]"), (card) => {
      if (!firstTime(card, "add-recipe")) return;
      const input = card.querySelector("textarea[name=prompt]");
      const refresh = () => update(card);
      if (input) {
        input.addEventListener("input", refresh);
        // Older Kindle browsers send no input event.
        input.addEventListener("keyup", refresh);
      }
      card.addEventListener("change", refresh);
      card.addEventListener("click", (event) => {
        const remove = closest(event.target, "[data-slip-remove]");
        if (remove) removeLink(card, remove.getAttribute("data-slip-remove") || "");
        else if (closest(event.target, "[data-slip-options]")) openOptions(card);
      });
      update(card);
    });
  });
}
