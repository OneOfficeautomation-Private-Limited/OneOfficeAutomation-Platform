"""Where each unit-test agent lives, in the repository (../agents), a Studio workspace and One CommandCenter alike:

    Product tests/<section>/<family>/<toolkit>/UT <toolkit>.flow.json

One folder per toolkit, so its unit test, its wrong-input test and its use cases stand together.
"""
FOLDER = "Product tests"
NO, SIGN, QUEUES, ITEMS, CASES = "1 No sign-in", "2 With sign-in", "3 Work queues", "4 Item types", "5 Use cases"

# section/family: {group id: toolkit folder (empty: the agent's name without "UT ")}
_MAP = {
    NO + "/Data": "string number boolean list dictionary datatable datetime json xml convert currency fuzzy",
    NO + "/Files and folders": "file folder csv log office_attach",
    NO + "/Office": "excel_book excel_cells excel_desktop word powerpoint powerpoint_desktop pdf image ocr idp outlook_desktop",
    NO + "/Flow": "core triggerloop triggerloop_screen interrupts rules run_context longrunning jobs locks insights data global_values forms coded comms mining",
    NO + "/Windows and web": "application application_windows browser browser_capture ai_screen desktop desktop_ui window java_apps terminal terminal_viewer",
    NO + "/System": "system services network script dotnet dll printer sound crypto pgp",
    SIGN + "/Mail and calendar": "email exchange google_gmail google_calendar_docs m365_mail",
    SIGN + "/Cloud files": "google_connect google_drive google_sheets m365_files m365_excel box file_transfer",
    SIGN + "/Business systems": "salesforce servicenow jira workday okta asana docusign zendesk slack github azure_devops sap sap_bapi m365_teams m365_entra active_directory connector rest soap",
    SIGN + "/Cloud and databases": "aws_ec2 azure_vm databricks snowflake kafka database",
    SIGN + "/AI": "genai ai_skills ai_agent knowledge mcp a2a web_agent aws_ai azure_ai google_ai",
    SIGN + "/Vaults": "vault credential_manager",
    SIGN + "/Document Automation": "documents",
    QUEUES: "workload",
    ITEMS: "item_ai_agent item_workflow item_form item_document_type item_object_repository item_prompt_skill item_api_agent item_python item_powershell",
}
# agents that share one toolkit folder
_TOGETHER = {"application_windows": "Application", "browser_capture": "Browser", "triggerloop_screen": "Trigger Loop",
             "terminal_viewer": "Terminal emulator",
             "item_ai_agent": "ai-agent", "item_workflow": "workflow", "item_form": "form", "item_document_type": "document-type",
             "item_object_repository": "object-repository", "item_prompt_skill": "prompt-skill", "item_api_agent": "api-agent",
             "item_python": "python-script", "item_powershell": "powershell-script"}
_PLACE = {gid: place for place, ids in _MAP.items() for gid in ids.split()}


def place(gid: str, name: str) -> str:
    """The agent's folder below Product tests, e.g. "1 No sign-in/Office/Excel Cells"."""
    toolkit = _TOGETHER.get(gid) or name.removeprefix("UT ")
    return _PLACE[gid] + ("" if _PLACE[gid] == QUEUES else "/" + toolkit)


def check(groups: dict):
    """Every group has one place, and no place names a group that is gone."""
    lost = set(groups) - set(_PLACE)
    gone = set(_PLACE) - set(groups)
    if lost or gone:
        raise ValueError(f"tools/folders.py: without a place {sorted(lost)}, unknown {sorted(gone)}")
