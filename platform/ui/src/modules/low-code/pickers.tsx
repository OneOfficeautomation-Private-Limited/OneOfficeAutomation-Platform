import { useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import "./consoleApi";
import { Field, Select, TextInput } from "../../components";

/** Pickers the app builder and the Create app choices share: an agent or workflow, a Document Automation process, a storage bucket. */

/** The agent a button runs: chosen from the live agents (a typed path when the list cannot be read). */
export function AgentChoice({ api, value, onChange, label = "Agent", only }: { api: CrApi; value: string; onChange: (v: string) => void; label?: string;
  /** A10b: only paths ending so (.process.json: workflows). */
  only?: string }) {
  const [list, setList] = useState<string[] | null>(null);
  useEffect(() => { api.liveAgents().then((b) => setList(b.map((x) => x.path).filter((p) => !only || p.endsWith(only))), () => setList(null)); }, [api, only]);
  return <Field label={label}>{(id) => list && list.length
    ? <Select id={id} value={value} onChange={(e) => onChange(e.target.value)} options={[{ value: "", label: only ? "Choose a workflow" : "Choose an agent" },
        ...[...list, ...(value && !list.includes(value) ? [value] : [])].map((p) => ({ value: p, label: p.replace(/\.flow\.json$/, "").split("/").pop()!, group: p.includes("/") ? p.slice(0, p.lastIndexOf("/")) : undefined }))]} />
    : <TextInput id={id} value={value} placeholder="Finance/Refund.flow.json" onChange={(e) => onChange(e.target.value)} />}</Field>;
}

/** A10b: a Document Automation process by name (typed when the list cannot be read or is empty). */
export function ProcessChoice({ api, value, onChange }: { api: CrApi; value: string; onChange: (v: string) => void }) {
  const [list, setList] = useState<{ id: string; name: string; status?: string }[] | null>(null);
  useEffect(() => { api.appDocumentProcesses().then(setList, () => setList(null)); }, [api]);
  return <Field label="Process" hint="Only a live process takes documents">{(id) => list && list.length
    ? <Select id={id} value={value} onChange={(e) => onChange(e.target.value)} options={[{ value: "", label: "Choose a process" },
      ...list.map((p) => ({ value: p.name, label: p.name + (p.status && p.status !== "live" ? " (" + p.status + ")" : "") })),
      ...(value && !list.some((p) => p.name === value || p.id === value) ? [{ value, label: value + " (not found)" }] : [])]} />
    : <TextInput id={id} value={value} placeholder="Invoices" onChange={(e) => onChange(e.target.value)} />}</Field>;
}

/** A8: the storage bucket a file field keeps its files in. */
export function BucketChoice({ api, value, onChange }: { api: CrApi; value: string; onChange: (v: string) => void }) {
  const [list, setList] = useState<string[] | null | undefined>(undefined);
  useEffect(() => { api.dataBuckets().then((l) => setList(l.map((b) => b.name)), () => setList(null)); }, [api]);
  return <Field label="Storage bucket" hint="Where the files are kept (Manage > Data store)">{(id) => list !== null
    ? <Select id={id} value={value} onChange={(e) => onChange(e.target.value)} options={[{ value: "", label: !list ? "Loading…" : list.length ? "Choose a bucket" : "No buckets yet" },
        ...(list ?? []).map((b) => ({ value: b, label: b })), ...(list && value && !list.some((b) => b.toLowerCase() === value.toLowerCase()) ? [{ value, label: value + " (not found)" }] : [])]} />
    : <TextInput id={id} value={value} onChange={(e) => onChange(e.target.value)} />}</Field>;
}
