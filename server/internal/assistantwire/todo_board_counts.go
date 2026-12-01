package assistantwire

// Add combines board totals or applies a signed count delta.
func (c *TodoBoardCounts) Add(other TodoBoardCounts) {
	c.NeedsYou += other.NeedsYou
	c.CanWait += other.CanWait
	c.InProgress += other.InProgress
	c.PendingReview += other.PendingReview
	c.Waiting += other.Waiting
	c.Todo += other.Todo
	c.Someday += other.Someday
	c.Done += other.Done
	c.Cancelled += other.Cancelled
	c.OpenTotal += other.OpenTotal
}
