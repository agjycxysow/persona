import CoreGraphics
import Testing
@testable import PersonaKit

struct ZoomMathTests {
    @Test func fitsWideAndTallImages() {
        let bounds = CGSize(width: 400, height: 800)
        #expect(ZoomMath.fittedSize(image: CGSize(width: 2000, height: 1000), in: bounds) == CGSize(width: 400, height: 200))
        #expect(ZoomMath.fittedSize(image: CGSize(width: 500, height: 2000), in: bounds) == CGSize(width: 200, height: 800))
        #expect(ZoomMath.fittedSize(image: .zero, in: bounds) == .zero)
    }

    @Test func maxScaleIsClamped() {
        // A small screenshot still zooms to 3x; a huge photo stops at 12x.
        #expect(ZoomMath.maxScale(image: CGSize(width: 300, height: 300), fitted: CGSize(width: 400, height: 400), screenScale: 3) == 3)
        #expect(ZoomMath.maxScale(image: CGSize(width: 40000, height: 30000), fitted: CGSize(width: 400, height: 300), screenScale: 3) == 12)
    }

    @Test func centersSmallContent() {
        let inset = ZoomMath.centeringInset(content: CGSize(width: 400, height: 200), bounds: CGSize(width: 400, height: 800))
        #expect(inset == CGSize(width: 0, height: 300))
        #expect(ZoomMath.centeringInset(content: CGSize(width: 1000, height: 2000), bounds: CGSize(width: 400, height: 800)) == .zero)
    }

    @Test func pullDownToClose() {
        #expect(ZoomMath.pullProgress(translation: -50, height: 800) == 0)
        #expect(ZoomMath.pullProgress(translation: 200, height: 800) == 0.5)
        #expect(ZoomMath.pullProgress(translation: 2000, height: 800) == 1)
        #expect(ZoomMath.pullProgress(translation: 100, height: 0) == 0)
        // Far enough, or a short flick; a slow short drag springs back.
        #expect(ZoomMath.pullCloses(translation: 150, velocity: 0))
        #expect(ZoomMath.pullCloses(translation: 40, velocity: 1200))
        #expect(!ZoomMath.pullCloses(translation: 40, velocity: 200))
        #expect(!ZoomMath.pullCloses(translation: 10, velocity: 2000))
    }

    // #18225: the viewer's page on an iPhone 17 Pro (402 × 874 pt), the bars covering 112 pt at the top (status bar,
    // Close, the title) and 170 pt at the bottom (thumbnails, the bottom bar, the Home indicator); hidden, the status
    // bar's 62 and the Home indicator's 34 are left.
    private let page = CGSize(width: 402, height: 874)
    private let bars = ZoomInsets(top: 112, bottom: 170)
    private let system = ZoomInsets(top: 62, bottom: 34)

    /// Where the picture's edges can be brought in the page: its top when scrolled all the way down to it, its bottom
    /// when scrolled all the way up (and left, right), as UIScrollView limits the offset.
    private func reach(_ content: CGSize, _ i: ZoomInsets) -> (top: CGFloat, bottom: CGFloat, left: CGFloat, right: CGFloat) {
        let maxY = max(-i.top, content.height + i.bottom - page.height), maxX = max(-i.left, content.width + i.right - page.width)
        return (top: i.top, bottom: content.height - maxY, left: i.left, right: content.width - maxX)
    }

    @Test func aZoomedPictureScrollsClearOfWhatCoversThePage() {
        // The reported case: a 1932 px square picture (diagram on top, white below) fitted 402 wide, zoomed 2.5×.
        let zoomed = CGSize(width: 1005, height: 1005)
        // Before: the page's own edges were the limit, so the picture's top stopped under the status bar and the top
        // bar, and its bottom under the bottom bar.
        let before = ZoomMath.scrollInsets(content: zoomed, bounds: page, obscured: .zero)
        #expect(before == .zero)
        #expect(reach(zoomed, before).top == 0)
        // Now its top comes down to just under the bars, its bottom up to just above them, its sides to the screen's.
        let shown = ZoomMath.scrollInsets(content: zoomed, bounds: page, obscured: bars)
        #expect(shown == ZoomInsets(top: 112, left: 0, bottom: 170, right: 0))
        let r = reach(zoomed, shown)
        #expect(r.top == 112)
        #expect(r.bottom == page.height - 170)
        #expect(r.left == 0 && r.right == page.width)
        // The bars hidden: only the status bar and the Home indicator, no more empty space than that.
        #expect(ZoomMath.scrollInsets(content: zoomed, bounds: page, obscured: system) == ZoomInsets(top: 62, left: 0, bottom: 34, right: 0))
    }

