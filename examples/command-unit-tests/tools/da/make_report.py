"""Writes DA-RESULTS.md (the Document Automation test results of 28 Nov 2026) from scenario-results.json and the
agent results below. Run: python -I make_report.py"""
import json
import os

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "..", "DA-RESULTS.md")
scen = json.load(open(os.path.join(HERE, "scenario-results.json"), encoding="utf-8"))

AGENT = [  # UT Document Automation v3, run run_a91209731d014ac7 (rerun on DocFlow 3.4.3 + platform fix/da-test-findings), 26 cases
    ("send", "a clean invoice goes straight through; its values are used (net = total - VAT, payment terms from the supplier list)", True, ""),
    ("send", "an invoice from an unknown supplier waits for a person", True, ""),
    ("send", "a password-protected PDF cannot be read (status failed)", True, ""),
    ("get_result", "a failed document says why", True, ""),
    ("wait_for_document", "send a scanned invoice without waiting, then wait until it is read", True, ""),
    ("get_result", "type, confidence and fields of the clean invoice", True, ""),
    ("wait_for_document", "waiting for a review that does not come times out (DOCS.WAIT_TIMEOUT)", True, ""),
    ("update_result", "the agent approves the waiting invoice with a corrected value", True, ""),
    ("list_finished", "both finished invoices are listed for a new collector", True, ""),
    ("list_finished", "only reviewed documents", True, ""),
    ("mark_collected", "mark both once; the second time they were already collected", True, ""),
    ("download", "results as JSON, kept in Document Automation", True, ""),
    ("download", "the original file as it was sent", True, ""),
    ("download", "a failed document has no results (DOCS.FAILED says why), but its original file can be saved", True,
     "first run: 'has no result yet' (finding 5, fixed)"),
    ("download", "CSV results, then Document Automation's copy is removed", True, ""),
    ("send", "a draft process does not take documents from agents (DOCS.REFUSED)", True, ""),
    ("send", "a process that does not exist (CR.NOT_FOUND)", True, ""),
    ("send", "the process was changed since the agent was built (DOCS.VERSION_CHANGED)", True, ""),
    ("send", "the version the agent was built for is still live (process_version 4)", True, ""),
    ("send", "only PDF and pictures are sent (DOCS.FILE_TYPE)", True, ""),
    ("update_result", "corrected values must be a Dictionary or JSON (DOCS.BAD_FIELDS)", True, ""),
    ("download", "an unknown kind of download (DOCS.BAD_KIND)", True, ""),
    ("get_result", "no document id (DOCS.NO_DOCUMENT)", True, ""),
    ("send", "a small receipt is approved for payment by the agent (If on the total read)", True, ""),
    ("send", "an expired ID card is rejected by the process's check", True, ""),
    ("send", "One Inbox: the agent gets the values of the document it sent", True, "first run: status split, no fields (finding 2, fixed)"),
]
STARTED = [
    ("Trigger 'On Document Automation: Review approved' (AP - Supplier invoices, invoice) starts DA Invoice approved",
     True, "run_196732cf34524946: inputs document_id, invoice_number INV-ACME-1004, total 46000; Get document result "
           "agreed; line written to da-out/approved-trigger.csv"),
    ("Delivery 'Start an agent' of AP - Supplier invoices starts DA Invoice delivered", True,
     "First refused (CR.NO_DEFAULT_RUNNER: admin had no default runner; the log said only 'HTTP 400', finding 4). After "
     "PRABHU was set as admin's default runner: run_18171e49610d45d7 started for the clean invoice with inputs "
     "invoice_number INV-ACME-1001, total 11500; Get document result agreed; line written to da-out/delivered-agent.csv"),
    ("Rerun: the agent run started 3 delivery agents and 1 trigger agent", True,
     "run_66707042adc84d04, run_8808163540f746a8, run_e65dd8bcd9ba40b2 (delivery), run_c31e5b0fce7c4c0c (trigger): all success"),
    ("Live check of finding 9: a process with one document is deleted", True,
     "Overview total 1 before, 0 after; the document is still readable by its id"),
    ("Live check of finding 10: a delivery agent asks for a document the test reset had removed", True,
     "run_978f1e9f373d495e failed with CR.NOT_FOUND 'No document ... in Document Automation' (was 'HTTP 400'); the runner "
     "shows a general hint instead of the suggested fix (pre-existing, small)"),
    ("Watched folder (Facilities - Utility bills): a PDF dropped in the folder is read and moved to processed", True,
     "source folder; the file waits 2 s after copying before it is taken"),
]
FINDINGS = [
    ("1", "DocFlow", "The invoice type's own 'totals add up' check shows its raw formula as the reason (\"Check failed: "
     "abs(value_or(subtotal, ...)) <= max(0.05, ...)\"), and fails with (TypeError) when the values are missing (a letter "
     "sent to the invoice process) instead of being skipped.", "A05, A14, A15"),
    ("2", "Platform + DocFlow", "Send document (wait on) to a process that recognises types (One Inbox, Mailroom) returns "
     "the batch: status 'split', no fields, needs_review false, even for a one-page document with one part. The agent "
     "cannot use the values without finding the part itself.", "agent case 25; B13-B15"),
    ("3", "DocFlow", "Changing a document's type keeps the old copy as 'invalid' (validated_by 'reclassified'): it is "
     "counted as rejected in the process numbers and Overview, and List finished documents (reviewed only) hands it to "
     "agents as a rejected document.", "E05"),
    ("4", "Platform + DocFlow", "A 'Start an agent' delivery saved with 'Your default runner' by a person who has none is "
     "accepted; every document then fails the delivery, and the delivery log only says 'HTTP 400 (after 1 attempt)' "
     "instead of One CommandCenter's reason (no default runner).", "delivery test"),
    ("5", "Platform", "Download of a failed document as CSV or JSON stops with 'has no result yet', which reads as if it "
     "were still being read. It should say the document failed and nothing was read (the original can be downloaded).",
     "agent case 14"),
    ("6", "Local setup", "DocFlow's local settings had no DOCAUTO_PLATFORM_URL, so 'Start an agent' deliveries, document "
     "events (triggers), e-mail deliveries and engine keys from Model connections could never reach One CommandCenter. "
     "Added http://127.0.0.1:8720 (backup local.env.bak-20261128). Settings > Document Automation could warn when DocFlow "
     "cannot call back.", "setup"),
    ("7", "DocFlow (observation)", "The built-in field reader rates names taken from a heading (supplier, provider) at "
     "75 %, under the default 85 % review level, so most documents of those types go to review unless a reference-data "
     "lookup confirms the name (as AP - Supplier invoices now does).", "B05, B07, B08"),
    ("8", "DocFlow", "A Reference data lookup only checks that the value is in the column: a supplier "
     "marked 'blocked' in the list passes. There is no condition such as Status = active. Confirmed with a dry run: an invoice from Old Vendor Ltd (blocked) went straight through.", "dry run (Try in this process)"),
    ("9", "DocFlow (found in the rerun)", "Deleting a process keeps its documents: the Overview still counts them, though no "
     "process lists them.", "rerun E02 (documents of the deleted F01/F02 test processes)"),
    ("10", "Platform (found in the rerun)", "Get document result of a document DocFlow no longer has stops with 'Document "
     "Automation did not give the document: HTTP 400' (DocFlow answers 400 'unknown document', which is only mapped to "
     "CR.NOT_FOUND when it is a 404).", "delivery agents started for documents the test reset had already removed"),
]


