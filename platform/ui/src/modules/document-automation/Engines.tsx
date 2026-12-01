import { useEffect, useState } from "react";
import type { DocFlowApi, EngineOption, Routing } from "./api";
import { CostSection } from "./engines/CostSection";
import { EngineCatalog } from "./engines/EngineCatalog";
import { EnginesOverview } from "./engines/EnginesOverview";
import { OptInSwitch } from "./engines/OptInSwitch";
import { PluginsSection } from "./engines/PluginsSection";
import { RoutingSection } from "./engines/RoutingSection";
import { LanguagesPanel } from "./languages";
import { Loading, reportError, useLoad, dfHash } from "./ui";

export const ENGINE_SECTIONS = [
  { id: "overview", label: "Overview" }, { id: "routing", label: "How pages are routed" }, { id: "catalog", label: "Engines" }, { id: "plugins", label: "Plug-ins" },
  { id: "languages", label: "Languages" }, { id: "cost", label: "Monthly cost" },
] as const;
type SectionId = typeof ENGINE_SECTIONS[number]["id"];
const OPTION_IDS: EngineOption["id"][] = ["onecore", "oneconnect", "onemind"];

/**
 * Engines, in sections of their own, each with the whole page: how a page is routed, the engines of each option, the
 * languages offered for document types (what the OCR engines here can read), and the monthly cost. Cloud opt-in stays
 * at the top, as it changes routing, engines and cost. #/engines/<section>[/<option>].
 */
export function Engines({ api, onOptIn, section, option }: { api: DocFlowApi; onOptIn?: (on: boolean) => void; section?: string; option?: string }) {
  const [data, reload] = useLoad(() => api.engines(), [api]);
  const [routing, setRouting] = useState<Routing | null>(null);
  const [saved, setSaved] = useState(false);
  useEffect(() => { if (data) setRouting(data.routing); }, [data]);
  if (!data || !routing) return <Loading />;

  const current: SectionId = ENGINE_SECTIONS.some((s) => s.id === section) ? section as SectionId : "overview";
  const optionId = OPTION_IDS.includes(option as EngineOption["id"]) ? option as EngineOption["id"] : "onecore";
  const save = async (r: Routing) => {
    try { await api.saveRouting(r); setSaved(true); onOptIn?.(r.cloudOptIn); reload(); } catch (e) { reportError(e); }
  };
  // every cloud engine that reads pages, from any option pack (ABBYY reads whole documents, not single weak pages)
  const cloudEngines = data.options.flatMap((o) => o.engines).filter((e) => e.runs === "cloud" && e.does === "Reads pages" && e.id !== "abbyy");

  return (
    <div className="df-page">
      <div className="df-page-head">
        <div><h2>Engines</h2><p>Which engines read the pages, when the cloud may be used, and what it costs.</p></div>
        <span className="df-grow" />
        <OptInSwitch on={routing.cloudOptIn} onChange={(on) => { const r = { ...routing, cloudOptIn: on }; setRouting(r); void save(r); }} />
      </div>
      <nav className="df-seg df-seg-wide" aria-label="Engine sections">
        {ENGINE_SECTIONS.map((s) => (
          <a key={s.id} href={dfHash() + "engines/" + s.id} aria-current={s.id === current ? "page" : undefined}>{s.label}</a>
        ))}
      </nav>
      {current === "overview" && <EnginesOverview routing={routing} options={data.options} dirty={JSON.stringify(routing) !== JSON.stringify(data.routing)}
        onChange={(r) => { setSaved(false); setRouting(r); }} onSave={() => save(routing)} />}
      {current === "routing" && <RoutingSection routing={routing} cloudEngines={cloudEngines} engines={data.options.flatMap((o) => o.engines)} saved={saved} claude={data.claude}
        onChange={(r) => { setSaved(false); setRouting(r); }} onSave={() => save(routing)} />}
      {current === "catalog" && <EngineCatalog api={api} options={data.options} optionId={optionId} optIn={routing.cloudOptIn}
        onOption={(id) => { location.hash = dfHash() + "engines/catalog/" + id; }} onChanged={reload} />}
      {current === "plugins" && <PluginsSection api={api} options={data.options} onChanged={reload} />}
      {current === "languages" && <LanguagesPanel api={api} />}
      {current === "cost" && <CostSection optIn={routing.cloudOptIn} claude={data.claude} prices={data.prices} />}
    </div>
  );
}
