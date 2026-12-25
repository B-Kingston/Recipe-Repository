/* Settings: the model picker follows the chosen provider (only the shown
 * panel's fields are submitted) and fills from live model discovery; the
 * video cleaner's model list follows its own provider choice. The provider
 * and cleaner forms autosave two seconds after the last change (their
 * Save buttons remain for browsers without this script); the "Add a
 * provider" form shows the server URL and model fields only for the "Other
 * server" choices. Runs again whenever a save swaps the panel in, filling
 * from the lists it already fetched while those are fresh. */
namespace Recipes {
  interface ModelList {
    models: string[];
    selected?: string;
  }

  // The server keeps a model listing for 15 minutes (ai::discover_models), so
  // a list fetched within that time is still the current one: a save that
  // swaps the panel in reuses it rather than asking again.
  const LIST_FRESH_MS = 15 * 60 * 1000;
  const lists: { [source: string]: { at: number; data: ModelList } } = {};

  function now(): number {
    return new Date().getTime();
  }

  /** The model list for `source` ("pi", "claude", or an endpoint id), handed
   * to `done` at once when a fresh one is kept, else fetched. Returns the
   * request, or null when none was needed. */
  function modelList(source: string, done: (data: ModelList | null) => void): XMLHttpRequest | null {
    const kept = lists[source];
    if (kept && now() - kept.at < LIST_FRESH_MS) {
      done(kept.data);
      return null;
    }
    return getJson<ModelList>("/settings/models?provider=" + encodeURIComponent(source), (data) => {
      if (data && data.models) lists[source] = { at: now(), data: data };
      done(data);
    });
  }

  // Refresh (a subscription's check form) lists the models anew, so the
  // lists kept here are dropped for the swapped-in panel to fetch again.
  document.addEventListener("submit", (event) => {
    const form = event.target as HTMLElement;
    if (form.id === "check-codex") delete lists.pi;
    if (form.id === "check-claude") delete lists.claude;
  });

  function option(id: string, selected: boolean): HTMLOptionElement {
    const element = document.createElement("option");
    element.value = id;
    element.textContent = id;
    if (selected) element.selected = true;
    return element;
  }

  function fill(panel: HTMLElement, data: ModelList): void {
    const select = panel.querySelector("select");
    if (select) {
      const keep = select.value || data.selected || "";
      const models = data.models.slice();
      if (keep && models.indexOf(keep) === -1) models.unshift(keep);
      select.innerHTML = "";
      each(models, (id) => select.appendChild(option(id, id === keep)));
      return;
    }
    const list = panel.querySelector("datalist");
    if (!list || data.models.length === 0) return;
    list.innerHTML = "";
    each(data.models, (id) => list.appendChild(option(id, false)));
  }

  /* Autosave: a wired form saves itself two seconds after the last
   * change and shows Saving… / Saved ✓ in its status slot; the swap
   * replaces the slot, so the "Saved" note lands on the fresh copy.
   * Wiring also hides the form's Save button (kept for no-script use). */
  const AUTOSAVE_MS = 2000;
  const SAVED_MS = 2500;
  let pendingScope = "";
  let pendingStatus: HTMLElement | null = null;
  let savedTimer = 0;

  document.addEventListener("htmx:afterSwap", () => {
    if (!pendingScope || !pendingStatus || attached(pendingStatus)) return;
    const scope = pendingScope;
    pendingScope = "";
    pendingStatus = null;
    const fresh = document.querySelector('[data-autosave-status="' + scope + '"]') as HTMLElement | null;
    if (!fresh) return;
    fresh.textContent = "Saved \u2713";
    fresh.className = "autosave-status saved";
    fresh.hidden = false;
    if (savedTimer) window.clearTimeout(savedTimer);
    savedTimer = window.setTimeout(() => {
      fresh.hidden = true;
      fresh.textContent = "";
      fresh.className = "autosave-status";
    }, SAVED_MS);
  });

