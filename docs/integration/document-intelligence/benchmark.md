# Phase 0 baseline: supplier invoices

Status: synthetic baseline and offline model screening done (29-30 Nov 2026); the real-invoice baseline waits for 30 to 50 real supplier invoices
with their correct values. Requirements served: TRU-5 (evaluation gate), TRU-3 (honest confidence), ARC-6 (routing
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
   server with a GPU. Proposed default offline model: **gpt-oss:20b**, to be confirmed on a GPU machine and on real
   invoices.
7. **DocFlow needs these changes before a local model can be the default** (phase 1, ADR-002 and ADR-003):
   reasoning control per connection (thinking off or effort low); a context size setting (Ollama used 4,096 tokens);
   an answer parser that tolerates odd model output (a nested list in the answer failed a whole document; built in
   DocFlow 4.0, not yet released); a way to
   cancel a test run; and sending one invoice at a time to a local model (parallel requests queued behind each other
   and hit the time limit).
8. **Local vision models** need a "send page images" switch for `llm-local` (it exists for Azure OpenAI only).
9. **Hardware for customers:** an on-premises installation that wants local AI at invoice speed needs a server GPU;
   on a laptop or a CPU-only server, local AI should be a fallback for the documents the rules cannot read.

## Limits

- Synthetic invoices from one generator and one family of layouts; real supplier invoices will score lower and vary
  more. Treat these numbers as a floor for speed and a ceiling for accuracy.
- Only 6 fields are scored; line items, supplier name and currency are not.
- One laptop CPU; times on a server or with a GPU will differ.

## Next

1. **Real invoices:** 30 to 50 supplier invoices the company may use, with their purchase orders and delivery notes
   where they exist, and the correct values in [answer-key-template.csv](answer-key-template.csv). They are loaded
   into a separate test set and run the same way.
2. **Offline AI on a GPU:** run the shortlist (gpt-oss:20b, qwen3:8b) on a machine with a server GPU, with reasoning
   effort low, on the real-invoice set, to confirm the default offline model.
3. **Cloud engines:** the same set through Azure, Google and AWS readers, only with the product owner's OK to send
   these documents to a cloud service.