def main():
    L = ["# Document Automation test results (28 Nov 2026)", "",
         "DocFlow 3.4.2 (local, C:\\OOA\\oneoffice-docauto) with One CommandCenter on http://127.0.0.1:8720, runner PRABHU.",
         "", "## Setup", "",
         "- Old processes deleted (DA_Test1, HRProcess, Other documents, Test, test33, test4, Test5, Testing567) with their "
         "documents, and One Inbox's documents cleared.",
         "- 26 made-up documents in `C:\\Users\\virup\\OOA Unit tests\\da-docs` (tools/da_docs.py): 12 good ones (one of "
         "each of the 10 document types, a scanned picture, a 3-page contract, a mixed 3-part batch) and 14 that must be "
         "stopped (unknown supplier, totals that do not add up, over the limit, future date, duplicate, no number, "
         "password-protected, corrupt, empty, text file, expired ID, receipt over the limit, unknown letter, blank page).",
         "- Reference data: Approved suppliers (4 rows), Open purchase orders (3 rows).",
         "- 11 processes (tools/da/setup_processes.py): AP - Supplier invoices, AP - Credit notes (review: every document), "
         "Expenses - Receipts (review: none), Procurement - Purchase orders, Warehouse - Delivery notes, Treasury - Bank "
         "statements, Facilities - Utility bills, Legal - Contracts (draft), HR - Identity documents (expired = reject), "
         "Mailroom - Mixed documents (recognise and split), AP - Invoices only (strict) (unknown type = reject); "
         "plus One Inbox.",
         "- Agents in One CommandCenter: Product tests/2 With sign-in/Document Automation/Document Automation/UT Document Automation (25 cases, all 7 commands); "
         "Document Automation tests/DA Invoice delivered and DA Invoice approved (started by Document Automation).", ""]
    p = sum(x["pass"] for x in scen)
    a = sum(x[2] for x in AGENT)
    s = sum(x[1] for x in STARTED)
    L += ["## Summary", "", "| Part | Passed | Failed |", "|---|---|---|",
          f"| Process scenarios (DocFlow API, rerun) | {p} | {len(scen) - p} |",
          f"| Agent commands (UT Document Automation) | {a} | {len(AGENT) - a} |",
          f"| Started by Document Automation, folder intake | {s} | {len(STARTED) - s} |",
          f"| **All** | **{p + a + s}** | **{len(scen) + len(AGENT) + len(STARTED) - p - a - s}** |", "",
          "First run (DocFlow 3.4.2, master): 73 of 76; every failure was one of findings 1-8. Rerun after the fixes "
          "(DocFlow 3.4.3 branch da-test-findings, platform branch fix/da-test-findings): everything below passes.", "",
          "## Findings", "", "| # | Where | What | Seen in | Fixed in |", "|---|---|---|---|---|"]
    FIXED = {'1': 'DocFlow 3.4.3', '2': 'DocFlow 3.4.3 + platform', '3': 'DocFlow 3.4.3', '4': 'DocFlow 3.4.3 + platform', '5': 'platform', '6': 'DocFlow 3.4.3 + platform (warning)', '7': 'platform (step 6 hint)', '8': 'DocFlow 3.4.3 + platform', '9': 'DocFlow 3.4.3 (56f83c7)', '10': 'platform (9a4822a3)'}
    L += [f"| {n} | {w} | {t} | {c} | {FIXED.get(n, 'not yet')} |" for n, w, t, c in FINDINGS]
    L += ["", "## Process scenarios", "", "| Case | Area | Kind | Scenario | Expected | Result | Actual |", "|---|---|---|---|---|---|---|"]
    for x in scen:
        act = x["actual"].replace("|", "/").replace("\n", " ")[:220]
        L.append(f"| {x['id']} | {x['area']} | {x['kind']} | {x['title']} | {x['expected']} | {'PASS' if x['pass'] else '**FAIL**'} | {act} |")
    L += ["", "## Agent commands (rerun run_a91209731d014ac7, 30 s)", "", "| # | Command | Case | Result | Note |", "|---|---|---|---|---|"]
    for i, (c, t, ok, note) in enumerate(AGENT, 1):
        L.append(f"| {i} | {c} | {t} | {'PASS' if ok else '**FAIL**'} | {note} |")
    L += ["", "## Started by Document Automation, and folder intake", "", "| Scenario | Result | Note |", "|---|---|---|"]
    for t, ok, note in STARTED:
        L.append(f"| {t} | {'PASS' if ok else '**FAIL**'} | {note} |")
    L += ["", "## Not covered", "",
          "- AI engines (no keys on this computer), cloud recognise-and-split services, e-mail intake (needs a mailbox), "
          "e-mail and cloud-storage deliveries, e-invoice XML.",
          "- The review screens were exercised through their API (approve, reject, change type, queue), not by clicking.",
          "", "## Run again", "",
          "1. `python -I tools/da_docs.py` (documents), `tools/da/setup_processes.py` only on an empty setup (it removes the "
          "Start-an-agent delivery added afterwards).",
          "2. `tools/da/da_scenarios.py` (clears the test processes' documents first, writes scenario-results.json).",
          "3. Clear the documents again (`python -c \"import da_scenarios; da_scenarios.reset()\"`), then run "
          "UT Document Automation in One CommandCenter (the invoices would otherwise be duplicates of the last run).", ""]
    open(OUT, "w", encoding="utf-8").write("\n".join(L))
    print("wrote", os.path.abspath(OUT), len(L), "lines")


if __name__ == "__main__":
    main()
