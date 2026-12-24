"""Creates the Document Automation test setup (28 Nov 2026): 2 reference tables and 11 named processes."""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dfapi import call

DOCS = r"C:\Users\virup\OOA Unit tests\da-docs"
OUT = r"C:\Users\virup\OOA Unit tests\da-out"


def ok(r, what):
    s, b = r
    if s >= 300:
        raise SystemExit(f"{what}: {s} {b}")
    return b


# ---------------------------------------------------------------- reference data
tables = {}
for name, f in (("Approved suppliers", "Approved suppliers.csv"), ("Open purchase orders", "Open purchase orders.csv")):
    existing = [t for t in ok(call("GET", "/df/reftables"), "list") if t["name"] == name]
    fields = {"name": name, "headerRow": "1"}
    if existing:
        fields["id"] = existing[0]["id"]
    b = ok(call("POST", "/df/reftables", files=[("file", os.path.join(DOCS, f))], fields=fields), "upload " + name)
    tables[name] = b
    print("table", b["id"], b["columns"], b["rowCount"])
SUP, POS = tables["Approved suppliers"]["id"], tables["Open purchase orders"]["id"]


def folder_delivery(sub, files=("original", "json")):
    path = os.path.join(OUT, sub)
    os.makedirs(path, exist_ok=True)
    return {"type": "folder", "name": "Save to " + sub, "params": {"path": path, "files": list(files)}}


def excel_delivery(sub):
    path = os.path.join(OUT, sub)
    os.makedirs(path, exist_ok=True)
    return {"type": "excel", "name": "Add to the register", "params": {"path": os.path.join(path, "register.xlsx")}}


def rule(type_, name, action="review", **params):
    return {"type": type_, "name": name, "action": action, "params": params}


