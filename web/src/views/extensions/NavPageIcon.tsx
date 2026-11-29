// Unified monochrome icon renderer for nav_page entries across the sidebar, icon rail, drawer grid,
// More menu, extension page header, Settings › Sidebar pages, and ⌘K (#18267).
// Renders the semantic <Icon /> glyph directly when `navIconUrl` is absent (zero extra DOM or chunk
// overhead). When `navIconUrl` is present, lazily loads `extension-logo.ts` (keeping FIRST_SCREEN_BUDGET
// untouched on cold loads without extension template icons), fetches and decodes the alpha-mask template
// PNG via the shared bounded LRU blob cache, and renders a monochrome CSS mask-image glyph filled with
// `currentColor` so theme ink tokens and Colored sidebar icon tint (`pageIconStyle`, #10822) inherit
// naturally. Never renders a full-color <img> bitmap in navigation chrome.
import { useEffect, useRef, useState, useSyncExternalStore, type CSSProperties, type ReactNode, type RefObject } from "react";
import { credentialOwner, subscribeCredentialOwner } from "../../lib/api";
import { defaultManager, managerHeaderFor, onDefaultManager, useChosenManager } from "../../lib/manager-choice";
import { Icon, type IconName } from "../../ui/icons";

type ExtensionLogoModule = typeof import("../../lib/extension-logo");

const NAV_ICON_API_PATH = /^\/extensions\/[A-Za-z0-9_-]{1,64}\/-\/nav-icon\?v=[A-Za-z0-9_.~%+\-]+$/;
const subscribeDefault = (listener: () => void) => onDefaultManager(listener);

let cachedLogoModule: ExtensionLogoModule | null = null;
let loadingLogoModule: Promise<ExtensionLogoModule> | null = null;

function loadLogoModule(): Promise<ExtensionLogoModule> {
  return (loadingLogoModule ??= import("../../lib/extension-logo").then(
    (m) => (cachedLogoModule = m),
    (err) => {
      loadingLogoModule = null;
      throw err;
    },
  ));
}

function decodeTemplateMask(src: string, onReady: () => void, onFail: () => void): () => void {
  if (typeof Image === "undefined") {
    onReady();
    return () => {};
  }
  let settled = false;
  const img = new Image();
  img.decoding = "async";
  img.referrerPolicy = "no-referrer";
  img.onload = () => {
    if (settled) return;
    settled = true;
    if (img.naturalWidth > 0 && img.naturalHeight > 0) onReady();
    else onFail();
  };
  img.onerror = () => {
    if (settled) return;
    settled = true;
    onFail();
  };
  img.src = src;
  return () => {
    settled = true;
    img.onload = null;
    img.onerror = null;
  };
}

