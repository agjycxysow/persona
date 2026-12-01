# Weekly review

Persona looks back over the owner's last seven days without being asked: what got done, what has not moved, where the
work went and when the owner was active. Who it serves: someone running several things at once, with Agents doing much
of the work. It lives in Assistant and speaks plainly; directories and tokens never lead a page.

It is the `weekly-review` feature module (`server/internal/modules/weekly-review`, flag `module.weekly-review`), built in
three steps: the review and its presenter (#19125), booking the review meeting as a timed to-do on Persona's own
calendar (#19126), and Persona calling at that time to walk through it (#19127). This page describes what is built.

## What a review is

A review covers seven whole calendar days in the owner's time zone: from midnight six days before its last day to the
moment it is prepared (to the minute), so one prepared on Friday afternoon covers Saturday to Friday, that day's work
included. Its last day is the day of its last instant (prepared exactly at midnight, the day before). Clients show the
window as those seven dates, the last one inclusive. Its id is the ISO week of the last day (`2026-W49`): one review per
week, and preparing it again makes a new version of the same review rather than a second one. The index keeps the newest
26.

Its pages, in order (`WeeklyReviewPageKind`):

| Page | What the server works out |
| --- | --- |
| `summary` | To-dos done and to-dos created in the window, and the owner's messages to Persona |
| `done` | The to-dos done in the window, newest first, ten listed and the rest counted (`more`); a cancelled one is not done |
| `stuck` | Open to-dos unchanged for three days or more at the window's end, the longest-unchanged first |
| `effort` | The to-dos worked on (created, closed, or open and changed in the window) by knowledge-base project, largest first; past six bars the rest are one "Other projects" bar |
| `rhythm` | The owner's messages to Persona by local day and hour, every day the window touches, and the busiest three hours of the day |
| `sources` | The window and, for each source, whether it was read and how much it gave, or why not |

Every title, lead and number is the server's, written once in the owner's language when the review is prepared;
clients draw the pages as they are and word only the units (`WeeklyReviewUnit`) themselves. A source that is switched
off leaves its pages out and says so on the last page; a source that fails does the same, and a review whose every
enabled source failed is `failed`, with `problem` saying why in the owner's language. Nothing is ever guessed.

## Sources

Each source has its own switch in the settings, all on by default:

- `todos`: the owner's to-dos and concerns as the manager keeps them (titles, projects, when each was created, changed
  and closed).
- `assistant`: when the owner wrote to one of Persona's conversations, from the reply-wait events
  ([availability](north-star.md)); times only, never the conversation or the text. Those events are kept 30 days.

The module reads them through the core's port (`modapi.WeeklyReviewPort`, `server/internal/modapi/weekly_review.go`),
implemented in `server/internal/assistant/modules_weekly_review.go`; it reaches the core no other way.

## Preparing

- **On request.** `POST /api/v1/weekly-reviews` answers 202 at once with the review as `preparing` (the same one when
  this week's is already being prepared); the pages follow in the background. A client shows "Preparing" from that
  answer and reads the review again until it is `ready` or `failed`.
- **On schedule.** With `enabled` on, the module's loop (`weekly-review`, every 30 seconds) prepares the review once a
  week at the set weekday and local time, its window ending at that moment. If the manager was down then, it still
  starts within 12 hours; later, that week has no scheduled review. A review the owner prepared by hand after that
  moment stands as the week's.
- One review is prepared at a time. A review left `preparing` when the manager stopped is prepared when it starts again.
  When the owner asks again while a version is being put together, that version is dropped and the newer one prepared.

## Settings

`assistant.weekly_review` (persona_settings, through the owner's approval card), or `GET` / `PUT
/api/v1/weekly-review/settings` from a client (the owner's own change, a full-role device only): the whole object
`{enabled, weekday, time, sources: {todos, assistant}}`, `weekday` 1 (Monday) to 7 (Sunday), `time` `"HH:MM"`. Off by
default, Friday 17:00, every source. The value is stored with the assistant's settings, so it stays while the module is
off; a stored value this module cannot read counts as the defaults.

## API

| Route | Body |
| --- | --- |
| `GET /api/v1/weekly-reviews` | `WeeklyReviewList`: the kept reviews, newest first, without their pages |
| `GET /api/v1/weekly-reviews/{id}` | `WeeklyReview`; 404 for an id that is none |
| `POST /api/v1/weekly-reviews` | 202 with the `WeeklyReview` being prepared; 403 for a read-only device |
| `GET /api/v1/weekly-review/settings` | `WeeklyReviewSettings` in force |
| `PUT /api/v1/weekly-review/settings` | the whole `WeeklyReviewSettings`; 400 for anything else, 403 for a read-only device |

The types come from `schema/wire/weekly-review.schema.json` (Go, TypeScript and Swift; samples in
`spec/fixtures/weekly-review`). The routes are relayed for full credentials only; extension tokens never reach them.
Without the module the manager answers 404 and the hello has no `module.weekly-review`.

## Clients

- **Web** (`web/src/modules/weekly-review`, gated on `module.weekly-review`): Settings › Weekly review holds the switch,
  the day and time, the source switches, Review my week and the kept reviews; `/reviews/<id>` presents one review a page
  at a time ("Presenting a weekly review" in `docs/design/DESIGN_SYSTEM.md`), and `/reviews` opens the Settings category.
  It has no sidebar entry.
- **iPhone and iPad**: the presenter and the same Settings page follow (#19125).
- **Android**: #19128.

## Storage

The module's records are settings rows in the manager's database under `weekly_review.` (the index, each review whole,
and the week the schedule last prepared one for), written and read only through the port. A review that leaves the
index has its row cleared. Switching the module off keeps them; switching it back on finds them again.
