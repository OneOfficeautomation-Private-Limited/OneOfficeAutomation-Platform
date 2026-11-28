"""Document Automation scenario tests against DocFlow 3.4.2 (28 Nov 2026). Positive, negative and review cases for
every process, plus review actions, dry runs, test deliveries, Test lab, reference data, lists and counts.
Writes results to da_results.json. Run with DocFlow's Python from this folder."""
import json
import os
import sys
import time
import traceback

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dfapi import call

DOCS = r"C:\Users\virup\OOA Unit tests\da-docs"
TEST_FLOWS = ["ap-supplier-invoices", "ap-credit-notes", "expenses-receipts", "procurement-purchase-orders",
              "warehouse-delivery-notes", "treasury-bank-statements", "facilities-utility-bills", "legal-contracts",
              "hr-identity-documents", "mailroom-mixed-documents", "ap-invoices-only-strict", "smart-inbox"]
RESULTS = []
DOCIDS = {}


def f(name):
    return os.path.join(DOCS, name)


def reset():
    """Deletes every document of the test processes (DocFlow keeps documents; no API deletes them)."""
    root = r"C:\OOA\oneoffice-docauto"
    cwd = os.getcwd()
    os.chdir(root)
    sys.path.insert(0, root)
    for line in open(r"config\local.env", encoding="utf-8"):
        if "=" in line and not line.startswith("#"):
            k, v = line.rstrip("\n").split("=", 1)
            os.environ.setdefault(k, v)
    from docauto.store import Store
    st = Store(os.environ.get("DOCAUTO_DATA_DIR") or "./data", os.environ.get("DOCAUTO_DATABASE_URL") or None)
    q = ",".join("?" * len(TEST_FLOWS))
    docs = [r["id"] for r in st._all(f"SELECT id FROM documents WHERE instance_id IN ({q}) OR instance_id LIKE 'da-test-%'",
                                     tuple(TEST_FLOWS))]
    for d in docs:
        for t in ("df_deliveries", "df_dedupe", "outbox", "corrections"):
            st._exec(f"DELETE FROM {t} WHERE document_id=?", (d,))
        st.delete_document(d)
    os.chdir(cwd)
    return len(docs)


def upload(flow, name, wait=True, **query):
    qs = "&".join([f"wait={'true' if wait else 'false'}"] + [f"{k}={v}" for k, v in query.items()])
    s, b = call("POST", f"/df/flows/{flow}/documents?{qs}", files=[("files", f(name))])
    if s >= 300:
        return {"_refused": s, "_body": b}
    d = b["documents"][0]
    if "documentId" not in d:
        return {"_refused": s, "_body": d}
    DOCIDS[name] = d["documentId"]
    return doc(d["documentId"])


def doc(doc_id):
    for _ in range(120):
        s, d = call("GET", "/df/documents/" + doc_id)
        if d.get("status") not in ("queued", "processing"):
            return d
        time.sleep(1)
    return d


def reasons(d):
    rr = d.get("reviewReasons") or []
    msgs = []
    for r in rr if isinstance(rr, list) else []:
        msgs.append(r.get("message") or r.get("reason") if isinstance(r, dict) else str(r))
    for fl in d.get("flags") or []:
        msgs.append(fl.get("message") if isinstance(fl, dict) else str(fl))
    return msgs


def short(d):
    if "_refused" in d:
        return f"refused {d['_refused']}: {str(d['_body'])[:160]}"
    out = f"status={d.get('status')}"
    if d.get("doctype_id"):
        out += f" type={d['doctype_id']}"
    rs = reasons(d)
    if rs:
        out += " | " + "; ".join(str(x) for x in rs)[:300]
    if d.get("error"):
        out += f" | error: {str(d['error'])[:160]}"
    return out


def case(cid, area, kind, title, expect, fn):
    """kind: positive | negative | review. fn returns (passed, actual)."""
    try:
        passed, actual = fn()
    except Exception as e:
        passed, actual = False, f"{type(e).__name__}: {e} " + traceback.format_exc(limit=2)[-300:]
    RESULTS.append({"id": cid, "area": area, "kind": kind, "title": title, "expected": expect, "actual": actual,
                    "pass": bool(passed)})
    print(f"{'PASS' if passed else 'FAIL'}  {cid:<6} {title[:70]:<70} {actual[:150]}")


