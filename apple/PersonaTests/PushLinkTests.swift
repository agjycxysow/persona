import Foundation
import Testing
@testable import Persona

/// The page a push opens (#19126, `PushLink`): an app path the hub allows becomes `persona://app<path>` for the modules;
/// anything else, or no link at all (an older hub), opens what a tap opened before.
struct PushLinkTests {
    @Test func anAppPathOpensAsTheAppsURL() {
        #expect(PushLink.url(["link": "/reviews/2026-W49"])?.absoluteString == "persona://app/reviews/2026-W49")
    }

    @Test func anythingElseIsLeftAlone() {
        for bad in ["https://example.com/x", "//example.com/x", "/reviews/../settings", "/reviews?id=1", "reviews/1", "/",
                    "/" + String(repeating: "a", count: 200), "/写"] {
            #expect(PushLink.url(["link": bad]) == nil, "\(bad)")
        }
        #expect(PushLink.url([:]) == nil)
        #expect(PushLink.url(["link": 7]) == nil)
    }
}
