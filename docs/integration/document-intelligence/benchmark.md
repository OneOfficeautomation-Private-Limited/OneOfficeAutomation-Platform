# Phase 0 baseline: supplier invoices

Status: synthetic baseline, offline model screening and a re-run with DocFlow 4.0's local AI settings done (29-30 Nov
2026); the real-invoice baseline waits for 30 to 50 real supplier invoices with their correct values. Requirements served: TRU-5 (evaluation gate), TRU-3 (honest confidence), ARC-6 (routing
per page), GOV-1 (offline).

## What was run

- **Engine:** DocFlow 3.4.3 on a laptop CPU (no GPU), engines that work offline only: text layer, Tesseract 5.4,
  PaddleOCR (PP-OCRv5 detection, PP-OCRv6 recognition) and the built-in rules extractor. No cloud or AI engine was
  configured, so nothing left the machine.
- **Set:** DocFlow's test set "Synthetic invoices (seed)": 50 generated invoices with no real data, 10 each of clean,
  digital PDF, scanned, fax and Arabic/English bilingual pages, scored on 6 fields (invoice number, invoice date,
  supplier tax id, subtotal, tax amount, total).
- **How:** `POST /api/docs/v1/df/testsets/synthetic-invoices-seed/runs` with three engine combinations; run
  `39b9c01e95d0`, 34 minutes in total.

## Results

| Engines | Fields right | Seconds per page (p95) | Straight through | Wrongly auto-approved | Cost |
| --- | --- | --- | --- | --- | --- |
| Tesseract + rules | 94.7% | 2.2 (3.9) | 0% | 0 | 0 |
| PaddleOCR + rules | 99.3% | 32.7 (53.2) | 0% | 0 | 0 |
| Automatic choice + rules | 97.7% | 6.2 (23.5) | 0% | 0 | 0 |

By kind of document (fields right, average seconds per document):

| Engines | Clean | Digital PDF | Scan | Fax | Arabic/English |
| --- | --- | --- | --- | --- | --- |
| Tesseract + rules | 100%, 1.8 s | 98%, 2.5 s | 100%, 3.1 s | 83%, 1.4 s | 92%, 1.9 s |
| PaddleOCR + rules | 100%, 33.0 s | 100%, 46.6 s | 100%, 29.7 s | 97%, 17.1 s | 100%, 37.1 s |
| Automatic choice + rules | 100%, 2.0 s | 100%, 1.5 s | 100%, 4.0 s | 97%, 21.1 s | 92%, 2.2 s |

The automatic choice already routes per document: digital PDFs to the text layer, clean, scanned and bilingual pages
to Tesseract, and faxes to Tesseract with a PaddleOCR fallback.

## Findings

1. **Nothing went straight through, yet reading was good.** All 150 documents went to review. The reasons were
   confidence and checks, not reading errors: invoice number was read right on 96-100% of invoices but marked unsure
   on all of them; fields the scoring does not cover (supplier name, currency, line items) were marked unsure every
   time; and "amounts add up" failed on 20 invoices whose discount or charges were not read. Honest confidence
   (TRU-3) and better checks will raise straight-through more than better reading. Wrongly auto-approved stays at 0,
   so the safety side holds.
2. **Bilingual pages are the routing gap.** Automatic choice keeps Arabic/English pages on Tesseract (92%) while
   PaddleOCR reads them at 100%. Sending right-to-left and mixed-script pages to PaddleOCR (ARC-6) would lift the
   automatic choice to about 99% for about 35 more seconds on those pages only.
3. **PaddleOCR is accurate but slow on a CPU**: 15 times slower than Tesseract here. It belongs in its own engine
   container, on a GPU where one is available (ARC-5), and only for the pages that need it.
4. **PaddleOCR downloaded its models from the internet on first use.** An offline installation must ship these
   models (GOV-1); the installer and the engine container need them bundled.

## Offline AI models (screening, 29-30 Nov 2026)

