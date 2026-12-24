import type { UiModulePages } from "../pages";
import { GlobalSearch } from "./GlobalSearch";
import { SearchWords } from "./SearchWords";
import "./search.css";

/** The search module's console parts (G5): the top bar's search and Settings > Search > Other words per page. */
export const ui: UiModulePages = {
  parts: { "global-search": GlobalSearch, "search-words": SearchWords },
};
