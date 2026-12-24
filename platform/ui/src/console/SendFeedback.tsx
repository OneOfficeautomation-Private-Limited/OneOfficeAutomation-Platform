import { useState } from "react";
import type { CrApi, FeedbackKinds } from "../api/cr";
import { Button, Dialog, Field, Select, TextArea } from "../components";

/**
 * Help > Send feedback as a short form (G3, 16 Dec 2026): what it is about and a few words; the server files it as a
 * request on the support portal with the version and page. Shown only when the server says the form is set up
 * (GET /api/feedback); otherwise the Help menu opens the feedback address.
 */
export function SendFeedbackDialog({ api, kinds, onClose, page = location.hash }: { api: CrApi; kinds: FeedbackKinds; onClose: () => void; page?: string }) {
  const first = Object.keys(kinds)[0] ?? "other";
  const [kind, setKind] = useState(first);
  const [text, setText] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<{ ticket?: string; url?: string } | null>(null);
  const ready = text.trim().length >= 5 && text.length <= 4000;
  const send = () => {
    setBusy(true); setError(null);
    api.sendFeedback({ kind, text: text.trim(), page }).then((r) => setDone({ ticket: r.ticket ?? undefined, url: r.url }),
      (e: unknown) => setError(e instanceof Error ? e.message : String(e))).finally(() => setBusy(false));
  };
  if (done) return <Dialog open title="Feedback sent" width={480} onClose={onClose} footer={<Button kind="primary" onClick={onClose}>Close</Button>}>
    <p>Thank you. {done.ticket ? <>Your request is <strong>{done.ticket}</strong>{done.url ? <> (<a href={done.url} target="_blank" rel="noopener noreferrer">open it</a>)</> : null}.</> : "It was sent to the support team."}</p>
  </Dialog>;
  return <Dialog open title="Send feedback" width={520} onClose={onClose} footer={<>
    <Button kind="secondary" onClick={onClose}>Cancel</Button>
    <Button kind="primary" disabled={!ready || busy} onClick={send}>{busy ? "Sending…" : "Send"}</Button></>}>
    <p className="cc-list-hint">Goes to the support team as a request, with this product's version and the page you are on.</p>
    <Field label="What is it about">
      {(id) => <Select id={id} value={kind} onChange={(e) => setKind(e.target.value)} options={Object.entries(kinds).map(([value, label]) => ({ value, label }))} />}
    </Field>
    <Field label="Your feedback" hint={text.length > 4000 ? "At most 4000 characters" : "What happened, or what you would like"}>
      {(id) => <TextArea id={id} rows={6} maxLength={4000} value={text} onChange={(e) => setText(e.target.value)} />}
    </Field>
    {error && <p role="alert" className="st-alert">{error}</p>}
  </Dialog>;
}
