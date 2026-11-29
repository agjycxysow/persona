#if DEBUG && (os(iOS) || os(visionOS))
import PersonaKit
import UIKit

extension RuntimeCLI {
    static let imageViewerCommands: [String: Command] = [
        "viewerPaging": { _ in ImagePagingProbe.shared.snapshot() },
        "viewerPagingArmCancel": { args in ImagePagingProbe.shared.armCancel(args["fraction"] as? Double ?? 0.25) },
        "viewerZoom": { _ in ImagePagingProbe.shared.zoom() },
        "viewerStatusBar": { _ in ImagePagingProbe.shared.statusBarOwner() },
    ]
}

/// Test-only observations of the actual UIKit pager. Never sets a recognizer's state or calls its targets manually.
/// Disabling an already-active recognizer asks UIKit to cancel it; the resulting `.cancelled` callback is recorded.
/// The decode gate opens on an actual `.changed` pan, not after a timer, and observes completion and page update.
@MainActor
final class ImagePagingProbe {
    static let shared = ImagePagingProbe()
    private let enabled = UserDefaults.standard.bool(forKey: "showViewerPagingProbe")
    private let gateDecode = UserDefaults.standard.bool(forKey: "showViewerDecodeDuringPan")
    private weak var pager: PagerScrollView?
    private var events: [[String: Any]] = []
    private var gesture = 0
    private var gestureStart: CGFloat = 0
    private var cancelFraction: CGFloat?
    private var waiting: CheckedContinuation<Void, Never>?
    private var gateOpened = false
    private var waitingPage: Int?

    func attach(_ pager: PagerScrollView) {
        guard enabled else { return }
        self.pager = pager
    }

    func armCancel(_ fraction: Double) -> [String: Any] {
        guard enabled, let pager, fraction > 0, fraction < 1 else { return ["ok": false, "error": "no pager or invalid fraction"] }
        pager.panGestureRecognizer.isEnabled = true
        cancelFraction = CGFloat(fraction)
        return ["armed": true, "gesture": gesture + 1]
    }

    func pan(_ recognizer: UIPanGestureRecognizer) {
        guard enabled, let pager else { return }
        if recognizer.state == .began {
            gesture += 1
            gestureStart = pager.contentOffset.x
        }
        record("pan")
        if recognizer.state == .changed, pager.isDragging {
            if !gateOpened, waiting != nil {
                gateOpened = true
                record("decode-gate-open", page: waitingPage)
                let continuation = waiting
                waiting = nil
                continuation?.resume()
            }
            if let fraction = cancelFraction, abs(pager.contentOffset.x - gestureStart) >= pager.bounds.width * fraction {
                cancelFraction = nil
                record("cancel-request")
                // UIKit transitions a real began/changed recognizer to cancelled. Do not fabricate events.
                recognizer.isEnabled = false
            }
        }
    }

    /// The next portrait fixture is held before entering the real decoder. Thumbnail decoding is a separate path.
    func beforeDecode(_ page: Int) async {
        guard enabled, gateDecode, page == 2, !gateOpened else { return }
        waitingPage = page
        record("decode-wait", page: page)
        await withCheckedContinuation { waiting = $0 }
        record("decode-start", page: page)
    }

    func decoded(_ page: Int, image: UIImage?) {
        guard enabled, gateDecode, page == 2 else { return }
        record(image == nil ? "decode-failed" : "decode-complete", page: page)
    }

    func updated(_ incoming: [Int: UIImage], previous: [Int: UIImage]) {
        guard enabled, gateDecode else { return }
        for (page, image) in incoming where previous[page] !== image { record("image-update", page: page) }
    }

    func terminalAction() {
        guard enabled else { return }
        record("settle-request")
    }

    func settled(_ page: Int) {
        guard enabled else { return }
        record("settled", page: page)
    }

    private func record(_ event: String, page: Int? = nil) {
        guard let pager else { return }
        var row: [String: Any] = [
            "sequence": events.count, "gesture": gesture, "event": event,
            "state": Self.state(pager.panGestureRecognizer.state), "dragging": pager.isDragging,
            "tracking": pager.isTracking, "decelerating": pager.isDecelerating,
            "offset": Double(pager.contentOffset.x), "width": Double(pager.bounds.width),
        ]
        if let page { row["page"] = page }
        events.append(row)
    }

    func snapshot() -> [String: Any] {
        guard enabled, let pager else { return ["ok": false, "error": "viewer paging probe disabled or no viewer"] }
        let nearest = PagerMath.nearestPage(offset: pager.contentOffset.x, width: pager.bounds.width, count: pager.testPageCount)
        let offset = PagerMath.offset(page: nearest, width: pager.bounds.width, count: pager.testPageCount)
        return [
            "events": events, "gesture": gesture, "offset": Double(pager.contentOffset.x),
            "alignmentError": Double(abs(pager.contentOffset.x - offset)), "page": nearest,
            "dragging": pager.isDragging, "decelerating": pager.isDecelerating,
            "state": Self.state(pager.panGestureRecognizer.state),
            "appearance": pager.traitCollection.userInterfaceStyle == .dark ? "dark" : "light",
            "decodeWaiting": waiting != nil,
        ]
    }

