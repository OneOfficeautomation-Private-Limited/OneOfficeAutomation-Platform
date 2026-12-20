"""Document Automation cases for One CommandCenter (rebuilt 28 Nov 2026 on the named test processes).

Documents come from ${ut_dir}/da-docs (made by tools/da_docs.py); the processes are set up by the DA test setup
(AP - Supplier invoices, Expenses - Receipts, HR - Identity documents, Legal - Contracts (draft), One Inbox). Every
command is used, its outputs are consumed by later steps (values read become numbers, conditions and decisions), and
the negative cases check each error an agent can meet. Run it after the test documents of these processes were cleared:
the invoices would otherwise be caught as duplicates of the last run's."""
from helpers_platform import drop, renumber

D = "ooa.documents/"
AP = "$ap_process$"     # input ap_process: the AP test process (its name differs where AP - Supplier invoices is taken)
AP_VERSION = "$ap_version$"   # input ap_version: that process's live version (case 18)
DOCS = "${ut_dir}/da-run/"   # fresh copies of ${ut_dir}/da-docs, made at the start of each run (see fresh_copies)
CLEAN = DOCS + "01 Invoice - ACME Trading (clean).pdf"
SECOND = DOCS + "12 Invoice - ACME Trading (second clean invoice).pdf"
SCAN = DOCS + "02 Invoice - Gulf Office Supplies (scanned).png"
UNKNOWN = DOCS + "R1 Invoice - unknown supplier.pdf"
LOCKED = DOCS + "R7 Invoice - password protected.pdf"
CORRUPT = DOCS + "R8 Corrupt file.pdf"
COLLECTOR = "ut_da_collector"


# The files sent to a process. Each run sends its own copy with the run id added at the end (after the PDF's %%EOF or
# the PNG's last chunk, where readers ignore it), so Document Automation's "same file" check does not hold a re-run.
SENT = ["01 Invoice - ACME Trading (clean).pdf", "12 Invoice - ACME Trading (second clean invoice).pdf",
        "02 Invoice - Gulf Office Supplies (scanned).png", "R1 Invoice - unknown supplier.pdf",
        "R7 Invoice - password protected.pdf", "R8 Corrupt file.pdf", "03 Receipt - Corner Cafe.pdf",
        "R11 ID card - expired.png"]


def fresh_copies(ua):
    """Set-up steps at the top of the agent: copy the test documents, then make each sent file unique to this run."""
    f = ua.f
    first = f.steps[0]["children"]
    f._stack.append(first)
    f.act("ooa.file/copy", desc="Copy the test documents for this run", source="${ut_dir}/da-docs", pattern="*",
          target="${ut_dir}/da-run", overwrite=True)
    for name in SENT:
        f.act("ooa.file/write_text", desc="Make this run's copy of " + name + " unique", path=DOCS + name,
              text="\n%ooa-unit-test-run ${sys.run_id}\n", append=True)
    f._stack.pop()


