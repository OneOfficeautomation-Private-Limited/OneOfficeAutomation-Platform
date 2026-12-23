# Work queue tests on several runners

Scripts of Part D of the full product test (`docs/backlog/full-test-plan-2026-12-23.md`). Use them on a test server only:
they add and delete queues, kill runners and cut lines.

- `QUEUE_TEST_HOME`: a work folder with a built copy of the product in `ut-app`. `UT_TOOLS`: the tools folder of the command unit tests.
- `proxy.py` gives each runner its own line (ports 9001 to 9004) that can be cut; `setup.py` registers the four runners;
  `run.py start|kill N` starts one or ends it without warning; `agents.py` makes the two agents; `rec.py` notes when items begin and end.
- `q1` sharing, `q3`/`q3b` machine killed, `q4` line cut, `q5` server restart, `q6` order, retries and limits, `q10` agents
  that take items, `q11` maintenance, pool, export, `q13` members, `q14` overdue alert, `api` and `xl` adding items.
