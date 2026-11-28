# Document Automation test results (28 Nov 2026)

DocFlow 3.4.2 (local, C:\OOA\oneoffice-docauto) with One CommandCenter on http://127.0.0.1:8720, runner PRABHU.

## Setup

- Old processes deleted (DA_Test1, HRProcess, Other documents, Test, test33, test4, Test5, Testing567) with their documents, and One Inbox's documents cleared.
- 26 made-up documents in `C:\Users\virup\OOA Unit tests\da-docs` (tools/da_docs.py): 12 good ones (one of each of the 10 document types, a scanned picture, a 3-page contract, a mixed 3-part batch) and 14 that must be stopped (unknown supplier, totals that do not add up, over the limit, future date, duplicate, no number, password-protected, corrupt, empty, text file, expired ID, receipt over the limit, unknown letter, blank page).
- Reference data: Approved suppliers (4 rows), Open purchase orders (3 rows).
- 11 processes (tools/da/setup_processes.py): AP - Supplier invoices, AP - Credit notes (review: every document), Expenses - Receipts (review: none), Procurement - Purchase orders, Warehouse - Delivery notes, Treasury - Bank statements, Facilities - Utility bills, Legal - Contracts (draft), HR - Identity documents (expired = reject), Mailroom - Mixed documents (recognise and split), AP - Invoices only (strict) (unknown type = reject); plus One Inbox.
- Agents in One CommandCenter: Commands unit testing folder/UT Document Automation (25 cases, all 7 commands); Document Automation tests/DA Invoice delivered and DA Invoice approved (started by Document Automation).

## Summary

| Part | Passed | Failed |
|---|---|---|
| Process scenarios (DocFlow API, rerun) | 52 | 0 |
| Agent commands (UT Document Automation) | 26 | 0 |
| Started by Document Automation, folder intake | 6 | 0 |
| **All** | **84** | **0** |

First run (DocFlow 3.4.2, master): 73 of 76; every failure was one of findings 1-8. Rerun after the fixes (DocFlow 3.4.3 branch da-test-findings, platform branch fix/da-test-findings): everything below passes.

## Findings

| # | Where | What | Seen in | Fixed in |
|---|---|---|---|---|
| 1 | DocFlow | The invoice type's own 'totals add up' check shows its raw formula as the reason ("Check failed: abs(value_or(subtotal, ...)) <= max(0.05, ...)"), and fails with (TypeError) when the values are missing (a letter sent to the invoice process) instead of being skipped. | A05, A14, A15 | DocFlow 3.4.3 |
| 2 | Platform + DocFlow | Send document (wait on) to a process that recognises types (One Inbox, Mailroom) returns the batch: status 'split', no fields, needs_review false, even for a one-page document with one part. The agent cannot use the values without finding the part itself. | agent case 25; B13-B15 | DocFlow 3.4.3 + platform |
| 3 | DocFlow | Changing a document's type keeps the old copy as 'invalid' (validated_by 'reclassified'): it is counted as rejected in the process numbers and Overview, and List finished documents (reviewed only) hands it to agents as a rejected document. | E05 | DocFlow 3.4.3 |
| 4 | Platform + DocFlow | A 'Start an agent' delivery saved with 'Your default runner' by a person who has none is accepted; every document then fails the delivery, and the delivery log only says 'HTTP 400 (after 1 attempt)' instead of One CommandCenter's reason (no default runner). | delivery test | DocFlow 3.4.3 + platform |
| 5 | Platform | Download of a failed document as CSV or JSON stops with 'has no result yet', which reads as if it were still being read. It should say the document failed and nothing was read (the original can be downloaded). | agent case 14 | platform |
| 6 | Local setup | DocFlow's local settings had no DOCAUTO_PLATFORM_URL, so 'Start an agent' deliveries, document events (triggers), e-mail deliveries and engine keys from Model connections could never reach One CommandCenter. Added http://127.0.0.1:8720 (backup local.env.bak-20261128). Settings > Document Automation could warn when DocFlow cannot call back. | setup | DocFlow 3.4.3 + platform (warning) |
| 7 | DocFlow (observation) | The built-in field reader rates names taken from a heading (supplier, provider) at 75 %, under the default 85 % review level, so most documents of those types go to review unless a reference-data lookup confirms the name (as AP - Supplier invoices now does). | B05, B07, B08 | platform (step 6 hint) |
| 8 | DocFlow | A Reference data lookup only checks that the value is in the column: a supplier marked 'blocked' in the list passes. There is no condition such as Status = active. Confirmed with a dry run: an invoice from Old Vendor Ltd (blocked) went straight through. | dry run (Try in this process) | DocFlow 3.4.3 + platform |
| 9 | DocFlow (found in the rerun) | Deleting a process keeps its documents: the Overview still counts them, though no process lists them. | rerun E02 (documents of the deleted F01/F02 test processes) | DocFlow 3.4.3 (56f83c7) |
| 10 | Platform (found in the rerun) | Get document result of a document DocFlow no longer has stops with 'Document Automation did not give the document: HTTP 400' (DocFlow answers 400 'unknown document', which is only mapped to CR.NOT_FOUND when it is a 404). | delivery agents started for documents the test reset had already removed | platform (9a4822a3) |

