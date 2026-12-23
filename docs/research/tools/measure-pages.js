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
  const wait = (ms) => new Promise((r) => setTimeout(r, ms));
  const seen = (e) => { const r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0 && getComputedStyle(e).visibility !== "hidden"; };
  const name = (e) => e.tagName.toLowerCase() + (typeof e.className === "string" && e.className ? "." + e.className.trim().split(/\s+/).slice(0, 2).join(".") : "")
    + ' "' + (e.innerText || e.getAttribute("aria-label") || "").trim().replace(/\s+/g, " ").slice(0, 40) + '"';
  const scroller = (e, top) => { let p = e.parentElement; while (p && p !== top && !/(auto|scroll)/.test(getComputedStyle(p).overflowX)) p = p.parentElement; return p === top ? null : p; };

  function measure() {
    const main = document.querySelector("main"); if (!main) return ["no page"];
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
    for (const e of controls) if (!((e.innerText || "").trim() || e.getAttribute("aria-label") || e.title || e.labels?.length || e.getAttribute("aria-labelledby"))) add("NONAME", e.outerHTML.slice(0, 100));
    const boxes = controls.map((e) => [e, e.getBoundingClientRect()]).filter(([, r]) => r.bottom > 0 && r.top < innerHeight).slice(0, 200);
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
})();
