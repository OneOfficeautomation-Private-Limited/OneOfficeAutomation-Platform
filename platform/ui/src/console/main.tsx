import { setNonce } from "get-nonce";
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import "../fonts";
import "../theme.css";
import "../components/components.css";
import "../studio/studio.css";
import "./console.css";
import "../components/tables.css";
import { ConsoleApp } from "./ConsoleApp";
import { modulePart } from "../modules/pages";

// /embed/<link id> pages come from the low-code module
const EmbedApp = modulePart<object>("embed-app");

// Dialogs add one style element (to stop the page scrolling behind them). The security policy refuses inline styles
// unless they carry the page's nonce, which the server puts in this meta tag.
const nonce = document.querySelector<HTMLMetaElement>('meta[name="ooa-style-nonce"]')?.content;
if (nonce && nonce !== "__CSP_NONCE__") setNonce(nonce);

// A11: after a deploy the files an open console was built with are gone, so opening a part loaded on demand (the
// Studio, for one) fails and leaves a blank area. Load the page again once, which brings the new files; a second
// failure within a minute is left to show, so a server that is down never makes the page reload over and over.
window.addEventListener("vite:preloadError", (e) => {
  const last = Number(sessionStorage.getItem("ooa-reloaded-at") ?? 0);
  if (Date.now() - last < 60_000) return;
  sessionStorage.setItem("ooa-reloaded-at", String(Date.now()));
  e.preventDefault();
  window.location.reload();
});

// /embed/<link id>: an app shown inside another site (G68), with no sign-in and no menus
const embedded = window.location.pathname.startsWith("/embed/");
// the console as an app on phones (G69): the service worker only shows a notice when a page load finds no connection
if (!embedded && window.location.pathname.startsWith("/next/") && window.isSecureContext && "serviceWorker" in navigator)
  navigator.serviceWorker.register("./sw.js").catch(() => { /* the console works without it */ });
createRoot(document.getElementById("root")!).render(<StrictMode>{embedded && EmbedApp ? <EmbedApp /> : <ConsoleApp />}</StrictMode>);
