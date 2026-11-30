import XCTest

/// The hub hides Scheduled Tasks from its navigation (`pages.hidden` has "routines"): the sidebar has no row for it, and it
/// does again when the hub shows it. Against scripts/mock/mock_hub.py (PERSONA_MOCK_HUB); PERSONA_SHOTS=<dir> keeps the screens.
final class HiddenRoutinesNavigationTests: XCTestCase {
    private var env: [String: String] { ProcessInfo.processInfo.environment }

    private func setHidden(_ pages: [String], hub: String) throws {
        var request = URLRequest(url: URL(string: hub + "/api/v1/navigation")!)
        request.httpMethod = "PUT"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: ["pages": ["hidden": pages]])
        let done = expectation(description: "PUT navigation")
        var status = 0
        URLSession.shared.dataTask(with: request) { _, response, _ in
            status = (response as? HTTPURLResponse)?.statusCode ?? 0
            done.fulfill()
        }.resume()
        wait(for: [done], timeout: 10)
        XCTAssertEqual(status, 200)
    }

    @MainActor private func openSidebar(hidden: [String], hub: String, shot name: String) throws -> XCUIApplication {
        try setHidden(hidden, hub: hub)
        let app = XCUIApplication()
        let pair = "persona://pair?url=" + hub.addingPercentEncoding(withAllowedCharacters: .alphanumerics)! + "&token=mock"
        app.launchArguments = ["-pairURL", pair, "-tab", "assistant", "-app.tab", "assistant", "-app.navigation", "separate",
                               "-openChatsFresh", "YES", "-dev.openChat", ""]
        app.launchPinned()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["不允许", "Don’t Allow", "Don't Allow"] where springboard.alerts.buttons[label].waitForExistence(timeout: 2) {
            springboard.alerts.buttons[label].tap()
            break
        }
        let button = app.buttons["assistant-sidebar-button"].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 30), "no sidebar button:\n\(app.debugDescription)")
        sleep(2) // the navigation read lands after the first screen
        button.tapCenter()
        XCTAssertTrue(app.buttons["assistant-drawer-close"].firstMatch.waitForExistence(timeout: 10), "the sidebar did not open")
        sleep(1)
        let s = XCTAttachment(screenshot: app.screenshot())
        s.name = name
        s.lifetime = .keepAlways
        add(s)
        if let dir = env["PERSONA_SHOTS"] {
            try? app.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: dir).appendingPathComponent("\(name).png"))
        }
        return app
    }

    private func scheduledTasks(_ app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Scheduled Tasks' OR label BEGINSWITH '定时任务'")).firstMatch
    }

    @MainActor func testSidebarOmitsHiddenScheduledTasks() throws {
        guard UIDevice.current.userInterfaceIdiom == .phone else { throw XCTSkip("iPhone: the sidebar is a drawer over the page") }
        guard let hub = env["PERSONA_MOCK_HUB"] else { throw XCTSkip("needs scripts/mock/mock_hub.py (PERSONA_MOCK_HUB)") }
        continueAfterFailure = false

        let shown = try openSidebar(hidden: [], hub: hub, shot: "routines-shown")
        XCTAssertTrue(scheduledTasks(shown).waitForExistence(timeout: 10), "Scheduled Tasks missing while shown:\n\(shown.debugDescription)")
        shown.terminate()

        let hidden = try openSidebar(hidden: ["routines"], hub: hub, shot: "routines-hidden")
        XCTAssertTrue(scheduledTasks(hidden).waitForNonExistence(timeout: 10), "Scheduled Tasks still in the sidebar:\n\(hidden.debugDescription)")
        try setHidden([], hub: hub)
    }
}
