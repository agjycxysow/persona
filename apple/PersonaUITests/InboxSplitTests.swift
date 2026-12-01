import XCTest

/// Regular width (iPad, iPhone Duo open), in the Merged layout these widths get by default (#7543; named here, since
/// `launchPinned` would pick Separate): the Inbox is the page beside the sidebar, an item opens over the list and Back
/// returns to it. Each opens as its own page: another Feishu chat shows its own messages and draft, not those of the chat
/// open before, and the first chat opened again shows its own with its draft kept.
///
/// Against scripts/mock/mock_hub.py (PERSONA_MOCK_HUB), on its 「工作」 assistant (`m-3fa21c`), whose Inbox holds two
/// Feishu chats, 「设计评审」 and 「周末徒步群」 (the default assistant's holds one); the class puts the default assistant
/// back after (`AssistantUITestReset`). The list is read under All, since the Inbox opens on Needs You (#9053). Skipped
/// when the window is a phone's width. TEST_RUNNER_PERSONA_SHOTS=<dir> keeps a screenshot of each step.
final class InboxSplitTests: XCTestCase {
    private var app: XCUIApplication!

    /// Back on the default assistant's main conversation for the classes after this one.
    override class func tearDown() {
        MainActor.assumeIsolated { AssistantUITestReset.toDefaultMain(hub: ProcessInfo.processInfo.environment["PERSONA_MOCK_HUB"]) }
        super.tearDown()
    }

    override func setUpWithError() throws {
        continueAfterFailure = false
        guard let hub = ProcessInfo.processInfo.environment["PERSONA_MOCK_HUB"] else {
            throw XCTSkip("needs scripts/mock/mock_hub.py (PERSONA_MOCK_HUB)")
        }
        app = XCUIApplication()
        let pair = "persona://pair?url=" + hub.addingPercentEncoding(withAllowedCharacters: .alphanumerics)! + "&token=mock"
        app.launchArguments = ["-pairURL", pair, "-app.navigation", "sidebar", "-tab", "assistant", "-app.tab", "assistant",
                               "-openAssistantManager", "m-3fa21c", "-inbox.kind", "", "-inbox.source", ""]
        app.launchPinned()
        guard app.windows.firstMatch.frame.width > 600 else { throw XCTSkip("not regular width: needs an iPad or iPhone Duo open") }
    }

    override func tearDown() {
        if let app, (testRun?.totalFailureCount ?? 0) > 0 {
            let a = XCTAttachment(screenshot: app.screenshot())
            a.lifetime = .keepAlways
            add(a)
        }
        super.tearDown()
    }