    @Test func aPictureThatFitsTheUncoveredPartStaysInTheMiddle() {
        // Fitted (no cover counted): centered in the whole page, as before.
        let fitted = CGSize(width: 402, height: 402)
        let centered = ZoomMath.centeringInset(content: fitted, bounds: page)
        #expect(ZoomMath.scrollInsets(content: fitted, bounds: page, obscured: .zero)
            == ZoomInsets(top: centered.height, left: 0, bottom: centered.height, right: 0))
        // Clear of the bars in the middle: the middle.
        #expect(ZoomMath.scrollInsets(content: fitted, bounds: page, obscured: bars) == ZoomInsets(top: 236, left: 0, bottom: 236, right: 0))
        // Its bottom would be under the bottom bar in the middle: moved up just clear of it, and it can't scroll.
        // (560 tall: 157 pt from each edge in the middle, under the 170 pt bottom cover.)
        let taller = ZoomMath.scrollInsets(content: CGSize(width: 402, height: 560), bounds: page, obscured: bars)
        #expect(taller == ZoomInsets(top: 144, left: 0, bottom: 170, right: 0))
        // Exactly as tall as the uncovered part: from the top bar to the bottom bar.
        #expect(ZoomMath.scrollInsets(content: CGSize(width: 402, height: 592), bounds: page, obscured: bars)
            == ZoomInsets(top: 112, left: 0, bottom: 170, right: 0))
        // A wide banner zoomed 2.5× (1005 × 209): scrolls sideways, and sits in the middle up and down.
        let banner = ZoomMath.scrollInsets(content: CGSize(width: 1005, height: 209), bounds: page, obscured: bars)
        #expect(banner == ZoomInsets(top: 332.5, left: 0, bottom: 332.5, right: 0))
        // A long screenshot zoomed 2.5× (455 × 2185): scrolls both ways, clear of the bars up and down.
        let long = ZoomMath.scrollInsets(content: CGSize(width: 455, height: 2185), bounds: page, obscured: bars)
        #expect(long == ZoomInsets(top: 112, left: 0, bottom: 170, right: 0))
        // A cover bigger than the page leaves it as it is.
        #expect(ZoomMath.scrollInsets(content: fitted, bounds: page, obscured: ZoomInsets(top: 500, bottom: 500))
            == ZoomInsets(top: 500, left: 0, bottom: 500, right: 0))
    }

    @Test func hidingTheBarsNeverMovesThePicture() {
        let zoomed = CGSize(width: 1005, height: 1005)
        // Dragged to its top, just under the top bar; the bars hide: the top stays where it is (held at 112, the
        // offset still inside the range, so no jump and no spring back at the next touch).
        let atTop = ZoomMath.heldInsets(wanted: system, current: bars, offset: CGPoint(x: 300, y: -112), content: zoomed, bounds: page)
        #expect(atTop.top == 112)
        #expect(atTop.bottom == 34) // the bottom edge is far off screen: narrows at once
        // Scrolled back 22 pt: the held side follows the picture; past the new limit it is the new limit.
        #expect(ZoomMath.heldInsets(wanted: system, current: atTop, offset: CGPoint(x: 300, y: -90), content: zoomed, bounds: page).top == 90)
        #expect(ZoomMath.heldInsets(wanted: system, current: atTop, offset: CGPoint(x: 300, y: -40), content: zoomed, bounds: page).top == 62)
        #expect(ZoomMath.heldInsets(wanted: system, current: atTop, offset: CGPoint(x: 300, y: 200), content: zoomed, bounds: page).top == 62)
        // Scrolled to its bottom, just above the bottom bar (offset 1005 + 170 - 874): held there too.
        let atBottom = ZoomMath.heldInsets(wanted: system, current: bars, offset: CGPoint(x: 300, y: 301), content: zoomed, bounds: page)
        #expect(atBottom.bottom == 170)
        #expect(atBottom.top == 62)
        // The bars shown again: the cover widens at once, the picture stays (its top now under the top bar, which a
        // drag down brings clear).
        #expect(ZoomMath.heldInsets(wanted: bars, current: system, offset: CGPoint(x: 300, y: -62), content: zoomed, bounds: page) == bars)
        // Sideways the same.
        let side = ZoomMath.heldInsets(wanted: .zero, current: ZoomInsets(left: 20, right: 20), offset: CGPoint(x: -20, y: 0), content: zoomed, bounds: page)
        #expect(side.left == 20 && side.right == 0)
    }

    @Test func aDoubleTapFillsThePage() {
        // The square picture: fills the page's height (874 / 402 ≈ 2.17×).
        #expect(abs(ZoomMath.doubleTapScale(fitted: CGSize(width: 402, height: 402), bounds: page, maximum: 8) - 874.0 / 402) < 0.001)
        // A long screenshot (1000 × 4800, fitted 182 × 874): fills the width, to read on scrolling down.
        let long = ZoomMath.fittedSize(image: CGSize(width: 1000, height: 4800), in: page)
        #expect(abs(ZoomMath.doubleTapScale(fitted: long, bounds: page, maximum: 8) * long.width - page.width) < 0.001)
        // A 4:3 photo: about 2.9×.
        let photo = ZoomMath.fittedSize(image: CGSize(width: 4032, height: 3024), in: page)
        #expect(abs(ZoomMath.doubleTapScale(fitted: photo, bounds: page, maximum: 8) * photo.height - page.height) < 0.001)
        // A phone screenshot already fills the page; a panorama would need 10×: both 2.5×.
        #expect(ZoomMath.doubleTapScale(fitted: ZoomMath.fittedSize(image: CGSize(width: 1206, height: 2622), in: page), bounds: page, maximum: 8) == 2.5)
        #expect(ZoomMath.doubleTapScale(fitted: ZoomMath.fittedSize(image: CGSize(width: 4800, height: 1000), in: page), bounds: page, maximum: 12) == 2.5)
        // Never past the picture's maximum; nothing to fit is 2.5×.
        #expect(ZoomMath.doubleTapScale(fitted: CGSize(width: 402, height: 402), bounds: page, maximum: 2) == 2)
        #expect(ZoomMath.doubleTapScale(fitted: .zero, bounds: page, maximum: 8) == 2.5)
    }

    @Test func theDoubleTappedPointStaysUnderTheFinger() {
        let scale: CGFloat = 2.174
        for (point, finger) in [(CGPoint(x: 120, y: 300), CGPoint(x: 120, y: 536)), (CGPoint(x: 390, y: 10), CGPoint(x: 390, y: 246)),
                                (CGPoint(x: 0, y: 0), CGPoint(x: 0, y: 236))] {
            let r = ZoomMath.doubleTapRect(at: point, finger: finger, scale: scale, bounds: page)
            // zoom(to:) makes the rect fill the page: the point lands where the finger is.
            #expect(abs((point.x - r.minX) * scale - finger.x) < 0.001)
            #expect(abs((point.y - r.minY) * scale - finger.y) < 0.001)
            #expect(abs(r.width * scale - page.width) < 0.001 && abs(r.height * scale - page.height) < 0.001)
        }
    }

    @Test func onlyOneFingerPullsDownToClose() {
        let down = CGPoint(x: 40, y: 600)
        #expect(ZoomMath.pullBegins(fitted: true, pageAtRest: true, touches: 1, velocity: down))
        // Two fingers moving down together are a pinch, not a pull (#18225).
        #expect(!ZoomMath.pullBegins(fitted: true, pageAtRest: true, touches: 2, velocity: down))
        #expect(!ZoomMath.pullBegins(fitted: false, pageAtRest: true, touches: 1, velocity: down)) // zoomed in: it pans
        #expect(!ZoomMath.pullBegins(fitted: true, pageAtRest: false, touches: 1, velocity: down)) // the pages move
        #expect(!ZoomMath.pullBegins(fitted: true, pageAtRest: true, touches: 1, velocity: CGPoint(x: 600, y: 400))) // sideways
        #expect(!ZoomMath.pullBegins(fitted: true, pageAtRest: true, touches: 1, velocity: CGPoint(x: 0, y: -600))) // up
        #expect(!ZoomMath.pullBegins(fitted: true, pageAtRest: true, touches: 0, velocity: down))
        // Under way: a second finger or a pinch ends it.
        #expect(ZoomMath.pullGoesOn(touches: 1, pinching: false))
        #expect(!ZoomMath.pullGoesOn(touches: 2, pinching: false))
        #expect(!ZoomMath.pullGoesOn(touches: 1, pinching: true))
    }
}