  function setAutosaveStatus(status: HTMLElement | null, text: string, saved: boolean): void {
    if (!status) return;
    status.textContent = text;
    status.className = "autosave-status" + (saved ? " saved" : "");
    status.hidden = !text;
  }

  function wireAutosave(form: HTMLFormElement, scope: string, canSave?: () => boolean): () => void {
    form.className += " autosave-on";
    const status = form.querySelector("[data-autosave-status]") as HTMLElement | null;
    let timer = 0;
    let dirty = false;
    function save(): void {
      if (!dirty) return;
      dirty = false;
      pendingScope = scope;
      pendingStatus = status;
      setAutosaveStatus(status, "Saving\u2026", false);
      if (typeof htmx === "undefined") {
        form.submit();
        return;
      }
      // A dispatched submit runs the same path as pressing Save: the
      // capture-phase busy/confirm wiring, then htmx's own handling.
      const event = document.createEvent("Event");
      event.initEvent("submit", true, true);
      form.dispatchEvent(event);
    }
    return () => {
      if (canSave && !canSave()) return;
      dirty = true;
      setAutosaveStatus(status, "Unsaved changes", false);
      if (timer) window.clearTimeout(timer);
      timer = window.setTimeout(save, AUTOSAVE_MS);
    };
  }

  function providerForm(form: HTMLFormElement): void {
    const radios = form.querySelectorAll('input[name="provider"]');
    const panels: { [provider: string]: HTMLElement } = {};
    const loaded: { [provider: string]: boolean } = {};
    each(form.querySelectorAll("[data-model-panel]"), (panel) => {
      panels[panel.getAttribute("data-model-panel") || ""] = panel as HTMLElement;
    });
    const actionPanels: { [provider: string]: HTMLElement } = {};
    each(form.querySelectorAll("[data-action-panel]"), (panel) => {
      actionPanels[panel.getAttribute("data-action-panel") || ""] = panel as HTMLElement;
    });

    function load(provider: string): void {
      const panel = panels[provider];
      // A subscription that is not connected shows its sign-in link instead
      // of a model field, so there is nothing to fill.
      if (!panel || loaded[provider] || !panel.querySelector("select, datalist")) return;
      loaded[provider] = true;
      modelList(provider, (data) => {
        if (!data || !data.models) { loaded[provider] = false; return; }
        fill(panel, data);
      });
    }

    function sync(): void {
      each(radios, (radio) => {
        const input = radio as HTMLInputElement;
        if (!input.checked) return;
        for (const key in panels) {
          if (!Object.prototype.hasOwnProperty.call(panels, key)) continue;
          const hidden = key !== input.value;
          panels[key].hidden = hidden;
          // Only the shown panel's fields are submitted.
          each(panels[key].querySelectorAll("input, select"), (field) => { (field as HTMLInputElement).disabled = hidden; });
        }
        load(input.value);
        for (const key in actionPanels) {
          if (!Object.prototype.hasOwnProperty.call(actionPanels, key)) continue;
          actionPanels[key].hidden = key !== input.value;
        }
        each(radios, (radio) => {
          const tile = closest(radio, ".ai-tile");
          if (!tile) return;
          if ((radio as HTMLInputElement).checked) tile.classList.add("sel");
          else tile.classList.remove("sel");
        });
      });
    }

    each(radios, (radio) => radio.addEventListener("change", sync));
    sync();

    // Autosave, except while an unconnected subscription is picked: its
    // panel has no model field yet (only the sign-in link), and the
    // server would refuse Claude until it is connected.
    const schedule = wireAutosave(form, "ai", () => {
      let ok = true;
      each(radios, (radio) => {
        const input = radio as HTMLInputElement;
        if (!input.checked || (input.value !== "pi" && input.value !== "claude")) return;
        const panel = panels[input.value];
        if (panel && !panel.querySelector("select")) ok = false;
      });
      return ok;
    });
    form.addEventListener("change", schedule);
    form.addEventListener("input", schedule);
  }