    /// An inbox row's title: in the list's column, under its section bar (the open page's title is the same text, in
    /// its navigation bar; the sidebar is the column before it). A row above or below the list's part in sight is
    /// scrolled to with a finger's drag inside the column.
    @MainActor private func row(_ title: String) -> XCUIElement? {
        let deadline = Date.now.addingTimeInterval(20)
        repeat {
            let bar = app.descendants(matching: .any).matching(identifier: "inbox.bar").firstMatch
            if bar.exists {
                let column = app.staticTexts.matching(identifier: title).allElementsBoundByIndex.filter { $0.frame.minX >= bar.frame.minX }
                if let r = column.first(where: { $0.isHittable && $0.frame.minY > bar.frame.maxY }) { return r }
                if let r = column.first {
                    let height = app.windows.firstMatch.frame.height
                    let x = bar.frame.midX / app.windows.firstMatch.frame.width
                    let (from, to) = r.frame.minY > bar.frame.maxY ? (0.75, 0.45) : (0.45, 0.75) // below: up; above: down
                    if r.frame.minY > height * 0.5 || r.frame.maxY <= bar.frame.maxY {
                        app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: from))
                            .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: to)))
                    }
                }
            }
            usleep(250_000)
        } while Date.now < deadline
        XCTFail("no inbox row \(title):\n\(app.debugDescription)")
        return nil
    }

    /// The Inbox of 「工作」, from the sidebar, once `-openAssistantManager` has picked it (the pick sets Persona's page,
    /// so a list opened before it is asked for again).
    @MainActor private func openInbox() {
        let header = app.buttons.matching(NSPredicate(format: "(identifier == %@ OR identifier == %@) AND label BEGINSWITH %@",
                                                      "assistant-switcher", "assistant-sidebar", "工作")).firstMatch
        XCTAssertTrue(header.waitForExistence(timeout: 30), "「工作」 is not the current assistant:\n\(app.debugDescription)")
        let inbox = app.descendants(matching: .any)["sidebar-inbox"].firstMatch
        let all = app.buttons["inbox.bar.all"].firstMatch
        for _ in 0..<3 where !all.waitForExistence(timeout: 5) {
            XCTAssertTrue(inbox.waitForExistence(timeout: 10), "no Inbox in the sidebar:\n\(app.debugDescription)")
            inbox.tap()
        }
        XCTAssertTrue(all.exists, "the Inbox list is not shown:\n\(app.debugDescription)")
    }

    /// Opens the row titled `title` from the list under All.
    @MainActor private func open(_ title: String) {
        let all = app.buttons["inbox.bar.all"].firstMatch
        XCTAssertTrue(all.waitForExistence(timeout: 20), "the Inbox list is not shown:\n\(app.debugDescription)")
        let strip = app.descendants(matching: .any).matching(identifier: "inbox.bar").firstMatch
        for _ in 0..<3 where !all.isHittable { strip.swipeLeft() }
        if !all.isSelected {
            all.tap()
            XCTAssertTrue(wait { all.isSelected }, "All is not the choice")
        }
        row(title)?.tapCenter()
    }

    /// Back to the list: the navigation bar's Back, else a finger's drag from the window's leading edge.
    @MainActor private func back() {
        if let system = app.navigationBars.buttons.matching(identifier: "BackButton").allElementsBoundByIndex.first(where: \.isHittable) {
            system.tap()
        } else {
            let window = app.windows.firstMatch
            window.coordinate(withNormalizedOffset: CGVector(dx: 0.0, dy: 0.5))
                .press(forDuration: 0.1, thenDragTo: window.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.5)),
                       withVelocity: .slow, thenHoldForDuration: 0.1)
        }
        XCTAssertTrue(wait(10) { self.app.buttons["inbox.bar.all"].firstMatch.isHittable }, "Back did not return to the Inbox list")
    }

    /// The open page's title, in its navigation bar.
    @MainActor private func title(_ text: String) -> XCUIElement {
        app.navigationBars.staticTexts.matching(identifier: text).firstMatch
    }

    @MainActor private func message(_ text: String) -> XCUIElement {
        app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    }

    @MainActor private func wait(_ timeout: TimeInterval = 3, _ condition: () -> Bool) -> Bool {
        let end = Date.now.addingTimeInterval(timeout)
        while Date.now < end {
            if condition() { return true }
            usleep(200_000)
        }
        return condition()
    }

    /// Expands the original source on a freshly opened non-event inbox detail.
    @MainActor private func expandSource() {
        let source = app.buttons["inbox.detail.source"].firstMatch
        XCTAssertTrue(source.waitForExistence(timeout: 15), "the original source control did not appear")
        source.tapCenter()
    }

    /// Types into the chat's box once it has the cursor: a tap while the chat is still settling can leave it without.
    @MainActor private func type(_ text: String, into box: XCUIElement) {
        for _ in 0..<3 {
            box.tapCenter()
            let deadline = Date.now.addingTimeInterval(2)
            repeat {
                if box.value(forKey: "hasKeyboardFocus") as? Bool == true {
                    box.typeText(text)
                    return
                }
                usleep(200_000)
            } while Date.now < deadline
        }
        XCTFail("the box did not take the cursor:\n\(app.debugDescription)")
    }

    /// Puts the keyboard away (it covers the page's lower part); the draft stays in the box.
    @MainActor private func hideKeyboard() {
        let keyboard = app.keyboards.firstMatch
        guard keyboard.exists else { return }
        let hide = keyboard.buttons["Hide keyboard"]
        if hide.exists { hide.tap() } else { keyboard.coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.94)).tap() }
        XCTAssertTrue(keyboard.waitForNonExistence(timeout: 3), "the keyboard stayed over the page")
    }

    @MainActor private func shot(_ name: String) {
        guard let dir = ProcessInfo.processInfo.environment["PERSONA_SHOTS"] else { return }
        try? app.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: dir).appendingPathComponent("inbox-split-\(name).png"))
    }

    @MainActor func testAnotherChatOpensWithItsOwnMessagesAndDraft() {
        let mine = "The new icon set" // in 「设计评审」's chat only
        let theirs = "全程大约 12 公里"  // in 「周末徒步群」 only
        let draft = "给设计评审的草稿 " + UUID().uuidString.prefix(4)
        openInbox()
        open("设计评审")
        expandSource()
        XCTAssertTrue(message(mine).waitForExistence(timeout: 15), "设计评审's chat did not open")
        let box = app.textFields["lark.box"]
        XCTAssertTrue(box.waitForExistence(timeout: 5))
        type(draft, into: box)
        shot("1-first")
        hideKeyboard()
        back()

        open("周末徒步群")
        XCTAssertTrue(title("周末徒步群").waitForExistence(timeout: 10), "周末徒步群 did not open")
        expandSource()
        _ = message(theirs).waitForExistence(timeout: 15)
        shot("2-second")
        XCTAssertTrue(message(theirs).exists, "周末徒步群 did not show its own messages")
        XCTAssertFalse(message(mine).exists, "设计评审's messages went along to 周末徒步群")
        XCTAssertTrue(box.waitForExistence(timeout: 5))
        XCTAssertFalse((box.value as? String ?? "").contains(draft), "设计评审's draft went along to 周末徒步群")
        back()

        open("设计评审")
        XCTAssertTrue(title("设计评审").waitForExistence(timeout: 10), "设计评审's chat did not open again")
        expandSource()
        XCTAssertTrue(message(mine).waitForExistence(timeout: 15), "设计评审's chat did not show its messages again")
        XCTAssertFalse(message(theirs).exists, "周末徒步群's messages went along to 设计评审's chat")
        XCTAssertTrue(box.waitForExistence(timeout: 5))
        XCTAssertTrue(wait(5) { (box.value as? String ?? "").contains(draft) }, "设计评审's draft was not kept")
        shot("3-back")
        // The chat as it was, for the tests that open it after this one.
        type(String(repeating: XCUIKeyboardKey.delete.rawValue, count: (box.value as? String ?? "").count), into: box)
    }
}
