/* Recipe chat: the thread opens scrolled to its latest message, and Enter
 * sends the question (Shift+Enter starts a new line). The drawer, the
 * question form, and the pending-answer poll are plain htmx attributes in
 * recipe_chat.html, so the chat also works without this script: with htmx
 * the forms and the poll get just the #recipe-chat fragment back.
 *
 * With htmx, asking appends the question and a pending answer at once and
 * clears the box once htmx has collected the form's parameters (in
 * htmx:beforeRequest), so the question shows before the server answers. A
 * swap from the ask form focuses the new question box when it is enabled.
 *
 * The chat is a <details>; opening or closing it is posted to the server, so
 * it stays that way on the next page.
 *
 * Expand pops the drawer out into a dialog over the blurred page: the
 * drawer itself moves into an overlay, with a placeholder where it was, so
 * the drawer's own swaps (#recipe-chat) land in the dialog. It stays popped
 * out across a swap of the same recipe (Keep as note, Deny, the poll), and
 * goes back on Close, Escape, a click outside it, or Accept, since the card
 * changed. */
namespace Recipes {
  let expandedFor = "";
  let overlay: HTMLElement | null = null;
  let placeholder: Comment | null = null;
  // htmx 1.9 does not put the request element on the swap/afterRequest
  // details, so an ask request remembers its form until its response lands.
  let pendingAskForm: HTMLElement | null = null;
  let pendingQuestion = "";
  let focusAfterAskSwap = false;

  function chatNode(): HTMLElement | null {
    return document.getElementById("recipe-chat");
  }

  function label(chat: HTMLElement): void {
    const open = expandedFor !== "";
    each(within(chat, "[data-chat-expand]"), (button) => {
      button.hidden = false;
      button.textContent = open ? "Close" : "Expand";
      button.setAttribute("aria-expanded", open ? "true" : "false");
    });
  }

  function expand(chat: HTMLElement): void {
    if (!overlay || !attached(overlay)) {
      overlay = el("div", "chat-overlay");
      overlay.setAttribute("role", "dialog");
      overlay.setAttribute("aria-modal", "true");
      overlay.setAttribute("aria-labelledby", "recipe-chat-title");
      document.body.appendChild(overlay);
    }
    if (chat.parentNode !== overlay && chat.parentNode) {
      placeholder = document.createComment("recipe-chat");
      chat.parentNode.insertBefore(placeholder, chat);
      overlay.appendChild(chat);
    }
    expandedFor = chat.getAttribute("data-chat-recipe") || "";
    document.body.classList.add("chat-expanded");
    label(chat);
  }

  function collapse(): void {
    expandedFor = "";
    // The body's class outlives a page swap, so it is cleared even when the
    // overlay itself has gone.
    document.body.classList.remove("chat-expanded");
    const chat = chatNode();
    if (chat && overlay && overlay.contains(chat) && placeholder && placeholder.parentNode && attached(placeholder)) {
      placeholder.parentNode.replaceChild(chat, placeholder);
    }
    if (overlay && overlay.parentNode) overlay.parentNode.removeChild(overlay);
    overlay = null;
    placeholder = null;
    if (chat) label(chat);
  }

  // Also after the drawer moves, since moving an element resets its scroll.
  function toLatest(chat: HTMLElement): void {
    each(within(chat, "[data-chat-thread]"), (thread) => {
      thread.scrollTop = thread.scrollHeight;
    });
  }

  function focusExpand(): void {
    const chat = chatNode();
    const button = chat ? chat.querySelector("[data-chat-expand]") as HTMLElement | null : null;
    if (button) button.focus();
  }

  /** Appends the cook's question and a pending answer to the thread, making
   * the thread list where the template would put it if there was none yet. */
  function optimisticQuestion(form: HTMLElement, question: string): void {
    const chat = closest(form, ".recipe-chat");
    if (!chat) return;
    let thread = within(chat, "[data-chat-thread]")[0] || null;
    if (!thread) {
      thread = el("ol", "chat-thread");
      thread.setAttribute("data-chat-thread", "");
      const anchor = within(chat, ".chat-waiting")[0] || within(chat, ".chat-ask")[0] || null;
      if (anchor && anchor.parentNode) anchor.parentNode.insertBefore(thread, anchor);
      else chat.appendChild(thread);
    }
    const asked = el("li", "chat-turn chat-question");
    asked.appendChild(el("p", "chat-bubble", question));
    const thinking = el("li", "chat-turn chat-answer");
    thinking.appendChild(el("p", "chat-bubble is-pending", "Thinking…"));
    thread.appendChild(asked);
    thread.appendChild(thinking);
    thread.scrollTop = thread.scrollHeight;
  }

  function questionField(chat: HTMLElement | null): HTMLTextAreaElement | null {
    return chat ? chat.querySelector("[data-chat-question]") as HTMLTextAreaElement | null : null;
  }