def status_is(flow, name, want, contains=None, field=None):
    def run():
        d = upload(flow, name)
        a = short(d)
        ok = d.get("status") in (want if isinstance(want, (list, tuple)) else [want])
        if contains:
            ok = ok and any(contains.lower() in str(m).lower() for m in reasons(d) + [d.get("error") or ""])
        if field:
            for k, v in field.items():
                got = (d.get("fields") or {}).get(k)
                a += f" | {k}={got!r}"
                ok = ok and (str(got) == str(v))
        return ok, a
    return run


def main():
    print("reset: deleted", reset(), "documents")
    AP, ST = "ap-supplier-invoices", "ap-invoices-only-strict"

    # ------------------------------------------------------------------ A. Accounts payable: invoices
    case("A01", "AP - Supplier invoices", "positive", "Clean digital invoice goes straight through",
         "success; number, total and payment terms (from the supplier list) read",
         status_is(AP, "01 Invoice - ACME Trading (clean).pdf", "success",
                   field={"invoice_number": "INV-ACME-1001", "total": 11500.0, "payment_terms": "30 days"}))
    case("A02", "AP - Supplier invoices", "positive", "Scanned, slightly turned invoice picture is read by OCR",
         "success or validation; invoice number read", status_is(AP, "02 Invoice - Gulf Office Supplies (scanned).png",
                                                                 ["success", "validation"], field={"invoice_number": "INV-GOS-2002"}))
    case("A03", "AP - Supplier invoices", "positive", "Second clean invoice of the same supplier is not a duplicate",
         "success", status_is(AP, "12 Invoice - ACME Trading (second clean invoice).pdf", "success"))
    case("A04", "AP - Supplier invoices", "review", "Supplier not on the approved list",
         "validation: supplier not approved", status_is(AP, "R1 Invoice - unknown supplier.pdf", "validation", "approved list"))
    case("A05", "AP - Supplier invoices", "review", "VAT and total do not add up",
         "validation: tax check", status_is(AP, "R2 Invoice - totals do not add up.pdf", "validation", "total"))
    case("A06", "AP - Supplier invoices", "review", "Total over the 25,000 approval limit",
         "validation: approval limit", status_is(AP, "R3 Invoice - over the approval limit.pdf", "validation", "approval limit"))
    case("A07", "AP - Supplier invoices", "review", "Invoice dated in the future",
         "validation: in the future", status_is(AP, "R4 Invoice - dated in the future.pdf", "validation", "future"))
    case("A08", "AP - Supplier invoices", "review", "Same invoice sent twice (copy of A01)",
         "validation: possible duplicate", status_is(AP, "R5 Invoice - duplicate of 01.pdf", "validation", "duplicate"))
    case("A09", "AP - Supplier invoices", "review", "Invoice without an invoice number",
         "validation: invoice_number required", status_is(AP, "R6 Invoice - no invoice number.pdf", "validation", "invoice_number"))
    case("A10", "AP - Supplier invoices", "negative", "Password-protected PDF",
         "failed with a reason (or refused)", lambda: (lambda d: (d.get("status") == "failed" or "_refused" in d, short(d)))(
             upload(AP, "R7 Invoice - password protected.pdf")))
    case("A11", "AP - Supplier invoices", "negative", "Corrupt PDF",
         "failed with a reason (or refused)", lambda: (lambda d: (d.get("status") == "failed" or "_refused" in d, short(d)))(
             upload(AP, "R8 Corrupt file.pdf")))
    case("A12", "AP - Supplier invoices", "negative", "Empty file (0 bytes)",
         "refused or failed", lambda: (lambda d: (d.get("status") == "failed" or "_refused" in d, short(d)))(
             upload(AP, "R10 Empty file.pdf")))
    case("A13", "AP - Supplier invoices", "negative", "Text file (not a document)",
         "refused or failed", lambda: (lambda d: (d.get("status") == "failed" or "_refused" in d, short(d)))(
             upload(AP, "R9 Notes (not a document).txt")))
    case("A14", "AP - Supplier invoices", "review", "A letter sent to the invoice process (type check on)",
         "validation: document type not recognised", status_is(AP, "R13 Letter - not a known document type.pdf", "validation", "not recognised"))
    case("A15", "AP - Invoices only (strict)", "negative", "A letter sent to the strict process is rejected",
         "invalid (rejected) with the reason", status_is(ST, "R13 Letter - not a known document type.pdf", "invalid", "not recognised"))
    case("A16", "AP - Supplier invoices", "negative", "A draft-only upload: requireLive on a live process works",
         "accepted (process is live)", lambda: (lambda d: ("_refused" not in d, short(d)))(
             upload(AP, "12 Invoice - ACME Trading (second clean invoice).pdf", requireLive="true")))

    # ------------------------------------------------------------------ B. other processes
    case("B01", "AP - Credit notes", "review", "Review mode 'every document': a confident credit note still goes to a person",
         "validation", status_is("ap-credit-notes", "06 Credit note - ACME Trading.pdf", "validation",
                                 field={"credit_note_number": "CN-ACME-0007"}))
    case("B02", "Expenses - Receipts", "positive", "Review mode 'none': a small receipt goes straight through",
         "success; total 69", status_is("expenses-receipts", "03 Receipt - Corner Cafe.pdf", "success", field={"total": 69.0}))
    case("B03", "Expenses - Receipts", "review", "Review mode 'none' still stops a receipt over the expense limit",
         "validation: over the expense limit", status_is("expenses-receipts", "R12 Receipt - over the expense limit.pdf",
                                                         "validation", "expense limit"))
    case("B04", "Procurement - Purchase orders", "positive", "Purchase order is read; known PO only warns",
         "success; PO-7003", status_is("procurement-purchase-orders", "04 Purchase order - Nordic Paper.pdf",
                                       ["success", "validation"], field={"po_number": "PO-7003"}))
    case("B05", "Warehouse - Delivery notes", "positive", "Delivery note for an open purchase order",
         "success; PO-7002 found in Open purchase orders", status_is("warehouse-delivery-notes",
                                                                     "05 Delivery note - Gulf Office Supplies.pdf", ["success", "validation"], field={"po_number": "PO-7002"}))
    case("B06", "Treasury - Bank statements", "positive", "Bank statement with its IBAN and balances",
         "success or validation; IBAN read", status_is("treasury-bank-statements", "07 Bank statement - November.pdf",
                                                       ["success", "validation"], field={"account_number": "SA4420000001234567891234"}))
    case("B07", "Facilities - Utility bills", "positive", "Utility bill with its account and total",
         "success; total 842.5", status_is("facilities-utility-bills", "08 Utility bill - City Power.pdf",
                                           ["success", "validation"], field={"total": 842.5}))
    case("B08", "Legal - Contracts", "positive", "Three-page contract in a draft process: read, deliveries held",
         "read (any status but failed); delivery log says held", lambda: contract_held())
    case("B09", "Legal - Contracts", "negative", "An agent may only send to a live process (requireLive) - draft refused",
         "refused (4xx)", lambda: (lambda d: ("_refused" in d, short(d)))(
             upload("legal-contracts", "09 Contract - Support services (3 pages).pdf", requireLive="true")))
    case("B10", "HR - Identity documents", "positive", "Scanned ID card that has not expired",
         "success or validation; ID number read", status_is("hr-identity-documents", "10 ID card - Sample Person.png",
                                                            ["success", "validation"], field={"id_number": "784-1990-1234567-1"}))
    case("B11", "HR - Identity documents", "negative", "Expired ID card is rejected by its check",
         "invalid: the ID card has expired", status_is("hr-identity-documents", "R11 ID card - expired.png", "invalid", "expired"))
    case("B12", "HR - Identity documents", "negative", "Blank scanned page",
         "failed, or review with nothing read", lambda: (lambda d: (d.get("status") in ("failed", "validation", "invalid"), short(d)))(
             upload("hr-identity-documents", "R14 Blank scanned page.png")))
    case("B13", "Mailroom - Mixed documents", "positive", "Mixed batch is split into invoice, receipt and delivery note",
         "3 parts with those types", lambda: mixed_split())
    case("B14", "One Inbox", "positive", "One Inbox recognises the type of a document",
         "its part is classified as invoice", lambda: inbox_type())
    case("B15", "Mailroom - Mixed documents", "review", "A letter in the mailroom fits no type: a person chooses",
         "a part with no type, waiting for review", lambda: mailroom_unknown())

    # ------------------------------------------------------------------ C. review actions
    case("C01", "Review", "positive", "Approve a waiting invoice with a corrected value",
         "validated; corrected total kept; corrected_count 1", lambda: review_approve())
    case("C02", "Review", "negative", "Reject a waiting invoice with a reason",
         "invalid; reason kept", lambda: review_reject())
    case("C03", "Review", "positive", "Change the type of a document (credit note read as an invoice)",
         "type becomes credit_note", lambda: reclassify())
    case("C04", "Review", "positive", "Review queue lists the waiting documents and the next one",
         "queue not empty; next is one of them", lambda: queue())
    case("C05", "Review", "negative", "Review with an unknown action is refused", "400",
         lambda: (lambda r: (r[0] == 400, f"{r[0]} {str(r[1])[:120]}"))(
             call("POST", f"/df/documents/{DOCIDS.get('R3 Invoice - over the approval limit.pdf')}/review", {"action": "maybe"})))

    # ------------------------------------------------------------------ D. try, test deliveries, Test lab, reference data
    case("D01", "Try in this process", "positive", "Dry run of a document: checks shown, nothing kept",
         "result with status; document count unchanged", lambda: try_run())
    case("D02", "Deliveries", "positive", "Send a test to the folder delivery", "ok", lambda: test_delivery(AP, "folder"))
    case("D03", "Deliveries", "positive", "Deliveries ran for the documents that went straight through",
         "log has ok entries for A01", lambda: delivery_log(AP))
    case("D04", "Test lab", "positive", "Compare two page readers on the clean invoice", "two runs with rows",
         lambda: lab("pages", "auto,tesseract"))
    case("D05", "Test lab", "positive", "Compare who reads the fields (3.4.2)", "runs with rows",
         lambda: lab("fields", "auto,builtin-rules"))
    case("D06", "Reference data", "positive", "Preview a table file before uploading (3.4.2)", "5 columns, 4 rows",
         lambda: ref_preview())
    case("D07", "Reference data", "negative", "Lookup check on a deleted table is reported when going live",
         "saving or going live is refused, naming the table", lambda: missing_table())

    # ------------------------------------------------------------------ E. lists and counts
    case("E01", "Lists", "positive", "Failed documents carry the reason in the list (3.4.2)", "error text on failed rows",
         lambda: failed_errors(AP))
    case("E02", "Overview", "positive", "Overview counts match the documents", "processed/byStatus consistent",
         lambda: overview())
    case("E03", "Lists", "positive", "Export of a process's results as CSV", "CSV with a header and rows",
         lambda: export(AP))
    case("E05", "Overview", "negative", "A document whose type was changed is not counted as rejected",
         "the replaced copy is not in the rejected count", lambda: reclassified_not_rejected())
    case("F01", "Reference data", "review", "A supplier on the list but marked blocked is stopped (lookup with a condition, 3.4.3)",
         "validation: its Status is 'blocked', not 'active'", lambda: blocked_supplier())
    case("F02", "Deliveries", "negative", "A refused delivery keeps the receiver's reason in the log (3.4.3)",
         "detail has One CommandCenter's message, not only HTTP 400", lambda: refused_reason())
    case("F03", "Setup", "positive", "DocFlow says whether it can call One CommandCenter back (3.4.3)", "platformCallback true",
         lambda: (lambda v: (v.get("platformCallback") is True, f"version {v.get('version')} platformCallback={v.get('platformCallback')}"))(
             call("GET", "/admin/version")[1]))
    case("F04", "AP - Supplier invoices", "review", "The amounts check is named in plain words (3.4.3)",
         "reason 'Amounts add up ...', no formula", lambda: named_check())
    case("E04", "Versions", "positive", "Each document keeps the process version that read it", "instance_version = process version",
         lambda: versions(AP))

    json.dump(RESULTS, open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "da_results.json"), "w"), indent=1)
    json.dump(DOCIDS, open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "da_docids.json"), "w"), indent=1)
    p = sum(r["pass"] for r in RESULTS)
    print(f"\n{p} of {len(RESULTS)} passed")


