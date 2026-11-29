import PersonaKit
import Testing
import UIKit
@testable import Persona

@Suite(.serialized)
@MainActor
struct ImagePagingTests {
    private func picture(_ color: UIColor) -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: 80, height: 60)).image { context in
            color.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 80, height: 60))
        }
    }

    @Test func decodeUpdateKeepsExistingPageAndFractionalOffset() throws {
        let pager = PagerScrollView()
        pager.frame = CGRect(x: 0, y: 0, width: 400, height: 800)
        let first = picture(.red)
        pager.update(count: 5, images: [1: first], page: 1)
        pager.layoutIfNeeded()
        let page = try #require(pager.subviews.compactMap { $0 as? PagerPage }.first { $0.frame.minX == 400 })
        let zoom = try #require(page.subviews.compactMap { $0 as? ZoomScrollView }.first)
        pager.contentOffset.x = 530
        let second = picture(.blue)
        pager.update(count: 5, images: [1: second], page: 1)
        #expect(pager.contentOffset.x == 530)
        #expect(page.superview === pager)
        #expect(zoom.superview === page)
        #expect(zoom.imageView.image === second)
        #expect(page.frame.minX == 400)
    }

    @Test func widthChangeKeepsTheCommittedPageExactlyAligned() {
        let pager = PagerScrollView()
        pager.frame = CGRect(x: 0, y: 0, width: 400, height: 800)
        pager.update(count: 5, images: [:], page: 2)
        pager.layoutIfNeeded()
        #expect(pager.contentOffset.x == 800)
        pager.contentOffset.x = 920
        pager.frame = CGRect(x: 0, y: 0, width: 800, height: 600)
        pager.layoutIfNeeded()
        #expect(pager.contentOffset.x == 1600)
        #expect(PagerMath.isAligned(offset: pager.contentOffset.x, width: 800, count: 5))
    }

    @Test func debugLaunchFlagsFollowNamingAndReleaseChecks() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        // release.sh refuses a Release binary whose `strings` has a line equal to a name in this file (one per line).
        let switches = try String(contentsOf: root.appending(path: "scripts/release/debug_switches.txt"), encoding: .utf8)
        let listed = Set(switches.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespaces) })
        let viewer = try String(contentsOf: root.appending(path: "apple/Persona/Views/Chat/ImageViewer.swift"), encoding: .utf8)
        let probe = try String(contentsOf: root.appending(path: "apple/Persona/Debug/RuntimeCLI+ImageViewer.swift"), encoding: .utf8)
        for flag in ["showViewerDecodeDelay", "showViewerDecodeDuringPan", "showViewerPagingProbe"] {
            #expect(flag.hasPrefix("show"))
            #expect(listed.contains(flag))
        }
        #expect(!viewer.contains("\"viewerDecodeDelay\""))
        #expect(probe.hasPrefix("#if DEBUG && (os(iOS) || os(visionOS))"))
    }

    @Test func imageUpdateDoesNotResetAnExistingZoomedPage() throws {
        let pager = PagerScrollView()
        pager.frame = CGRect(x: 0, y: 0, width: 400, height: 800)
        let image = picture(.green)
        pager.update(count: 5, images: [1: image], page: 1)
        pager.layoutIfNeeded()
        let page = try #require(pager.subviews.compactMap { $0 as? PagerPage }.first { $0.frame.minX == 400 })
        let zoom = try #require(page.subviews.compactMap { $0 as? ZoomScrollView }.first)
        zoom.layoutIfNeeded()
        zoom.setZoomScale(2, animated: false)
        pager.update(count: 5, images: [1: image, 2: picture(.blue)], page: 1)
        #expect(zoom.zoomScale == 2)
        #expect(pager.contentOffset.x == 400)
    }

    /// #18225: zoomed in, the picture scrolls clear of what covers the page's edges (the bars, the status bar); fitted, it
    /// stays in the middle of the whole page; the bars hidden while it sits just under them never move it.
    @Test func aZoomedPictureScrollsClearOfTheBarsAndHidingThemNeverMovesIt() throws {
        // The reported shape: a 1932 px square with a diagram in its top half and white below, on a 402 × 874 page.
        let square = UIGraphicsImageRenderer(size: CGSize(width: 1932, height: 1932), format: { let f = UIGraphicsImageRendererFormat(); f.scale = 1; return f }()).image { c in
            UIColor.white.setFill()
            c.fill(CGRect(x: 0, y: 0, width: 1932, height: 1932))
            UIColor.brown.setFill()
            c.fill(CGRect(x: 0, y: 0, width: 1932, height: 966))
        }
        let zoom = ZoomScrollView(image: square)
        zoom.frame = CGRect(x: 0, y: 0, width: 402, height: 874)
        let bars = ZoomInsets(top: 112, bottom: 170)
        zoom.obscured = bars
        zoom.layoutIfNeeded()
        // Fitted: in the middle of the page, the cover not counted (it fills the page under the bars, as in Photos).
        #expect(zoom.isFitted)
        #expect(zoom.contentInset == UIEdgeInsets(top: 236, left: 0, bottom: 236, right: 0))
        // Zoomed in 2.5×: its top comes down to just under the top bar, its bottom up to just above the bottom bars.
        zoom.setZoomScale(2.5, animated: false)
        #expect(zoom.contentSize == CGSize(width: 1005, height: 1005))
        #expect(zoom.contentInset == UIEdgeInsets(top: 112, left: 0, bottom: 170, right: 0))
        // Dragged to its top: the top edge 112 pt down, clear of the bars. The bars hide (the cover is the status bar's
        // 62 and the Home indicator's 34 now): the picture stays exactly where it is.
        zoom.contentOffset = CGPoint(x: 300, y: -112)
        zoom.obscured = ZoomInsets(top: 62, bottom: 34)
        #expect(zoom.contentOffset == CGPoint(x: 300, y: -112))
        #expect(zoom.contentInset.top == 112)
        #expect(zoom.contentInset.bottom == 34)
        // Scrolled back down: the held top gives way, then stops at the new cover.
        zoom.contentOffset = CGPoint(x: 300, y: -80)
        #expect(zoom.contentInset.top == 80)
        zoom.contentOffset = CGPoint(x: 300, y: 40)
        #expect(zoom.contentInset.top == 62)
        // The bars back: the cover widens at once, nothing moves.
        zoom.obscured = bars
        #expect(zoom.contentInset == UIEdgeInsets(top: 112, left: 0, bottom: 170, right: 0))
        #expect(zoom.contentOffset == CGPoint(x: 300, y: 40))
        // Back to fitted: in the middle again.
        zoom.setZoomScale(1, animated: false)
        #expect(zoom.contentInset == UIEdgeInsets(top: 236, left: 0, bottom: 236, right: 0))
    }

    /// The pager hands what covers the page's edges to every page's zoom, the ones it makes later too.
    @Test func thePagerHandsTheCoverToEveryPage() throws {
        let pager = PagerScrollView()
        pager.frame = CGRect(x: 0, y: 0, width: 400, height: 800)
        pager.update(count: 3, images: [0: picture(.red), 1: picture(.green)], page: 0)
        pager.layoutIfNeeded()
        func zooms() -> [CGFloat: ZoomScrollView] {
            var found: [CGFloat: ZoomScrollView] = [:]
            for page in pager.subviews.compactMap({ $0 as? PagerPage }) {
                found[page.frame.minX] = page.subviews.compactMap { $0 as? ZoomScrollView }.first
            }
            return found
        }
        let cover = ZoomInsets(top: 100, bottom: 150)
        pager.obscured = cover
        #expect(try #require(zooms()[0]).obscured == cover)
        #expect(try #require(zooms()[400]).obscured == cover)
        pager.update(count: 3, images: [0: picture(.red), 1: picture(.green), 2: picture(.blue)], page: 0)
        pager.contentOffset.x = 400
        pager.layoutIfNeeded()
        #expect(try #require(zooms()[800]).obscured == cover)
    }
}
