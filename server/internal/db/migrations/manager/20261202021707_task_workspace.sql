-- Each manager can save one workspace attention preference row. Absence means no workspace preference has been saved.
CREATE TABLE tw_attention_prefs (
    singleton boolean PRIMARY KEY CHECK (singleton),
    digest_window_minutes smallint NOT NULL CHECK (digest_window_minutes IN (0, 30, 60, 120))
);
