/*
 * Measures every page of One CommandCenter at the window's present size and lists layout defects the automatic page tests
 * cannot see (they have no real sizes). Only opens pages: it changes nothing. In a signed-in browser's console, load this
 * file, then: await measurePages()            every page
 *             await measurePages(["apps"])    some pages
 * Set the window's width first (1920, 1366, 1280, 1024, 390); the first word of the answer is the width it had.
 *
 * NARROW   a table under 60 % of the page's width with nothing beside it     WINDOW-X, MAIN-X  the page scrolls sideways
 * TABLE-X  a table wider than its scroll box                                 SPILL, CUT        text over its edge, or cut off
 * TABS     tabs hidden behind the strip's edge    OVERLAP  two controls on each other    MENU  the row menu is out of view
 * RAW, CODE  undefined, NaN or a stored name such as run_failed shown        NONAME  a control without a name
 */
(() => {
  const PAGES = ("automation docautomation apps skills knowledge ideas activity workflows schedules triggers apitasks upcoming queues inbox my-apps devices locks chat "
    + "users roles teams credentials policies audit savedconn connections aliases outside-tools globals data toolkits settings licenses templates events "
    + "status insights operations runner-status business alerts alert-rules governance ai-agents").split(" ");
  // a hidden page's timers are slowed down; messages are not, so waiting goes by the clock
  const wait = (ms) => document.hidden ? new Promise((r) => { const end = performance.now() + ms, c = new MessageChannel();
    c.port1.onmessage = () => { if (performance.now() >= end) { c.port1.close(); r(); } else c.port2.postMessage(0); }; c.port2.postMessage(0); }) : new Promise((r) => setTimeout(r, ms));
  const seen = (e) => { const r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0 && getComputedStyle(e).visibility !== "hidden"; };
  const name = (e) => e.tagName.toLowerCase() + (typeof e.className === "string" && e.className ? "." + e.className.trim().split(/\s+/).slice(0, 2).join(".") : "")
    + ' "' + (e.innerText || e.getAttribute("aria-label") || "").trim().replace(/\s+/g, " ").slice(0, 40) + '"';
  const scroller = (e, top) => { let p = e.parentElement; while (p && p !== top && !/(auto|scroll)/.test(getComputedStyle(p).overflowX)) p = p.parentElement; return p === top ? null : p; };

  function measure(root) {
    const main = root || document.querySelector("main"); if (!main) return ["no page"];
    const mr = main.getBoundingClientRect(), out = [], count = {};
    const add = (k, t) => { count[k] = (count[k] || 0) + 1; if (count[k] <= 3) out.push(k + ": " + t); };
    if (document.documentElement.scrollWidth > innerWidth + 1) add("WINDOW-X", document.documentElement.scrollWidth + " > " + innerWidth);
    if (main.scrollWidth > main.clientWidth + 1) add("MAIN-X", main.scrollWidth + " > " + main.clientWidth);
    for (const t of main.querySelectorAll("table")) {
      if (!seen(t)) continue;
      const box = scroller(t, main), b = (box || t).getBoundingClientRect();
      if (b.width < mr.width * 0.6) {
        const x = Math.min(b.right + 60, innerWidth - 30), y = Math.max(0, Math.min(t.getBoundingClientRect().top + 10, innerHeight - 5));
        if (!document.elementsFromPoint(x, y).some((e) => e !== main && main.contains(e) && !e.contains(t) && (e.innerText || "").trim())) add("NARROW", Math.round(b.width) + " of " + Math.round(mr.width) + " " + name(t));
      }
      if (box && box.scrollWidth > box.clientWidth + 1) {
        add("TABLE-X", box.scrollWidth + " > " + box.clientWidth + " " + name(t));
        const menu = t.querySelector("tbody td.cc-list-menu"); if (menu && menu.getBoundingClientRect().right > b.right + 2) add("MENU", name(t));
      }
    }
    for (const strip of main.querySelectorAll('[role="tablist"], .ov-tabs')) if (seen(strip) && strip.scrollHeight > strip.clientHeight + 6) add("TABS", strip.scrollHeight + " > " + strip.clientHeight + " " + name(strip));
    for (const e of main.querySelectorAll("*")) {
      if (!seen(e) || e.clientWidth <= 2 || e.closest("svg, canvas, .st-sr") || ![...e.childNodes].some((n) => n.nodeType === 3 && n.textContent.trim())) continue;
      const s = getComputedStyle(e), t = (e.innerText || "").trim();
      if (s.display !== "inline" && e.scrollWidth > e.clientWidth + 2) {
        if (s.overflowX === "visible") { if (e.tagName !== "TH" || e.scrollWidth - e.clientWidth > 4) add("SPILL", e.scrollWidth + " > " + e.clientWidth + " " + name(e)); }   // a heading's width handle reaches 3 px over
        else if (s.overflowX === "hidden" && !e.title && s.textOverflow !== "ellipsis") add("CUT", e.scrollWidth + " > " + e.clientWidth + " " + name(e));
      }
      if (/\b(undefined|NaN|\[object Object\]|Invalid Date)\b/.test(t) || t === "null") add("RAW", name(e));
      if (/^[a-z]+(_[a-z]+)+$/.test(t)) add("CODE", name(e));
    }
    const controls = [...main.querySelectorAll("button, a[href], input, select, textarea")].filter(seen);
    for (const e of controls) if (!e.closest("details:not([open])") && !((e.innerText || "").trim() || e.getAttribute("aria-label") || e.title || e.labels?.length || e.getAttribute("aria-labelledby"))) add("NONAME", e.outerHTML.slice(0, 100));
    const inView = (e) => {   // the part of a control that its scroll boxes show
      const r = e.getBoundingClientRect(), v = { left: r.left, right: r.right, top: r.top, bottom: r.bottom };
      for (let p = e.parentElement; p; p = p.parentElement) if (/(auto|scroll|hidden)/.test(getComputedStyle(p).overflowY)) { const b = p.getBoundingClientRect();
        v.left = Math.max(v.left, b.left); v.right = Math.min(v.right, b.right); v.top = Math.max(v.top, b.top); v.bottom = Math.min(v.bottom, b.bottom); }
      return v;
    };
    const boxes = controls.map((e) => [e, inView(e)]).filter(([, r]) => r.bottom > Math.max(0, r.top) && r.right > r.left && r.top < innerHeight).slice(0, 200);
    boxes.forEach(([a, x], i) => boxes.slice(i + 1).forEach(([b, y]) => {
      const w = Math.min(x.right, y.right) - Math.max(x.left, y.left), h = Math.min(x.bottom, y.bottom) - Math.max(x.top, y.top);
      if (w <= 4 || h <= 4 || a.contains(b) || b.contains(a) || a.closest(".cc-list-menu") || b.closest(".cc-list-menu")) return;
      const at = [Math.max(x.left, y.left) + w / 2, Math.max(x.top, y.top) + h / 2], top = document.elementFromPoint(...at);
      if (top && (a.contains(top) || b.contains(top))) add("OVERLAP", name(a) + " / " + name(b));
    }));
    for (const a of main.querySelectorAll("[role=alert]")) if (seen(a) && a.innerText.trim()) add("ALERT", a.innerText.trim().slice(0, 120));
    if (/Loading/.test(main.innerText) && main.innerText.length < 400) add("LOADING", "");
    for (const k in count) if (count[k] > 3) out.push(k + " in all " + count[k]);
    return out;
  }

  window.measurePages = async (pages = PAGES) => {
    const width = innerWidth, lines = [], clean = [];
    for (const p of pages) {
      location.hash = "#/" + p; await wait(900);
      for (let i = 0; i < 5 && /Loading/.test(document.querySelector("main")?.innerText || ""); i++) await wait(500);
      const f = measure(); if (f.length) lines.push(p + "\n   " + f.join("\n   ")); else clean.push(p);
    }
    return width + (innerWidth === width ? "" : " (the width CHANGED to " + innerWidth + ": measure again)") + "\n" + lines.join("\n") + "\nclean (" + clean.length + "): " + clean.join(" ");
  };
  window.measurePages.pages = PAGES;

  /*
   * Layers 2 and 3: opens every tab of a page, and in each every button, row menu entry and first row, and measures the
   * dialog, menu or panel that comes. It clicks, so use it only where nothing can be saved: behind a server that refuses
   * every request but GET. Runs by itself; read window.deep.out while it works.
   *   DLG-SIZE a dialog larger than the window   DLG-FOCUS the focus stays outside it   DLG-ESC Esc does not close it
   *   DLG-NAME a dialog without a name           ERR an error on the page's console     GONE the page went blank
   */
  const SKIP = /favourites|export|download|sign out|print|e-mail|refresh|docs|video|studio|run now|collapse|expand/i;
  const dialogs = () => [...document.querySelectorAll('[role="dialog"], dialog[open]')].filter(seen);
  const menus = () => [...document.querySelectorAll('[role="menu"]')].filter(seen);
  const label = (e) => (e.getAttribute("aria-label") || e.innerText || e.title || "").trim().replace(/\s+/g, " ").slice(0, 60);
  const esc = () => (document.activeElement || document.body).dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", code: "Escape", keyCode: 27, bubbles: true, cancelable: true }));
  /* A press as a mouse does it: menus open when the button goes down. */
  const press = (e) => { const o = { bubbles: true, cancelable: true, button: 0, pointerType: "mouse" };
    e.focus(); e.dispatchEvent(new PointerEvent("pointerdown", o)); e.dispatchEvent(new MouseEvent("mousedown", o)); e.dispatchEvent(new PointerEvent("pointerup", o)); e.dispatchEvent(new MouseEvent("mouseup", o)); e.click(); };
  window.deepPages = async (pages = PAGES) => {
    const D = window.deep = { out: {}, n: { tabs: 0, dialogs: 0, menus: 0 }, at: "", done: false };
    const say = (where, list) => { for (const x of list) { const k = x.replace(/\d+ > \d+ /, ""); if (!D.known.has(D.page + k)) { D.known.add(D.page + k); (D.out[where] ??= []).push(x); } } };
    D.known = new Set();
    let errors = []; const onErr = (e) => errors.push(String(e.message || e.reason?.message || e.reason).slice(0, 160));
    addEventListener("error", onErr); addEventListener("unhandledrejection", onErr);
    const settle = async (ms = 350) => { await wait(ms); for (let i = 0; i < 6 && /Loading/.test(document.querySelector("main")?.innerText || ""); i++) await wait(300); };
    const closeAll = async (where) => {
      for (let i = 0; i < 4 && (dialogs().length || menus().length); i++) { esc(); await wait(150); }
      if (dialogs().length) { say(where, ["DLG-ESC: " + label(dialogs()[0])]);
        for (const d of dialogs().reverse()) { const b = [...d.querySelectorAll("button")].find((x) => /^(cancel|close|discard|done|leave)/i.test(label(x))); b?.click(); await wait(150); } }
    };
    const look = async (where) => {
      const d = dialogs().at(-1); if (!d) return false;
      D.n.dialogs++; await settle(300);
      const r = d.getBoundingClientRect(), f = measure(d).filter((x) => !/^(NARROW|MAIN-X)/.test(x));
      if (r.right > innerWidth + 1 || r.bottom > innerHeight + 1 || r.top < -1 || r.left < -1) f.push("DLG-SIZE: " + Math.round(r.width) + "x" + Math.round(r.height) + " in " + innerWidth + "x" + innerHeight);
      if (!d.contains(document.activeElement)) f.push("DLG-FOCUS: " + label(document.activeElement || d));
      if (!(d.getAttribute("aria-label") || d.getAttribute("aria-labelledby"))) f.push("DLG-NAME");
      say(where, f); return true;
    };
    for (const p of pages) {
      D.page = p; location.hash = "#/" + p; await settle(700);
      const tabName = [...document.querySelectorAll("main [role=tab]")].filter(seen).map(label);
      for (const tab of tabName.length ? [...new Set(tabName)] : [""]) {
        if (tab) { if (!location.hash.startsWith("#/" + p)) { location.hash = "#/" + p; await settle(700); }
          const t = [...document.querySelectorAll("main [role=tab]")].filter(seen).find((x) => label(x) === tab); if (!t) continue; t.click(); await settle(500); D.n.tabs++; }
        const at = p + (tab ? " / " + tab : ""); D.at = at; say(at, measure());
        const home = location.hash, back = async () => { if (location.hash !== home) { location.hash = home; await settle(600); } };
        const names = [...new Set([...document.querySelectorAll("main button")].filter((b) => seen(b) && !b.disabled && b.getAttribute("role") !== "tab" && !b.closest("tbody tr:nth-child(n+3)")).map(label))].filter((x) => x && !SKIP.test(x)).slice(0, 25);
        for (const nm of names) {
          const b = [...document.querySelectorAll("main button")].filter(seen).find((x) => label(x) === nm); if (!b) continue;
          D.at = at + " > " + nm; press(b); await wait(250);
          if (!document.querySelector("main")?.innerText.trim()) { say(D.at, ["GONE"]); location.reload(); return; }
          if (menus().length && !dialogs().length) {
            D.n.menus++; const m = menus()[0], r = m.getBoundingClientRect();
            if (r.right > innerWidth + 1 || r.bottom > innerHeight + 1 || r.left < -1) say(D.at, ["MENU-OUT: " + Math.round(r.right) + "," + Math.round(r.bottom)]);
            const items = [...m.querySelectorAll('[role^="menuitem"]')].filter((x) => !x.disabled && x.getAttribute("aria-disabled") !== "true").map(label).filter((x) => !SKIP.test(x));
            for (const it of items) {
              if (!menus().length) { const again = [...document.querySelectorAll("main button")].filter(seen).find((x) => label(x) === nm); if (!again) break; press(again); await wait(200); }
              const e = [...(menus()[0]?.querySelectorAll('[role^="menuitem"]') ?? [])].find((x) => label(x) === it); if (!e) continue;
              D.at = at + " > " + nm + " > " + it; e.click(); await wait(250); await look(D.at); await closeAll(D.at); await back();
            }
          } else await look(D.at);
          await closeAll(D.at); await back();
        }
        const row = [...document.querySelectorAll("main tbody tr:not(.is-static)")].filter(seen)[0];
        if (row) { D.at = at + " > first row"; (row.querySelector("td strong") || row.cells[1] || row).click(); await settle(500); if (!(await look(D.at))) say(D.at, measure()); await closeAll(D.at); await back(); }
        if (errors.length) { say(at, errors.map((x) => "ERR: " + x)); errors = []; }
      }
    }
    removeEventListener("error", onErr); removeEventListener("unhandledrejection", onErr);
    delete D.known; D.at = ""; D.done = true;
  };

  /*
   * The page that is open now, without going anywhere: the editor, the sign-in page, a full-screen form. Every tab of every
   * strip, every button and menu entry, and one row of each kind (rows: a selector; kind: the row's name) with the panel it
   * opens. It clicks: only on a test server. Read window.deep.out while it works. skip: names not to press.
   */
  window.deepHere = async ({ rows = "", kind = (r) => label(r), skip = /^close|sign out|^run|^debug|^save|check in/i, restore, parts = ["open", "tabs", "rows"], tabs = /./ } = {}) => {
    const D = window.deep = { out: {}, n: { tabs: 0, dialogs: 0, menus: 0, buttons: 0, rows: 0 }, at: "", done: false }, known = new Set(), pressed = new Set(), body = document.body;
    const say = (where, list) => { for (const x of list) { const k = x.replace(/\d+ > \d+ /, ""); if (!known.has(k)) { known.add(k); (D.out[where] ??= []).push(x); } } };
    const onErr = (e) => say(D.at, ["ERR: " + String(e.message || e.reason?.message || e.reason).slice(0, 160)]);
    addEventListener("error", onErr); addEventListener("unhandledrejection", onErr);
    const closeAll = async () => {
      for (let i = 0; i < 4 && (dialogs().length || menus().length); i++) { esc(); await wait(120); }
      if (dialogs().length) { say(D.at, ["DLG-ESC: " + label(dialogs()[0])]);
        for (const d of dialogs().reverse()) { const b = [...d.querySelectorAll("button")].find((x) => /^(cancel|close|discard|done|leave)/i.test(label(x))); b?.click(); await wait(120); } }
    };
    const look = async () => {
      const d = dialogs().at(-1); if (!d) return false;
      D.n.dialogs++; await wait(250);
      const r = d.getBoundingClientRect(), f = measure(d).filter((x) => !/^(NARROW|MAIN-X)/.test(x));
      if (r.right > innerWidth + 1 || r.bottom > innerHeight + 1 || r.top < -1 || r.left < -1) f.push("DLG-SIZE: " + Math.round(r.width) + "x" + Math.round(r.height) + " in " + innerWidth + "x" + innerHeight);
      if (!d.contains(document.activeElement)) f.push("DLG-FOCUS: " + label(document.activeElement || d));
      if (!(d.getAttribute("aria-label") || d.getAttribute("aria-labelledby"))) f.push("DLG-NAME");
      say(D.at, f); return true;
    };
    const find = (nm) => [...document.querySelectorAll("button")].filter(seen).find((x) => label(x) === nm && !x.disabled);
    const pressAll = async (at) => {
      const names = [...new Set([...document.querySelectorAll("button")].filter((b) => seen(b) && !b.disabled && !b.matches("[role=tab]") && !(rows && b.closest(rows)) && !b.closest("tbody tr:nth-child(n+3)")).map(label))]
        .filter((x) => x && !pressed.has(x) && !skip.test(x) && !SKIP.test(x));
      for (const nm of names) {
        const b = find(nm); if (!b) continue;
        pressed.add(nm); D.n.buttons++; D.at = at + " > " + nm; press(b); await wait(200);
        if (!body.innerText.trim()) { say(D.at, ["GONE"]); return; }
        if (menus().length && !dialogs().length) {
          D.n.menus++; const m = menus()[0], r = m.getBoundingClientRect();
          if (r.right > innerWidth + 1 || r.bottom > innerHeight + 1 || r.left < -1 || r.top < -1) say(D.at, ["MENU-OUT: " + [r.left, r.top, r.right, r.bottom].map(Math.round)]);
          for (const it of [...m.querySelectorAll('[role^="menuitem"]')].filter((x) => !x.disabled && x.getAttribute("aria-disabled") !== "true").map(label).filter((x) => !SKIP.test(x) && !skip.test(x))) {
            if (!menus().length) { const again = find(nm); if (!again) break; press(again); await wait(150); }
            const e = [...(menus()[0]?.querySelectorAll('[role^="menuitem"]') ?? [])].find((x) => label(x) === it); if (!e) continue;
            D.at = at + " > " + nm + " > " + it; e.click(); await wait(200); if (!(await look())) say(D.at, measure(body)); await closeAll(); await restore?.();
          }
        } else if (!(await look())) say(D.at, measure(body));
        await closeAll(); await restore?.();
      }
    };
    D.at = "open"; say(D.at, measure(body)); if (parts.includes("open")) await pressAll("open");
    const strips = () => [...document.querySelectorAll("[role=tablist]")].filter(seen);
    if (parts.includes("tabs")) for (let i = 0; i < strips().length; i++) for (const t of [...strips()[i].querySelectorAll("[role=tab]")].filter(seen).map(label)) {
      const e = [...(strips()[i]?.querySelectorAll("[role=tab]") ?? [])].find((x) => label(x) === t); if (!e || /^close/i.test(t) || !tabs.test(t)) continue;
      press(e); await wait(350); D.n.tabs++; D.at = "tab " + t; say(D.at, measure(body)); await pressAll(D.at);
    }
    const kinds = new Set();
    if (rows && parts.includes("rows")) for (const r of [...document.querySelectorAll(rows)]) {
      const k = kind(r); if (!k || kinds.has(k) || !seen(r)) continue;
      kinds.add(k); r.scrollIntoView({ block: "nearest" }); press(r); await wait(150); D.n.rows++; D.at = "row " + k; say(D.at, measure(body)); await closeAll();
    }
    removeEventListener("error", onErr); removeEventListener("unhandledrejection", onErr);
    D.at = ""; D.done = true;
  };
})();