# ---------------------------------------------------------------------- helpers for the cases
def contract_held():
    d = upload("legal-contracts", "09 Contract - Support services (3 pages).pdf")
    if d.get("status") == "validation":   # deliveries run once approved
        call("POST", f"/df/documents/{d['id']}/review", {"reviewer": "da-tests", "action": "submit"})
        d = doc(d["id"])
    time.sleep(1)
    log = call("GET", "/df/flows/legal-contracts/deliveries")[1]
    mine = [x for x in log if x.get("document_id") == d.get("id")]
    held = any("held" in str(x.get("detail", "")).lower() for x in mine)
    return d.get("status") not in ("failed", None) and held, short(d) + f" | log: {[x.get('detail') for x in mine]}"


def mixed_split():
    d = upload("mailroom-mixed-documents", "11 Mixed batch - invoice, receipt, delivery note.pdf")
    kids = d.get("children") or []
    types = []
    for k in kids:
        kid = doc(k["id"] if isinstance(k, dict) else k)
        types.append((kid.get("doctype_id"), kid.get("status")))
    want = {"invoice", "receipt", "delivery_note"}
    return {t for t, _ in types} == want, short(d) + f" | parts: {types}"


def child(d, i=0):
    kids = d.get("children") or []
    return doc(kids[i]["id"]) if len(kids) > i else d   # 3.4.3: one document comes back as itself