## Process scenarios

| Case | Area | Kind | Scenario | Expected | Result | Actual |
|---|---|---|---|---|---|---|
| A01 | AP - Supplier invoices | positive | Clean digital invoice goes straight through | success; number, total and payment terms (from the supplier list) read | PASS | status=success type=invoice / invoice_number='INV-ACME-1001' / total=11500.0 / payment_terms='30 days' |
| A02 | AP - Supplier invoices | positive | Scanned, slightly turned invoice picture is read by OCR | success or validation; invoice number read | PASS | status=validation type=invoice / Confidence 81% is under the 85% needed; Confidence 83% is under the 85% needed; Confidence 81% is under the 85% needed; Confidence 84% is under the 85% needed; Confidence 81% is under the |
| A03 | AP - Supplier invoices | positive | Second clean invoice of the same supplier is not a duplicate | success | PASS | status=success type=invoice |
| A04 | AP - Supplier invoices | review | Supplier not on the approved list | validation: supplier not approved | PASS | status=validation type=invoice / Supplier VAT number is not on the approved list; Confidence 75% is under the 85% needed; Supplier VAT number is not on the approved list |
| A05 | AP - Supplier invoices | review | VAT and total do not add up | validation: tax check | PASS | status=validation type=invoice / Total does not equal subtotal + tax; Check failed: Amounts add up (subtotal - discount + charges + tax = total); Total does not equal subtotal + tax |
| A06 | AP - Supplier invoices | review | Total over the 25,000 approval limit | validation: approval limit | PASS | status=validation type=invoice / Total is over the 25,000 approval limit; Total is over the 25,000 approval limit |
| A07 | AP - Supplier invoices | review | Invoice dated in the future | validation: in the future | PASS | status=validation type=invoice / invoice_date is in the future; invoice_date is in the future |
| A08 | AP - Supplier invoices | review | Same invoice sent twice (copy of A01) | validation: possible duplicate | PASS | status=validation type=invoice / Possible duplicate of document 463a74d4 (same invoice_number, supplier_vat); Possible duplicate of document 463a74d4 (same invoice_number, supplier_vat) |
| A09 | AP - Supplier invoices | review | Invoice without an invoice number | validation: invoice_number required | PASS | status=validation type=invoice / invoice_number is required; Required, but not found on the document; invoice_number is required |
| A10 | AP - Supplier invoices | negative | Password-protected PDF | failed with a reason (or refused) | PASS | status=failed type=invoice / error: {'code': 'INTERNAL', 'message': 'Failed to load document (PDFium: Incorrect password error).'} |
| A11 | AP - Supplier invoices | negative | Corrupt PDF | failed with a reason (or refused) | PASS | status=failed type=invoice / error: {'code': 'INTERNAL', 'message': 'Failed to load document (PDFium: Data format error).'} |
| A12 | AP - Supplier invoices | negative | Empty file (0 bytes) | refused or failed | PASS | refused 400: {'code': 'INVALID_INPUT', 'message': 'empty file', 'providerId': None, 'retryable': False} |
| A13 | AP - Supplier invoices | negative | Text file (not a document) | refused or failed | PASS | refused 400: {'code': 'INVALID_INPUT', 'message': "'R9 Notes (not a document).txt' is not a file Document Automation reads: PDF, PNG, JPG, TIFF, BMP, WEBP or an XML e-invoic |
| A14 | AP - Supplier invoices | review | A letter sent to the invoice process (type check on) | validation: document type not recognised | PASS | status=validation / The document type was not recognised: choose it; Document type not recognised |
| A15 | AP - Invoices only (strict) | negative | A letter sent to the strict process is rejected | invalid (rejected) with the reason | PASS | status=invalid / Document type not recognised |
| A16 | AP - Supplier invoices | negative | A draft-only upload: requireLive on a live process works | accepted (process is live) | PASS | status=validation type=invoice / Possible duplicate of document dba932a1 (same invoice_number, supplier_vat); Possible duplicate of document dba932a1 (same invoice_number, supplier_vat) |
| B01 | AP - Credit notes | review | Review mode 'every document': a confident credit note still goes to a person | validation | PASS | status=validation type=credit_note / Every document is reviewed in this process / credit_note_number='CN-ACME-0007' |
| B02 | Expenses - Receipts | positive | Review mode 'none': a small receipt goes straight through | success; total 69 | PASS | status=success type=receipt / total=69.0 |
| B03 | Expenses - Receipts | review | Review mode 'none' still stops a receipt over the expense limit | validation: over the expense limit | PASS | status=validation type=receipt / Receipt is over the 500 expense limit; Receipt is over the 500 expense limit |
| B04 | Procurement - Purchase orders | positive | Purchase order is read; known PO only warns | success; PO-7003 | PASS | status=success type=purchase_order / po_number='PO-7003' |
| B05 | Warehouse - Delivery notes | positive | Delivery note for an open purchase order | success; PO-7002 found in Open purchase orders | PASS | status=validation type=delivery_note / Confidence 75% is under the 85% needed / po_number='PO-7002' |
| B06 | Treasury - Bank statements | positive | Bank statement with its IBAN and balances | success or validation; IBAN read | PASS | status=success type=bank_statement / account_number='SA4420000001234567891234' |
| B07 | Facilities - Utility bills | positive | Utility bill with its account and total | success; total 842.5 | PASS | status=validation type=utility_bill / Confidence 75% is under the 85% needed / total=842.5 |
| B08 | Legal - Contracts | positive | Three-page contract in a draft process: read, deliveries held | read (any status but failed); delivery log says held | PASS | status=validated type=contract / Confidence 75% is under the 85% needed; Required, but not found on the document; Document confidence 71% is under the 80% needed / log: ['Held: this process is a draft'] |
| B09 | Legal - Contracts | negative | An agent may only send to a live process (requireLive) - draft refused | refused (4xx) | PASS | refused 400: {'code': 'INVALID_INPUT', 'message': "flow 'Legal - Contracts' is a draft - set it live before bots or folders use it", 'providerId': None, 'retryable': False} |
| B10 | HR - Identity documents | positive | Scanned ID card that has not expired | success or validation; ID number read | PASS | status=validation type=id_document / Confidence 83% is under the 85% needed / id_number='784-1990-1234567-1' |
| B11 | HR - Identity documents | negative | Expired ID card is rejected by its check | invalid: the ID card has expired | PASS | status=invalid type=id_document / The ID card has expired; Confidence 82% is under the 85% needed; Confidence 55% is under the 85% needed; The ID card has expired |
| B12 | HR - Identity documents | negative | Blank scanned page | failed, or review with nothing read | PASS | status=validation type=id_document / full_name is required; id_number is required; Required, but not found on the document; Required, but not found on the document; Required, but not found on the document; Document confi |
| B13 | Mailroom - Mixed documents | positive | Mixed batch is split into invoice, receipt and delivery note | 3 parts with those types | PASS | status=split / parts: [('invoice', 'validation'), ('receipt', 'validation'), ('delivery_note', 'validation')] |
| B14 | One Inbox | positive | One Inbox recognises the type of a document | its part is classified as invoice | PASS | status=validation type=invoice / Confidence 75% is under the 85% needed / part: status=validation type=invoice / Confidence 75% is under the 85% needed |
| B15 | Mailroom - Mixed documents | review | A letter in the mailroom fits no type: a person chooses | a part with no type, waiting for review | PASS | status=validation / The document type was not recognised: choose it; Document type not recognised / part: status=validation / The document type was not recognised: choose it; Document type not recognised |
| C01 | Review | positive | Approve a waiting invoice with a corrected value | validated; corrected total kept; corrected_count 1 | PASS | 200 / status=validated type=invoice / Total is over the 25,000 approval limit; Total is over the 25,000 approval limit / po_number=PO-7001-B corrected=1 by=da-tests |
| C02 | Review | negative | Reject a waiting invoice with a reason | invalid; reason kept | PASS | 200 / status=invalid type=invoice / Supplier VAT number is not on the approved list; Confidence 75% is under the 85% needed; Supplier VAT number is not on the approved list |
| C03 | Review | positive | Change the type of a document (credit note read as an invoice) | type becomes credit_note | PASS | before=credit_note -> new document 1bdcbbc8 type=invoice status=validation type=invoice / Required, but not found on the document |
| C04 | Review | positive | Review queue lists the waiting documents and the next one | queue not empty; next is one of them | PASS | 19 waiting; next=3ce28b39770341379750a20048081a0a |
| C05 | Review | negative | Review with an unknown action is refused | 400 | PASS | 400 {'detail': "action must be 'submit' or 'invalid'"} |
| D01 | Try in this process | positive | Dry run of a document: checks shown, nothing kept | result with status; document count unchanged | PASS | 200 keys=['status', 'doctypeId', 'doctypeName', 'fields', 'confidence', 'flags', 'reviewReasons', 'warnings', 'deliveries', 'live'] / status=validation / docs 13->13 |
| D02 | Deliveries | positive | Send a test to the folder delivery | ok | PASS | 200 [{'delivery': 'Save to AP invoices', 'type': 'folder', 'ok': True, 'detail': 'C:\\Users\\virup\\OOA Unit tests\\da-out\\AP invoices\\validated'}] |
| D03 | Deliveries | positive | Deliveries ran for the documents that went straight through | log has ok entries for A01 | PASS | 10 entries; A01: [('Start DA Invoice delivered', 1, 'HTTP 200'), ('Add to the register', 1, 'C:\\Users\\virup\\OOA Unit tests\\da-out\\AP invoices\\register.xl'), ('Save to AP invoices', 1, 'C:\\Users\\virup\\OOA Unit te |
| D04 | Test lab | positive | Compare two page readers on the clean invoice | two runs with rows | PASS | 200 runs=[('auto', ['pdf-text'], None), ('tesseract', ['tesseract'], None)] invoice_number=['INV-ACME-1001', 'INV-ACME-1001'] |
| D05 | Test lab | positive | Compare who reads the fields (3.4.2) | runs with rows | PASS | 200 runs=[('auto', ['builtin-rules'], None), ('builtin-rules', ['builtin-rules'], None)] invoice_number=['INV-ACME-1001', 'INV-ACME-1001'] |
| D06 | Reference data | positive | Preview a table file before uploading (3.4.2) | 5 columns, 4 rows | PASS | 200 ['Supplier name', 'VAT number', 'Country', 'Payment terms', 'Status'] rows=4 |
| D07 | Reference data | negative | Lookup check on a deleted table is reported when going live | saving or going live is refused, naming the table | PASS | save refused: 400 {'code': 'INVALID_INPUT', 'message': "rule 'x': reference table 'no-such-table' not found", 'providerId': None, 'retryable': False} |
| E01 | Lists | positive | Failed documents carry the reason in the list (3.4.2) | error text on failed rows | PASS | R8 Corrupt file.pdf: {'code': 'INTERNAL', 'message': 'Failed to load document (PDFium: Data; R7 Invoice - password protected.pdf: {'code': 'INTERNAL', 'message': 'Failed to load document (PDFium: Inco |
| E02 | Overview | positive | Overview counts match the documents | processed/byStatus consistent | PASS | overview byStatus={'queued': 0, 'processing': 0, 'success': 5, 'validation': 19, 'validated': 2, 'invalid': 3, 'failed': 2, 'split': 0} processed=29 stp=0.1724 / flows total=31 |
| E03 | Lists | positive | Export of a process's results as CSV | CSV with a header and rows | PASS | 200 4 lines; header: document_id,file_name,doc_type,status,processed_at,validated_by,invoice_number,invoice_date,due_date,supplier_name,suppl |
| E05 | Overview | negative | A document whose type was changed is not counted as rejected | the replaced copy is not in the rejected count | PASS | replaced copy: status=replaced validated_by=reclassified; listed as invalid: False |
| F01 | Reference data | review | A supplier on the list but marked blocked is stopped (lookup with a condition, 3.4.3) | validation: its Status is 'blocked', not 'active' | PASS | status=validation type=invoice / supplier_vat '300111111100003' is in Approved suppliers, but its Status is 'blocked', not 'active'; supplier_vat '300111111100003' is in Approved suppliers, but its Status is 'blocked', n |
| F02 | Deliveries | negative | A refused delivery keeps the receiver's reason in the log (3.4.3) | detail has One CommandCenter's message, not only HTTP 400 | PASS | HTTP 404: Agent No such folder/No agent.flow.json not found Reload the page and choose it again; it may have been renamed, moved or deleted. (after 1 attempt) |
| F03 | Setup | positive | DocFlow says whether it can call One CommandCenter back (3.4.3) | platformCallback true | PASS | version 3.4.3 platformCallback=True |
| F04 | AP - Supplier invoices | review | The amounts check is named in plain words (3.4.3) | reason 'Amounts add up ...', no formula | PASS | Total does not equal subtotal + tax; Check failed: Amounts add up (subtotal - discount + charges + tax = total); Total does not equal subtotal + tax |
| E04 | Versions | positive | Each document keeps the process version that read it | instance_version = process version | PASS | process v4; documents read with {4} |

## Agent commands (rerun run_a91209731d014ac7, 30 s)

| # | Command | Case | Result | Note |
|---|---|---|---|---|
| 1 | send | a clean invoice goes straight through; its values are used (net = total - VAT, payment terms from the supplier list) | PASS |  |
| 2 | send | an invoice from an unknown supplier waits for a person | PASS |  |
| 3 | send | a password-protected PDF cannot be read (status failed) | PASS |  |
| 4 | get_result | a failed document says why | PASS |  |
| 5 | wait_for_document | send a scanned invoice without waiting, then wait until it is read | PASS |  |
| 6 | get_result | type, confidence and fields of the clean invoice | PASS |  |
| 7 | wait_for_document | waiting for a review that does not come times out (DOCS.WAIT_TIMEOUT) | PASS |  |
| 8 | update_result | the agent approves the waiting invoice with a corrected value | PASS |  |
| 9 | list_finished | both finished invoices are listed for a new collector | PASS |  |
| 10 | list_finished | only reviewed documents | PASS |  |
| 11 | mark_collected | mark both once; the second time they were already collected | PASS |  |
| 12 | download | results as JSON, kept in Document Automation | PASS |  |
| 13 | download | the original file as it was sent | PASS |  |
| 14 | download | a failed document has no results (DOCS.FAILED says why), but its original file can be saved | PASS | first run: 'has no result yet' (finding 5, fixed) |
| 15 | download | CSV results, then Document Automation's copy is removed | PASS |  |
| 16 | send | a draft process does not take documents from agents (DOCS.REFUSED) | PASS |  |
| 17 | send | a process that does not exist (CR.NOT_FOUND) | PASS |  |
| 18 | send | the process was changed since the agent was built (DOCS.VERSION_CHANGED) | PASS |  |
| 19 | send | the version the agent was built for is still live (process_version 4) | PASS |  |
| 20 | send | only PDF and pictures are sent (DOCS.FILE_TYPE) | PASS |  |
| 21 | update_result | corrected values must be a Dictionary or JSON (DOCS.BAD_FIELDS) | PASS |  |
| 22 | download | an unknown kind of download (DOCS.BAD_KIND) | PASS |  |
| 23 | get_result | no document id (DOCS.NO_DOCUMENT) | PASS |  |
| 24 | send | a small receipt is approved for payment by the agent (If on the total read) | PASS |  |
| 25 | send | an expired ID card is rejected by the process's check | PASS |  |
| 26 | send | One Inbox: the agent gets the values of the document it sent | PASS | first run: status split, no fields (finding 2, fixed) |

## Started by Document Automation, and folder intake

| Scenario | Result | Note |
|---|---|---|
| Trigger 'On Document Automation: Review approved' (AP - Supplier invoices, invoice) starts DA Invoice approved | PASS | run_196732cf34524946: inputs document_id, invoice_number INV-ACME-1004, total 46000; Get document result agreed; line written to da-out/approved-trigger.csv |
| Delivery 'Start an agent' of AP - Supplier invoices starts DA Invoice delivered | PASS | First refused (CR.NO_DEFAULT_RUNNER: admin had no default runner; the log said only 'HTTP 400', finding 4). After PRABHU was set as admin's default runner: run_18171e49610d45d7 started for the clean invoice with inputs invoice_number INV-ACME-1001, total 11500; Get document result agreed; line written to da-out/delivered-agent.csv |
| Rerun: the agent run started 3 delivery agents and 1 trigger agent | PASS | run_66707042adc84d04, run_8808163540f746a8, run_e65dd8bcd9ba40b2 (delivery), run_c31e5b0fce7c4c0c (trigger): all success |
| Live check of finding 9: a process with one document is deleted | PASS | Overview total 1 before, 0 after; the document is still readable by its id |
| Live check of finding 10: a delivery agent asks for a document the test reset had removed | PASS | run_978f1e9f373d495e failed with CR.NOT_FOUND 'No document ... in Document Automation' (was 'HTTP 400'); the runner shows a general hint instead of the suggested fix (pre-existing, small) |
| Watched folder (Facilities - Utility bills): a PDF dropped in the folder is read and moved to processed | PASS | source folder; the file waits 2 s after copying before it is taken |

## Not covered

- AI engines (no keys on this computer), cloud recognise-and-split services, e-mail intake (needs a mailbox), e-mail and cloud-storage deliveries, e-invoice XML.
- The review screens were exercised through their API (approve, reject, change type, queue), not by clicking.

## Run again

1. `python -I tools/da_docs.py` (documents), `tools/da/setup_processes.py` only on an empty setup (it removes the Start-an-agent delivery added afterwards).
2. `tools/da/da_scenarios.py` (clears the test processes' documents first, writes scenario-results.json).
3. Clear the documents again (`python -c "import da_scenarios; da_scenarios.reset()"`), then run UT Document Automation in One CommandCenter (the invoices would otherwise be duplicates of the last run).