PROCESSES = [
    {"name": "AP - Supplier invoices", "folder": "Finance / Accounts payable",
     "description": "Supplier invoices: checked against approved suppliers, VAT, duplicates and the approval limit.",
     "docTypes": ["invoice"], "classify": {"mode": "single", "checkType": True, "whenNoType": "review"},
     "review": {"mode": "unsure", "fieldConfidence": 0.85, "documentConfidence": 0.8, "slaHours": 24},
     "rules": [rule("required", "Invoice number is required", fields=["invoice_number", "total"]),
               rule("duplicate", "Same invoice twice", fields=["invoice_number", "supplier_vat"]),
               rule("lookup", "Supplier is approved", field="supplier_vat", table=SUP, column="VAT number",
                    message="Supplier VAT number is not on the approved list", enrich={"payment_terms": "Payment terms", "supplier_name": "Supplier name"}),
               rule("tax", "VAT adds up (15%)", preset="ksa"),
               rule("threshold", "Over the approval limit", field="total", op=">", value=25000,
                    message="Total is over the 25,000 approval limit"),
               rule("date_range", "Not dated in the future", field="invoice_date", notFuture=True)],
     "deliveries": [folder_delivery("AP invoices"), excel_delivery("AP invoices")], "live": True},
    {"name": "AP - Credit notes", "folder": "Finance / Accounts payable",
     "description": "Supplier credit notes: every one is reviewed by a person while the process is new.",
     "docTypes": ["credit_note"], "review": {"mode": "all"},
     "rules": [rule("required", "Credit note number and total", fields=["credit_note_number", "total"])],
     "deliveries": [folder_delivery("AP credit notes")], "live": True},
    {"name": "Expenses - Receipts", "folder": "Finance / Expenses",
     "description": "Staff expense receipts: only receipts over the limit go to a person.",
     "docTypes": ["receipt"], "review": {"mode": "none"},
     "rules": [rule("threshold", "Over the expense limit", field="total", op=">", value=500,
                    message="Receipt is over the 500 expense limit")],
     "deliveries": [excel_delivery("Expenses")], "live": True},
    {"name": "Procurement - Purchase orders", "folder": "Procurement",
     "description": "Purchase orders sent to vendors, kept as a register.",
     "docTypes": ["purchase_order"],
     "rules": [rule("lookup", "PO is known", field="po_number", table=POS, column="PO number", action="warn")],
     "deliveries": [folder_delivery("Purchase orders", ("json",))], "live": True},
    {"name": "Warehouse - Delivery notes", "folder": "Operations / Warehouse",
     "description": "Goods received: each delivery note must name an open purchase order.",
     "docTypes": ["delivery_note"],
     "rules": [rule("lookup", "Delivery is for an open PO", field="po_number", table=POS, column="PO number",
                    message="No open purchase order with this number")],
     "deliveries": [folder_delivery("Delivery notes")], "live": True},
    {"name": "Treasury - Bank statements", "folder": "Finance / Treasury",
     "description": "Monthly bank statements with their transactions.",
     "docTypes": ["bank_statement"],
     "rules": [rule("pattern", "Saudi IBAN format", field="account_number", pattern=r"SA\d{22}", action="warn")],
     "deliveries": [folder_delivery("Bank statements", ("json",))], "live": True},
    {"name": "Facilities - Utility bills", "folder": "Operations / Facilities",
     "description": "Electricity and water bills, paid before the due date.",
     "docTypes": ["utility_bill"],
     "rules": [rule("date_range", "Bill date within 60 days", field="bill_date", notOlderThanDays=60, notFuture=True)],
     "deliveries": [excel_delivery("Utility bills")], "live": True},
    {"name": "Legal - Contracts", "folder": "Legal",
     "description": "Signed contracts (still a draft: its deliveries are held).",
     "docTypes": ["contract"], "deliveries": [folder_delivery("Contracts")], "live": False},
    {"name": "HR - Identity documents", "folder": "HR / Onboarding",
     "description": "ID cards of new staff: expired cards are rejected.",
     "docTypes": ["id_document"],
     "rules": [rule("required", "Name and ID number", fields=["full_name", "id_number"]),
               rule("date_range", "Card has not expired", action="reject", field="expiry_date", notOlderThanDays=0,
                    message="The ID card has expired"),
               rule("pattern", "ID number format", field="id_number", pattern=r"\d{3}-\d{4}-\d{7}-\d")],
     "deliveries": [folder_delivery("Identity documents", ("json",))], "live": True},
    {"name": "Mailroom - Mixed documents", "folder": "Operations / Mailroom",
     "description": "Scanned post: each part is recognised and split, unknown documents go to a person.",
     "docTypes": ["invoice", "receipt", "delivery_note", "purchase_order", "credit_note"],
     "classify": {"mode": "auto", "split": True, "whenNoType": "review"},
     "deliveries": [folder_delivery("Mailroom")], "live": True},
    {"name": "AP - Invoices only (strict)", "folder": "Finance / Accounts payable",
     "description": "Accepts only invoices: anything else is rejected with the reason.",
     "docTypes": ["invoice"], "classify": {"mode": "single", "checkType": True, "whenNoType": "reject"},
     "deliveries": [], "live": True},
]

# for the agent UT Document Automation, which sends the same invoices on every run: no duplicate rule, no deliveries
ut = json.loads(json.dumps(PROCESSES[0]))
ut.update(name="UT AP - Supplier invoices", description="For the unit test agent: AP - Supplier invoices without the duplicate check.",
          rules=[r for r in ut["rules"] if r["type"] != "duplicate"], deliveries=[])
PROCESSES.append(ut)

existing = {f["name"]: f for f in ok(call("GET", "/df/flows"), "flows")}
for p in PROCESSES:
    live = p.pop("live")
    body = {k: v for k, v in p.items()}
    if p["name"] in existing:
        fl = ok(call("PUT", "/df/flows/" + existing[p["name"]]["id"], body), "update " + p["name"])
    else:
        fl = ok(call("POST", "/df/flows", body), "create " + p["name"])
    if live:
        s, b = call("POST", f"/df/flows/{fl['id']}/live?live=true")
        if s >= 300:
            print("  could not go live:", s, b)
    g = ok(call("GET", "/df/flows/" + fl["id"]), "get")
    print(f"{g['id']:<34} {g['status']:<6} v{g['version']}  {g['name']}  rules={len(g['rules'])} deliveries={len(g['deliveries'])}")