def inbox_type():
    d = upload("smart-inbox", "12 Invoice - ACME Trading (second clean invoice).pdf")
    k = child(d)
    return k.get("doctype_id") == "invoice", short(d) + " | part: " + short(k)


def mailroom_unknown():
    d = upload("mailroom-mixed-documents", "R13 Letter - not a known document type.pdf")
    k = child(d)
    return k.get("status") == "validation" and not k.get("doctype_id"), short(d) + " | part: " + short(k)


RECLASSIFIED = {}


def reclassified_not_rejected():
    old = RECLASSIFIED.get("old")
    if not old:
        return False, "C03 did not run"
    d = doc(old)
    rows = call("GET", "/df/flows/mailroom-mixed-documents/documents?status=invalid")[1]
    counted = any(r["id"] == old for r in rows)
    return not counted, f"replaced copy: status={d.get('status')} validated_by={d.get('validated_by')}; listed as invalid: {counted}"


def review_approve():
    did = DOCIDS["R3 Invoice - over the approval limit.pdf"]
    s, b = call("POST", f"/df/documents/{did}/review", {"reviewer": "da-tests", "fields": {"total": 46000.0, "po_number": "PO-7001-B"}, "action": "submit"})
    d = doc(did)
    ok = s < 300 and d.get("status") == "validated" and d["fields"].get("po_number") == "PO-7001-B"
    return ok, f"{s} | {short(d)} | po_number={d['fields'].get('po_number')} corrected={d.get('corrected_count')} by={d.get('validated_by')}"


