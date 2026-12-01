# To-do v2 read fixtures

Go and Web read the same `cases.json` (#18465). Each case captures the parts of the HTTP response the v2 consumers need.
Timestamps, identifiers and repository names are synthetic and fixed.

- `folded_goal` includes a goal, two direct children and one nested child. The manager supplies the display order and
  the goal's direct-child progress. Go builds the board from the projected rows and Web renders the same membership.
- `closed_history` contains the bounded list, a continuation page and the final eligible row. The complete board
  counts all three closed rows while the client walks the per-manager cursor.
- `merged_managers` supplies each manager's reply and the expected combined response. Each input board is also the
  expected value under `boards_by_manager`. Two repositories have pull request 123. The case also pins a decision
  group response and a signed count delta with its base revision.
- `future_enums` feeds a newer manager's enum values to both clients. Go preserves their strings and Web uses its
  existing fallback presentation. The schema checker validates current producer samples.

The wire definitions are in [todo-board.schema.json](../../../schema/wire/todo-board.schema.json) and
[todo-wait.schema.json](../../../schema/wire/todo-wait.schema.json).