  function remember(recipeId: string, open: boolean): void {
    const request = new XMLHttpRequest();
    request.open("POST", "/recipes/" + recipeId + "/chat/drawer");
    request.setRequestHeader("Content-Type", "application/x-www-form-urlencoded");
    request.send("open=" + (open ? "on" : "off"));
  }

  // The click lands before the browser toggles the panel, so its state is
  // read afterwards. Browsers without <details> have no `open` to remember.
  document.addEventListener("click", (event) => {
    const summary = closest(event.target, "[data-chat-toggle]");
    const chat = chatNode();
    if (!summary || !chat) return;
    // Popped out, the panel only closes through Close.
    if (expandedFor) {
      event.preventDefault();
      return;
    }
    const panel = summary.parentNode as HTMLElement & { open?: boolean };
    window.setTimeout(() => {
      if (typeof panel.open !== "boolean") return;
      remember(chat.getAttribute("data-chat-recipe") || "", panel.open);
      // A closed panel cannot scroll, so the thread is placed once it opens.
      if (panel.open) toLatest(chat);
    }, 0);
  });

  onPage(() => {
    const chat = chatNode();
    if (!chat) {
      if (expandedFor || overlay) collapse();
      return;
    }
    if (expandedFor && chat.getAttribute("data-chat-recipe") === expandedFor) {
      if (!overlay || !overlay.contains(chat)) expand(chat);
    } else if (expandedFor || overlay) {
      collapse();
    }
    label(chat);
    toLatest(chat);
  });

  // htmx has collected the form's parameters by the time beforeRequest fires,
  // so clearing and disabling the box now cannot lose the question.
  document.addEventListener("htmx:beforeRequest", ((event: HtmxEvent) => {
    if (typeof htmx === "undefined") return;
    const form = closest(event.detail.elt, "form.chat-ask");
    if (!form) return;
    const field = questionField(closest(form, ".recipe-chat"));
    if (!field) return;
    const question = field.value.trim();
    if (!/\S/.test(question)) return;
    pendingAskForm = form;
    pendingQuestion = field.value;
    focusAfterAskSwap = true;
    optimisticQuestion(form, question);
    field.value = "";
    field.disabled = true;
  }) as EventListener);

  // The new drawer's textarea took the old one's place; keep typing if the
  // server left it enabled. (It stays disabled while an answer is pending.)
  document.addEventListener("htmx:afterSwap", ((event: HtmxEvent) => {
    if (!focusAfterAskSwap) return;
    if (!event.detail.elt || !closest(event.detail.elt, "#recipe-chat")) return;
    focusAfterAskSwap = false;
    const field = questionField(chatNode());
    if (field && !field.disabled) field.focus();
  }) as EventListener);

  // A failed request leaves the form on the page; give the question back and
  // make the box usable again. After a swap the old form is detached, so only
  // a surviving one. Other requests (a poll) finishing meanwhile are ignored.
  document.addEventListener("htmx:afterRequest", ((event: HtmxEvent) => {
    const form = pendingAskForm;
    if (!form || closest(event.detail.elt, "form.chat-ask") !== form) return;
    focusAfterAskSwap = false;
    pendingAskForm = null;
    const question = pendingQuestion;
    pendingQuestion = "";
    if (!attached(form)) return;
    const field = questionField(closest(form, ".recipe-chat"));
    if (field && field.disabled) {
      field.disabled = false;
      if (!field.value) field.value = question;
      field.focus();
    }
  }) as EventListener);

  document.addEventListener("click", (event) => {
    if (overlay && event.target === overlay) {
      collapse();
      focusExpand();
      return;
    }
    if (!closest(event.target, "[data-chat-expand]")) return;
    const chat = chatNode();
    if (!chat) return;
    if (expandedFor) collapse();
    else expand(chat);
    toLatest(chat);
    focusExpand();
  });

  // Accept reloads the page with a changed card, so it is shown in place.
  document.addEventListener("submit", (event) => {
    if (closest(event.target, "[data-chat-collapse]")) expandedFor = "";
  });

  document.addEventListener("keydown", (event) => {
    if (overlay && expandedFor) {
      if (event.key === "Escape" || event.key === "Esc" || event.keyCode === 27) {
        event.preventDefault();
        collapse();
        focusExpand();
        return;
      }
      keepTabWithin(event, overlay);
    }
    if (event.keyCode !== 13 || event.shiftKey || event.altKey || event.ctrlKey || event.metaKey) return;
    const field = closest(event.target, "[data-chat-question]") as HTMLTextAreaElement | null;
    if (!field) return;
    event.preventDefault();
    if (!/\S/.test(field.value)) return;
    const form = closest(field, "form");
    const button = form ? form.querySelector("button") as HTMLButtonElement | null : null;
    // A click submits the way a tap does: through htmx, with the busy label.
    if (button && !button.disabled) button.click();
  });
}
