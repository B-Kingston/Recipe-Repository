/* Recipe chat: the thread opens scrolled to its latest message, and Enter
 * sends the question (Shift+Enter starts a new line). The drawer, the
 * question form, and the pending-answer poll are plain htmx attributes in
 * recipe_chat.html, so the chat also works without this script.
 *
 * Expand pops the drawer out into a dialog over the blurred page: the
 * drawer itself moves into an overlay, with a placeholder where it was, so
 * the drawer's own swaps (#recipe-chat) land in the dialog. It stays popped
 * out across a reload of the same recipe (Keep as note), and goes back on
 * Close, Escape, a click outside it, or Accept, since the card changed. */
namespace Recipes {
  let expandedFor = "";
  let overlay: HTMLElement | null = null;
  let placeholder: Comment | null = null;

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
