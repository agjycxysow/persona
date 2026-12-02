-- Membership granted when a to-do is captured in the personal checklist. Its content, dates and completion
-- stay in the authoritative to-do row. The membership goes away with that row.
CREATE TABLE pt_items (
    todo_id text PRIMARY KEY REFERENCES todos (id) ON DELETE CASCADE
);
