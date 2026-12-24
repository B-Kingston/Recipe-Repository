/* Library: a ticket's thumbnail pins its full dish photo open, the live search
 * leaves an empty query out of the address bar, and an open folder comes back
 * on Back or refresh. The search itself is htmx attributes in home.html. */
namespace Recipes {
  const OPEN_FOLDER_KEY = "recipe_open_folder";
  let firstPage = true;

  function rememberedFolder(): string | null {
    try { return window.sessionStorage.getItem(OPEN_FOLDER_KEY); } catch (error) { return null; }
  }

  function rememberFolder(slug: string | null): void {
    try {
      if (slug) window.sessionStorage.setItem(OPEN_FOLDER_KEY, slug);
      else window.sessionStorage.removeItem(OPEN_FOLDER_KEY);
    } catch (error) { /* Private windows may refuse storage; the folder is just not remembered. */ }
  }

  function folderUrl(slug: string): string {
    return "/?folder=" + encodeURIComponent(slug);
  }

  /** This document came from a refresh or Back, not from following a link. */
  function returnedToPage(): boolean {
    const timing = window.performance && window.performance.navigation;
    return !!timing && (timing.type === 1 || timing.type === 2);
  }

  // Opening a folder leaves the address bar at "/", so the folder is kept here
  // for the tab. Any library page without one, such as the Recipes link, forgets it.
  onPage((root) => {
    const returned = firstPage && returnedToPage();
    firstPage = false;
    const results = within(root, "#search-results")[0];
    if (!results) return;
    const open = results.getAttribute("data-open-folder");
    const remembered = rememberedFolder();
    if (!open && returned && remembered && !window.location.search && typeof htmx !== "undefined") {
      htmx.ajax("GET", folderUrl(remembered), { target: "#all-recipes", select: "#all-recipes", swap: "outerHTML show:none" });
      return;
    }
    rememberFolder(open);
  });

  // Each ticket leans towards the side with more room, so its tilt fills the
  // larger gap instead of crowding a neighbour. A hanging card swings its
  // bottom right under a negative rotation, hence the signs.
  function leanTickets(root: HTMLElement): void {
    each(within(root, ".ticket-board"), (board) => {
      const tickets = within(board, ".ticket");
      if (!tickets.length) return;
      const boardRect = board.getBoundingClientRect();
      const viewWidth = document.documentElement.clientWidth || window.innerWidth;
      const boxes: { ticket: HTMLElement; top: number; left: number; right: number }[] = [];
      each(tickets, (ticket) => {
        const left = boardRect.left + ticket.offsetLeft - board.offsetLeft;
        const top = boardRect.top + ticket.offsetTop - board.offsetTop;
        boxes.push({ ticket: ticket, top: top, left: left, right: left + ticket.offsetWidth });
      });
      each(boxes, (box) => {
        let leftGap = box.left;
        let rightGap = viewWidth - box.right;
        each(boxes, (other) => {
          if (other === box || Math.abs(other.top - box.top) > 1) return;
          if (other.right <= box.left + 1) {
            const gap = box.left - other.right;
            if (gap < leftGap) leftGap = gap;
          } else if (other.left >= box.right - 1) {
            const gap = other.left - box.right;
            if (gap < rightGap) rightGap = gap;
          }
        });
        let angle = 0;
        if (rightGap > leftGap + 1 || leftGap > rightGap + 1) {
          const leanRight = rightGap > leftGap + 1;
          const preferred = parseFloat(window.getComputedStyle(box.ticket).getPropertyValue("--tilt")) || 0;
          const gap = leanRight ? rightGap : leftGap;
          const height = box.ticket.offsetHeight;
          // Both neighbours may lean into the same gap: each takes less than
          // half of it, so the card's bottom corner never crosses theirs.
          const maxShift = Math.max(0, gap * .45 - 2);
          const maxAngle = height > 0 ? Math.asin(Math.min(1, maxShift / height)) * 180 / Math.PI : 0;
          angle = Math.min(preferred, maxAngle);
          if (angle < .1) angle = 0;
          if (leanRight) angle = -angle;
        }
        box.ticket.style.setProperty("--tilt-angle", angle.toFixed(2) + "deg");
      });
    });
  }

  onPage((root) => {
    leanTickets(root);
  });

  window.addEventListener("resize", () => {
    leanTickets(document.body);
  });

  // Back to "/" through htmx: fetch the folder in place of the overview, so the
  // overview never shows. htmx opens the request just after this event.
  document.addEventListener("htmx:historyCacheMiss", ((event: HtmxEvent) => {
    const slug = rememberedFolder();
    if (!slug || event.detail.path !== "/") return;
    const xhr = event.detail.xhr;
    const open = xhr.open as (method: string, url: string, async: boolean) => void;
    xhr.open = ((method: string, _url: string, async: boolean) => open.call(xhr, method, folderUrl(slug), async)) as typeof xhr.open;
  }) as EventListener);

  document.addEventListener("click", (event) => {
    const toggle = closest(event.target, "[data-ticket-photo]");
    const ticket = toggle && closest(toggle, ".ticket");
    if (!ticket) return;
    const open = !ticket.classList.contains("is-photo-open");
    if (open) ticket.classList.add("is-photo-open");
    else ticket.classList.remove("is-photo-open");
    const button = ticket.querySelector(".ticket-thumb-toggle");
    if (!button) return;
    button.setAttribute("aria-expanded", open ? "true" : "false");
    button.setAttribute("aria-label", open ? "Hide dish photo" : "Show dish photo");
  });

  // "/?q=" with nothing after it is just the library: send "/" instead, so
  // the address bar reads "/" when the field is cleared.
  document.addEventListener("htmx:configRequest", ((event: HtmxEvent) => {
    const params = event.detail.parameters;
    if (!closest(event.detail.elt, "[data-live-search]")) return;
    const query = params.q;
    if (typeof query === "string" && !query.replace(/\s+/g, "")) delete params.q;
  }) as EventListener);
}
