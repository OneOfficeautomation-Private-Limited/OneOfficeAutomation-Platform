import type { WhatsNewEntry } from "../api/client";
import { Button, Dialog } from "../components";
import { docLink } from "../shell/helpCatalogue";

/** Newest first; entries of one day keep the file's order. */
export const newestFirst = (entries: WhatsNewEntry[]) => entries.map((e, i) => [e, i] as const)
  .sort(([a, i], [b, j]) => b.date.localeCompare(a.date) || i - j).map(([e]) => e);

/** Whether there are entries newer than the last date the person saw (none seen yet: every entry is new). */
export const hasUnseen = (entries: WhatsNewEntry[], seen: string) => entries.some((e) => e.date > seen);

/** "3 Dec 2026", in the browser's language. */
const day = (iso: string) => {
  const d = new Date(iso + "T00:00:00");
  return isNaN(d.getTime()) ? iso : d.toLocaleDateString(undefined, { day: "numeric", month: "short", year: "numeric" });
};

/**
 * Help > What's new (Phase 1.9): what changed in Studio and One CommandCenter, newest first, from the whats-new.json
 * Studio carries. Each entry links to its docs page. Opening it marks every entry as seen (the dot on Help goes).
 */
export function WhatsNewDialog({ entries, seen, onClose }: { entries: WhatsNewEntry[]; seen: string; onClose: () => void }) {
  const list = newestFirst(entries);
  return (
    <Dialog open onClose={onClose} title="What's new" width={620} footer={<Button kind="primary" onClick={onClose}>Close</Button>}>
      {!list.length ? <p className="st-muted">Nothing to show yet.</p> : <ul className="st-news" aria-label="What's new, newest first">
        {list.map((e, i) => <li key={i} className="st-news-item">
          <div className="st-news-head">
            <strong>{e.title}</strong>
            {e.date > seen && <span className="st-pill st-news-new">New</span>}
            <span className="st-news-date">{day(e.date)}</span>
          </div>
          <p>{e.text}{e.doc && <> <a href={docLink(e.doc)} target="_blank" rel="noopener noreferrer" aria-label={"Read more about " + e.title}>Read more</a></>}</p>
        </li>)}
      </ul>}
    </Dialog>
  );
}
