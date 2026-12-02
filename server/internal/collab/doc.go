// Package collab implements Phase 1 of Persona's two-dimensional multi-agent collaboration architecture (#18605):
//
//  1. Virtual collaboration groups projected into the first-class Messages surface (#18109, contributes.messaging
//     source "collab"), orchestrated per run by Run.policy (linear handoff and chaired roundtable in Phase 1, with
//     extensible policy kernel hooks for review_panel, debate, and pipeline).
//  2. An independent formal organizational and OKR graph (OrgNode, ReportingEdge, Objective, KeyResult) enforcing
//     single-administrative-parent acyclicity per cycle and linked many-to-many with Groups, assistant.leaders, and
//     executable todos without implicit chat visibility or automatic task acceptance.
//
//persona:layer application
package collab

import "errors"

// Sentinel errors returned by collab store, org graph, orchestration state machine, and messaging adapter operations.
var (
	ErrNotFound                 = errors.New("collab: entity not found")
	ErrDuplicateEntity          = errors.New("collab: duplicate entity")
	ErrInvalidInput             = errors.New("collab: invalid input")
	ErrInvalidPolicy            = errors.New("collab: invalid or unsupported run policy")
	ErrInvalidTransition        = errors.New("collab: invalid run state transition")
	ErrNotGroupMember           = errors.New("collab: participant is not a member of the group")
	ErrUnauthorizedSpeaker      = errors.New("collab: participant does not hold authorization for this action")
	ErrStaleTurnPermit          = errors.New("collab: stale or mismatched single-turn permit")
	ErrGuardrailTripped         = errors.New("collab: run stopped by safety guardrail")
	ErrSelfReportingEdge        = errors.New("collab: org node cannot report to itself")
	ErrDuplicateReportingParent = errors.New("collab: org node already has an active reporting parent in this cycle")
	ErrCycleDetected            = errors.New("collab: edge creates a cycle in the organization graph")
)