function HubNavTemplateIcon({
  loader,
  path,
  manager,
  host,
  maskSize,
  fallback,
}: {
  loader: ExtensionLogoModule;
  path: string;
  manager?: string;
  host: RefObject<HTMLSpanElement | null>;
  maskSize: number;
  fallback: ReactNode;
}) {
  const [readySrc, setReadySrc] = useState<string | null>(null);
  useEffect(() => {
    let active = true;
    let objectURL: string | undefined;
    let cancelDecode: (() => void) | undefined;
    let request: ReturnType<ExtensionLogoModule["acquireExtensionLogo"]> | undefined;
    const start = () => {
      if (!active || request) return;
      request = loader.acquireExtensionLogo(path, manager);
      request.promise
        .then((blob) => {
          if (!active) return;
          const nextUrl = URL.createObjectURL(blob);
          objectURL = nextUrl;
          cancelDecode = decodeTemplateMask(
            nextUrl,
            () => {
              if (active) setReadySrc(nextUrl);
            },
            () => {
              if (objectURL === nextUrl) {
                URL.revokeObjectURL(nextUrl);
                objectURL = undefined;
              }
            },
          );
        })
        .catch(() => {
          // Keep the semantic fallback icon when the template PNG is unavailable or invalid.
        });
    };
    let observer: IntersectionObserver | undefined;
    if (typeof IntersectionObserver !== "undefined" && host.current) {
      observer = new IntersectionObserver((entries) => {
        if (entries.some((entry) => entry.isIntersecting)) {
          observer?.disconnect();
          start();
        }
      });
      observer.observe(host.current);
    } else {
      start();
    }
    return () => {
      active = false;
      observer?.disconnect();
      cancelDecode?.();
      request?.release();
      if (objectURL) URL.revokeObjectURL(objectURL);
    };
  }, [loader, path, manager, host]);

  if (!readySrc) return <>{fallback}</>;
  const maskUrl = `url("${readySrc}")`;
  const maskStyle: CSSProperties = {
    width: maskSize,
    height: maskSize,
    WebkitMaskImage: maskUrl,
    maskImage: maskUrl,
    WebkitMaskRepeat: "no-repeat",
    maskRepeat: "no-repeat",
    WebkitMaskPosition: "center",
    maskPosition: "center",
    WebkitMaskSize: "contain",
    maskSize: "contain",
    backgroundColor: "currentColor",
  };
  return <span aria-hidden="true" data-nav-template-icon className="block shrink-0" style={maskStyle} />;
}

function DeferredNavTemplateIcon({
  url,
  manager,
  maskSize,
  fallback,
}: {
  url: string;
  manager?: string;
  maskSize: number;
  fallback: ReactNode;
}) {
  const [loader, setLoader] = useState<ExtensionLogoModule | null>(() => cachedLogoModule);
  useEffect(() => {
    if (loader) return;
    let live = true;
    void loadLogoModule().then(
      (loaded) => {
        if (live) setLoader(loaded);
      },
      () => {}, // Chunk load failed: keep the semantic fallback glyph without breaking navigation.
    );
    return () => {
      live = false;
    };
  }, [loader]);

  const owner = useSyncExternalStore(subscribeCredentialOwner, credentialOwner, () => "offline");
  useChosenManager();
  const fallbackOwner = useSyncExternalStore(subscribeDefault, defaultManager, () => "");
  const source = loader ? loader.extensionLogoSource(url) : null;
  const navPath = source?.path && NAV_ICON_API_PATH.test(source.path) ? source.path : null;
  const resolvedManager = (manager ?? (navPath ? managerHeaderFor(navPath) : undefined)) || fallbackOwner;
  const host = useRef<HTMLSpanElement>(null);

  return (
    <span ref={host} className="flex shrink-0 items-center justify-center">
      {loader && navPath ? (
        <HubNavTemplateIcon
          key={`${owner}:${resolvedManager}:${navPath}`}
          loader={loader}
          path={navPath}
          manager={resolvedManager}
          host={host}
          maskSize={maskSize}
          fallback={fallback}
        />
      ) : (
        fallback
      )}
    </span>
  );
}

export interface NavPageIconProps {
  icon: IconName;
  navIconUrl?: string;
  /** Default manager ("") for default-manager nav_page entries; pass an explicit manager if scoped elsewhere. */
  manager?: string;
  /** Fallback semantic <Icon /> pixel size. */
  size: number;
  /** Optical pixel size for the monochrome template glyph (defaults to `size`). */
  templateSize?: number;
  stroke?: number;
  /** Optional class applied to the semantic glyph when rendered directly. */
  className?: string;
}

export function NavPageIcon({ icon, navIconUrl, manager = "", size, templateSize, stroke, className }: NavPageIconProps) {
  const glyph = <Icon name={icon} size={size} stroke={stroke} className={className} />;
  const url = navIconUrl?.trim();
  if (!url) return glyph;
  return <DeferredNavTemplateIcon url={url} manager={manager} maskSize={templateSize ?? size} fallback={glyph} />;
}
