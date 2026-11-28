"""Made-up documents for the Document Automation tests (28 Nov 2026): good ones of every document type, and ones that
must go to review, be rejected or fail. Nothing here is real data. Run: python -I da_docs.py [out folder]."""
from __future__ import annotations

import csv
import shutil
import sys
from datetime import date, timedelta
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont
from reportlab.lib import pdfencrypt
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas

OUT = Path(sys.argv[1] if len(sys.argv) > 1 else "C:/Users/virup/OOA Unit tests/da-docs")
TODAY = date(2026, 11, 28)


def D(d: date) -> str:
    return d.strftime("%d/%m/%Y")


def pdf(name: str, pages: list[list[str]], encrypt: str | None = None) -> Path:
    """A digital PDF: each page a list of lines; a line starting with # is a heading."""
    p = OUT / name
    enc = pdfencrypt.StandardEncryption(encrypt, canPrint=0) if encrypt else None
    c = canvas.Canvas(str(p), pagesize=A4, encrypt=enc)
    c.setTitle(name)
    for lines in pages:
        y = 800
        for line in lines:
            if line.startswith("#"):
                c.setFont("Helvetica-Bold", 16)
                c.drawString(60, y, line[1:])
                y -= 28
            else:
                c.setFont("Helvetica", 11)
                c.drawString(60, y, line)
                y -= 18
        c.showPage()
    c.save()
    return p


def font(size: int, bold: bool = False):
    try:
        return ImageFont.truetype("C:/Windows/Fonts/arialbd.ttf" if bold else "C:/Windows/Fonts/arial.ttf", size)
    except OSError:
        return ImageFont.load_default()


def scan(name: str, lines: list[str], angle: float = 1.2, size=(1700, 2200)) -> Path:
    """A scanned-looking picture: slightly turned and blurred, so the page has to be read by OCR."""
    img = Image.new("RGB", size, "white")
    d = ImageDraw.Draw(img)
    y = 120
    for line in lines:
        bold = line.startswith("#")
        d.text((140, y), line.lstrip("#"), fill="black", font=font(40 if bold else 30, bold))
        y += 90 if bold else 66
    if angle:
        img = img.rotate(angle, expand=True, fillcolor="white")
    img = img.filter(ImageFilter.GaussianBlur(0.6))
    p = OUT / name
    img.save(p)
    return p


