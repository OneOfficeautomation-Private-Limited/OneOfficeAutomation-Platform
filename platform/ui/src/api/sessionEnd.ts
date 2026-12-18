/**
 * RU-058: One CommandCenter's answer that the session has ended (CR.UNAUTHENTICATED on a request made while signed
 * in), told to the shell once for every page: the console then clears what it shows and offers Sign in, instead of
 * each page keeping its old data with a small "Please sign in" alert.
 */
export const SESSION_ENDED = "ooa:session-ended";

/** Called by the API client when a request is refused because there is no session. */
export function announceSessionEnd() {
  if (typeof window !== "undefined") window.dispatchEvent(new Event(SESSION_ENDED));
}

/** Calls `then` each time the session is found to have ended; returns the function that stops listening. */
export function onSessionEnd(then: () => void): () => void {
  window.addEventListener(SESSION_ENDED, then);
  return () => window.removeEventListener(SESSION_ENDED, then);
}
