package extwire

// BrowserSitePolicy is what an extension's browser.run may navigate to, as the extension manager hands it to a
// browser backend (extmgr.BrowserBackend), which passes it on to the computer that runs the browser. Sites are
// canonical exact HTTPS origins (permissions.browser.sites). Legacy is the one-release compatibility behavior for a
// browser.run grant with no permissions.browser declaration: it allows today's all-site behavior, and the grant page
// warns about it.
type BrowserSitePolicy struct {
	Sites  []string
	Legacy bool
}
