import CoreGraphics
import Foundation

/// How far a zoom page's scrollable area reaches past its picture on each side (`UIEdgeInsets` without UIKit), or how
/// much of the page's edges something covers.
public nonisolated struct ZoomInsets: Equatable, Sendable {
    public var top: CGFloat
    public var left: CGFloat
    public var bottom: CGFloat
    public var right: CGFloat

    public init(top: CGFloat = 0, left: CGFloat = 0, bottom: CGFloat = 0, right: CGFloat = 0) {
        self.top = top
        self.left = left
        self.bottom = bottom
        self.right = right
    }

    public static let zero = ZoomInsets()
}

/// Pure geometry, unit-tested.
public nonisolated enum ZoomMath {
    public static func fittedSize(image: CGSize, in bounds: CGSize) -> CGSize {
        guard image.width > 0, image.height > 0, bounds.width > 0, bounds.height > 0 else { return .zero }
        let s = min(bounds.width / image.width, bounds.height / image.height)
        return CGSize(width: image.width * s, height: image.height * s)
    }

    public static func maxScale(image: CGSize, fitted: CGSize, screenScale: CGFloat) -> CGFloat {
        guard fitted.width > 0 else { return 3 }
        let pixelScale = image.width / (fitted.width * screenScale) * 5
        return max(3, min(pixelScale, 12))
    }

    /// Insets that keep content centered when it is smaller than the viewport.
    public static func centeringInset(content: CGSize, bounds: CGSize) -> CGSize {
        CGSize(width: max(0, (bounds.width - content.width) / 2), height: max(0, (bounds.height - content.height) / 2))
    }

    /// A zoomed picture's scroll insets in its page, from `content` (the picture at its zoom) and `obscured` (what
    /// covers the page's edges: the viewer's bars, the status bar, the Home indicator; zero for a fitted picture, which
    /// fills the page under the bars as Photos does). Along each axis a picture that fits the uncovered part sits in the
    /// page's middle, moved only as far as keeps it clear of the cover; a bigger one scrolls from one of its edges just
    /// clear of the cover on that side to the other edge just clear of the other side. The page's own edges were the
    /// limit before, so a zoomed picture's top stayed under the status bar and the bars, out of reach (#18225).
    public static func scrollInsets(content: CGSize, bounds: CGSize, obscured: ZoomInsets) -> ZoomInsets {
        func axis(_ size: CGFloat, _ page: CGFloat, _ lead: CGFloat, _ trail: CGFloat) -> (CGFloat, CGFloat) {
            let lead = max(0, lead), trail = max(0, trail)
            guard size < page - lead - trail else { return (lead, trail) }
            let start = min(max((page - size) / 2, lead), page - trail - size)
            return (start, page - size - start)
        }
        let (top, bottom) = axis(content.height, bounds.height, obscured.top, obscured.bottom)
        let (left, right) = axis(content.width, bounds.width, obscured.left, obscured.right)
        return ZoomInsets(top: top, left: left, bottom: bottom, right: right)
    }

    /// The insets on the way to `wanted` without moving the picture (the bars hidden while it sat just clear of them):
    /// a side that would narrow stays where the picture is now, so it neither jumps nor springs back at the next touch,
    /// and narrows as the picture is scrolled back from it; a side that widens does so at once (#18225).
    public static func heldInsets(wanted: ZoomInsets, current: ZoomInsets, offset: CGPoint, content: CGSize, bounds: CGSize) -> ZoomInsets {
        // How far each edge of the picture is inside the page now (negative: past the page's edge).
        func hold(_ want: CGFloat, _ now: CGFloat, _ shown: CGFloat) -> CGFloat { want >= now ? want : max(want, min(now, shown)) }
        return ZoomInsets(top: hold(wanted.top, current.top, -offset.y),
                          left: hold(wanted.left, current.left, -offset.x),
                          bottom: hold(wanted.bottom, current.bottom, offset.y + bounds.height - content.height),
                          right: hold(wanted.right, current.right, offset.x + bounds.width - content.width))
    }

    /// The zoom a double tap on a fitted picture goes to: just enough to fill the page, as Photos does (a long screenshot
    /// fills the width, to read on scrolling down; a square one on a phone fills the height). 2.5× when filling is
    /// hardly a zoom (the picture nearly fills the page already) or far too much (a panorama's height); never past
    /// `maximum`.
    public static func doubleTapScale(fitted: CGSize, bounds: CGSize, maximum: CGFloat) -> CGFloat {
        guard fitted.width > 0, fitted.height > 0 else { return min(maximum, 2.5) }
        let fill = max(bounds.width / fitted.width, bounds.height / fitted.height)
        return min(maximum, fill >= 1.5 && fill <= 4 ? fill : 2.5)
    }

    /// The rect of the fitted picture to zoom to so that `point` (in the fitted picture) stays under the finger, which is
    /// at `finger` in the page (from its top leading corner as shown): `zoom(to:)` shows it filling the page.
    public static func doubleTapRect(at point: CGPoint, finger: CGPoint, scale: CGFloat, bounds: CGSize) -> CGRect {
        guard scale > 0 else { return CGRect(origin: .zero, size: bounds) }
        return CGRect(x: point.x - finger.x / scale, y: point.y - finger.y / scale, width: bounds.width / scale, height: bounds.height / scale)
    }

    /// Whether a drag starts a pull to close: one finger only (two are a pinch, even when they move down together), on a
    /// fitted picture whose page is at rest, mostly downward.
    public static func pullBegins(fitted: Bool, pageAtRest: Bool, touches: Int, velocity: CGPoint) -> Bool {
        fitted && pageAtRest && touches == 1 && velocity.y > 0 && velocity.y > abs(velocity.x) * 1.2
    }

    /// Whether a pull goes on: a second finger down or a pinch under way ends it, and the pinch zooms.
    public static func pullGoesOn(touches: Int, pinching: Bool) -> Bool {
        touches <= 1 && !pinching
    }

    /// How far a pull-down to close has gone, 0…1: half the view's height is all the way (the image viewer fades its
    /// backdrop and shrinks the picture with it). An upward drag is 0.
    public static func pullProgress(translation: CGFloat, height: CGFloat) -> CGFloat {
        guard height > 0 else { return 0 }
        return min(1, max(0, translation / (height / 2)))
    }

    /// Whether a pull-down let go here closes: far enough, or a quick flick downward.
    public static func pullCloses(translation: CGFloat, velocity: CGFloat) -> Bool {
        translation > 120 || (translation > 30 && velocity > 700)
    }
}
