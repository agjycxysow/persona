//! Replays every case of `spec/fixtures/agent-view` through the old-hub fallback (`state::legacy_views`): a manager
//! that sends no `Session.view` must read the same as one that does.

use persona_core::agent_view_wire::AgentView;
use persona_core::state::{FixtureInput, LegacyFleet, LegacySession, infer_view, legacy_views, project_fixture};
use serde_json::{Value, json};

fn cases() -> Vec<Value> {
    let path = concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../../../spec/fixtures/agent-view/cases.json"
    );
    let document: Value = serde_json::from_str(&std::fs::read_to_string(path).expect("fixture")).expect("json");
    assert_eq!(document["version"], 1);
    document["cases"].as_array().expect("cases").clone()
}

#[test]
fn every_fixture_case_reads_as_the_manager_decides() {
    let cases = cases();
    assert!(cases.len() >= 20, "the corpus shrank: {}", cases.len());
    for case in cases {
        let name = case["name"].as_str().expect("name");
        let fleet: LegacyFleet = serde_json::from_value(case["input"].clone()).expect(name);
        let actual = serde_json::to_value(legacy_views(&fleet)).expect(name);
        assert_eq!(actual, case["expected"]["views"], "{name}");
        // The JNI / ArkTS host fixture entry reads the same.
        let input = FixtureInput {
            kind: "agent_view".into(),
            input: case["input"].clone(),
        };
        assert_eq!(
            project_fixture(&input).expect(name)["views"],
            case["expected"]["views"],
            "{name}"
        );
    }
}

#[test]
fn a_view_from_the_manager_always_wins() {
    for case in cases() {
        let mut input = case["input"].clone();
        // A deliberately different view on every row: the fallback must not replace it.
        for session in input["sessions"].as_array_mut().unwrap() {
            session["view"] = json!({"phase": "idle", "reason": {"kind": "seen"}, "rank": 40});
            session["state"] = json!("needs_you");
        }
        let fleet: LegacyFleet = serde_json::from_value(input).unwrap();
        for keyed in legacy_views(&fleet) {
            assert_eq!(serde_json::to_value(&keyed.view).unwrap()["phase"], "idle");
        }
    }
}

fn session(fields: Value) -> LegacySession {
    let mut base = json!({"machine_id": "machine", "session_id": "parent", "status": "working"});
    base.as_object_mut()
        .unwrap()
        .extend(fields.as_object().unwrap().clone());
    serde_json::from_value(base).unwrap()
}

fn infer(fields: Value) -> Value {
    serde_json::to_value(infer_view(&session(fields))).unwrap()
}

#[test]
fn a_single_session_infers_waiting_and_honors_its_badge_exclusions() {
    let waiting = json!({"status": "blocked"});
    assert_eq!(
        infer(waiting.clone()),
        json!({"phase": "needs_you", "reason": {"kind": "terminal_dialog"}, "counted": true, "rank": 10})
    );
    assert_eq!(
        infer(json!({"status": "blocked", "pending_interactions": 2}))["reason"],
        json!({"kind": "cards", "n": 2})
    );
    for excluded in [
        json!({"quiet": true}),
        json!({"folded_under": "lead"}),
        json!({"hidden_by_directory": true}),
        json!({"assistant": true}),
    ] {
        let mut fields = waiting.clone();
        fields
            .as_object_mut()
            .unwrap()
            .extend(excluded.as_object().unwrap().clone());
        assert_eq!(
            infer(fields),
            json!({"phase": "needs_you", "reason": {"kind": "terminal_dialog"}, "rank": 11})
        );
    }
}

#[test]
fn the_hosts_known_state_comes_before_interrupted_and_start_errors_before_turn_errors() {
    let errors = json!({"status": "interrupted", "start_error_code": "launcher_missing", "turn_error": "Failed"});
    assert_eq!(
        infer(errors.clone())["reason"],
        json!({"kind": "restart_interrupted", "resumable": true})
    );
    let mut working = errors.clone();
    working["state"] = json!("working");
    assert_eq!(infer(working)["reason"], json!({"kind": "turn"}));
    let mut unread = errors;
    unread["state"] = json!("unread");
    assert_eq!(
        infer(unread)["reason"],
        json!({"kind": "start_refused", "code": "launcher_missing"})
    );
    assert_eq!(infer(json!({"status": "done"}))["reason"], json!({"kind": "unseen"}));
    assert_eq!(
        infer(json!({"status": "interrupted", "capabilities": {"send": false, "terminal": false}}))["reason"],
        json!({"kind": "restart_interrupted"})
    );
    // A stop the owner asked for is no error.
    assert_eq!(
        infer(json!({"state": "idle", "turn_error": "Stopped", "turn_error_kind": "stopped"}))["reason"],
        json!({"kind": "seen"})
    );
}

