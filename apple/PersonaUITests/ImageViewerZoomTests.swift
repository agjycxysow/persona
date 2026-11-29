import Darwin
import XCTest

/// A zoomed picture in the image viewer can always be dragged until each of its four edges is in view, clear of the bars
/// and the status bar, and no further (#18225: zoomed in, a square picture's top stayed under the status bar and the top
/// bar, out of reach). A double tap fills the page with the tapped point under the finger; the bars hidden and shown
/// never move the picture, and the status bar hides with them.
/// Large made-up pictures (MOCK_VIEWER_SHAPES=1: tall, wide, then the square one the viewer opens on), real gestures
/// (double tap, pinch, drags, the bars hidden and shown, a pull let go, a swipe away and back) on the viewer opened
/// from the turn's strip of read pictures, and the zoom's geometry read through the runtime CLI (`viewerZoom`).
///   PORT=18831 MOCK_VIEWER_SHAPES=1 python3 scripts/mock/mock_hub.py &
///   TEST_RUNNER_PERSONA_MOCK_HUB=http://127.0.0.1:18831 xcodebuild test … -only-testing:PersonaUITests/ImageViewerZoomTests
/// `TEST_RUNNER_PERSONA_SHOTS=<dir>` also writes the screenshots there; for dark ones, `xcrun simctl ui <udid> appearance
/// dark` and `TEST_RUNNER_PERSONA_LOOK=dark`.
final class ImageViewerZoomTests: XCTestCase {
    private var hub = ""
    private let blog = "studio/a1f3c2d4-0000-4000-8000-000000000003"
    private static let port = Int(ProcessInfo.processInfo.environment["PERSONA_VIEWER_CLI_PORT"] ?? "18933") ?? 18933
    private static let token = UUID().uuidString
    /// The simulator's look (`TEST_RUNNER_PERSONA_LOOK`, set with `simctl ui <udid> appearance` before the run): the app
    /// follows it (`-ui.scheme system`), so it keeps its icon and the system's "You have changed the icon" alert never
    /// comes up over the viewer (a `-ui.scheme light|dark` launch switches the icon).
    private let look = ProcessInfo.processInfo.environment["PERSONA_LOOK"] ?? "light"

    override func setUpWithError() throws {
        guard let h = ProcessInfo.processInfo.environment["PERSONA_MOCK_HUB"] else {
            throw XCTSkip("needs scripts/mock/mock_hub.py with MOCK_VIEWER_SHAPES=1 (PERSONA_MOCK_HUB)")
        }
        hub = h
        // Every step is checked and recorded: one edge off doesn't hide what the rest of the walk finds.
        continueAfterFailure = true
    }

