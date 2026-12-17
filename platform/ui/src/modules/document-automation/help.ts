/**
 * "How to use this page": a few short steps for every Document Automation screen, and one-line hints for the options
 * people ask about. Plain words, one action per step, so anyone can follow them. Kept in one place for translation.
 */
export type HelpPage = "overview" | "dashboard" | "inbox" | "process" | "review" | "processes" | "types" | "refdata" | "engines" | "testlab" | "testsets";

export const HELP: Record<HelpPage, { summary: string; steps: string[] }> = {
  overview: {
    summary: "Every process in one table: how it is set up and what is happening.",
    steps: [
      "Search, or filter by status, folder or how documents come in.",
      "Click a column title to sort by it. Click again to reverse.",
      "Show Activity for what is happening, or Set-up for how each process is set up.",
      "Click a row to open that process.",
      "Open Dashboard for the charts.",
    ],
  },
  dashboard: {
    summary: "How documents are doing, across every process, in charts.",
    steps: [
      "Read the numbers at the top: today, straight through, waiting, failed.",
      "Click an item under Needs attention to go where action is needed.",
      "Compare the days (7, 14, 30 or 90), and the straight-through rate per day.",
      "See which process has a review backlog or failures. Click its name to open it.",
      "Cloud cost shows when cloud opt-in is on.",
    ],
  },
  inbox: {
    summary: "Every process at a glance.",
    steps: [
      "Watch the Status column: Processing, Done or Needs review.",
      "Use the filters to find a process.",
      "Click a process to see its documents, or to add new ones.",
      "Documents of different kinds? Add them in One Inbox: it recognises each one.",
      "No process yet? Click New process.",
    ],
  },
  process: {
    summary: "Every document of this process, and adding new ones.",
    steps: [
      "Click Add documents, or drop files on the box, then Start processing.",
      "Use the filters to find documents.",
      "Needs review? Click Open to check it.",
      "Failed? The note says why. Fix the file and add it again.",
      "Click Export to download the results.",
    ],
  },
  review: {
    summary: "Check the values DocFlow was not sure about.",
    steps: [
      "Start with the highlighted field. The reason is shown under it.",
      "Click a field to see its box on the page. Click a box to find its field.",
      "Not found on the page? Look for the value yourself and type the right one.",
      "Tables: fix a cell, or add and remove rows.",
      "Click Approve and next (Ctrl+Enter) to save and open the next one.",
      "Wrong document? Click Reject or Change document type.",
    ],
  },
  processes: {
    summary: "Build a process step by step, from choosing it to going live.",
    steps: [
      "In step 1, choose a process, or click New process.",
      "In step 2, set where documents come in. Upload files to try it, even on a draft.",
      "Keep Read e-invoice data first on for e-invoices (Peppol, Factur-X, ZUGFeRD, XRechnung, ZATCA, India GST and others).",
      "In step 3, choose the document type and check its fields on the same screen.",
      "In step 6, give important fields, such as the total, a stricter threshold.",
      "Click Save draft as you go. On a live process, Save changes applies at once.",
      "In step 8, try 1–3 sample documents, then click Go live.",
    ],
  },
  types: {
    summary: "What DocFlow reads from each kind of document.",
    steps: [
      "Pick a type on the left to see its fields.",
      "Labels are the words DocFlow looks for on the page.",
      "Learned shows labels picked up from reviewers' corrections.",
      "Tick the languages on the documents. Need another? An administrator offers it in Engines, Languages.",
      "Need a new type? Click Teach from samples and add 1 to 5 example files.",
    ],
  },
  refdata: {
    summary: "Lists that checks look values up in, such as known suppliers.",
    steps: [
      "Click Upload a table and choose an Excel or CSV file.",
      "Click a table to see its rows. Search or filter to find a value.",
      "Use it in a process: Processes, Checks, Add check, Reference data lookup.",
      "Upload again when the list changes. The old list is replaced.",
    ],
  },
  engines: {
    summary: "Which engines read the pages, and when the cloud may be used.",
    steps: [
      "Leave Cloud opt-in off unless the client agreed to it.",
      "How pages are routed: choose when weak pages are read again, and by which engine.",
      "Engines: click On this server, Cloud reading or AI reading, then Test or Configure an engine.",
      "Languages: tick the languages people may choose for document types, then Save languages.",
      "Monthly cost: enter the client's volumes before turning the cloud on.",
    ],
  },
  testlab: {
    summary: "Try a document before going live. Nothing is saved.",
    steps: [
      "Choose a sample document and its type.",
      "Pick an engine, or switch on Compare two.",
      "Click Run test.",
      "Fix the process where a row differs or fails a check, then test again.",
      "Many documents to check? Open Test sets.",
    ],
  },
  testsets: {
    summary: "Compare engines on documents whose right values you know.",
    steps: [
      "Click New test set, or Add our sample set to start with generated invoices.",
      "Open a set. Click Add a document and type its right values.",
      "Or, in Review, open an approved document and click Add to test set.",
      "Click Run test and choose the engines to compare.",
      "Compare the results. The best in each column is marked.",
      "Check the documents with a wrong field, fix the process, then run again.",
    ],
  },
};

export const HINTS = {
  cloudOptIn: "Off: documents never leave this server. On: weak pages may go to paid cloud engines.",
  retryBelow: "Pages read with less confidence than this are read again.",
  localRetry: "A second free engine on this server. The better reading wins.",
  cloudEngine: "Reads pages that are still weak. Only with cloud opt-in on. Costs per page.",
  secondRead: "When the rules leave fields to a person, this engine reads the document again. Its value is taken only for those fields, and only when it is found on the page; a value read with confidence never changes.",
  processName: "A name people recognise, for example Supplier invoices.",
  watchedFolder: "DocFlow checks this folder and reads every new file.",
  ifFails: "Review: a person checks it. Reject: the document is refused. Warn: noted, nothing stops.",
  recognise: "DocFlow finds out what each document is and sends it to the matching process.",
  reviewReject: "The document is marked as rejected and nothing is delivered.",
  changeType: "Read the document again as another document type.",
  einvoiceFirst: "Uses an e-invoice's own XML instead of reading the page, and checks the values read against its QR code. Choose which standards below; all by default.",
  fieldThresholds: "A field listed here goes to review under its own level, not the one above: for example the total under 99%. "
    + "A level can also be lower: the built-in reader is 75% sure of names it takes from a heading (supplier, provider), so set those at 70%, "
    + "or let a Reference data lookup in step 5 confirm them.",
  wronglyAutoApproved: "Went straight through with a wrong value, so no one checked it. Keep this at 0.",
  addToTestSet: "Copies this document and its approved values into a test set, to test engines on it later.",
};
