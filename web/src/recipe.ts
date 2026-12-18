/* Recipe page: the cooking-step timer counts down and announces its end once,
 * the arrow keys step through the chart, an ingredient or step link opens its
 * edit form without a reload (and the form's Cancel closes it again), clicking
 * the plate opens the dish-photo prompt, and a refreshed dish-photo panel above
 * the viewport keeps the page from jumping. The chart links and the pending
 * photo and moment polls are plain htmx attributes in recipe.html. */
namespace Recipes {
  let timerId: number | null = null;

  function format(seconds: number): string {
    const minutes = Math.floor(seconds / 60);
    const remainder = seconds % 60;
    return minutes + ":" + (remainder < 10 ? "0" : "") + remainder;
  }

  function stopTimer(): void {
    if (timerId) { window.clearInterval(timerId); timerId = null; }
  }

  function startTimer(detail: HTMLElement): void {
    stopTimer();
    const seconds = parseInt(detail.getAttribute("data-timer-seconds") || "", 10) || 0;
    const output = detail.querySelector("[data-timer-value]");
    if (!seconds || !output) return;
    const deadline = new Date().getTime() + seconds * 1000;
    const tick = () => {
      // The step was swapped out: this timer belongs to a page no longer shown.
      if (!attached(detail)) { stopTimer(); return; }
      const remaining = Math.max(0, Math.ceil((deadline - new Date().getTime()) / 1000));
      output.textContent = format(remaining);
      if (!remaining) {
        stopTimer();
        const note = detail.querySelector("[data-timer-announce]");
        if (note) note.textContent = "Time's up";
      }
    };
    tick();
    timerId = window.setInterval(tick, 250);
  }

  onPage((root) => {
    each(within(root, "[data-chart-detail]"), startTimer);
    each(within(root, ".chart-cell.is-active"), (cell) => {
      if (cell.scrollIntoView) cell.scrollIntoView(false);
    });
    // A long version row scrolls sideways: bring the open tab, flares and
    // all, into it. Only the row moves; scrollIntoView would move the page.
    each(within(root, ".version-tabs"), (row) => {
      const tab = row.querySelector(".version-tab.is-current") as HTMLElement | null;
      if (!tab || row.scrollWidth <= row.clientWidth) return;
      const flare = 18;
      const left = tab.offsetLeft - flare; // the row is the offsetParent
      const right = left + tab.offsetWidth + 2 * flare;
      if (left < row.scrollLeft) row.scrollLeft = left;
      else if (right > row.scrollLeft + row.clientWidth) row.scrollLeft = right - row.clientWidth;
    });
  });

  // A modified click (a new tab or window) is left to the browser, which
  // opens the ?edit= or plain page the link names.
  document.addEventListener("click", (event) => {
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    const cancel = closest(event.target, "[data-edit-cancel]");
    if (cancel) {
      closeEdit(cancel.getAttribute("data-edit-cancel") || "", event);
      return;
    }
    const link = closest(event.target, "[data-edit-block]");
    if (!link) return;
    const form = document.getElementById("edit-" + link.getAttribute("data-edit-block")) as HTMLFormElement | null;
    if (!form) return;
    event.preventDefault();
    form.hidden = false;
    if (form.scrollIntoView) form.scrollIntoView(true);
    const field = form.querySelector("input,textarea") as HTMLElement | null;
    if (field) field.focus();
  });

  // Cancel puts back what the form held and hides it, so the pollers that
  // wait while an edit is open run again; focus returns to the block.
  function closeEdit(id: string, event: Event): void {
    const form = document.getElementById("edit-" + id) as HTMLFormElement | null;
    if (!form) return;
    event.preventDefault();
    form.reset();
    form.hidden = true;
    const link = document.querySelector('[data-edit-block="' + id + '"]') as HTMLElement | null;
    if (link) link.focus();
  }

  let photoPromptOpener: HTMLElement | null = null;

  function photoPrompt(): HTMLElement | null {
    return document.querySelector("[data-photo-prompt]") as HTMLElement | null;
  }

  function resetPhotoForms(prompt: HTMLElement): void {
    each(within(prompt, "form"), (form) => { (form as HTMLFormElement).reset(); });
  }

