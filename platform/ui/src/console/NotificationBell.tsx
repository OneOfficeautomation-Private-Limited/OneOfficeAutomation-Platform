import { useEffect, useRef, useState } from "react";
import type { AppNotification, CrApi, CrUser } from "../api/cr";
import { Icon } from "../components";
import { NotificationPreferences } from "./NotificationPreferences";

/**
 * The bell (G2 N1, 16 Dec 2026; docs/design/notifications-architecture.md): for everyone, a panel with their own
 * notifications (runs, runners, alerts they may see), newest first, an unread count, a Needs attention filter,
 * Acknowledge for alerts, and See all alerts. When the notifications module is switched off or not installed the
 * bell is as before: the open alerts, for people who see Monitor, leading to Monitor > Alerts.
 */
const POLL_MS = 60000;
const SEVERITY_NAME: Record<AppNotification["severity"], string> = { critical: "Critical", error: "Error", warning: "Warning", info: "Information", success: "Done" };

/** "just now", "5 min ago", "3 h ago", "2 d ago". */
export function ago(iso: string, now = Date.now()): string {
  const s = Math.max(0, Math.round((now - new Date(iso).getTime()) / 1000));
  if (s < 60) return "just now";
  if (s < 3600) return Math.floor(s / 60) + " min ago";
  if (s < 86400) return Math.floor(s / 3600) + " h ago";
  return Math.floor(s / 86400) + " d ago";
}

