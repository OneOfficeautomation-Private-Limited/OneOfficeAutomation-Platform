import { useState } from "react";
import { Button } from "./Button";
import { TextInput } from "./Field";
import { Icon } from "./Icon";

/**
 * Thumbs up or down on an AI answer, with an optional comment (Phase 4.13). The thumbs is sent at once; a comment can
 * follow and is added to it. send says where it goes (POST /api/ai/feedback, or Studio's way to it); the server keeps
 * a snapshot of the question and the answer with personal data masked. compact shows the two buttons only.
 */
export function AiFeedback({ send, compact = false, label = "Was this answer helpful?" }:
  { send: (rating: 1 | -1, comment?: string) => Promise<unknown>; compact?: boolean; label?: string }) {
  const [rating, setRating] = useState<1 | -1 | null>(null);
  const [comment, setComment] = useState("");
  const [asking, setAsking] = useState(false);
  const [state, setState] = useState<"idle" | "saving" | "saved" | "error">("idle");
  const [error, setError] = useState<string | null>(null);
  const save = (r: 1 | -1, c?: string) => {
    setState("saving"); setError(null);
    send(r, c).then(() => setState("saved"), (e) => { setState("error"); setError(e instanceof Error ? e.message : String(e)); });
  };
  const rate = (r: 1 | -1) => { setRating(r); setAsking(true); save(r); };
  return <div className={"ui-feedback" + (compact ? " is-compact" : "")} role="group" aria-label="Feedback on this answer">
    {!compact && <span className="ui-feedback-q">{label}</span>}
    <button type="button" className="ui-btn ui-btn-plain ui-feedback-btn" aria-pressed={rating === 1} disabled={state === "saving"} onClick={() => rate(1)}
      aria-label="Helpful" title="Helpful"><Icon name="thumbup" size={14} />{!compact && <span>Helpful</span>}</button>
    <button type="button" className="ui-btn ui-btn-plain ui-feedback-btn" aria-pressed={rating === -1} disabled={state === "saving"} onClick={() => rate(-1)}
      aria-label="Not helpful" title="Not helpful"><Icon name="thumbdown" size={14} />{!compact && <span>Not helpful</span>}</button>
    {asking && rating != null && <form className="ui-feedback-more" onSubmit={(e) => { e.preventDefault(); if (comment.trim()) { save(rating, comment.trim()); setAsking(false); } }}>
      <TextInput aria-label="Comment (optional)" placeholder={rating < 0 ? "What was wrong? (optional)" : "What was useful? (optional)"} maxLength={1000}
        value={comment} onChange={(e) => setComment(e.target.value)} />
      <Button kind="secondary" type="submit" disabled={!comment.trim() || state === "saving"}>Send comment</Button>
    </form>}
    {state === "saved" && <span className="ui-feedback-done" role="status">{asking ? "Noted." : "Thanks, noted."}</span>}
    {state === "error" && <span className="ui-feedback-err" role="alert">{error}</span>}
  </div>;
}