  function openPhotoPrompt(trigger: HTMLElement): void {
    const prompt = photoPrompt();
    if (!prompt) return;
    // Capture-phase stopPropagation below skips the account menu's outside-click
    // listener, so close it here before the modal covers the page.
    const menu = document.querySelector("[data-account-menu]");
    if (menu && menu.hasAttribute("open")) menu.removeAttribute("open");
    photoPromptOpener = trigger;
    resetPhotoForms(prompt);
    prompt.hidden = false;
    document.body.classList.add("photo-prompt-open");
    const first = prompt.querySelector("[data-photo-file]") as HTMLElement | null;
    if (first) first.focus();
  }

  function closePhotoPrompt(): void {
    document.body.classList.remove("photo-prompt-open");
    const prompt = photoPrompt();
    // The body's class outlives a page swap, so it is cleared even when the
    // prompt itself has gone.
    if (!prompt || prompt.hidden) return;
    prompt.hidden = true;
    resetPhotoForms(prompt);
    if (photoPromptOpener && attached(photoPromptOpener)) photoPromptOpener.focus();
    photoPromptOpener = null;
  }

  onPage(() => {
    const prompt = photoPrompt();
    if (!prompt || prompt.hidden) {
      photoPromptOpener = null;
      document.body.classList.remove("photo-prompt-open");
    }
  });

  // The plate is an ordinary link to the photo panel without JavaScript; with
  // it, a plain click opens the prompt. Capture phase keeps htmx's boost from
  // treating the link as a page load.
  document.addEventListener("click", (event) => {
    const prompt = photoPrompt();
    if (prompt && !prompt.hidden) {
      if (event.target === prompt) {
        event.preventDefault();
        closePhotoPrompt();
        return;
      }
      const close = closest(event.target, "[data-photo-close]");
      if (close && prompt.contains(close)) {
        event.preventDefault();
        event.stopPropagation();
        closePhotoPrompt();
        return;
      }
    }
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    const trigger = closest(event.target, "[data-photo-trigger]");
    if (!trigger) return;
    const dialog = photoPrompt();
    if (!dialog) return;
    event.preventDefault();
    event.stopPropagation();
    openPhotoPrompt(trigger);
  }, true);

  // Picking a file uploads it at once, as the panel's own upload form does.
  document.addEventListener("change", (event) => {
    const input = closest(event.target, "[data-photo-file]") as HTMLInputElement | null;
    if (!input || !input.value) return;
    const form = closest(input, "form") as HTMLFormElement | null;
    if (form) form.submit();
  });

  document.addEventListener("keydown", (event) => {
    const prompt = photoPrompt();
    if (!prompt || prompt.hidden) return;
    if (event.key === "Escape" || event.key === "Esc" || event.keyCode === 27) {
      event.preventDefault();
      closePhotoPrompt();
      return;
    }
    keepTabWithin(event, prompt);
  });

  document.addEventListener("keydown", (event) => {
    if (event.altKey || event.ctrlKey || event.metaKey || isTyping(event.target)) return;
    // The still viewer has the arrow keys while it is open.
    if (document.body.classList.contains("still-viewer-open")) return;
    // The dish-photo prompt holds focus while it is open.
    if (document.body.classList.contains("photo-prompt-open")) return;
    const selector = event.keyCode === 37 ? "[data-chart-back]" : event.keyCode === 39 ? "[data-chart-next]" : null;
    const link = selector ? document.querySelector(selector) as HTMLElement | null : null;
    if (!link) return;
    event.preventDefault();
    // A click takes the same htmx route as a tap on the link.
    link.click();
  });

  // The dish-photo panel changes height when its poll swaps in the frames.
  // When the panel sits above the viewport, scroll by the difference so the
  // text being read stays put. A poll whose swap is held back (the frames are
  // still pending) changes nothing.
  let thumbAbove: { bottom: number; offset: number } | null = null;
  document.addEventListener("htmx:beforeSwap", ((event: HtmxEvent) => {
    const target = event.detail.target;
    thumbAbove = null;
    if (!event.detail.shouldSwap || !target || !target.className || !/(^| )thumb-manage( |$)/.test(target.className)) return;
    const box = target.getBoundingClientRect();
    if (box.bottom <= 0) thumbAbove = { bottom: box.bottom, offset: window.pageYOffset || 0 };
  }) as EventListener);
  document.addEventListener("htmx:afterSwap", () => {
    if (!thumbAbove) return;
    const fresh = document.querySelector(".thumb-manage");
    if (fresh && window.scrollTo) window.scrollTo(0, thumbAbove.offset + fresh.getBoundingClientRect().bottom - thumbAbove.bottom);
    thumbAbove = null;
  });
}
