import XCTest

/// A photo you sent takes taps only on its own square in the chat (#18234). Its thumbnail is drawn filling the square
/// (`ChatThumbnail`, `scaledToFill`) and cut to it; a very tall or very wide picture's thumbnail is laid out far past the
/// square, and a clip limits only what is drawn: the tall photo's button took taps over the messages and the photo below
/// it, and the wide one's reached the screen's left edge (as the + panel's grid did, #3702). VoiceOver's frame for the
/// button was the picture's whole size too.
/// MOCK_SENT_SHAPES=1: the blog conversation ends with three photos sent one after another, each a message of its own: a
/// tall (1000 × 4800), a wide (4800 × 1000) and a square (1932 × 1932) made-up picture, each with a color of its own at its
/// middle (`SENT_SHAPE_COLORS` in the mock), which is what the viewer shows at the middle of the screen.
///   PORT=18831 MOCK_SENT_SHAPES=1 python3 scripts/mock/mock_hub.py &
///   TEST_RUNNER_PERSONA_MOCK_HUB=http://127.0.0.1:18831 xcodebuild test … -only-testing:PersonaUITests/SentPhotoHitAreaTests
/// `TEST_RUNNER_PERSONA_SHOTS=<dir>` also writes the screenshots there.
final class SentPhotoHitAreaTests: XCTestCase {
    private var hub = ""
    private let blog = "studio/a1f3c2d4-0000-4000-8000-000000000003"
    /// A photo alone in its message is a square of this side (`SentPhotos`).
    private static let side: CGFloat = 140
    /// The photos in the order they were sent, with the color at each picture's middle.
    private static let photos: [(name: String, rgb: [Int])] = [
        ("tall", [13, 148, 136]), ("wide", [37, 99, 235]), ("square", [234, 88, 12]),
    ]
    /// Where on a square the map taps, as fractions of its side: the middle and near each corner.
    private static let spots: [CGVector] = [
        CGVector(dx: 0.5, dy: 0.5), CGVector(dx: 0.12, dy: 0.12), CGVector(dx: 0.88, dy: 0.12),
        CGVector(dx: 0.12, dy: 0.88), CGVector(dx: 0.88, dy: 0.88),
    ]

    override func setUpWithError() throws {
        guard let h = ProcessInfo.processInfo.environment["PERSONA_MOCK_HUB"] else {
            throw XCTSkip("needs scripts/mock/mock_hub.py with MOCK_SENT_SHAPES=1 (PERSONA_MOCK_HUB)")
        }
        hub = h
        // Every tap is checked and listed: one that goes elsewhere doesn't hide what the rest of the map finds.
        continueAfterFailure = true
    }

    /// Each photo's button is as large as its square; a tap anywhere on a square opens that photo and no other; a tap
    /// beside a square, where a tall or wide picture's thumbnail used to reach, opens none.
    @MainActor func testATapOpensThePhotoUnderTheFinger() throws {
        let app = open(scheme: "light")
        let (frames, tiles) = try photoTiles(app)
        var wrong: [String] = []
        for (i, frame) in frames.enumerated()
        where abs(frame.width - Self.side) > 1 || abs(frame.height - Self.side) > 1 {
            wrong.append("the \(Self.photos[i].name) photo's button is \(frame.size) for its \(Self.side) pt square")
        }
        for (i, tile) in tiles.enumerated() {
            for spot in Self.spots {
                let opened = tapAndSee(app, CGPoint(x: tile.minX + tile.width * spot.dx, y: tile.minY + tile.height * spot.dy))
                if opened != Self.photos[i].name {
                    wrong.append("a tap on the \(Self.photos[i].name) photo at (\(spot.dx), \(spot.dy)) opened \(opened ?? "nothing")")
                }
            }
        }
        // Beside the squares, inside what the pictures' thumbnails used to cover: the message under the tall photo, the
        // row's empty side left of the wide one, and the message right above the square one.
        let beside: [(String, CGPoint)] = [
            ("on the message under the tall photo", CGPoint(x: tiles[0].midX, y: tiles[0].maxY + 24)),
            ("left of the wide photo", CGPoint(x: tiles[1].minX - 60, y: tiles[1].midY)),
            ("on the message above the square photo", CGPoint(x: tiles[2].midX, y: tiles[2].minY - 24)),
        ]
        for (what, point) in beside {
            if let opened = tapAndSee(app, point, wait: 3) { wrong.append("a tap \(what) opened the \(opened) photo") }
        }
        XCTAssertTrue(wrong.isEmpty, "taps that went elsewhere:\n" + wrong.joined(separator: "\n"))
    }

