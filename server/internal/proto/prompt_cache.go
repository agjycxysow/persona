package proto

import "time"

// PromptCacheMinTokens is the smallest context for which a session carries its prompt cache (Session.PromptCache,
// #18249). At 100,000 tokens an hour's cache write instead of a cache read costs the next message about $0.40 to $0.80
// more at the built-in catalog's current Claude prices; below it the difference is not worth a line over the composer.
const PromptCacheMinTokens = 100_000

// NewPromptCache is the prompt cache a Claude Code reply written at repliedAt leaves for a context of tokens, kept for
// ttl (an hour when unreported or unknown): nil when the reply's time is unknown or the context is under
// PromptCacheMinTokens. The expiry is in whole seconds, so a row read again with the same reply compares equal.
func NewPromptCache(repliedAt time.Time, ttl PromptCacheTTL, tokens int) *PromptCache {
	if repliedAt.IsZero() || tokens < PromptCacheMinTokens {
		return nil
	}
	if !ttl.Valid() {
		ttl = PromptCacheTTLUnreported
	}
	life := time.Hour
	if ttl == PromptCacheTTLFiveMinutes {
		life = 5 * time.Minute
	}
	return &PromptCache{ExpiresAt: repliedAt.Add(life).UTC().Truncate(time.Second), Ttl: ttl, RewriteTokens: tokens}
}

// PromptCache is the session's prompt cache, nil when its node sent none. Shared with the row's other copies: not to
// be modified in place.
func (s *Session) PromptCache() *PromptCache {
	if s.Hierarchy == nil {
		return nil
	}
	return s.Hierarchy.PromptCache
}

// SetPromptCache replaces the session's prompt cache without changing other copies of the row; nil takes it away. An
// equal value leaves the row as it is.
func (s *Session) SetPromptCache(c *PromptCache) {
	was := s.PromptCache()
	if was == c || was != nil && c != nil && was.ExpiresAt.Equal(c.ExpiresAt) && was.Ttl == c.Ttl && was.RewriteTokens == c.RewriteTokens {
		return
	}
	h := s.hierarchy()
	h.PromptCache = c
	s.setHierarchy(h)
}
