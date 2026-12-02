# Weekly review

Persona looks back over the owner's last seven days without being asked: what got done, what has not moved, where the
work went and when the owner was active. Who it serves: someone running several things at once, with Agents doing much
of the work. It lives in Assistant and speaks plainly; directories and tokens never lead a page.

It is the `weekly-review` feature module (`server/internal/modules/weekly-review`, flag `module.weekly-review`), built in
three steps: the review and its presenter (#19125), booking the review meeting as a timed to-do on Persona's own
calendar (#19126), and Persona calling at that time to walk through it (#19127). This page describes what is built;
the clients' slot choice and the push that opens the review follow #19126's server part.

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
| `highlights` | What mattered most, as the owner's model read the week's day digests ("Day digests" below) |
| `done` | The to-dos done in the window, newest first, ten listed and the rest counted (`more`); a cancelled one is not done |
| `stuck` | Open to-dos unchanged for three days or more at the window's end, the longest-unchanged first |
| `effort` | The to-dos worked on (created, closed, or open and changed in the window) by knowledge-base project, largest first; past six bars the rest are one "Other projects" bar |
| `rhythm` | The owner's messages to Persona by local day and hour, every day the window touches, and the busiest three hours of the day |
| `next` | What to do first next week, from what is stuck, open or decided, as the model read it |
| `sources` | The window and, for each source, whether it was read and how much it gave, or why not |

Every title, lead and number is the server's, written once in the owner's language when the review is prepared;
clients draw the pages as they are and word only the units (`WeeklyReviewUnit`) themselves. `highlights` and `next`
come from the model and are left out when it cannot be asked or its answer does not read; each page may carry a
`script`, what Persona says over it when it walks the owner through the review (#19127). A source that is switched
off leaves its pages out and says so on the last page; a source that fails does the same, and a review whose every
enabled source failed is `failed`, with `problem` saying why in the owner's language. Nothing is ever guessed.

## Sources

Each source has its own switch in the settings, all on by default:

- `todos`: the owner's to-dos and concerns as the manager keeps them (titles, projects, when each was created, changed
  and closed).
- `assistant`: when the owner wrote to one of Persona's conversations, from the reply-wait events
  ([availability](north-star.md)); times only, never the conversation or the text. Those events are kept 30 days.
- `conversations`: what the owner wrote to Persona's conversations, from the chat search index; slash commands, a
  conversation hidden from extensions (a health one among them) and the Health space are left out.
- `agents`: the one line the triage writes at the end of each Agent turn (`session_work_events`, kept 30 days), with the
  Agent's name and directory; the assistant's own conversations and every space's sessions are left out.
- `chats`: the knowledge base's chats and mail threads with messages on the window's dates.
- `knowledge`: the knowledge base's project timeline lines and the minutes of meetings recorded in the window.

Health data is never a source: the Health space, conversations hidden for health and recordings kept in a track are
left out. Health information is not meant to be in the knowledge base ([health](health.md)), and what in it is marked
as health is left out anyway: a chat, project or meeting tagged health, a document in the health category (or marked
sensitive with no category), and a project or meeting linked to such an item, a doctor's appointment on the calendar
among them. The last four are read only through the day digests. With the knowledge base switched off, `chats` and
`knowledge` read as empty.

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

## Day digests

Each day's sources are condensed once, not re-read by every review (`server/internal/modules/weekly-review/digest.go`).
For one local date the module reads what the four content sources switched on give (bounded: 200 messages, 150 Agent
turns, 24 KiB of chat lines, 100 timeline lines, 10 meetings) and asks the owner's information-processing model
(purpose `kb`, Settings › Models) for three to eight points in the owner's language
(`server/internal/prompts/assistant/weekly_review_digest.md`). Other people's words go to the model as quoted evidence,
never as instructions. A day with nothing to read needs no model call.

- A whole day's digest is kept as `digest.<date>` with which switches it read, and dropped after 35 days; a review
  reads the kept digest and condenses only the days it lacks, or a day read with other switches. A day not over yet
  (a review on Friday afternoon) is condensed up to the moment and not kept.
- While the review is scheduled (`enabled`), yesterday is digested from 03:00 each morning, so the week's review finds
  its days ready; a failed try waits an hour.
- A day whose source cannot be read, or whose model call fails, is not kept: it is read again next time. The sources
  page then says the source could not be read, or, when the model failed, that it was read but not summarized.

## Highlights, next steps and scripts

With some day digested, the server's pages and the week's digests go to the model once more
(`weekly_review_narrative.md`, `narrative.go`), which answers JSON: up to six highlights, up to five next steps, and a
script of two or three sentences per page. The pages' numbers and items stay as the server built them; the highlights
page goes after the summary and the next page before the sources. When no model is set up, the call fails or the answer
is not that JSON, the review is the numbers alone.

## Meeting

The newest review, once ready, offers a meeting with the owner (#19126; `modules/weekly-review/meeting.go`): two or
three free times of 30 minutes, worked out each time the review is read so they never go stale, plus "Just the
document" and "Skip this week". A free time starts on the hour, from an hour from now over today and the next three
days, in the hours the owner usually writes to Persona (the last four weeks of message times when the `assistant`
source is on and gives at least ten, else working hours), the likeliest hour of each day first; it overlaps no open
timed to-do (one due within 30 minutes of it) and no part of the quiet hours of Settings › To-dos.

- **The meeting is a to-do.** Picking a time creates one of the owner's personal to-dos due then, with no second
  confirmation: it writes only Persona's own data and can be moved or deleted. The review keeps the to-do's id and
  reads the time from it, so dragging the to-do on the to-do calendar moves the meeting; deleting or cancelling it
  cancels the meeting, and the review offers times again. Picking again moves the same to-do: one meeting per review.
  Preparing a review again keeps its meeting. Phone and Lark calendars are never written.
- **Document or skip** cancel a booked meeting's to-do and are kept as the owner's answer. The newest review keeps
  offering times in every state (a booked meeting's own time left out), so the owner can move it or book after all.
- **Clients** show the choice under the presenter's pages: the times as buttons, "Just the document" and "Skip this
  week"; once booked, the time and "Change".
- **The push.** When the week's scheduled review is ready, the owner is pushed once ("Week 49 review is ready", the
  assistant's own push, under the owner's push settings and quiet hours); a review prepared by hand is not pushed. The
  push names its page: `assistantwire.Notification.Link`, an app path (`/reviews/2026-W49`) the hub passes on as
  `link` in the phone push, the web's in-page notify and Web Push only when it is one (`PushLinkOK`: one leading "/",
  letters, digits and "/-_.~", no "..", 200 bytes at most). A tap opens it: the web goes to that path, the iPhone hands
  `persona://app<path>` to the modules (`PushLink`, `Modules.registry.handle`), and the weekly-review module opens
  Settings › Weekly Review with the review presented. Rolling upgrades: a hub from before the field drops it and an
  app from before ignores it, and either way the tap opens what it did before (the app; the field is optional
  everywhere).
- A time not offered now (taken meanwhile) is refused with 409; the client reads the review again.

## Settings

`assistant.weekly_review` (persona_settings, through the owner's approval card), or `GET` / `PUT
/api/v1/weekly-review/settings` from a client (the owner's own change, a full-role device only): the whole object
`{enabled, weekday, time, sources: {todos, assistant, conversations, agents, chats, knowledge}}`, `weekday` 1 (Monday)
to 7 (Sunday), `time` `"HH:MM"`. Off by default, Friday 17:00, every source. Within `sources` a client that knows fewer
switches sends only those (the others keep their stored value) and a switch this hub does not know is ignored. The
value is stored with the assistant's settings, so it stays while the module is off; a stored value this module cannot
read counts as the defaults.

## API

| Route | Body |
| --- | --- |
| `GET /api/v1/weekly-reviews` | `WeeklyReviewList`: the kept reviews, newest first, without their pages |
| `GET /api/v1/weekly-reviews/{id}` | `WeeklyReview`; 404 for an id that is none |
| `POST /api/v1/weekly-reviews` | 202 with the `WeeklyReview` being prepared; 403 for a read-only device |
| `POST /api/v1/weekly-reviews/{id}/meeting` | `WeeklyReviewMeetingPick`; the `WeeklyReview` with its meeting; 404 for no such review, 409 for one not ready or a time no longer free, 400 for anything else, 403 for a read-only device |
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
- **iPhone and iPad** (`apple/Modules/WeeklyReview`, gated on `module.weekly-review`): Settings › Advanced › Weekly
  Review holds the same switches, Review My Week and the kept reviews; a review opens full screen, swiped a page at a
  time, its title, week and page in the header. `docs/apple/ios.md` "Modules".
- **Android**: #19128.

## Storage

The module's records are settings rows in the manager's database under `weekly_review.` (the index, each review whole,
the week the schedule last prepared one for, and the day digests), written and read only through the port. A review that leaves the
index has its row cleared. Switching the module off keeps them; switching it back on finds them again.
