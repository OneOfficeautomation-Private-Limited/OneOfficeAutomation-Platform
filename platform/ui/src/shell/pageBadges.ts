import { useCallback, useEffect, useState } from "react";
import { useHelpVersion } from "./helpCatalogue";
import { MENU_SECTIONS, pageBadge, type MenuPage, type PageBadge } from "./menu";
import { readPersonal, writePersonal } from "./personal";

/**
 * The console's New and Preview badges for one person (Phase 3.10, P10): which badge each menu page shows, by
 * shell/menu.ts pageBadge. Opening a page with a New badge marks it opened for that person in this browser, so its
 * badge goes; only such pages are remembered. The running version comes from the server's help links.
 */
export function usePageBadges(person: string | null, page: string, pages: MenuPage[] = MENU_SECTIONS.flatMap((s) => s.pages)): (p: MenuPage) => PageBadge | null {
  const version = useHelpVersion();
  const [opened, setOpened] = useState<string[]>(() => person ? readPersonal<string[]>(person, "pages.opened", []) : []);
  useEffect(() => { setOpened(person ? readPersonal<string[]>(person, "pages.opened", []) : []); }, [person]);
  useEffect(() => {
    if (!person || pages.find((p) => p.id === page)?.badge !== "new") return;
    const before = readPersonal<string[]>(person, "pages.opened", []);
    if (before.includes(page)) return;
    const next = [...before, page];
    writePersonal(person, "pages.opened", next);
    setOpened(next);
  }, [person, page]);   // eslint-disable-line react-hooks/exhaustive-deps
  return useCallback((p: MenuPage) => pageBadge(p, { version, opened }), [version, opened]);
}