    /// The square picture: double tap, then drag to the top, the bottom, the left and the right; pinch; the bars hidden
    /// and shown; a pull let go before a double tap; a swipe to the next picture and back.
    @MainActor func testASquarePictureZoomedReachesEveryEdge() throws {
        let app = open()
        let win = app.windows.firstMatch
        let opened = try fitted("opened")
        // Double tap on the white lower half of the picture: it fills the page's height, the point under the finger.
        at(win, 0.5, 0.62).doubleTap()
        try check("square-double-tap", app)
        try stayedUnderTheFinger(opened, try zoom(), at: CGPoint(x: 0.5, y: 0.62), win: win, scale: 874.0 / 402)
        try dragToEveryEdge(app, "square-double-tap")
        at(win, 0.5, 0.5).doubleTap()
        try fitted("square-double-tap-back")

        // Pinch out around the middle.
        page(app).pinch(withScale: 3, velocity: 3)
        try check("square-pinch", app)
        try dragToEveryEdge(app, "square-pinch")

        // The bars hidden and shown: the picture stays where it is, every edge still reachable.
        let before = try zoom()
        at(win, 0.5, 0.5).tap()
        XCTAssertTrue(waitUntil { !app.buttons["viewer-close"].isHittable }, "the bars stayed after a tap")
        try check("square-bars-hidden", app, justToggled: true)
        try sameOnScreen(before, try zoom(), "hiding the bars moved the picture")
        try dragTo("top", app)
        try check("square-bars-hidden-top", app, edge: "top")
        try dragTo("bottom", app)
        try check("square-bars-hidden-bottom", app, edge: "bottom")
        let hidden = try zoom()
        at(win, 0.5, 0.5).tap()
        XCTAssertTrue(waitUntil { app.buttons["viewer-close"].isHittable }, "the bars did not come back")
        try check("square-bars-shown", app, justToggled: true)
        try sameOnScreen(hidden, try zoom(), "showing the bars moved the picture")

        // Back to fitted; a short pull down let go (it springs back), then a double tap at once.
        at(win, 0.5, 0.5).doubleTap()
        try fitted("square-fitted-again")
        at(win, 0.5, 0.5).press(forDuration: 0.05, thenDragTo: at(win, 0.5, 0.56), withVelocity: .slow, thenHoldForDuration: 0.1)
        at(win, 0.5, 0.62).doubleTap()
        try check("square-pull-then-double-tap", app)
        try dragToEveryEdge(app, "square-pull-then-double-tap")

        // A swipe to the neighbour and back: the picture comes back fitted, and zooms as before.
        at(win, 0.5, 0.5).doubleTap()
        try fitted("square-before-swipe")
        win.swipeRight(velocity: .fast)
        XCTAssertTrue(waitUntil { (try? self.zoom())?["page"] as? Int == 1 }, "the swipe did not reach the wide picture")
        win.swipeLeft(velocity: .fast)
        XCTAssertTrue(waitUntil { (try? self.zoom())?["page"] as? Int == 2 }, "the swipe did not come back")
        try fitted("square-after-swipe")
        at(win, 0.5, 0.3).doubleTap()
        try check("square-after-swipe-double-tap", app)

        // Closed with the bars (and the status bar) hidden: the status bar comes back with the chat.
        at(win, 0.5, 0.5).doubleTap()
        try fitted("square-before-close")
        at(win, 0.5, 0.5).tap()
        XCTAssertTrue(waitUntil { !app.buttons["viewer-close"].isHittable }, "the bars stayed after a tap")
        at(win, 0.5, 0.5).press(forDuration: 0.05, thenDragTo: at(win, 0.5, 0.9))
        XCTAssertTrue(app.buttons["viewer-close"].waitForNonExistence(timeout: 5), "a pull down did not close the viewer")
        XCTAssertTrue(waitUntil { (try? self.ctl("viewerZoom"))?["statusBarHidden"] as? Bool == false }, "the status bar did not come back")
    }

    /// A very tall and a very wide picture, zoomed with a double tap: every edge reachable, nothing beyond.
    @MainActor func testTallAndWidePicturesZoomedReachEveryEdge() throws {
        let app = open()
        let win = app.windows.firstMatch
        win.swipeRight(velocity: .fast)
        XCTAssertTrue(waitUntil { (try? self.zoom())?["page"] as? Int == 1 }, "no wide picture")
        try fitted("wide-opened")
        at(win, 0.5, 0.5).doubleTap()
        try check("wide-double-tap", app)
        drag(win, from: (0.5, 0.3), to: (0.5, 0.75), times: 2)
        try check("wide-dragged-down", app)
        at(win, 0.5, 0.5).doubleTap()
        try fitted("wide-back")
        win.swipeRight(velocity: .fast)
        XCTAssertTrue(waitUntil { (try? self.zoom())?["page"] as? Int == 0 }, "no tall picture")
        let tall = try fitted("tall-opened")
        // A long screenshot: the double tap fills the width (402 / (874 × 1000 / 4800)), the point under the finger.
        at(win, 0.5, 0.2).doubleTap()
        try check("tall-double-tap", app)
        try stayedUnderTheFinger(tall, try zoom(), at: CGPoint(x: 0.5, y: 0.2), win: win, scale: 402 / (874.0 * 1000 / 4800))
        try dragTo("top", app)
        try check("tall-top", app, edge: "top")
        try dragTo("bottom", app)
        try check("tall-bottom", app, edge: "bottom")
    }