    /// The chat with the three photos, then what a tap on the middle of the wide photo and one on the message under the
    /// tall photo bring up (the wide photo; nothing), light and dark.
    @MainActor func testShots() throws {
        for scheme in ["light", "dark"] {
            let app = open(scheme: scheme)
            let (_, tiles) = try photoTiles(app)
            shot(app, "sent-photos-\(scheme)")
            let wide = tapAndSee(app, CGPoint(x: tiles[1].midX, y: tiles[1].midY), shot: "tap-wide-photo-\(scheme)")
            XCTAssertEqual(wide, "wide", "a tap on the middle of the wide photo (\(scheme))")
            let under = tapAndSee(app, CGPoint(x: tiles[0].midX, y: tiles[0].maxY + 24), wait: 3, shot: "tap-message-under-tall-photo-\(scheme)")
            XCTAssertNil(under, "a tap on the message under the tall photo (\(scheme))")
            app.terminate()
        }
    }

    // MARK: Helpers

    @MainActor private func open(scheme: String) -> XCUIApplication {
        let app = XCUIApplication()
        let pair = "persona://pair?url=" + hub.addingPercentEncoding(withAllowedCharacters: .alphanumerics)! + "&token=mock"
        app.launchArguments = ["-pairURL", pair, "-tab", "dev", "-openSession", blog, "-ui.scheme", scheme]
        app.launchPinned()
        return app
    }