export function NotificationBell({ api, user }: { api: CrApi; user: CrUser }) {
  const can = (p: string) => user.permissions.includes(p);
  // null: not known yet; false: the module is off, so the old bell
  const [enabled, setEnabled] = useState<boolean | null>(null);
  const [unread, setUnread] = useState(0);
  const [alerts, setAlerts] = useState<number | null>(null);
  const [open, setOpen] = useState(false);
  const [filter, setFilter] = useState<"all" | "attention">("all");
  const [items, setItems] = useState<AppNotification[] | null>(null);
  const [more, setMore] = useState(false);
  const [failed, setFailed] = useState(false);
  const [settings, setSettings] = useState(false);   // N2: the cog's dialog
  const box = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const load = () => api.notificationCount().then((r) => { setEnabled(r.enabled); setUnread(r.unread ?? 0); }, () => setEnabled(false));
    load(); const t = setInterval(load, POLL_MS); return () => clearInterval(t);
  }, [api]);
  useEffect(() => {   // the old bell: open alerts for people who see Monitor
    if (enabled !== false || !can("analytics.view")) return;
    const load = () => api.alerts({ status: "open", limit: "1" }).then((r) => setAlerts(r.open), () => {});
    load(); const t = setInterval(load, POLL_MS); return () => clearInterval(t);
  }, [api, enabled]);   // eslint-disable-line react-hooks/exhaustive-deps

  const loadList = (f = filter) => {
    setFailed(false);
    api.notifications(f === "attention" ? { filter: "attention" } : {}).then((r) => {
      if (!r.enabled) { setEnabled(false); setOpen(false); return; }
      setItems(r.notifications ?? []); setMore(!!r.more); setUnread(r.unread ?? 0);
    }, () => setFailed(true));
  };
  useEffect(() => { if (open) loadList(); }, [open, filter]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {   // closes on Escape and on a click outside
    if (!open) return;
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") setOpen(false); };
    const click = (e: MouseEvent) => { if (box.current && !box.current.contains(e.target as Node)) setOpen(false); };
    addEventListener("keydown", key); addEventListener("mousedown", click);
    return () => { removeEventListener("keydown", key); removeEventListener("mousedown", click); };
  }, [open]);

  if (enabled === null) return null;
  if (!enabled) return alerts != null ? <a className="st-top-icon cc-bell" href="#/alerts" aria-label={"Open alerts: " + alerts} title="Open alerts">
    <Icon name="bell" size={16} />{alerts > 0 && <span className="cc-badge">{alerts}</span>}</a> : null;

  const markRead = (ids: string[]) => {
    if (!ids.length) return Promise.resolve();
    setItems((xs) => xs?.map((x) => ids.includes(x.id) ? { ...x, read: true } : x) ?? null);
    return api.readNotifications({ ids }).then((r) => setUnread((u) => Math.max(0, u - r.read)), () => {});
  };
  const openOne = (n: AppNotification) => {
    if (!n.read) markRead([n.id]);
    setOpen(false);
    if (n.link) location.hash = n.link;
  };
  const acknowledge = (n: AppNotification) => {
    if (!n.alert_id) return;
    api.acknowledgeAlerts([n.alert_id]).then(() => markRead([n.id]), () => setFailed(true));
  };
  const readAll = () => api.readNotifications({ all: true }).then(() => { setUnread(0); setItems((xs) => xs?.map((x) => ({ ...x, read: true })) ?? null); }, () => setFailed(true));
  const label = unread > 0 ? "Notifications: " + unread + " unread" : "Notifications";

  return (
    <div className="cc-notify" ref={box}>
      <button type="button" className="st-top-icon cc-bell" aria-label={label} title="Notifications" aria-expanded={open} aria-haspopup="dialog" onClick={() => setOpen((o) => !o)}>
        <Icon name="bell" size={16} />{unread > 0 && <span className="cc-badge" aria-hidden="true">{unread > 99 ? "99+" : unread}</span>}
      </button>
      {open && <div className="cc-notify-panel" role="dialog" aria-label="Notifications">
        <div className="cc-notify-head">
          <strong>Notifications</strong>
          <div className="cc-notify-filter" role="group" aria-label="Show">
            <button type="button" aria-pressed={filter === "all"} onClick={() => setFilter("all")}>All</button>
            <button type="button" aria-pressed={filter === "attention"} onClick={() => setFilter("attention")}>Needs attention</button>
          </div>
          {unread > 0 && <button type="button" className="cc-notify-link" onClick={readAll}>Mark all as read</button>}
          <button type="button" className="st-top-icon cc-notify-cog" aria-label="Notification settings" title="Notification settings"
            onClick={() => { setOpen(false); setSettings(true); }}><Icon name="gear" size={14} /></button>
        </div>
        {failed && <p className="cc-notify-none" role="alert">Notifications could not be loaded. <button type="button" className="cc-notify-link" onClick={() => loadList()}>Try again</button></p>}
        {!failed && items == null && <p className="cc-notify-none">Loading…</p>}
        {!failed && items?.length === 0 && <p className="cc-notify-none">{filter === "attention" ? "Nothing needs attention." : "No notifications yet. Failed runs, runners that stop and alerts appear here."}</p>}
        {items && items.length > 0 && <ul className="cc-notify-list">
          {items.map((n) => <li key={n.id} className={"cc-notify-item" + (n.read || n.cleared ? "" : " is-unread") + (n.cleared ? " is-cleared" : "")}>
            <span className={"cc-ndot is-" + n.severity} title={SEVERITY_NAME[n.severity]} aria-label={SEVERITY_NAME[n.severity]} role="img" />
            <button type="button" className="cc-notify-open" onClick={() => openOne(n)}>
              <span className="cc-notify-title">{n.title}</span>
              {n.message && <span className="cc-notify-msg">{n.message}</span>}
              <span className="cc-notify-when">{ago(n.created)}{n.cleared ? " · cleared" : n.read ? "" : " · unread"}</span>
            </button>
            {n.alert_id && can("analytics.view") && !n.read && <button type="button" className="cc-notify-link" onClick={() => acknowledge(n)}>Acknowledge</button>}
          </li>)}
        </ul>}
        <div className="cc-notify-foot">
          {more && <span>Showing the newest {items?.length}.</span>}
          {can("analytics.view") && <a href="#/alerts" onClick={() => setOpen(false)}>See all alerts</a>}
        </div>
      </div>}
      {settings && <NotificationPreferences api={api} onClose={() => { setSettings(false); api.notificationCount().then((r) => setUnread(r.unread ?? 0), () => {}); }} />}
    </div>
  );
}
