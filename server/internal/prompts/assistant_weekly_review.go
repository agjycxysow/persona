package prompts

// The weekly review's model prompts (internal/modules/weekly-review, docs/assistant/weekly-review.md): a day's digest
// and the review's highlights, next steps and spoken scripts. The evidence goes in the user message as JSON the module
// builds; these are the instructions.

// WeeklyReviewPrompt carries the owner's language name for the answer (`English`, `日本語`; empty for Simplified
// Chinese). It is the prompt-rendering input only; the wire contract is the generated
// assistantwire.WeeklyReview type in schema/wire/weekly-review.schema.json.
type WeeklyReviewPrompt struct {
	Language string
}

// RenderWeeklyReviewDigest is the system prompt of one day's digest.
func RenderWeeklyReviewDigest(data WeeklyReviewPrompt) string {
	return render("assistant/weekly_review_digest", data)
}

// RenderWeeklyReviewNarrative is the system prompt of the review's highlights, next steps and scripts.
func RenderWeeklyReviewNarrative(data WeeklyReviewPrompt) string {
	return render("assistant/weekly_review_narrative", data)
}