Four candidate models, all Apache-2.0 (licence checked on each model's Ollama page), ran through DocFlow's local AI
engine (`llm-local`, Ollama's OpenAI-compatible endpoint) on a 10-invoice screening set: 2 of each kind, copied from
the 50. Same laptop: Intel Core i7-10810U (6 cores), 32 GB memory, NVIDIA Quadro P520 with 4 GB, so most of each model
ran on the CPU. The engine's time limit was raised to 15 minutes for this run and set back afterwards.

| Model | Download | Fields right | Time per invoice | What happened |
| --- | --- | --- | --- | --- |
| Rules only (reference) | none | 98.3% | 6 s | |
| granite4:tiny-h | 4.2 GB | 90% | about 1 minute | 9 invoices fully right; 1 failed when the answer could not be read (finding 7) |
| qwen3:8b | 5.2 GB | 100% on 4 invoices | 10 to 27 minutes | Reasons at length before answering; stopped after 4 |
| gpt-oss:20b | 13 GB | 100% on 7 invoices | 5 to 9 minutes | Loading onto the 4 GB graphics card crashed once; ran mostly on the CPU; stopped after 7 |
| qwen3-vl:8b | 6.2 GB | not run | | Reading page images needs a DocFlow setting that does not exist yet (finding 8) |

5. **On a laptop CPU no local model is practical as the default.** Rules alone read these invoices as well (98.3%)
   in seconds, while the accurate models take minutes. Local models earn their place on layouts the rules cannot read,
   which synthetic invoices do not test.
6. **gpt-oss:20b and qwen3:8b read every field right** on the invoices they finished. They are the shortlist for a
   server with a GPU. (Decided on 1 Dec 2026, after the re-run below: the rules first, then **qwen3:8b with reasoning
   off** on every server; gpt-oss:20b as the larger option on servers with a GPU; both checked again on real invoices.)
7. **DocFlow needs these changes before a local model can be the default** (phase 1, ADR-002 and ADR-003):
   reasoning control per connection (thinking off or effort low); a context size setting (Ollama used 4,096 tokens);
   an answer parser that tolerates odd model output (a nested list in the answer failed a whole document; built in
   DocFlow 4.0, not yet released); a way to
   cancel a test run; and sending one invoice at a time to a local model (parallel requests queued behind each other
   and hit the time limit).
8. **Local vision models** need a "send page images" switch for `llm-local` (it exists for Azure OpenAI only).
9. **Hardware for customers:** an on-premises installation that wants local AI at invoice speed needs a server GPU;
   on a laptop or a CPU-only server, local AI should be a fallback for the documents the rules cannot read.

## Re-run with DocFlow 4.0's local AI settings (30 Nov 2026)

DocFlow branch `da-v2-split-core` (commit `837de0c`, not released) ran separately on the same laptop, with its own
database, on 10 synthetic invoices: 2 of each kind, a new seed with the same mix as the screening set. OCR was the
automatic choice; each model ran through `llm-local` with a 16,384-token context (sent through Ollama's own API), a
15-minute limit per call and one call at a time.

| Engines | Fields right | Straight through | Wrongly auto-approved | Time per invoice | Run |
| --- | --- | --- | --- | --- | --- |
| Rules only (reference) | 98.3% | 0% | 0 | 6 s | Completed in 1 minute |
| qwen3:8b, reasoning off | 100% | 100% | 0 | 3.5 to 4.8 minutes | Completed, 10 of 10, in 43 minutes |
| qwen3-vl:8b, reasoning off, page images | none read | | | over 15 minutes | Stopped after 31 minutes: every call hit the 15-minute limit |

10. **Reasoning off makes a local model usable on a CPU.** qwen3:8b went from 10 to 27 minutes per invoice with
    thinking on (screening above) to about 4 minutes, and read every field right on all 10. It is the first local
    model practical on this laptop, as the fallback for documents the rules cannot read.
11. **qwen3:8b sent every invoice straight through; the rules sent none.** No invoice was wrongly approved. On
    synthetic invoices this is promising, not proof: the model's own confidence decides it, so real invoices and a
    calibration report (TRU-3) must show that confidence is earned before any process relies on it.
12. **The context setting works.** Each prompt was about 2,000 tokens and Ollama's log shows none was cut; Ollama's
    own default on this laptop is 4,096 tokens, which longer invoices would exceed.
13. **Vision models need a GPU.** qwen3-vl:8b reading page images gave no answer within 15 minutes on this CPU.
14. **Two DocFlow changes proposed from this run:** a time-out from a local model should not be retried (DocFlow
    retries it twice, so a slow model waits three times the limit per invoice); and a test run should save its
    progress after each document, not only when a whole engine combination ends.

## External synthetic invoices (1 Dec 2026)

A set of 50 synthetic invoices from another generator, given by the product owner with its own answer key (kept
locally, not in this repository): five layouts (compact, letterhead, classic, dense table, minimal), digital and
scan-like, 13 fields scored per invoice (number, dates, supplier, supplier tax id, customer, PO number, currency and
five amounts). DocFlow ran in-process on the laptop with its PDF text layer; qwen3:8b through `llm-local` with
reasoning off, an 8,192-token context and one call at a time. The qwen3:8b run was stopped after 39 invoices at the
product owner's request; every row below is those same 39 invoices.

| Engines | Values right | Straight through | Wrongly auto-approved | Median time per invoice |
| --- | --- | --- | --- | --- |
| Rules, DocFlow 4.0.0 | 85.4% | 0 of 39 | 0 | 1.5 s |
| Rules, with the batch 1 fix (DocFlow 4.1, not released) | 100% | 0 of 39 | 0 | 2.5 s |
| qwen3:8b, reasoning off | 96.1% | 28 of 39 | 0 | 5.4 minutes |

15. **The rules reader now reads every value of this set** (all 650 on the 50 invoices; 85.5% before). The fixes: a
    value stops where another field's label begins ("IN-2026-0031 Invoice Date ..."), a "." ends a label, an amount
    the PDF gives as a line of its own before its label is read from the label's row, and an amount label inside an
    item description ("Shipping Carton 60L") is not the amount.
16. **The rules still send every invoice to review, for one reason: the supplier name.** These invoices print it
    with no label, so the rules take the company name at the top of the page and, as a guess from the layout, give
    it at most 75% confidence (under the 85% review level). All 50 were right. A supplier list lookup in the
    process confirms it; a change that raises the guess when the same name is confirmed elsewhere on the page is
    proposed.
17. **qwen3:8b missed 20 values, all on 5 invoices**, every eighth one (7, 15, 23, 31, 39), where the PDF text gives
    each right-aligned amount on its own line before its label: it took the next amount for each label (on one, no
    amount at all). The amounts check and the line items sent all 5 to review, so none was wrongly approved. It is
    the same trap the rules fell into before their fix; for AI engines the proposed fix is to give the text in
    reading order (pieces on the same row joined, left to right) instead of the PDF's order.
18. **qwen3:8b sent 72% straight through at about 5 minutes an invoice** on this laptop's CPU, with no wrong value
    approved. One invoice took 7.5 hours while the laptop slept: long runs need a machine that stays awake.

After the two fixes proposed in findings 16 and 17 (DocFlow branch `ddi-batch1`, commit `b852e21`, not released):

| Engines | Invoices | Values right | Straight through | Wrongly auto-approved |
| --- | --- | --- | --- | --- |
| Rules, supplier heading confirmed on the page | all 50 | 100% | 50 of 50 | 0 |
| qwen3:8b, reasoning off, text in reading order | its 5 misses and 2 it read right | 100% (91 of 91) | 6 of 7 | 0 |

19. **Both fixes work on this set.** The rules take the supplier from the heading as read when the page confirms it
    (here every invoice's e-mail domain is made of the company's name), so nothing waits for a person. qwen3:8b,
    given the text with each row's pieces side by side, read every amount of the 5 invoices it had missed; one
    invoice still went to review, for its line items only. About 5 minutes an invoice, as before.

## Limits

- Synthetic invoices from one generator and one family of layouts; real supplier invoices will score lower and vary
  more. Treat these numbers as a floor for speed and a ceiling for accuracy.
- Only 6 fields are scored; line items, supplier name and currency are not.
- One laptop CPU; times on a server or with a GPU will differ.

## Next

1. **Real invoices:** 30 to 50 supplier invoices the company may use, with their purchase orders and delivery notes
   where they exist, and the correct values in [answer-key-template.csv](answer-key-template.csv). They are loaded
   into a separate test set and run the same way.
2. **Offline AI on a GPU:** run the shortlist (gpt-oss:20b, qwen3:8b) and the vision model qwen3-vl:8b on a machine
   with a server GPU, with reasoning off or low, on the real-invoice set, to check the decided default (qwen3:8b with
   reasoning off after the rules; gpt-oss:20b on GPU servers).
3. **Cloud engines:** the same set through Azure, Google and AWS readers, only with the product owner's OK to send
   these documents to a cloud service.