    /// The three photos' buttons as the element tree has them, and the squares drawn for them, in the order they were
    /// sent (top to bottom). A thumbnail is centred on its square whatever it reaches, so the square is `side` around
    /// the button's middle. Drags the chat down while the tall photo is not laid out yet or its square is under the top
    /// bar, up while the square photo's is under the composer.
    @MainActor private func photoTiles(_ app: XCUIApplication) throws -> (frames: [CGRect], tiles: [CGRect]) {
        let buttons = app.buttons.matching(identifier: "sent-photo-0")
        XCTAssertTrue(waitUntil(30) { buttons.count >= 1 }, "no sent photo in the chat:\n\(app.debugDescription)")
        let window = app.windows.firstMatch.frame
        let top = window.minY + 140, bottom = window.maxY - 160 // clear of the top bar and the composer
        var frames: [CGRect] = []
        for _ in 0..<5 {
            frames = Array(buttons.allElementsBoundByIndex.map(\.frame).sorted { $0.midY < $1.midY }.suffix(3))
            let by: CGFloat
            if frames.count < 3 {
                by = 200 // the oldest ones are above, not laid out yet
            } else {
                let first = frames[0].midY - Self.side / 2, last = frames[2].midY + Self.side / 2
                if first >= top, last <= bottom { break }
                by = first < top ? min(top - first + 20, bottom - last) : max(bottom - last - 20, top - first)
            }
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.2, dy: 0.5))
            from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: by)), withVelocity: .slow, thenHoldForDuration: 0.5)
            _ = waitUntil(3) { buttons.count >= 3 }
        }
        guard frames.count == 3 else { throw Missing(found: frames.count, tree: app.debugDescription) }
        // A tap while the list still glides lands somewhere else: wait until the photos stop moving.
        var last = frames
        _ = waitUntil(5) {
            let now = Array(buttons.allElementsBoundByIndex.map(\.frame).sorted { $0.midY < $1.midY }.suffix(3))
            defer { last = now }
            return now == last
        }
        frames = last
        let tiles = frames.map { CGRect(x: $0.midX - Self.side / 2, y: $0.midY - Self.side / 2, width: Self.side, height: Self.side) }
        XCTAssertTrue(tiles.allSatisfy { $0.minY >= top && $0.maxY <= bottom && $0.minX >= 0 && $0.maxX <= window.maxX },
                      "the photos' squares are not all on screen: \(tiles)")
        return (frames, tiles)
    }

    /// Taps `point` (in the window) and returns the photo the viewer opened on, if one opened, and closes it. `shot`:
    /// the screen as the tap left it (the viewer, or the chat when none opened).
    @MainActor private func tapAndSee(_ app: XCUIApplication, _ point: CGPoint, wait: TimeInterval = 8, shot name: String? = nil) -> String? {
        app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: point.x, dy: point.y)).tap()
        let close = app.buttons["viewer-close"]
        guard close.waitForExistence(timeout: wait) else {
            if let name { shot(app, name) }
            return nil
        }
        var seen: String?
        var middle: [Int] = []
        // The zoom transition first, then the picture decoded: its middle at the middle of the screen.
        _ = waitUntil(15) {
            (seen, middle) = self.pictureAtMiddle(app)
            return seen != nil
        }
        if let name { shot(app, name) }
        if seen == nil { shot(app, "viewer-unrecognized-\(Int(point.x))-\(Int(point.y))") }
        close.tap()
        _ = close.waitForNonExistence(timeout: 8)
        return seen ?? "a viewer with none of the three pictures (\(middle) at its middle)"
    }

    /// Which of the photos the middle of the screen shows: the one whose color is close to the pixels there, if any, and
    /// the color there.
    @MainActor private func pictureAtMiddle(_ app: XCUIApplication) -> (String?, [Int]) {
        let image = app.screenshot().image
        guard let cg = image.cgImage else { return (nil, []) }
        let window = app.windows.firstMatch.frame
        let scale = CGFloat(cg.width) / window.width
        let n = 8 // a small square of pixels, averaged
        var px = [UInt8](repeating: 0, count: n * n * 4)
        guard let ctx = CGContext(data: &px, width: n, height: n, bitsPerComponent: 8, bytesPerRow: n * 4,
                                  space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return (nil, []) }
        let x = window.midX * scale - CGFloat(n) / 2, y = window.midY * scale - CGFloat(n) / 2
        ctx.draw(cg, in: CGRect(x: -x, y: -(CGFloat(cg.height) - y - CGFloat(n)), width: CGFloat(cg.width), height: CGFloat(cg.height)))
        var mean = [0, 0, 0]
        for i in stride(from: 0, to: px.count, by: 4) { for c in 0..<3 { mean[c] += Int(px[i + c]) } }
        mean = mean.map { $0 / (n * n) }
        let nearest = Self.photos.min { distance($0.rgb, mean) < distance($1.rgb, mean) }
        guard let nearest, distance(nearest.rgb, mean) < 90 else { return (nil, mean) }
        return (nearest.name, mean)
    }

    private struct Missing: Error {
        var found: Int
        var tree: String
    }

    private func distance(_ a: [Int], _ b: [Int]) -> Int { zip(a, b).map { abs($0 - $1) }.reduce(0, +) }

    @MainActor private func shot(_ app: XCUIApplication, _ name: String) {
        let s = app.screenshot()
        let a = XCTAttachment(screenshot: s)
        a.name = name
        a.lifetime = .keepAlways
        add(a)
        if let dir = ProcessInfo.processInfo.environment["PERSONA_SHOTS"] {
            try? s.pngRepresentation.write(to: URL(fileURLWithPath: dir).appendingPathComponent(name + ".png"))
        }
    }

    private func waitUntil(_ timeout: TimeInterval, _ ok: @escaping () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if ok() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.3))
        }
        return false
    }
}