  // An empty cleaner provider means the active AI provider. The blank option
  // ("Provider's model") always comes first.
  function cleanerForm(form: HTMLFormElement): void {
    const provider = form.querySelector("#cleaner_provider") as HTMLSelectElement | null;
    const model = form.querySelector("#cleaner_model") as HTMLSelectElement | null;
    if (!provider || !model) return;
    // R1: the model starts as plain text ("Provider's model") behind a
    // toggle; choosing "Use provider's model" again clears the override
    // and saves that like any other change.
    const wrap = form.querySelector("[data-cleaner-modelwrap]") as HTMLElement | null;
    const toggle = form.querySelector("[data-cleaner-model-toggle]") as HTMLButtonElement | null;
    const modelName = form.querySelector("[data-cleaner-model-name]") as HTMLElement | null;
    const schedule = wireAutosave(form, "cleaner");
    let request: XMLHttpRequest | null = null;
    // Only the newest load fills the list; an older one answering late (or
    // aborted) is ignored.
    let newest = 0;

    function load(): void {
      if (!provider || !model) return;
      const source = provider.value || model.getAttribute("data-ai-provider") || "";
      const ticket = newest += 1;
      if (request) {
        request.abort();
        request = null;
      }
      if (!source) {
        const blank = option("", false);
        blank.textContent = "Add an API key first.";
        model.innerHTML = "";
        model.appendChild(blank);
        if (modelName) modelName.textContent = "Provider's model";
        return;
      }
      request = modelList(source, (data) => {
        if (ticket !== newest) return;
        request = null;
        if (!data || !data.models) return;
        const keep = model.value;
        const models = data.models.slice();
        if (keep && models.indexOf(keep) === -1) models.unshift(keep);
        const blank = option("", keep === "");
        blank.textContent = "Provider's model";
        model.innerHTML = "";
        model.appendChild(blank);
        each(models, (id) => model.appendChild(option(id, id === keep)));
        if (modelName) modelName.textContent = model.value || "Provider's model";
      });
    }

    provider.addEventListener("change", () => {
      // A model from another provider would not run there.
      model.value = "";
      if (modelName) modelName.textContent = "Provider's model";
      load();
    });
    if (toggle && wrap) toggle.addEventListener("click", () => {
      const showing = wrap.hidden;
      wrap.hidden = !showing;
      toggle.textContent = showing ? "Use provider's model" : "Use a different model\u2026";
      if (!showing) {
        model.value = "";
        if (modelName) modelName.textContent = "Provider's model";
        schedule();
      }
    });
    model.addEventListener("change", () => {
      if (modelName) modelName.textContent = model.value || "Provider's model";
    });
    form.addEventListener("change", schedule);
    form.addEventListener("input", schedule);
    load();
  }

  function addProviderForm(form: HTMLFormElement): void {
    const picker = form.querySelector("#add_provider") as HTMLSelectElement | null;
    const custom = form.querySelector("[data-custom-fields]") as HTMLElement | null;
    const baseUrl = form.querySelector("#add_base_url") as HTMLInputElement | null;
    if (!picker || !custom) return;
    const syncCustom = () => {
      const chosen = picker.options[picker.selectedIndex];
      const on = !!chosen && chosen.getAttribute("data-custom") === "true";
      custom.hidden = !on;
      if (baseUrl) baseUrl.required = on;
    };
    picker.addEventListener("change", syncCustom);
    syncCustom();
  }

  type TouchLike = Event & { touches?: ArrayLike<{ clientX: number }>; changedTouches?: ArrayLike<{ clientX: number }> };