def add(ua):
    drop(ua, "")   # the command samples use the old process ut_invoices: only these cases are kept
    ua.f.var("ap_process", "String", "input", "AP - Supplier invoices",
             "The AP test process (approved suppliers, VAT 15%, approval limit 25,000; no duplicate rule, so the "
             "test can be re-run).")
    ua.f.var("ap_version", "Number", "input", 4, "The live version of the AP test process.")
    fresh_copies(ua)
    for v, t in (("dc_id", "String"), ("dc_rev", "String"), ("dc_bad", "String"), ("dc_scan", "String"),
                 ("dc_status", "String"), ("dc_fields", "Dictionary"), ("dc_conf", "Dictionary"),
                 ("dc_tables", "Dictionary"), ("dc_done", "Boolean"), ("dc_review", "Boolean"),
                 ("dc_text", "String"), ("dc_type", "String"), ("dc_by", "String"), ("dc_ids", "List"),
                 ("dc_n", "Number"), ("dc_total", "Number"), ("dc_net", "Number"), ("dc_path", "String"),
                 ("dc_deleted", "Boolean"), ("dc_table", "Table"), ("dc_decision", "String")):
        ua.var(v, t)
    f = ua.f

    # ---------------------------------------------------------------- send and consume
    with ua.case(D + "send", "a clean invoice goes straight through; its values are used",
                 "Send document with wait on gives the document's id, status and the fields read. The clean ACME "
                 "invoice needs no person: status success. Its values are then used as numbers: total less VAT "
                 "is the net amount 10,000, and the payment terms come from the approved-supplier list."):
        f.act(D + "send", process=AP, path=CLEAN, wait=True,
              out={"document_id": "dc_id", "status": "dc_status", "fields": "dc_fields", "needs_review": "dc_review"})
        ua.check_eq("dc_status", "success")
        ua.check_eq("dc_review", False)
        f.expr("dc_text", "$dc_fields.invoice_number")
        ua.check_eq("dc_text", "INV-ACME-1001")
        f.expr("dc_total", "$dc_fields.total")
        f.expr("dc_net", "$dc_fields.total - $dc_fields.vat_amount")
        ua.check("eq", "$dc_net$", 10000, what="the net amount (total less VAT)")
        f.expr("dc_text", "$dc_fields.payment_terms")
        ua.check_eq("dc_text", "30 days")
    with ua.case(D + "send", "an invoice from an unknown supplier waits for a person",
                 "The supplier's VAT number is not on the approved list, so the process stops it for review: "
                 "status validation and needs_review true."):
        f.act(D + "send", process=AP, path=UNKNOWN, wait=True,
              out={"document_id": "dc_rev", "status": "dc_status", "needs_review": "dc_review"})
        ua.check_eq("dc_status", "validation")
        ua.check_eq("dc_review", True)
    with ua.case(D + "send", "a password-protected PDF is held in quarantine",
                 "Safe intake holds a locked PDF in quarantine before it is read, so Send document is refused with "
                 "DOCS.REFUSED and the reason. (Delete it from the quarantine afterwards.)"):
        ua.expect_error("DOCS.REFUSED", lambda ff: ff.act(D + "send", process=AP, path=LOCKED, wait=True))
    with ua.case(D + "send", "a corrupt PDF cannot be read",
                 "A file that starts like a PDF but is broken gets through intake and cannot be opened: the document "
                 "is kept with status failed."):
        f.act(D + "send", process=AP, path=CORRUPT, wait=True, out={"document_id": "dc_bad", "status": "dc_status"})
        ua.check_eq("dc_status", "failed")
    with ua.case(D + "get_result", "a failed document says why",
                 "Get document result of the corrupt PDF: done (nothing more will happen) and the error says why it "
                 "could not be read."):
        f.act(D + "get_result", document_id="$dc_bad$", out={"done": "dc_done", "error": "dc_text", "status": "dc_status"})
        ua.check_eq("dc_status", "failed")
        ua.check_eq("dc_done", True)
        ua.check("notEmpty", "$dc_text$", what="the error")
    with ua.case(D + "wait_for_document", "send a scanned invoice without waiting, then wait until it is read",
                 "Send document without wait returns at once; Wait for document then waits until the scanned "
                 "picture is read by OCR and gives its file name and invoice number."):
        f.act(D + "send", process=AP, path=SCAN, out={"document_id": "dc_scan"})
        f.act(D + "wait_for_document", document_id="$dc_scan$", until="read", timeout_seconds=300,
              check_every_seconds=2, out={"done": "dc_done", "file_name": "dc_text", "fields": "dc_fields"})
        ua.check_eq("dc_done", True)
        ua.check_eq("dc_text", "02 Invoice - Gulf Office Supplies (scanned).png")
        f.expr("dc_text", "$dc_fields.invoice_number")
        ua.check_eq("dc_text", "INV-GOS-2002")
    with ua.case(D + "get_result", "type, confidence and fields of the clean invoice",
                 "Get document result by id: the document type, how sure each value is (0 to 1) and that no person "
                 "has reviewed it."):
        f.act(D + "get_result", document_id="$dc_id$", out={"document_type": "dc_type", "confidence": "dc_conf",
                                                            "reviewed": "dc_review", "tables": "dc_tables"})
        ua.check_eq("dc_type", "invoice")
        ua.check_eq("dc_review", False)
        f.expr("dc_n", "$dc_conf.invoice_number")
        ua.check("ge", "$dc_n$", 0.85, what="the invoice number's confidence")
    with ua.case(D + "wait_for_document", "waiting for a review that does not come times out",
                 "Wait for document until reviewed gives up after timeout_seconds with DOCS.WAIT_TIMEOUT while the "
                 "unknown supplier's invoice still waits for a person."):
        ua.expect_error("DOCS.WAIT_TIMEOUT", lambda ff: ff.act(D + "wait_for_document", document_id="$dc_rev$",
                                                              until="reviewed", timeout_seconds=4, check_every_seconds=1))
    with ua.case(D + "update_result", "the agent approves the waiting invoice with a corrected value",
                 "Update document result writes corrected values back as a review by the run's user: the document "
                 "becomes validated, Get document result says reviewed, by whom, and gives the corrected value."):
        f.act(D + "update_result", document_id="$dc_rev$", fields={"po_number": "PO-7001-AGENT"},
              out={"status": "dc_status", "fields": "dc_fields"})
        ua.check_eq("dc_status", "validated")
        f.act(D + "get_result", document_id="$dc_rev$", out={"reviewed": "dc_review", "fields": "dc_fields",
                                                             "reviewed_by": "dc_by"})
        ua.check_eq("dc_review", True)
        ua.check("notEmpty", "$dc_by$", what="who reviewed it")
        f.expr("dc_text", "$dc_fields.po_number")
        ua.check_eq("dc_text", "PO-7001-AGENT")

    # ---------------------------------------------------------------- collect
    with ua.case(D + "list_finished", "both finished invoices are listed for a new collector",
                 "List finished documents lists the process's documents that need nothing more and that this "
                 "collector has not collected: the clean invoice and the one the agent approved."):
        f.act(D + "list_finished", process=AP, collector=COLLECTOR, out={"document_ids": "dc_ids", "count": "dc_n",
                                                                         "documents": "dc_table"})
        ua.check("contains", "$dc_ids$", "$dc_id$", what="the listed ids")
        ua.check("contains", "$dc_ids$", "$dc_rev$", what="the listed ids")
    with ua.case(D + "list_finished", "only reviewed documents",
                 "With reviewed_only on, only documents a person approved or rejected are listed: the approved "
                 "invoice, not the one that went straight through."):
        f.act(D + "list_finished", process=AP, reviewed_only=True, collector=COLLECTOR, out={"document_ids": "dc_ids"})
        ua.check("contains", "$dc_ids$", "$dc_rev$", what="the listed ids")
        ua.check("notContains", "$dc_ids$", "$dc_id$", what="the listed ids")
    with ua.case(D + "mark_collected", "mark both once; the second time they were already collected",
                 "Mark collected marks documents for a collector: 2 marked, then 2 already collected, and List "
                 "finished documents leaves them out for that collector."):
        f.act(D + "mark_collected", document_ids=["$dc_id$", "$dc_rev$"], collector=COLLECTOR, out={"marked": "dc_n"})
        ua.check("eq", "$dc_n$", 2, what="marked")
        f.act(D + "mark_collected", document_ids=["$dc_id$", "$dc_rev$"], collector=COLLECTOR,
              out={"already_collected": "dc_n"})
        ua.check("eq", "$dc_n$", 2, what="already collected")
        f.act(D + "list_finished", process=AP, collector=COLLECTOR, out={"document_ids": "dc_ids"})
        ua.check("notContains", "$dc_ids$", "$dc_id$", what="the listed ids")

    # ---------------------------------------------------------------- download
    with ua.case(D + "download", "results as JSON, kept in Document Automation",
                 "Download saves what was read as JSON; with delete_after off the document stays. The file holds "
                 "the invoice number."):
        f.act(D + "download", document_id="$dc_id$", kind="json", folder="${ut_dir}/da-out/agent", delete_after=False,
              out={"path": "dc_path", "deleted": "dc_deleted"})
        ua.check_eq("dc_deleted", False)
        f.act("ooa.file/read_text", path="$dc_path$", out={"text": "dc_text"})
        ua.check("contains", "$dc_text$", "INV-ACME-1001", what="the JSON")
    with ua.case(D + "download", "the original file as it was sent",
                 "Download with kind original saves the document that was sent (a PDF)."):
        f.act(D + "download", document_id="$dc_rev$", kind="original", folder="${ut_dir}/da-out/agent",
              delete_after=False, out={"path": "dc_path"})
        ua.check("endsWith", "$dc_path$", ".pdf", what="the saved file")
    with ua.case(D + "download", "a failed document has no results, but its file can be saved",
                 "Download as CSV of the corrupt PDF stops with DOCS.FAILED, saying it could not be read; kind original "
                 "still saves the file it was sent as."):
        ua.expect_error("DOCS.FAILED", lambda ff: ff.act(D + "download", document_id="$dc_bad$", kind="csv",
                                                         folder="${ut_dir}/da-out/agent"))
        f.act(D + "download", document_id="$dc_bad$", kind="original", folder="${ut_dir}/da-out/agent",
              out={"path": "dc_path"})
        ua.check("endsWith", "$dc_path$", ".pdf", what="the saved file")
    with ua.case(D + "download", "CSV results, then Document Automation's copy is removed",
                 "Download as CSV with delete_after on: the results are saved and the service is asked to remove its "
                 "copy (when the service keeps documents, the step warns and goes on)."):
        f.act(D + "download", document_id="$dc_scan$", kind="csv", folder="${ut_dir}/da-out/agent",
              out={"path": "dc_path", "deleted": "dc_deleted"})
        ua.check("endsWith", "$dc_path$", ".csv", what="the saved file")

    # ---------------------------------------------------------------- what an agent cannot do
    with ua.case(D + "send", "a draft process does not take documents from agents",
                 "Legal - Contracts is still a draft: Send document is refused with DOCS.REFUSED, so nothing is read "
                 "with a setup that is not live."):
        ua.expect_error("DOCS.REFUSED", lambda ff: ff.act(D + "send", process="Legal - Contracts",
                                                          path=DOCS + "09 Contract - Support services (3 pages).pdf"))
    with ua.case(D + "send", "a process that does not exist",
                 "A wrong process name stops the step with CR.NOT_FOUND before anything is sent."):
        ua.expect_error("CR.NOT_FOUND", lambda ff: ff.act(D + "send", process="AP - No such process", path=CLEAN))
    with ua.case(D + "send", "the process was changed since the agent was built",
                 "With process_version set, a process whose live version is different is refused with "
                 "DOCS.VERSION_CHANGED, so a changed setup never reads the agent's documents unnoticed."):
        ua.expect_error("DOCS.VERSION_CHANGED", lambda ff: ff.act(D + "send", process=AP, path=SECOND,
                                                                  process_version=999))
    with ua.case(D + "send", "the version the agent was built for is still live",
                 "With process_version set to the live version (input ap_version) the document is sent and read as usual."):
        f.act(D + "send", process=AP, path=SECOND, wait=True, process_version=AP_VERSION, out={"status": "dc_status"})
        ua.check("in", "$dc_status$", ["success", "validation"], what="status")
    with ua.case(D + "send", "only PDF and pictures are sent",
                 "Send document refuses other files before sending anything: a .txt fails with DOCS.FILE_TYPE."):
        ua.expect_error("DOCS.FILE_TYPE", lambda ff: ff.act(D + "send", process=AP,
                                                            path=DOCS + "R9 Notes (not a document).txt"))
    with ua.case(D + "update_result", "corrected values must be a Dictionary or JSON",
                 "Text that is not JSON is refused with DOCS.BAD_FIELDS before anything is changed."):
        ua.expect_error("DOCS.BAD_FIELDS", lambda ff: ff.act(D + "update_result", document_id="$dc_id$",
                                                             fields="total = 12"))
    with ua.case(D + "download", "an unknown kind of download",
                 "Only csv, json and original can be downloaded: xml (given at run time, as Check now refuses it "
                 "when typed in) fails with DOCS.BAD_KIND."):
        f.set("dc_text", "xml", desc="A kind the step does not know")
        ua.expect_error("DOCS.BAD_KIND", lambda ff: ff.act(D + "download", document_id="$dc_id$", kind="$dc_text$"))
    with ua.case(D + "get_result", "no document id",
                 "Get document result needs an id: an empty one fails with DOCS.NO_DOCUMENT."):
        ua.expect_error("DOCS.NO_DOCUMENT", lambda ff: ff.act(D + "get_result", document_id=" "))

    # ---------------------------------------------------------------- other processes
    with ua.case(D + "send", "a small receipt is approved for payment by the agent",
                 "Expenses - Receipts reviews nothing for confidence alone: a 69.00 receipt comes back success, and "
                 "the agent decides from its total (500 or less: approved for payment)."):
        f.act(D + "send", process="Expenses - Receipts", path=DOCS + "03 Receipt - Corner Cafe.pdf", wait=True,
              out={"status": "dc_status", "fields": "dc_fields"})
        ua.check_eq("dc_status", "success")
        f.expr("dc_total", "$dc_fields.total")
        f.set("dc_decision", "send to a manager")
        with f.if_({"op": "le", "left": "$dc_total$", "right": 500}, desc="Is the receipt within the expense limit?"):
            f.set("dc_decision", "approved for payment", desc="Within the limit")
        ua.check_eq("dc_decision", "approved for payment")
    with ua.case(D + "send", "an expired ID card is rejected by the process's check",
                 "HR - Identity documents rejects expired cards: status invalid, and no person needs to look."):
        f.act(D + "send", process="HR - Identity documents", path=DOCS + "R11 ID card - expired.png", wait=True,
              out={"status": "dc_status", "needs_review": "dc_review"})
        ua.check_eq("dc_status", "invalid")
        ua.check_eq("dc_review", False)
    with ua.case(D + "send", "One Inbox: the agent gets the values of the document it sent",
                 "One Inbox recognises each document's type. An agent that sends an invoice there with wait on should "
                 "get the invoice's status and fields, as with any other process."):
        f.act(D + "send", process="One Inbox", path=SECOND, wait=True,
              out={"status": "dc_status", "fields": "dc_fields", "document_id": "dc_text"})
        ua.check("in", "$dc_status$", ["success", "validation"], what="status")
        ua.check("contains", "$dc_fields$", "invoice_number", what="the fields read")
    renumber(ua)


