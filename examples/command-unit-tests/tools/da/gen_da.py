import os, sys
T = r"C:\OOA\unit-tests\examples\command-unit-tests\tools"
sys.path.insert(0, T)
os.chdir(T)
import importlib.util
spec = importlib.util.spec_from_file_location("docs_cases", os.path.join(T, "cases", "documents.py"))
m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)
WS = r"C:\Users\virup\OOA Workspace\Document Automation tests"
os.makedirs(WS, exist_ok=True)
for fid, name, about, log, by in (
    ("da_invoice_delivered", "DA Invoice delivered",
     "Started by the 'Start an agent' delivery of AP - Supplier invoices for each invoice read or approved: reads the result by its id, checks the invoice number it was given and logs a line.",
     "delivered-agent.csv", "delivery"),
    ("da_invoice_approved", "DA Invoice approved",
     "Started by the trigger 'On Document Automation: Review approved' for AP - Supplier invoices: reads the approved result, checks the invoice number and logs a line.",
     "approved-trigger.csv", "trigger")):
    f = m.consumer(fid, name, about, log, by)
    text = f.to_json()
    open(os.path.join(WS, name + ".flow.json"), "w", encoding="utf-8").write(text)
    open(os.path.join(T, "..", "agents", name + ".flow.json"), "w", encoding="utf-8").write(text)
    print("wrote", name)