#[test]
fn cross_computer_folds_stay_on_each_computers_list() {
    let fleet: LegacyFleet = serde_json::from_value(json!({
        "sessions": [
            {"machine_id": "machine", "session_id": "parent", "status": "working"},
            {"machine_id": "other", "session_id": "child", "status": "working", "folded_under": "parent", "folded_under_machine_id": "machine"}
        ],
        "interactions": [{"machine_id": "other", "session_id": "child", "id": "question", "kind": "question"}]
    }))
    .unwrap();
    let views = legacy_views(&fleet);
    assert_eq!(serde_json::to_value(&views[0].view).unwrap()["phase"], "working");
    assert_eq!(
        serde_json::to_value(&views[1].view).unwrap(),
        json!({"phase": "needs_you", "reason": {"kind": "cards", "n": 1}, "counted": true, "rank": 10})
    );
}

#[test]
fn a_folded_dialog_counts_even_when_every_card_in_its_row_is_held() {
    let fleet: LegacyFleet = serde_json::from_value(json!({
        "sessions": [
            {"machine_id": "machine", "session_id": "parent", "status": "working"},
            {"machine_id": "machine", "session_id": "child", "status": "working", "folded_under": "parent", "state": "needs_you"}
        ],
        "interactions": [{"machine_id": "machine", "session_id": "parent", "id": "question", "kind": "question", "delegating": true}]
    }))
    .unwrap();
    let views: Vec<Value> = legacy_views(&fleet)
        .iter()
        .map(|keyed| serde_json::to_value(&keyed.view).unwrap())
        .collect();
    assert_eq!(
        views[0],
        json!({"phase": "needs_you", "reason": {"kind": "cards", "n": 1, "held": true}, "counted": true, "rank": 10})
    );
    assert_eq!(
        views[1],
        json!({"phase": "needs_you", "reason": {"kind": "terminal_dialog"}, "rank": 11})
    );
}

#[test]
fn muted_errors_and_finished_turns_go_last_in_their_phase_and_idle_keeps_its_rank() {
    let fleet: LegacyFleet = serde_json::from_value(json!({
        "sessions": [
            {"machine_id": "machine", "session_id": "failed", "state": "idle", "start_error": "Failed"},
            {"machine_id": "machine", "session_id": "finished", "state": "unread"},
            {"machine_id": "machine", "session_id": "offline", "state": "offline"}
        ],
        "mutes": {"sessions": ["machine/failed", "machine/finished", "machine/offline"]}
    }))
    .unwrap();
    let ranks: Vec<i64> = legacy_views(&fleet).iter().map(|keyed| keyed.view.rank).collect();
    assert_eq!(ranks, [9, 29, 42]);
}

#[test]
fn an_unknown_phase_or_reason_from_a_newer_manager_is_kept() {
    let raw = json!({"phase": "paused", "reason": {"kind": "snoozed", "until": "later"}, "rank": 50});
    let view: AgentView = serde_json::from_value(raw.clone()).unwrap();
    assert_eq!(
        serde_json::to_value(infer_view(&LegacySession {
            view: Some(view),
            ..Default::default()
        }))
        .unwrap(),
        raw
    );
}

#[test]
fn before_the_cards_are_read_each_session_reads_alone() {
    let fleet: LegacyFleet = serde_json::from_value(json!({
        "alone": true,
        "sessions": [
            {"machine_id": "mac", "session_id": "asks", "state": "idle", "pending_interactions": 2},
            {"machine_id": "mac", "session_id": "quiet", "state": "needs_you", "quiet": true},
            {"machine_id": "mac", "session_id": "busy", "state": "working"}
        ],
        "mutes": {"sessions": ["mac/busy"]}
    }))
    .unwrap();
    let views: Vec<Value> = legacy_views(&fleet)
        .iter()
        .map(|keyed| serde_json::to_value(&keyed.view).unwrap())
        .collect();
    assert_eq!(
        views[0],
        json!({"phase": "needs_you", "reason": {"kind": "cards", "n": 2}, "counted": true, "rank": 10})
    );
    assert_eq!(
        views[1],
        json!({"phase": "needs_you", "reason": {"kind": "terminal_dialog"}, "rank": 11})
    );
    assert_eq!(
        views[2],
        json!({"phase": "working", "reason": {"kind": "turn"}, "rank": 39})
    );
}
