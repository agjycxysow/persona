//! The Agents list's five-phase mode (`settings.agent_view`, #15397 P5d): By Status groups by `Session.view.phase`,
//! orders by `rank` and counts Needs you from `counted`; a manager that sends no view reads the same through the
//! core's fallback. Inputs come from `spec/fixtures/agent-view`.

use persona_core::sort::{Input, project};
use serde_json::{Value, json};

fn cases() -> Vec<Value> {
    let path = concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../../../spec/fixtures/agent-view/cases.json"
    );
    let document: Value = serde_json::from_str(&std::fs::read_to_string(path).expect("fixture")).expect("json");
    document["cases"].as_array().expect("cases").clone()
}

fn sort(sessions: Vec<Value>, interactions: &Value, mutes: &Value, agent_view: bool) -> Value {
    let input: Input = serde_json::from_value(json!({
        "sessions": sessions,
        "interactions": interactions,
        "machines": [],
        "pins": {},
        "mutes": mutes,
        "settings": {"grouping": "state", "quick": "all", "agent_view": agent_view, "include_filter_counts": true}
    }))
    .expect("input");
    serde_json::to_value(project(&input)).expect("projection")
}

fn fixture_sessions(case: &Value, with_views: bool) -> Vec<Value> {
    let quiet: Vec<&str> = case["input"]["quiet"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(Value::as_str)
        .collect();
    let views = case["expected"]["views"].as_array().unwrap();
    case["input"]["sessions"]
        .as_array()
        .unwrap()
        .iter()
        .map(|session| {
            let mut session = session.clone();
            let id = format!(
                "{}/{}",
                session["machine_id"].as_str().unwrap(),
                session["session_id"].as_str().unwrap()
            );
            session["quiet"] = json!(quiet.contains(&id.as_str()));
            if with_views {
                let view = views
                    .iter()
                    .find(|keyed| keyed["id"] == id.as_str())
                    .expect("a view per session");
                session["view"] = view["view"].clone();
            }
            session
        })
        .collect()
}

#[test]
fn an_older_manager_reads_as_one_that_sends_the_view() {
    for case in cases() {
        let name = case["name"].as_str().unwrap();
        let interactions = &case["input"]["interactions"];
        let mutes = &case["input"]["mutes"];
        let sent = sort(fixture_sessions(&case, true), interactions, mutes, true);
        let fallback = sort(fixture_sessions(&case, false), interactions, mutes, true);
        assert_eq!(sent, fallback, "{name}");
    }
}

#[test]
fn by_status_groups_by_phase_orders_by_rank_and_counts_counted() {
    let order = [
        "state/needs",
        "state/error",
        "state/working",
        "state/done",
        "state/idle",
    ];
    for case in cases() {
        let name = case["name"].as_str().unwrap();
        let sessions = fixture_sessions(&case, true);
        let projection = sort(
            sessions.clone(),
            &case["input"]["interactions"],
            &case["input"]["mutes"],
            true,
        );
        let rank_of = |id: &str| -> i64 {
            sessions
                .iter()
                .find(|s| {
                    format!(
                        "{}/{}",
                        s["machine_id"].as_str().unwrap(),
                        s["session_id"].as_str().unwrap()
                    ) == id
                })
                .map(|s| s["view"]["rank"].as_i64().unwrap())
                .unwrap()
        };
        let mut last_section = 0;
        for group in projection["groups"].as_array().unwrap() {
            let id = group["id"].as_str().unwrap();
            let section = order
                .iter()
                .position(|known| *known == id)
                .unwrap_or_else(|| panic!("{name}: {id}"));
            assert!(section >= last_section, "{name}: {id} out of phase order");
            last_section = section;
            let ranks: Vec<i64> = group["rows"]
                .as_array()
                .unwrap()
                .iter()
                .map(|row| rank_of(row.as_str().unwrap()))
                .collect();
            assert!(
                ranks.windows(2).all(|pair| pair[0] <= pair[1]),
                "{name}: {id} not in rank order: {ranks:?}"
            );
            for row in group["rows"].as_array().unwrap() {
                let phase = sessions
                    .iter()
                    .find(|s| {
                        format!(
                            "{}/{}",
                            s["machine_id"].as_str().unwrap(),
                            s["session_id"].as_str().unwrap()
                        ) == row.as_str().unwrap()
                    })
                    .map(|s| s["view"]["phase"].as_str().unwrap().to_owned())
                    .unwrap();
                let expected = if phase == "needs_you" {
                    "state/needs".to_owned()
                } else {
                    format!("state/{phase}")
                };
                assert_eq!(id, expected, "{name}: {row} is in its phase's section");
            }
        }
        let counted = sessions.iter().filter(|s| s["view"]["counted"] == true).count();
        assert_eq!(
            projection["counts"]["needsYou"], counted,
            "{name}: Needs you counts counted rows"
        );
        // The Needs you filter lists every needs_you row, counted or not, and nothing else.
        let waiting = sessions
            .iter()
            .filter(|s| s["assistant"] != true && s["view"]["phase"] == "needs_you")
            .count();
        assert_eq!(
            projection["filter_counts"]["needsYou"], waiting,
            "{name}: the Needs you filter"
        );
    }
}

fn session(id: &str, state: &str, view: Value) -> Value {
    json!({"machine_id": "work", "session_id": id, "state": state, "status": state, "updated_at": "2026-11-29T08:00:00Z", "view": view})
}

#[test]
fn errors_get_their_own_section_and_frozen_fields_do_not_matter() {
    let sessions = vec![
        session(
            "asks",
            "idle",
            json!({"phase": "done", "reason": {"kind": "asks", "question": "Tuesday?"}, "rank": 31}),
        ),
        session(
            "failed",
            "unread",
            json!({"phase": "error", "reason": {"kind": "restart_interrupted", "resumable": true}, "rank": 10}),
        ),
        session(
            "held",
            "needs_you",
            json!({"phase": "needs_you", "reason": {"kind": "cards", "n": 2, "held": true}, "rank": 1}),
        ),
        session(
            "dialog",
            "working",
            json!({"phase": "needs_you", "reason": {"kind": "terminal_dialog"}, "counted": true, "rank": 0}),
        ),
        session(
            "sync",
            "idle",
            json!({"phase": "working", "reason": {"kind": "background", "waiting": true}, "rank": 22}),
        ),
    ];
    let projection = sort(sessions, &json!([]), &json!({}), true);
    let groups: Vec<(String, Vec<String>)> = projection["groups"]
        .as_array()
        .unwrap()
        .iter()
        .map(|g| {
            (
                g["id"].as_str().unwrap().to_owned(),
                g["rows"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .map(|r| r.as_str().unwrap().to_owned())
                    .collect(),
            )
        })
        .collect();
    assert_eq!(
        groups,
        vec![
            (
                "state/needs".to_owned(),
                vec!["work/dialog".to_owned(), "work/held".to_owned()]
            ),
            ("state/error".to_owned(), vec!["work/failed".to_owned()]),
            ("state/working".to_owned(), vec!["work/sync".to_owned()]),
            ("state/done".to_owned(), vec!["work/asks".to_owned()]),
        ]
    );
    assert_eq!(
        projection["counts"],
        json!({"needsYou": 1, "unread": 1, "working": 0, "backgroundWaiting": 1})
    );
    // Only an unseen reply is noted as Unread for this visit.
    assert_eq!(projection["unread_shown"], json!([]));
}

#[test]
fn without_the_setting_the_legacy_sections_ignore_the_view() {
    let sessions = vec![session(
        "failed",
        "unread",
        json!({"phase": "error", "reason": {"kind": "model"}, "rank": 10}),
    )];
    let projection = sort(sessions, &json!([]), &json!({}), false);
    assert_eq!(projection["groups"][0]["id"], "state/unread");
    assert_eq!(projection["counts"]["unread"], 1);
}

#[test]
fn an_open_agent_held_in_the_list_keeps_its_done_place() {
    let sessions = vec![session(
        "open",
        "idle",
        json!({"phase": "idle", "reason": {"kind": "seen"}, "rank": 40}),
    )];
    let input: Input = serde_json::from_value(json!({
        "sessions": sessions, "machines": [], "pins": {}, "mutes": {},
        "settings": {"grouping": "state", "quick": "all", "agent_view": true, "held": "work/open"}
    }))
    .unwrap();
    let projection = serde_json::to_value(project(&input)).unwrap();
    assert_eq!(projection["groups"][0]["id"], "state/done");
}

#[test]
fn space_groups_count_errors_apart() {
    let sessions = vec![
        session(
            "failed",
            "idle",
            json!({"phase": "error", "reason": {"kind": "model"}, "rank": 10}),
        ),
        session(
            "busy",
            "working",
            json!({"phase": "working", "reason": {"kind": "turn"}, "rank": 20}),
        ),
    ];
    let input: Input = serde_json::from_value(json!({
        "sessions": sessions, "machines": [{"id": "work", "name": "Work"}], "pins": {}, "mutes": {},
        "settings": {"grouping": "space", "quick": "all", "agent_view": true}
    }))
    .unwrap();
    let projection = serde_json::to_value(project(&input)).unwrap();
    let group = &projection["groups"][0];
    assert_eq!(
        group["state_counts"],
        json!({"needs_you": 0, "working": 1, "unread": 0, "idle": 0, "unknown": 0, "error": 1})
    );
    assert_eq!(group["rows"], json!(["work/failed", "work/busy"]));
}
