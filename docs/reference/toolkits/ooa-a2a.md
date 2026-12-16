# A2A agents

Toolkit `ooa.a2a`, version 1.0.0. Read the card of an outside agent and send it messages over the Agent2Agent (A2A) protocol, version 1.0.

[All toolkits](README.md)

## Contents

- **A2A**: Get agent card, Get agent task, Send message to agent

## A2A

### Get agent card

`ooa.a2a/get_agent_card` (action)

Read an outside agent's card: its name, what it does, its skills and how to reach it.

**Settings**

| Field | Name | Type | Required | Default | Where | Description |
| --- | --- | --- | --- | --- | --- | --- |
| Outside tool | `outside_tool` | Text | No |  | Main | An A2A agent's name in Manage > Outside tools (One CommandCenter keeps its address and token). Example: `quotes` |
| Agent address (URL) | `agent_url` | Text | No |  | Main | Or the agent's address (its JSON-RPC address or its agent card's address). Example: `https://agents.example.com/a2a` |
| Token | `token` | Credential (vault) | No |  | Main | A bearer token for the address, when the agent needs one. |
| Timeout (seconds) | `timeout_seconds` | Number | No | `60` | More options | How long to wait for the answer. Range: 1 to 600 |

**Results**

| Name | Type | Description |
| --- | --- | --- |
| `card` | Dictionary | The agent card as the agent publishes it. |
| `name` | Text | The agent's name. |
| `description` | Text | What the agent does. |
| `skills` | List | Each skill: id, name, description and tags. |

*Time limit 120 s; safe to repeat; needs: network.*

### Get agent task

`ooa.a2a/get_task` (action)

Read a task an outside agent is working on: its state and its answer so far.

**Settings**

| Field | Name | Type | Required | Default | Where | Description |
| --- | --- | --- | --- | --- | --- | --- |
| Outside tool | `outside_tool` | Text | No |  | Main | An A2A agent's name in Manage > Outside tools (One CommandCenter keeps its address and token). Example: `quotes` |
| Agent address (URL) | `agent_url` | Text | No |  | Main | Or the agent's address (its JSON-RPC address or its agent card's address). Example: `https://agents.example.com/a2a` |
| Token | `token` | Credential (vault) | No |  | Main | A bearer token for the address, when the agent needs one. |
| Task ID | `task_id` | Text | Yes |  | Main | The task's id (Send message to agent gives it). |
| Fail on failed | `fail_on_failed` | Yes/No | No | No | More options | Fail the step when the agent's task failed or was rejected. |
| Timeout (seconds) | `timeout_seconds` | Number | No | `60` | More options | How long to wait for the answer. Range: 1 to 600 |

**Results**

| Name | Type | Description |
| --- | --- | --- |
| `status` | Text | The task's state: completed, working, submitted, input_required, auth_required, failed, canceled or rejected. |
| `text` | Text | The agent's answer as text (its message, then its results). |
| `task_id` | Text | The task's id. |
| `context_id` | Text | The conversation's id. |
| `data` | List | Structured results the agent gave (data parts). |
| `result` | Dictionary | The task as the agent gave it. |

*Time limit 120 s; safe to repeat; needs: network.*

### Send message to agent

`ooa.a2a/send_message` (action)

Send a text message to an outside agent and wait for its answer, or for the task it starts to finish or to need more input.

**Settings**

| Field | Name | Type | Required | Default | Where | Description |
| --- | --- | --- | --- | --- | --- | --- |
| Outside tool | `outside_tool` | Text | No |  | Main | An A2A agent's name in Manage > Outside tools (One CommandCenter keeps its address and token). Example: `quotes` |
| Agent address (URL) | `agent_url` | Text | No |  | Main | Or the agent's address (its JSON-RPC address or its agent card's address). Example: `https://agents.example.com/a2a` |
| Token | `token` | Credential (vault) | No |  | Main | A bearer token for the address, when the agent needs one. |
| Text | `text` | Text | Yes |  | Main | The message. Example: `Quote 20 chairs, model C-200, delivered to the main office.` |
| Context ID | `context_id` | Text | No |  | More options | The conversation's id from an earlier message, to go on in the same conversation. |
| Task ID | `task_id` | Text | No |  | More options | A task's id, when the message answers a task that needs more input. |
| Wait (seconds) | `wait_seconds` | Number | No | `120` | More options | How long to wait for the task to finish (0: do not wait; read it later with Get agent task). Range: 0 to 3600 |
| Fail on failed | `fail_on_failed` | Yes/No | No | Yes | More options | Fail the step when the agent's task failed or was rejected. |
| Timeout (seconds) | `timeout_seconds` | Number | No | `60` | More options | How long to wait for each answer. Range: 1 to 600 |

**Results**

| Name | Type | Description |
| --- | --- | --- |
| `status` | Text | The task's state: completed, working, submitted, input_required, auth_required, failed, canceled or rejected; answered when the agent answered at once without a task. |
| `text` | Text | The agent's answer as text (its message, then its results). |
| `task_id` | Text | The task's id, to read it later with Get agent task or to answer it. |
| `context_id` | Text | The conversation's id, to send the next message in the same conversation. |
| `data` | List | Structured results the agent gave (data parts). |
| `result` | Dictionary | The task or message as the agent gave it. |

*Time limit 3600 s; needs: network.*