  // The Delete control's three-stop pill: tapping a label moves the radio
  // with CSS alone; this adds dragging and swaps the confirm pill's label.
  function cloudDelete(form: HTMLFormElement): void {
    const radios = form.querySelectorAll('input[name="scope"]');
    if (!radios.length) return;
    const button = form.querySelector(".cloud-confirm-button") as HTMLButtonElement | null;
    const labels: { [scope: string]: string } = {
      cloud: form.getAttribute("data-confirm-cloud") || "",
      local: form.getAttribute("data-confirm-local") || "",
      all: form.getAttribute("data-confirm-all") || "",
    };

    function checked(): HTMLInputElement | null {
      for (let index = 0; index < radios.length; index += 1) {
        const radio = radios[index] as HTMLInputElement;
        if (radio.checked) return radio;
      }
      return null;
    }

    function update(): void {
      if (!button) return;
      const current = checked();
      if (!current) return;
      const label = labels[current.value];
      if (label) button.textContent = label;
    }

    function pointX(event: Event): number | null {
      const touch = event as TouchLike;
      const list = touch.touches && touch.touches.length ? touch.touches : touch.changedTouches;
      if (list && list.length) return list[0].clientX;
      const mouse = event as MouseEvent;
      return typeof mouse.clientX === "number" ? mouse.clientX : null;
    }

    function selectAt(x: number): void {
      const track = form.querySelector(".cloud-track") as HTMLElement | null;
      if (!track) return;
      const rect = track.getBoundingClientRect();
      if (rect.width <= 0) return;
      const ratio = (x - rect.left) / rect.width;
      const index = ratio < 1 / 3 ? 0 : ratio < 2 / 3 ? 1 : 2;
      const radio = radios[index] as HTMLInputElement;
      if (!radio || radio.disabled) return;
      if (!radio.checked) {
        radio.checked = true;
        update();
      }
    }

    each(radios, (radio) => radio.addEventListener("change", update));
    update();

    let dragging = false;
    function move(event: Event): void {
      if (!dragging) return;
      const x = pointX(event);
      if (x !== null) selectAt(x);
    }
    function stop(): void {
      if (!dragging) return;
      dragging = false;
      document.removeEventListener("mousemove", move);
      document.removeEventListener("mouseup", stop);
      document.removeEventListener("touchmove", move);
      document.removeEventListener("touchend", stop);
      document.removeEventListener("touchcancel", stop);
    }
    function begin(event: Event): void {
      const target = event.target as HTMLElement | null;
      if (target && /^(button|a|input)$/i.test(target.tagName) && target.tagName !== "INPUT") return;
      const x = pointX(event);
      if (x === null) return;
      dragging = true;
      selectAt(x);
      document.addEventListener("mousemove", move);
      document.addEventListener("mouseup", stop);
      document.addEventListener("touchmove", move);
      document.addEventListener("touchend", stop);
      document.addEventListener("touchcancel", stop);
    }
    form.addEventListener("mousedown", begin);
    form.addEventListener("touchstart", begin);
  }

  onPage((root) => {
    each(within(root, "[data-provider-form]"), (form) => {
      if (firstTime(form, "provider")) providerForm(form as HTMLFormElement);
    });
    each(within(root, "[data-cleaner-form]"), (form) => {
      if (firstTime(form, "cleaner")) cleanerForm(form as HTMLFormElement);
    });
    each(within(root, "[data-add-provider]"), (form) => {
      if (firstTime(form, "add-provider")) addProviderForm(form as HTMLFormElement);
    });
    each(within(root, "[data-cloud-delete]"), (form) => {
      if (firstTime(form, "cloud-delete")) cloudDelete(form as HTMLFormElement);
    });
    each(within(root, "[data-open-add-provider]"), (tile) => {
      if (!firstTime(tile, "open-add")) return;
      tile.addEventListener("click", () => {
        const details = document.querySelector("#add-provider-block");
        if (!details) return;
        details.setAttribute("open", "");
        if (details.scrollIntoView) details.scrollIntoView(false);
      });
    });
  });
}