    /// Screenshots of the square picture zoomed, in the simulator's look (the PR's before / after), and a long screenshot
    /// double tapped.
    @MainActor func testZoomScreenshots() throws {
        let s = look
        let app = open()
        let win = app.windows.firstMatch
        try fitted("\(s)-shots-opened")
        shot(app, "\(s)-1-fitted")
        at(win, 0.5, 0.62).doubleTap()
        try check("\(s)-double-tap", app)
        shot(app, "\(s)-2-double-tap")
        try dragTo("top", app)
        try check("\(s)-top", app, edge: "top")
        shot(app, "\(s)-3-dragged-to-top")
        try dragTo("bottom", app)
        try check("\(s)-bottom", app, edge: "bottom")
        shot(app, "\(s)-4-dragged-to-bottom")
        try dragTo("left", app)
        try check("\(s)-left", app, edge: "left")
        shot(app, "\(s)-5-dragged-to-left")
        try dragTo("right", app)
        try check("\(s)-right", app, edge: "right")
        shot(app, "\(s)-6-dragged-to-right")
        at(win, 0.5, 0.5).tap()
        XCTAssertTrue(waitUntil { !app.buttons["viewer-close"].isHittable }, "the bars stayed after a tap")
        try check("\(s)-bars-hidden", app, justToggled: true)
        shot(app, "\(s)-7-bars-hidden")
        try dragTo("top", app)
        try check("\(s)-bars-hidden-top", app, edge: "top")
        shot(app, "\(s)-8-bars-hidden-top")
        at(win, 0.5, 0.5).tap()
        XCTAssertTrue(waitUntil { app.buttons["viewer-close"].isHittable }, "the bars did not come back")
        try check("\(s)-bars-shown", app, justToggled: true)
        shot(app, "\(s)-9-bars-shown")
        // A long screenshot double tapped: it fills the width, to read on scrolling down.
        at(win, 0.5, 0.5).doubleTap()
        try fitted("\(s)-shots-fitted-again")
        win.swipeRight(velocity: .fast)
        win.swipeRight(velocity: .fast)
        XCTAssertTrue(waitUntil { (try? self.zoom())?["page"] as? Int == 0 }, "no long screenshot")
        try fitted("\(s)-long-opened")
        at(win, 0.5, 0.3).doubleTap()
        try check("\(s)-long-double-tap", app)
        shot(app, "\(s)-10-long-double-tap")
        app.terminate()
    }

    // MARK: Gestures

    @MainActor private func dragToEveryEdge(_ app: XCUIApplication, _ name: String) throws {
        for edge in ["top", "bottom", "left", "right"] {
            try dragTo(edge, app)
            try check("\(name)-\(edge)", app, edge: edge)
        }
    }

    /// Drags the picture toward `edge` (its top: down) until that edge of it is just clear of the cover, a drag at a
    /// time (at most 6). Drags start clear of the bars (the top bar; the thumbnail strip and the bottom bar) and go far
    /// enough to pass the edge (the pan starts some 10 pt in), which springs back; sideways, never once the edge is
    /// there: a drag that starts at an edge turns the page.
    @MainActor private func dragTo(_ edge: String, _ app: XCUIApplication) throws {
        let win = app.windows.firstMatch
        let path: ((CGFloat, CGFloat), (CGFloat, CGFloat)) = switch edge {
        case "top": ((0.5, 0.25), (0.5, 0.75))
        case "bottom": ((0.5, 0.75), (0.5, 0.25))
        case "left": ((0.05, 0.5), (0.95, 0.5))
        default: ((0.95, 0.5), (0.05, 0.5))
        }
        for _ in 0..<6 {
            let z = try zoom()
            let shown = try XCTUnwrap(z["imageInWindow"] as? [Double]), page = try XCTUnwrap(z["pageInWindow"] as? [Double])
            let cover = try XCTUnwrap(z["obscured"] as? [String: Double])
            let gap: Double = switch edge {
            case "top": shown[1] - page[1]
            case "bottom": (page[1] + page[3]) - (shown[1] + shown[3])
            case "left": shown[0] - page[0]
            default: (page[0] + page[2]) - (shown[0] + shown[2])
            }
            if gap >= (cover[edge] ?? 0) - 1 { return }
            drag(win, from: path.0, to: path.1, times: 1)
        }
    }

