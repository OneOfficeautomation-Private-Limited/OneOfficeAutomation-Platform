"""Hand-written cases for the agent-to-agent (A2A) commands: two made-up outside agents on the stand-in."""
from helpers_cloud import value, cred

T = "ooa.a2a/"
NEW = "$standin_url$/a2a/quotes"        # speaks version 1.0, wants a token
OLD = "$standin_url$/a2a-earlier/quotes"  # speaks the earlier 0.3 form, no token


def add(ua):
    for n, t in (("a_name", "String"), ("a_about", "String"), ("a_skills", "List"), ("a_status", "String"), ("a_text", "String"),
                 ("a_task", "String"), ("a_context", "String"), ("a_data", "List"), ("a_card", "Dictionary")):
        ua.var(n, t)
    tok = cred("a2a/token")

    with ua.case(T + "get_agent_card", "name and skills",
                 "Get agent card reads what an outside agent says about itself. Checked: its name and its one skill.") as f:
        f.act(T + "get_agent_card", desc="Read the card", agent_url=NEW, token=tok,
              out={"name": "a_name", "description": "a_about", "skills": "a_skills", "card": "a_card"})
        ua.check_eq("a_name", "UT quotes agent")
        value(ua, "$a_skills[0].id", "eq", "quote", "the skill's id")
        value(ua, "$a_card.version", "eq", "2.1", "the card's version")
    with ua.case(T + "get_agent_card", "a wrong address", "An address without an agent must fail clearly.") as f:
        ua.expect_error("A2A.UNREACHABLE", lambda ff: ff.act(T + "get_agent_card", desc="Read a card that is not there", agent_url="http://127.0.0.1:1/none"))
    with ua.case(T + "get_agent_card", "neither a name nor an address", "Without an agent the step says what to give.") as f:
        ua.expect_error("A2A.NO_AGENT", lambda ff: ff.act(T + "get_agent_card", desc="Give nothing"))

    with ua.case(T + "send_message", "answer after a wait",
                 "Send message to agent sends a request and waits for the task to end. Checked: completed, the text, the price as data.") as f:
        f.act(T + "send_message", desc="Ask for a quote", agent_url=NEW, token=tok, text="Quote 20 chairs", wait_seconds=20,
              out={"status": "a_status", "text": "a_text", "task_id": "a_task", "context_id": "a_context", "data": "a_data"})
        ua.check_eq("a_status", "completed")
        ua.check("contains", "$a_text$", "20 chairs", what="the answer")
        value(ua, "$a_data[0].total", "eq", 1500, "the total in the data")
        ua.check("notEmpty", "$a_context$", what="the conversation's id")
    with ua.case(T + "send_message", "go on in the same conversation",
                 "The conversation's id from the first answer keeps the second message in the same conversation.") as f:
        f.act(T + "send_message", desc="First message", agent_url=NEW, token=tok, text="Quote 2 desks", wait_seconds=20, out={"context_id": "a_context"})
        f.act(T + "send_message", desc="Second message, same conversation", agent_url=NEW, token=tok, text="Same again", context_id="$a_context$",
              wait_seconds=20, out={"text": "a_text"})
        ua.check("contains", "$a_text$", "message 2", what="the answer")
    with ua.case(T + "send_message", "an agent that asks back",
                 "When the agent needs more, the status is input_required; the task's id answers it. Checked: both steps.") as f:
        f.act(T + "send_message", desc="Ask without a number", agent_url=NEW, token=tok, text="Quote chairs", wait_seconds=20,
              out={"status": "a_status", "text": "a_text", "task_id": "a_task", "context_id": "a_context"})
        ua.check_eq("a_status", "input_required")
        f.act(T + "send_message", desc="Give the number", agent_url=NEW, token=tok, text="Make it 5 chairs", task_id="$a_task$", context_id="$a_context$",
              wait_seconds=20, out={"status": "a_status"})
        ua.check_eq("a_status", "completed")
    with ua.case(T + "send_message", "a task that fails", "A failed task fails the step, or gives its status when Fail on failed is off.") as f:
        ua.expect_error("A2A.TASK_FAILED", lambda ff: ff.act(T + "send_message", desc="A request the agent cannot do", agent_url=NEW, token=tok, text="Please fail", wait_seconds=20))
        f.act(T + "send_message", desc="The same, handled in the agent", agent_url=NEW, token=tok, text="Please fail", wait_seconds=20,
              fail_on_failed=False, out={"status": "a_status"})
        ua.check_eq("a_status", "failed")
    with ua.case(T + "send_message", "without the token", "The agent refuses a caller without a token; the step fails.") as f:
        ua.expect_error("A2A.DENIED", lambda ff: ff.act(T + "send_message", desc="No token", agent_url=NEW, text="Quote 1 chair"))
    with ua.case(T + "send_message", "an empty message", "An empty message is refused before anything is sent.") as f:
        ua.expect_error("A2A.NO_TEXT", lambda ff: ff.act(T + "send_message", desc="No text", agent_url=NEW, token=tok, text=" "))
    with ua.case(T + "send_message", "an agent of the earlier form", "Agents that speak the earlier 0.3 form answer too.") as f:
        f.act(T + "send_message", desc="Ask the older agent", agent_url=OLD, text="Quote 3 lamps", wait_seconds=20, out={"status": "a_status", "text": "a_text"})
        ua.check_eq("a_status", "completed")
        ua.check("contains", "$a_text$", "3 lamps", what="the answer")

    with ua.case(T + "get_task", "read it later",
                 "With no wait the message returns at once; Get agent task reads the answer later. Checked: not finished first, completed after.") as f:
        f.act(T + "send_message", desc="Send without waiting", agent_url=NEW, token=tok, text="Quote 7 shelves", wait_seconds=0,
              out={"status": "a_status", "task_id": "a_task"})
        ua.check_eq("a_status", "working")
        f.act("core/delay", desc="Give the agent time", seconds=2)
        f.act(T + "get_task", desc="Read the answer", agent_url=NEW, token=tok, task_id="$a_task$", out={"status": "a_status", "text": "a_text"})
        ua.check_eq("a_status", "completed")
        ua.check("contains", "$a_text$", "7 shelves", what="the answer")
    with ua.case(T + "get_task", "a task that does not exist", "An unknown id fails with the agent's own message.") as f:
        ua.expect_error("A2A.ERROR", lambda ff: ff.act(T + "get_task", desc="Read a made-up id", agent_url=NEW, token=tok, task_id="ut-none"))
