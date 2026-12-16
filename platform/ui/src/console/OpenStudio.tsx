/**
 * Open OneAgentStudio (Studio step S1): where this One CommandCenter does not serve OneAgentStudio itself (it is not
 * started with `ooa server`), people build agents in the OneAgentStudio of their own computer, which comes with the
 * runner and listens on http://localhost:8710. The link opens it in a new tab; the line says how to start it first.
 */
export const LOCAL_STUDIO = "http://localhost:8710/";

export function OpenStudioLink() {
  return <a className="ui-btn ui-btn-secondary cc-btn-link" href={LOCAL_STUDIO} target="_blank" rel="noopener noreferrer">Open OneAgentStudio</a>;
}

/** The short line beside the link; {@code connect}: on My devices, where Connect to my computer gives the runner. */
export function OpenStudioHint({ connect = false }: { connect?: boolean }) {
  return <p className="cc-list-hint cc-studio-hint">Start OneAgentStudio from the Start menu first; it comes with the runner{connect ? " (Connect to my computer gives you the runner)" : ""}.</p>;
}