def review_reject():
    did = DOCIDS["R1 Invoice - unknown supplier.pdf"]
    s, b = call("POST", f"/df/documents/{did}/review", {"reviewer": "da-tests", "action": "invalid", "note": "Supplier not approved"})
    d = doc(did)
    return s < 300 and d.get("status") == "invalid", f"{s} | {short(d)}"


def reclassify():
    d = child(upload("mailroom-mixed-documents", "06 Credit note - ACME Trading.pdf"))
    before = d.get("doctype_id")
    want = "invoice" if before != "invoice" else "credit_note"
    s, b = call("POST", f"/df/documents/{d['id']}/reclassify", {"docType": want})
    RECLASSIFIED["old"] = d["id"]
    new = doc(b["id"]) if isinstance(b, dict) and b.get("id") else {}
    return s < 300 and new.get("doctype_id") == want, f"before={before} -> new document {new.get('id', '')[:8]} type={new.get('doctype_id')} {short(new)}"


def queue():
    q = call("GET", "/df/review")[1]
    n = call("GET", "/df/review/next")[1]
    ids = [x.get("id") for x in q]
    return bool(q) and n.get("documentId") in ids, f"{len(q)} waiting; next={n.get('documentId')}"


def try_run():
    before = len(call("GET", "/df/flows/ap-supplier-invoices/documents")[1])
    s, b = call("POST", "/df/flows/ap-supplier-invoices/try", files=[("file", f("R2 Invoice - totals do not add up.pdf"))])
    after = len(call("GET", "/df/flows/ap-supplier-invoices/documents")[1])
    return s < 300 and before == after, f"{s} keys={list(b)[:10] if isinstance(b, dict) else b} | status={b.get('status') if isinstance(b, dict) else ''} | docs {before}->{after}"