# ---------------------------------------------------------------------------------------------------------------------
# Agents Document Automation starts itself: a "Start an agent" delivery and an "On Document Automation" trigger
# ---------------------------------------------------------------------------------------------------------------------

def consumer(flow_id, name, about, log_name, started_by):
    """An agent started by Document Automation: it gets the document's id and values as inputs, reads the result with
    Get document result, checks the two agree and adds a line to a log file the tests read."""
    from flowlib import Flow
    f = Flow(flow_id, name, about)
    f.tags = ["document-automation", "unit-test"]
    f.var("ut_dir", "String", "input", "C:/Users/virup/OOA Unit tests", "Folder with the test data.")
    for v in ("document_id", "process", "status", "file_name", "invoice_number"):
        f.var(v, "String", "input", "", "Given by Document Automation when it starts this agent.")
    f.var("total", "Any", "input", "", "The invoice total, given by Document Automation.")
    for v, t in (("r_status", "String"), ("r_fields", "Dictionary"), ("r_number", "String"), ("r_type", "String")):
        f.var(v, t, "local", None if t == "Dictionary" else "")
    with f.step("1. Read the document", why="Get document result by the id this agent was started with: its status, "
                                            "type and fields."):
        f.act("ooa.documents/get_result", document_id="$document_id$",
              out={"status": "r_status", "fields": "r_fields", "document_type": "r_type"})
        f.expr("r_number", "$r_fields.invoice_number")
    with f.step("2. Check the values agree", why="The invoice number given as an input and the one read now must be "
                                                 "the same; otherwise the run fails."):
        with f.if_({"op": "ne", "left": "$r_number$", "right": "$invoice_number$"}, desc="Do the two numbers differ?"):
            f.act("core/throw", code="DA.MISMATCH", message="Input ${invoice_number} but read ${r_number}")
    with f.step("3. Log it", why="One line per run in " + log_name + ", read by the Document Automation tests."):
        f.act("ooa.file/write_text", path="${ut_dir}/da-out/" + log_name, append=True,
              text=started_by + ",${document_id},${process},${status},${file_name},${invoice_number},${total},${r_status},${r_type}\n")
        f.log(name + ": ${file_name} (${invoice_number}, ${total}) is ${r_status}")
    return f