    @MainActor private func drag(_ win: XCUIElement, from: (CGFloat, CGFloat), to: (CGFloat, CGFloat), times: Int) {
        for _ in 0..<times {
            at(win, from.0, from.1).press(forDuration: 0.05, thenDragTo: at(win, to.0, to.1), withVelocity: .default, thenHoldForDuration: 0.15)
            settle()
        }
    }

    @MainActor private func at(_ win: XCUIElement, _ x: CGFloat, _ y: CGFloat) -> XCUICoordinate {
        win.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y))
    }

    @MainActor private func page(_ app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any)["viewer-page-2"].firstMatch
    }

    // MARK: Checks

    /// Waits for the zoom to come to rest, records it, and checks every edge of the picture against what covers the
    /// page's edges (`obscured`), itself checked against where the bars are (or the safe area with the bars hidden, the
    /// status bar hidden too): a picture at least as big as the uncovered part along an axis scrolls exactly until each
    /// of its edges there is clear of the cover; a smaller one sits clear of it without scrolling. With `edge`, the
    /// picture was just dragged that way: that edge of it is just clear of the cover now. `justToggled`: the bars just
    /// hid, so a side may still be held where the picture's edge is (it narrows once the picture is scrolled back).
    @MainActor private func check(_ name: String, _ app: XCUIApplication, edge: String? = nil, justToggled: Bool = false) throws {
        let z = try zoom()
        record(z, name)
        let image = try XCTUnwrap(z["imageFrame"] as? [Double]), page = try XCTUnwrap(z["pageInWindow"] as? [Double])
        let cover = try XCTUnwrap(z["obscured"] as? [String: Double]), limits = try XCTUnwrap(z["limits"] as? [String: Double])
        XCTAssertGreaterThan(try XCTUnwrap(z["zoomScale"] as? Double), 1.01, "\(name): not zoomed in: \(z)")
        try coverMatchesTheBars(z, app, name)
        for (a, b, length, pageLength) in [("left", "right", image[2], page[2]), ("top", "bottom", image[3], page[3])] {
            let lead = cover[a] ?? .nan, trail = cover[b] ?? .nan
            let shown = try XCTUnwrap(z["imageInWindow"] as? [Double])
            let at = a == "left" ? (lead: shown[0] - page[0], trail: page[0] + page[2] - shown[0] - shown[2])
                : (lead: shown[1] - page[1], trail: page[1] + page[3] - shown[1] - shown[3])
            if justToggled, (limits[a] ?? 0) > lead + 1 || (limits[b] ?? 0) > trail + 1 {
                // Held: never under the cover, and the held side is exactly where the picture's edge is now.
                for (side, cov, now) in [(a, lead, at.lead), (b, trail, at.trail)] where (limits[side] ?? 0) > cov + 1 {
                    XCTAssertEqual(limits[side] ?? .nan, now, accuracy: 1, "\(name): the \(side) side is held away from the picture: \(z)")
                }
                XCTAssertGreaterThanOrEqual(limits[a] ?? .nan, lead - 1, "\(name): the picture's \(a) edge is under the cover: \(z)")
                XCTAssertGreaterThanOrEqual(limits[b] ?? .nan, trail - 1, "\(name): the picture's \(b) edge is under the cover: \(z)")
            } else if length >= pageLength - lead - trail - 0.5 {
                XCTAssertEqual(limits[a] ?? .nan, lead, accuracy: 1, "\(name): the picture's \(a) edge stops \(limits[a] ?? .nan) pt from the screen's, the cover is \(lead): \(z)")
                XCTAssertEqual(limits[b] ?? .nan, trail, accuracy: 1, "\(name): the picture's \(b) edge stops \(limits[b] ?? .nan) pt from the screen's, the cover is \(trail): \(z)")
            } else {
                XCTAssertGreaterThanOrEqual(limits[a] ?? .nan, lead - 1, "\(name): the picture's \(a) edge is under the cover: \(z)")
                XCTAssertGreaterThanOrEqual(limits[b] ?? .nan, trail - 1, "\(name): the picture's \(b) edge is under the cover: \(z)")
                XCTAssertEqual((limits[a] ?? .nan) + (limits[b] ?? .nan), pageLength - length, accuracy: 1, "\(name): it scrolls along \(a)–\(b): \(z)")
            }
        }
        if let edge {
            let shown = try XCTUnwrap(z["imageInWindow"] as? [Double])
            let gap: Double = switch edge {
            case "top": shown[1] - page[1]
            case "bottom": (page[1] + page[3]) - (shown[1] + shown[3])
            case "left": shown[0] - page[0]
            default: (page[0] + page[2]) - (shown[0] + shown[2])
            }
            XCTAssertEqual(gap, cover[edge] ?? .nan, accuracy: 1, "\(name): dragged to the \(edge), the picture's \(edge) edge is \(gap) pt from the screen's, the cover \(cover[edge] ?? .nan): \(z)")
        }
    }

    /// The cover the viewer gave the zoom is where the bars are: just past the top bar's buttons and the bottom bars
    /// (the thumbnails, the bottom bar) when shown; the safe area, with the status bar hidden, when not.
    @MainActor private func coverMatchesTheBars(_ z: [String: Any], _ app: XCUIApplication, _ name: String) throws {
        let cover = try XCTUnwrap(z["obscured"] as? [String: Double]), page = try XCTUnwrap(z["pageInWindow"] as? [Double])
        let safe = try XCTUnwrap(z["safeArea"] as? [String: Double])
        let shown = app.buttons["viewer-close"].isHittable
        // The status bar follows the bars (it fades for a moment).
        let follows = waitUntil(2) { (try? self.ctl("viewerZoom"))?["statusBarHidden"] as? Bool == !shown }
        if shown {
            XCTAssertTrue(follows, "\(name): the status bar is hidden with the bars shown")
            let top = ["viewer-close", "viewer-title", "viewer-more"].map { app.descendants(matching: .any)[$0].firstMatch.frame.maxY }.max() ?? 0
            // The strip's top is its thumbnails' (the strip's own frame, and a thumbnail of a tall picture, reach
            // past it: what a thumbnail clips still counts there).
            let thumbs = app.buttons.matching(NSPredicate(format: "label BEGINSWITH '第 ' AND label ENDSWITH ' 张'")).allElementsBoundByIndex.map(\.frame.minY)
            let bottom = min(app.buttons["分享"].firstMatch.frame.minY, thumbs.max() ?? .infinity)
            let wantTop = Double(top) - page[1], wantBottom = page[1] + page[3] - Double(bottom)
            XCTAssertGreaterThanOrEqual(cover["top"] ?? .nan, wantTop, "\(name): the top bar ends at \(wantTop), the cover at \(cover["top"] ?? .nan)")
            XCTAssertLessThanOrEqual(cover["top"] ?? .nan, wantTop + 16, "\(name): the cover reaches past the top bar: \(cover)")
            XCTAssertGreaterThanOrEqual(cover["bottom"] ?? .nan, wantBottom, "\(name): the bottom bars start \(wantBottom) up, the cover \(cover["bottom"] ?? .nan)")
            XCTAssertLessThanOrEqual(cover["bottom"] ?? .nan, wantBottom + 16, "\(name): the cover reaches past the bottom bars: \(cover)")
        } else {
            XCTAssertTrue(follows, "\(name): the status bar stayed with the bars hidden")
            XCTAssertEqual(cover["top"] ?? .nan, safe["top"] ?? .nan, accuracy: 1, "\(name): bars hidden, the cover is not the safe area: \(cover) \(safe)")
            XCTAssertEqual(cover["bottom"] ?? .nan, safe["bottom"] ?? .nan, accuracy: 1, "\(name): bars hidden, the cover is not the safe area: \(cover) \(safe)")
        }
    }

    /// After a double tap at `at` (fractions of the window), the picture point that was there still is, at `scale`.
    @MainActor private func stayedUnderTheFinger(_ before: [String: Any], _ after: [String: Any], at: CGPoint, win: XCUIElement, scale: Double) throws {
        let a = try XCTUnwrap(before["imageInWindow"] as? [Double]), b = try XCTUnwrap(after["imageInWindow"] as? [Double])
        XCTAssertEqual(try XCTUnwrap(after["zoomScale"] as? Double), scale, accuracy: 0.01, "the double tap did not fill the page: \(after)")
        let finger = (x: Double(win.frame.width * at.x), y: Double(win.frame.height * at.y))
        let point = (x: (finger.x - a[0]) / a[2], y: (finger.y - a[1]) / a[3])
        XCTAssertEqual(b[0] + point.x * b[2], finger.x, accuracy: 2, "the tapped point moved sideways: \(before) → \(after)")
        XCTAssertEqual(b[1] + point.y * b[3], finger.y, accuracy: 2, "the tapped point moved up or down: \(before) → \(after)")
    }

    /// Fitted: in the middle of the page (or filling it), at rest where it belongs.
    @discardableResult @MainActor private func fitted(_ name: String) throws -> [String: Any] {
        var z: [String: Any] = [:]
        let ok = waitUntil(8) {
            z = (try? self.zoom()) ?? [:]
            return z["fitted"] as? Bool == true
        }
        record(z, name)
        XCTAssertTrue(ok, "\(name): not fitted: \(z)")
        let limits = try XCTUnwrap(z["limits"] as? [String: Double]), shown = try XCTUnwrap(z["imageInWindow"] as? [Double])
        let page = try XCTUnwrap(z["pageInWindow"] as? [Double])
        XCTAssertEqual(limits["top"] ?? .nan, limits["bottom"] ?? .nan, accuracy: 1, "\(name): not centered: \(z)")
        XCTAssertEqual(limits["left"] ?? .nan, limits["right"] ?? .nan, accuracy: 1, "\(name): not centered: \(z)")
        XCTAssertEqual(shown[1] - page[1], limits["top"] ?? .nan, accuracy: 1, "\(name): not where it belongs: \(z)")
        return z
    }

    /// The picture is where it was on screen (the bars came or went).
    private func sameOnScreen(_ a: [String: Any], _ b: [String: Any], _ what: String) throws {
        let ra = try XCTUnwrap(a["imageInWindow"] as? [Double]), rb = try XCTUnwrap(b["imageInWindow"] as? [Double])
        for (x, y) in zip(ra, rb) { XCTAssertEqual(x, y, accuracy: 1, "\(what): \(ra) → \(rb)") }
    }

    /// The zoom at rest (not dragged, gliding, zooming or bouncing back).
    @MainActor private func zoom() throws -> [String: Any] {
        var z: [String: Any] = [:]
        _ = waitUntil(5) {
            z = (try? self.ctl("viewerZoom")) ?? [:]
            return z["dragging"] as? Bool == false && z["decelerating"] as? Bool == false && z["zooming"] as? Bool == false
                && z["zoomBouncing"] as? Bool == false
        }
        XCTAssertEqual(z["ok"] as? Bool, true, "no zoom from the probe: \(z)")
        return z
    }

    @MainActor private func settle() {
        _ = try? zoom()
        RunLoop.current.run(until: Date().addingTimeInterval(0.3))
    }

    // MARK: Plumbing

    @MainActor private func open() -> XCUIApplication {
        let app = XCUIApplication()
        let pair = "persona://pair?url=" + hub.addingPercentEncoding(withAllowedCharacters: .alphanumerics)! + "&token=mock"
        // From the turn's strip of pictures the Agent read, with the zoom transition a tap on one has (the debug
        // `-openFirstImage` cover has none).
        app.launchArguments = ["-pairURL", pair, "-tab", "dev", "-openSession", blog, "-openViewedImage", "3",
                               "-openImagesFresh", "YES", "-openChatsFresh", "YES", "-ui.scheme", "system",
                               "-showViewerPagingProbe", "YES", "-runtimeCLI", "\(Self.port)", "-runtimeCLIToken", Self.token]
        app.launchPinned()
        XCTAssertTrue(app.buttons["viewer-close"].waitForExistence(timeout: 40), "the viewer did not open:\n\(app.debugDescription)")
        XCTAssertTrue(page(app).waitForExistence(timeout: 20), "the square picture did not load:\n\(app.debugDescription)")
        XCTAssertTrue(waitUntil { app.buttons["viewer-close"].isHittable })
        return app
    }

    private func record(_ z: [String: Any], _ name: String) {
        let data = (try? JSONSerialization.data(withJSONObject: z, options: [.sortedKeys])) ?? Data()
        let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        if let dir = ProcessInfo.processInfo.environment["PERSONA_SHOTS"],
           let line = String(data: data, encoding: .utf8).map({ "{\"name\":\"\(name)\",\"zoom\":\($0)}\n" }),
           let h = FileHandle(forWritingAtPath: "\(dir)/zoom-log.jsonl") ?? {
               FileManager.default.createFile(atPath: "\(dir)/zoom-log.jsonl", contents: nil)
               return FileHandle(forWritingAtPath: "\(dir)/zoom-log.jsonl")
           }() {
            h.seekToEndOfFile()
            h.write(Data(line.utf8))
            h.closeFile()
        }
    }

    @MainActor private func shot(_ app: XCUIApplication, _ name: String) {
        let png = app.screenshot().pngRepresentation
        let attachment = XCTAttachment(data: png, uniformTypeIdentifier: "public.png")
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        if let dir = ProcessInfo.processInfo.environment["PERSONA_SHOTS"] {
            try? png.write(to: URL(fileURLWithPath: "\(dir)/zoom-\(name).png"))
        }
    }

    private func ctl(_ command: String) throws -> [String: Any] {
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { throw NSError(domain: "ImageViewerZoom", code: 1) }
        defer { Darwin.close(fd) }
        var timeout = timeval(tv_sec: 3, tv_usec: 0)
        _ = setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        _ = setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        var noPipe: Int32 = 1
        _ = setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &noPipe, socklen_t(MemoryLayout<Int32>.size))
        var address = sockaddr_in()
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = in_port_t(UInt16(Self.port).bigEndian)
        address.sin_addr.s_addr = inet_addr("127.0.0.1")
        let connected = withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) }
        }
        guard connected == 0 else { throw NSError(domain: "ImageViewerZoom", code: 2) }
        var request = try JSONSerialization.data(withJSONObject: ["token": Self.token, "cmd": command, "args": [String: Any]()])
        request.append(0x0A)
        let sent = request.withUnsafeBytes { send(fd, $0.baseAddress, request.count, 0) }
        guard sent == request.count else { throw NSError(domain: "ImageViewerZoom", code: 3) }
        var reply = Data(), buffer = [UInt8](repeating: 0, count: 65536)
        while reply.last != 0x0A {
            let n = recv(fd, &buffer, buffer.count, 0)
            guard n > 0, reply.count < 4 << 20 else { throw NSError(domain: "ImageViewerZoom", code: 4) }
            reply.append(contentsOf: buffer.prefix(n))
        }
        return try XCTUnwrap(try JSONSerialization.jsonObject(with: reply) as? [String: Any])
    }

    @MainActor private func waitUntil(_ timeout: TimeInterval = 5, _ ok: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if ok() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.2))
        }
        return ok()
    }
}