    /// The page on screen's zoom (#18225): its scale, where the picture is in the window now, what the viewer says
    /// covers the page's edges (`obscured`), and `limits`: how far each edge of the picture is from the matching edge of
    /// the page once scrolled all the way that way (a zoomed picture bigger than the uncovered part: `obscured`; a
    /// fitted one: centered).
    func zoom() -> [String: Any] {
        guard enabled, let pager else {
            let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
            return ["ok": false, "error": "viewer paging probe disabled or no viewer",
                    "statusBarHidden": scene?.statusBarManager?.isStatusBarHidden ?? false]
        }
        let page = PagerMath.nearestPage(offset: pager.contentOffset.x, width: pager.bounds.width, count: pager.testPageCount)
        guard let z = pager.testZoom(page: page) else { return ["ok": false, "error": "no picture on page \(page)", "page": page] }
        let inset = z.adjustedContentInset
        let frame = z.imageView.frame
        let window = z.imageView.convert(z.imageView.bounds, to: nil)
        let minX = -inset.left, minY = -inset.top
        let maxX = max(minX, z.contentSize.width + inset.right - z.bounds.width)
        let maxY = max(minY, z.contentSize.height + inset.bottom - z.bounds.height)
        func rect(_ r: CGRect) -> [Double] { [r.minX, r.minY, r.width, r.height].map { Double($0) } }
        func edges(_ i: ZoomInsets) -> [String: Double] {
            ["top": Double(i.top), "left": Double(i.left), "bottom": Double(i.bottom), "right": Double(i.right)]
        }
        let safe = z.window?.safeAreaInsets ?? .zero
        return [
            "ok": true, "page": page, "zoomScale": Double(z.zoomScale), "minimumZoomScale": Double(z.minimumZoomScale),
            "maximumZoomScale": Double(z.maximumZoomScale), "fitted": z.isFitted,
            "bounds": rect(z.bounds), "contentSize": [Double(z.contentSize.width), Double(z.contentSize.height)],
            "contentInset": [inset.top, inset.left, inset.bottom, inset.right].map { Double($0) },
            "contentOffset": [Double(z.contentOffset.x), Double(z.contentOffset.y)],
            "imageFrame": rect(frame), "imageInWindow": rect(window), "pageInWindow": rect(z.convert(z.bounds, to: nil)),
            "transform": [z.imageView.transform.a, z.imageView.transform.b, z.imageView.transform.c, z.imageView.transform.d,
                          z.imageView.transform.tx, z.imageView.transform.ty].map { Double($0) },
            "dragging": z.isDragging, "decelerating": z.isDecelerating, "zooming": z.isZooming, "zoomBouncing": z.isZoomBouncing,
            "obscured": edges(z.obscured),
            "safeArea": edges(ZoomInsets(top: safe.top, left: safe.left, bottom: safe.bottom, right: safe.right)),
            "statusBarHidden": z.window?.windowScene?.statusBarManager?.isStatusBarHidden ?? false,
            "limits": edges(ZoomInsets(top: frame.minY - minY, left: frame.minX - minX,
                                       bottom: maxY + z.bounds.height - frame.maxY, right: maxX + z.bounds.width - frame.maxX)),
        ]
    }

    /// Who decides the status bar over the viewer (`viewerStatusBar`): the controller the pager is in, the one
    /// presented, the window's chain of presented controllers, and every window of the scene with its controller's answer.
    func statusBarOwner() -> [String: Any] {
        #if os(iOS)
        guard enabled, let view = pager else { return ["ok": false, "error": "viewer paging probe disabled or no viewer"] }
        return Self.statusBarOwner(view)
        #else
        return ["ok": false, "error": "no status bar here"]
        #endif
    }

    #if os(iOS)

    private static func statusBarOwner(_ view: UIView) -> [String: Any] {
        var responder: UIResponder? = view
        while let r = responder, !(r is UIViewController) { responder = r.next }
        guard var vc = responder as? UIViewController else { return [:] }
        let own = String(describing: type(of: vc))
        while let parent = vc.parent { vc = parent }
        var chain: [String] = []
        var top = view.window?.rootViewController
        while let t = top {
            chain.append("\(type(of: t)) style=\(t.modalPresentationStyle.rawValue) captures=\(t.modalPresentationCapturesStatusBarAppearance) hidden=\(t.prefersStatusBarHidden)")
            top = t.presentedViewController
        }
        let windows = (view.window?.windowScene?.windows ?? []).map { w in
            "level=\(w.windowLevel.rawValue) hidden=\(w.isHidden) key=\(w.isKeyWindow) root=\(w.rootViewController.map { String(describing: type(of: $0)).prefix(40) } ?? "nil") prefersHidden=\(w.rootViewController?.prefersStatusBarHidden ?? false) \(String(describing: type(of: w)))"
        }
        return ["own": own, "presented": String(describing: type(of: vc)), "style": vc.modalPresentationStyle.rawValue, "windows": windows,
                "captures": vc.modalPresentationCapturesStatusBarAppearance, "prefersHidden": vc.prefersStatusBarHidden,
                "presenting": vc.presentingViewController.map { String(describing: type(of: $0)) } ?? "none", "chain": chain]
    }
    #endif

    private static func state(_ state: UIGestureRecognizer.State) -> String {
        switch state {
        case .possible: "possible"
        case .began: "began"
        case .changed: "changed"
        case .ended: "ended"
        case .cancelled: "cancelled"
        case .failed: "failed"
        @unknown default: "unknown"
        }
    }
}
#endif