def invoice(no, supplier, vat, dt, lines, sub, tax, total, po="PO-7001", cur="SAR", due_days=30, missing_no=False):
    body = ["#" + supplier, "#Tax Invoice"]
    if not missing_no:
        body.append("Invoice Number: " + no)
    body += ["Invoice Date: " + D(dt), "Due Date: " + D(dt + timedelta(days=due_days)), "Supplier VAT No: " + vat,
             "Customer: OneOffice Automation Pvt Ltd", "PO Number: " + po, "",
             "Description                         Qty        Amount"]
    body += [f"{d:<36}{q:<11}{a:,.2f}" for d, q, a in lines]
    body += ["", f"Subtotal: {sub:,.2f}", f"VAT 15%: {tax:,.2f}", f"Total: {total:,.2f} {cur}"]
    return body


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    for f in OUT.iterdir():
        if f.is_file():
            f.unlink()
    # ---------------------------------------------------------------- good documents, one of each type
    acme = invoice("INV-ACME-1001", "ACME Trading Co.", "300000000000003", TODAY - timedelta(days=3),
                   [("RPA licence", 2, 8000.00), ("Support plan", 1, 2000.00)], 10000.00, 1500.00, 11500.00)
    pdf("01 Invoice - ACME Trading (clean).pdf", [acme])
    scan("02 Invoice - Gulf Office Supplies (scanned).png",
         invoice("INV-GOS-2002", "Gulf Office Supplies", "310482766100003", TODAY - timedelta(days=5),
                 [("Printer paper A4", 40, 600.00), ("Toner cartridges", 4, 1400.00)], 2000.00, 300.00, 2300.00,
                 po="PO-7002"))
    pdf("03 Receipt - Corner Cafe.pdf", [["#Corner Cafe", "Receipt", "Date: " + D(TODAY - timedelta(days=1)),
        "Cappuccino x2          36.00", "Croissant x2           24.00", "VAT: 9.00", "Total: 69.00", "Payment: Card"]])
    pdf("04 Purchase order - Nordic Paper.pdf", [["#OneOffice Automation Pvt Ltd", "#Purchase Order",
        "PO Number: PO-7003", "PO Date: " + D(TODAY - timedelta(days=10)), "Vendor: Nordic Paper AB",
        "Delivery Date: " + D(TODAY + timedelta(days=14)), "", "Description            Qty     Amount",
        "Recycled paper rolls    50      5,000.00", "Packing tape            20        400.00", "", "Total: 5,400.00 SEK"]])
    pdf("05 Delivery note - Gulf Office Supplies.pdf", [["#Gulf Office Supplies", "#Delivery Note",
        "Delivery Note No: DN-55021", "Delivery Date: " + D(TODAY - timedelta(days=2)), "PO Number: PO-7002",
        "Supplier: Gulf Office Supplies", "", "Description            Qty", "Printer paper A4        40",
        "Toner cartridges         4", "", "Received by: Stores"]])
    pdf("06 Credit note - ACME Trading.pdf", [["#ACME Trading Co.", "#Credit Note",
        "Credit Note Number: CN-ACME-0007", "Credit Note Date: " + D(TODAY - timedelta(days=4)),
        "Original Invoice: INV-ACME-0990", "Supplier: ACME Trading Co.", "Reason: returned damaged goods",
        "VAT: 150.00", "Total: 1,150.00 SAR"]])
    pdf("07 Bank statement - November.pdf", [["#First Gulf Bank", "#Account Statement",
        "IBAN: SA4420000001234567891234", "Period: 01/11/2026 to 27/11/2026", "Opening Balance: 50,000.00", "",
        "Date          Description                    Amount", "03/11/2026    ACME Trading Co.            -11,500.00",
        "10/11/2026    Customer receipt             25,000.00", "20/11/2026    Gulf Office Supplies         -2,300.00",
        "", "Closing Balance: 61,200.00"]])
    pdf("08 Utility bill - City Power.pdf", [["#City Power & Water", "#Electricity Bill",
        "Account Number: CPW-889-0021", "Bill Date: " + D(TODAY - timedelta(days=6)),
        "Due Date: " + D(TODAY + timedelta(days=14)), "Units used: 1,240 kWh", "Total: 842.50 AED"]])
    pdf("09 Contract - Support services (3 pages).pdf", [
        ["#Support Services Agreement", "This agreement is made between OneOffice Automation Pvt Ltd",
         "and ACME Trading Co. (the parties).", "Effective Date: 01/12/2026", "End Date: 30/11/2027", "",
         "1. Services. ACME Trading Co. provides support for the RPA licences."],
        ["2. Fees. The fees are 2,000.00 SAR a year, invoiced yearly.", "3. Term. One year from the effective date."],
        ["4. Signatures.", "For OneOffice Automation Pvt Ltd: ____________", "For ACME Trading Co.: ____________"]])
    scan("10 ID card - Sample Person.png", ["#Republic of Example", "#Identity Card", "Name: Sample Person",
         "ID Number: 784-1990-1234567-1", "Nationality: Example", "Date of Birth: 14/03/1990",
         "Expiry Date: " + D(TODAY + timedelta(days=900))], angle=0.8, size=(1500, 1000))
    pdf("11 Mixed batch - invoice, receipt, delivery note.pdf", [
        invoice("INV-NP-3003", "Nordic Paper AB", "SE556677889901", TODAY - timedelta(days=7),
                [("Recycled paper rolls", 50, 5000.00)], 5000.00, 750.00, 5750.00, po="PO-7003", cur="SEK"),
        ["#Corner Cafe", "Receipt", "Date: " + D(TODAY - timedelta(days=2)), "Tea x3   27.00", "VAT: 4.05",
         "Total: 31.05", "Payment: Cash"],
        ["#Nordic Paper AB", "#Delivery Note", "Delivery Note No: DN-77001",
         "Delivery Date: " + D(TODAY - timedelta(days=1)), "PO Number: PO-7003", "Supplier: Nordic Paper AB",
         "Recycled paper rolls   50"]])
    pdf("12 Invoice - ACME Trading (second clean invoice).pdf", [invoice("INV-ACME-1002", "ACME Trading Co.",
        "300000000000003", TODAY - timedelta(days=2), [("Training day", 1, 3000.00)], 3000.00, 450.00, 3450.00)])
    # ---------------------------------------------------------------- documents that must be stopped
    pdf("R1 Invoice - unknown supplier.pdf", [invoice("INV-SHADY-9", "Shady Imports FZE", "399999999900003",
        TODAY - timedelta(days=3), [("Consulting", 1, 1000.00)], 1000.00, 150.00, 1150.00)])
    pdf("R2 Invoice - totals do not add up.pdf", [invoice("INV-ACME-1003", "ACME Trading Co.", "300000000000003",
        TODAY - timedelta(days=3), [("RPA licence", 1, 4000.00)], 4000.00, 600.00, 4900.00)])
    pdf("R3 Invoice - over the approval limit.pdf", [invoice("INV-ACME-1004", "ACME Trading Co.", "300000000000003",
        TODAY - timedelta(days=3), [("Enterprise licence", 1, 40000.00)], 40000.00, 6000.00, 46000.00)])
    pdf("R4 Invoice - dated in the future.pdf", [invoice("INV-ACME-1005", "ACME Trading Co.", "300000000000003",
        TODAY + timedelta(days=40), [("RPA licence", 1, 1000.00)], 1000.00, 150.00, 1150.00)])
    shutil.copy(OUT / "01 Invoice - ACME Trading (clean).pdf", OUT / "R5 Invoice - duplicate of 01.pdf")
    pdf("R6 Invoice - no invoice number.pdf", [invoice("", "ACME Trading Co.", "300000000000003",
        TODAY - timedelta(days=3), [("RPA licence", 1, 1000.00)], 1000.00, 150.00, 1150.00, missing_no=True)])
    pdf("R7 Invoice - password protected.pdf", [acme], encrypt="secret-7")
    (OUT / "R8 Corrupt file.pdf").write_bytes(b"%PDF-1.4\n%this is not really a pdf\x00\x01\x02 broken" * 20)
    (OUT / "R9 Notes (not a document).txt").write_text("Plain text notes: not a document type Document Automation reads.\n")
    (OUT / "R10 Empty file.pdf").write_bytes(b"")
    scan("R11 ID card - expired.png", ["#Republic of Example", "#Identity Card", "Name: Old Person",
         "ID Number: 784-1970-7654321-2", "Nationality: Example", "Date of Birth: 02/02/1970",
         "Expiry Date: " + D(TODAY - timedelta(days=200))], angle=0.5, size=(1500, 1000))
    pdf("R12 Receipt - over the expense limit.pdf", [["#Grand Hotel", "Receipt", "Date: " + D(TODAY - timedelta(days=1)),
        "Room, 3 nights        2,400.00", "VAT: 360.00", "Total: 2,760.00", "Payment: Card"]])
    pdf("R13 Letter - not a known document type.pdf", [["#Dear neighbour,", "We are planting trees on Saturday",
        "in the park. Bring gloves and water.", "See you there!"]])
    scan("R14 Blank scanned page.png", [], angle=0)
    # ---------------------------------------------------------------- reference data
    with open(OUT / "Approved suppliers.csv", "w", newline="", encoding="utf-8-sig") as fh:
        w = csv.writer(fh)
        w.writerow(["Supplier name", "VAT number", "Country", "Payment terms", "Status"])
        w.writerows([["ACME Trading Co.", "300000000000003", "SA", "30 days", "active"],
                     ["Gulf Office Supplies", "310482766100003", "AE", "45 days", "active"],
                     ["Nordic Paper AB", "SE556677889901", "SE", "30 days", "active"],
                     ["Old Vendor Ltd", "300111111100003", "SA", "30 days", "blocked"]])
    with open(OUT / "Open purchase orders.csv", "w", newline="", encoding="utf-8-sig") as fh:
        w = csv.writer(fh)
        w.writerow(["PO number", "Vendor", "Amount", "Currency"])
        w.writerows([["PO-7001", "ACME Trading Co.", "60000", "SAR"], ["PO-7002", "Gulf Office Supplies", "2300", "AED"],
                     ["PO-7003", "Nordic Paper AB", "5400", "SEK"]])
    for f in sorted(OUT.iterdir()):
        print(f"{f.stat().st_size:>9}  {f.name}")


if __name__ == "__main__":
    main()