def test_delivery(flow, type_):
    fl = call("GET", "/df/flows/" + flow)[1]
    dv = next(x for x in fl["deliveries"] if x["type"] == type_)
    s, b = call("POST", f"/df/flows/{flow}/deliveries/{dv['id']}/test")
    ok = all(x.get("ok") for x in b) if isinstance(b, list) and b else bool(isinstance(b, dict) and b.get("ok"))
    return s < 300 and ok, f"{s} {str(b)[:200]}"


def delivery_log(flow):
    log = call("GET", f"/df/flows/{flow}/deliveries")[1]
    a01 = DOCIDS["01 Invoice - ACME Trading (clean).pdf"]
    mine = [x for x in log if x.get("document_id") == a01]
    return bool(mine) and all(x.get("ok") for x in mine), f"{len(log)} entries; A01: {[(x.get('delivery'), x.get('ok'), str(x.get('detail'))[:60]) for x in mine]}"


def lab(compare, engines):
    s, b = call("POST", "/df/test", files=[("file", f("01 Invoice - ACME Trading (clean).pdf"))],
                fields={"docType": "invoice", "engines": engines, "compare": compare})
    runs = b.get("runs") if isinstance(b, dict) else None
    good = bool(runs) and len(runs) == 2 and all(r.get("fields") and not r.get("error") for r in runs)
    inv = [((r.get("fields") or {}).get("invoice_number") or {}).get("value") for r in runs or []]
    return s < 300 and good, f"{s} runs={[(r.get('engine'), r.get('readBy'), r.get('error')) for r in runs or []]} invoice_number={inv}"


def ref_preview():
    s, b = call("POST", "/df/reftables/preview", files=[("file", f("Approved suppliers.csv"))], fields={"headerRow": "1"})
    return s < 300 and len(b.get("columns", [])) == 5 and b.get("rowCount") == 4, f"{s} {b.get('columns')} rows={b.get('rowCount')}"


def missing_table():
    """A copy of the delivery-note process whose lookup names a table that does not exist."""
    body = {"name": "DA test - missing table", "docTypes": ["delivery_note"],
            "rules": [{"type": "lookup", "name": "x", "params": {"field": "po_number", "table": "no-such-table", "column": "PO number"}}]}
    s, fl = call("POST", "/df/flows", body)
    if s >= 400:
        return "not found" in str(fl), f"save refused: {s} {str(fl)[:200]}"
    s2, b2 = call("POST", f"/df/flows/{fl['id']}/live?live=true")
    call("DELETE", "/df/flows/" + fl["id"])
    return s2 >= 400 or "table" in str(b2).lower(), f"go live: {s2} {str(b2)[:200]}"


def temp_flow(body):
    s, fl = call("POST", "/df/flows", body)
    assert s < 300, fl
    call("POST", f"/df/flows/{fl['id']}/live?live=true")
    return fl


def blocked_supplier():
    sys.path.insert(0, "C:/OOA/unit-tests/examples/command-unit-tests/tools")
    import datetime
    from pathlib import Path
    import da_docs
    da_docs.OUT = Path(os.path.dirname(os.path.abspath(__file__)))
    da_docs.pdf("blocked-vendor.pdf", [da_docs.invoice("INV-OLD-1", "Old Vendor Ltd", "300111111100003", datetime.date(2026, 11, 20),
                                                       [("Paper", 1, 100.0)], 100.0, 15.0, 115.0)])
    fl = temp_flow({"name": "DA test - active suppliers only", "docTypes": ["invoice"], "rules": [
        {"type": "lookup", "name": "Supplier is active", "params": {"field": "supplier_vat", "table": "approved-suppliers",
                                                                     "column": "VAT number", "whereColumn": "Status", "whereValue": "active"}}]})
    try:
        s, b = call("POST", f"/df/flows/{fl['id']}/documents?wait=true",
                    files=[("files", os.path.join(os.path.dirname(os.path.abspath(__file__)), "blocked-vendor.pdf"))])
        d = doc(b["documents"][0]["documentId"])
        return d.get("status") == "validation" and any("blocked" in str(m) for m in reasons(d)), short(d)
    finally:
        call("DELETE", "/df/flows/" + fl["id"])


def refused_reason():
    fl = temp_flow({"name": "DA test - refused delivery", "docTypes": ["invoice"], "deliveries": [
        {"type": "start_bot", "name": "Start a missing agent", "on": ["success", "validated", "validation"], "params": {"platform": True, "bot": "No such folder/No agent.flow.json",
                                                                          "requestedBy": "admin"}}]})
    try:
        upload(fl["id"], "12 Invoice - ACME Trading (second clean invoice).pdf")   # its delivery runs on any outcome
        time.sleep(2)
        log = call("GET", f"/df/flows/{fl['id']}/deliveries")[1]
        detail = str(log[0].get("detail") if log else "no delivery logged")
        return detail.startswith("HTTP 4") and ": " in detail, detail[:220]
    finally:
        call("DELETE", "/df/flows/" + fl["id"])


def named_check():
    d = doc(DOCIDS["R2 Invoice - totals do not add up.pdf"])
    rs = [str(m) for m in reasons(d)]
    return any(m.startswith("Check failed: Amounts add up") for m in rs) and not any("value_or" in m for m in rs), "; ".join(rs)[:220]


def failed_errors(flow):
    rows = call("GET", f"/df/flows/{flow}/documents?fields=true&status=failed")[1]
    return bool(rows) and all(r.get("error") for r in rows), "; ".join(f"{r['file_name']}: {str(r.get('error'))[:70]}" for r in rows)


def overview():
    o = call("GET", "/df/overview")[1]
    flows = call("GET", "/df/flows")[1]
    tot = sum(sum(v for k, v in (fl["stats"].get("byStatus") or {}).items() if k != "split") for fl in flows)
    t = o.get("totals") or o.get("total") or {}
    by = t.get("byStatus") or {}
    return sum(v for k, v in by.items() if k != "split") == tot, f"overview byStatus={by} processed={t.get('processed')} stp={t.get('stpRate')} | flows total={tot}"


def export(flow):
    s, b = call("GET", f"/df/flows/{flow}/export?format=csv", raw=True)
    text = b.decode("utf-8-sig", errors="replace") if isinstance(b, bytes) else str(b)
    lines = [x for x in text.splitlines() if x.strip()]
    return s < 300 and len(lines) >= 2, f"{s} {len(lines)} lines; header: {lines[0][:120] if lines else ''}"


def versions(flow):
    v = call("GET", "/df/flows/" + flow)[1]["version"]
    rows = call("GET", f"/df/flows/{flow}/documents")[1]
    vs = {r.get("instance_version") for r in rows}
    return vs == {v}, f"process v{v}; documents read with {vs}"


if __name__ == "__main__":
    main()
