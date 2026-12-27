import {DOCUMENT} from '@angular/common';
import {inject, Injectable, NgZone} from '@angular/core';

export interface TieredMenuViewportBounds {
  width: number;
  height: number;
  offsetTop?: number;
  offsetLeft?: number;
  scrollX?: number;
  scrollY?: number;
}

const VIEWPORT_GUTTER_PX = 8;
const MIN_CLAMPED_HEIGHT_PX = 120;

export function getCurrentViewportBounds(win: Window = window): TieredMenuViewportBounds {
  const vv = win.visualViewport;
  return {
    width: vv?.width ?? win.innerWidth,
    height: vv?.height ?? win.innerHeight,
    offsetTop: vv?.offsetTop ?? 0,
    offsetLeft: vv?.offsetLeft ?? 0,
    scrollX: win.scrollX ?? 0,
    scrollY: win.scrollY ?? 0,
  };
}

/**
 * Clamps an open PrimeNG `.p-tieredmenu-overlay` and any visible nested
 * `.p-tieredmenu-submenu` elements inside the current viewport bounds.
 *
 * - In accordion mode (`.p-tieredmenu-mobile`, <=960px), submenus expand inline,
 *   so we shift the root overlay upward and cap `maxHeight` with `overflowY: auto`
 *   when the expanded height exceeds the viewport.
 * - In desktop flyout mode (>960px), we keep `overflow` visible on the root overlay
 *   (so child flyouts are never clipped horizontally) and clamp each visible submenu
 *   individually along both axes.
 */
export function clampTieredMenuOverlayToViewport(
  overlay: HTMLElement,
  viewport: TieredMenuViewportBounds = getCurrentViewportBounds()
): void {
  const vpTop = viewport.offsetTop ?? 0;
  const vpLeft = viewport.offsetLeft ?? 0;
  const scrollX = viewport.scrollX ?? 0;
  const scrollY = viewport.scrollY ?? 0;

  const minTop = vpTop + VIEWPORT_GUTTER_PX;
  const maxBottom = vpTop + viewport.height - VIEWPORT_GUTTER_PX;
  const maxAllowedHeight = Math.max(MIN_CLAMPED_HEIGHT_PX, viewport.height - VIEWPORT_GUTTER_PX * 2);
  const minLeft = vpLeft + VIEWPORT_GUTTER_PX;
  const maxRight = vpLeft + viewport.width - VIEWPORT_GUTTER_PX;

  const isMobileAccordion = overlay.classList.contains('p-tieredmenu-mobile');

  if (isMobileAccordion) {
    const naturalHeight = Math.max(overlay.scrollHeight, overlay.getBoundingClientRect().height);
    if (naturalHeight > maxAllowedHeight) {
      overlay.style.maxHeight = `${Math.floor(maxAllowedHeight)}px`;
      overlay.style.overflowY = 'auto';
      overlay.style.overscrollBehavior = 'contain';
    } else {
      overlay.style.maxHeight = '';
      overlay.style.overflowY = '';
    }
  } else {
    // Keep overflow visible on desktop root overlays so absolute flyout submenus are never clipped.
    overlay.style.maxHeight = '';
    overlay.style.overflowY = '';
  }

  // Clamp root overlay vertically and horizontally.
  const rootRect = overlay.getBoundingClientRect();
  if (rootRect.width > 0 || rootRect.height > 0) {
    let deltaY = 0;
    if (rootRect.bottom > maxBottom) {
      deltaY = maxBottom - rootRect.bottom;
    }
    if (rootRect.top + deltaY < minTop) {
      deltaY = minTop - rootRect.top;
    }
    if (Math.abs(deltaY) >= 0.5) {
      const currentTop = parseStylePx(overlay.style.top, rootRect.top + scrollY);
      overlay.style.top = `${Math.round(currentTop + deltaY)}px`;
    }

    let deltaX = 0;
    if (rootRect.right > maxRight) {
      deltaX = maxRight - rootRect.right;
    }
    if (rootRect.left + deltaX < minLeft) {
      deltaX = minLeft - rootRect.left;
    }
    if (Math.abs(deltaX) >= 0.5) {
      const currentLeft = parseStylePx(overlay.style.insetInlineStart || overlay.style.left, rootRect.left + scrollX);
      overlay.style.insetInlineStart = `${Math.round(currentLeft + deltaX)}px`;
    }
  }

  if (isMobileAccordion) {
    return;
  }

  // Desktop flyout mode: clamp every visible submenu in DOM order (parent before nested child).
  const submenus = Array.from(overlay.querySelectorAll<HTMLElement>('.p-tieredmenu-submenu'));
  for (const submenu of submenus) {
    if (!isSubmenuVisible(submenu)) {
      continue;
    }

    const hasNestedSubmenu = !!submenu.querySelector('.p-tieredmenu-submenu');
    submenu.style.bottom = 'auto';

    const naturalSubHeight = Math.max(submenu.scrollHeight, submenu.getBoundingClientRect().height);
    if (!hasNestedSubmenu && naturalSubHeight > maxAllowedHeight) {
      submenu.style.maxHeight = `${Math.floor(maxAllowedHeight)}px`;
      submenu.style.overflowY = 'auto';
      submenu.style.overscrollBehavior = 'contain';
    } else if (!hasNestedSubmenu) {
      submenu.style.maxHeight = '';
      submenu.style.overflowY = '';
    }

    const subRect = submenu.getBoundingClientRect();
    if (subRect.width === 0 && subRect.height === 0) {
      continue;
    }

    const parentEl = submenu.parentElement;
    const parentRect = parentEl?.getBoundingClientRect();

    let subDeltaY = 0;
    if (subRect.bottom > maxBottom) {
      subDeltaY = maxBottom - subRect.bottom;
    }
    if (subRect.top + subDeltaY < minTop) {
      subDeltaY = minTop - subRect.top;
    }
    if (Math.abs(subDeltaY) >= 0.5) {
      const currentRelTop = parentRect
        ? (subRect.top - parentRect.top)
        : parseStylePx(submenu.style.top, 0);
      submenu.style.top = `${Math.round(currentRelTop + subDeltaY)}px`;
    }

    if (parentRect) {
      if (subRect.right > maxRight) {
        const flipLeftEdge = parentRect.left - subRect.width;
        if (flipLeftEdge >= minLeft) {
          submenu.style.insetInlineStart = `${-Math.round(subRect.width)}px`;
        } else {
          const clampedLeft = Math.max(minLeft, maxRight - subRect.width);
          submenu.style.insetInlineStart = `${Math.round(clampedLeft - parentRect.left)}px`;
        }
      } else if (subRect.left < minLeft) {
        submenu.style.insetInlineStart = `${Math.round(minLeft - parentRect.left)}px`;
      }
    }
  }
}

function isSubmenuVisible(el: HTMLElement): boolean {
  if (el.style.display === 'none' || el.hidden) {
    return false;
  }
  const style = typeof getComputedStyle === 'function' ? getComputedStyle(el) : null;
  if (style && (style.display === 'none' || style.visibility === 'hidden')) {
    return false;
  }
  return true;
}

function parseStylePx(value: string | null | undefined, fallback: number): number {
  if (!value) {
    return fallback;
  }
  const parsed = parseFloat(value);
  return Number.isFinite(parsed) ? parsed : fallback;
}

interface TrackedOverlay {
  mutationObserver: MutationObserver;
  resizeObserver?: ResizeObserver;
  rafId: number | null;
  followUpRafId: number | null;
}

@Injectable({providedIn: 'root'})
export class TieredMenuViewportService {
  private readonly document = inject(DOCUMENT);
  private readonly ngZone = inject(NgZone);

  private bodyObserver: MutationObserver | null = null;
  private readonly trackedOverlays = new Map<HTMLElement, TrackedOverlay>();
  private isClamping = false;
  private initialized = false;

  private readonly onViewportResize = () => {
    for (const overlay of this.trackedOverlays.keys()) {
      this.scheduleClamp(overlay, false);
    }
  };

  initialize(): void {
    if (this.initialized || typeof MutationObserver === 'undefined' || !this.document?.body) {
      return;
    }
    this.initialized = true;

    this.ngZone.runOutsideAngular(() => {
      this.bodyObserver = new MutationObserver(mutations => {
        for (const mutation of mutations) {
          mutation.addedNodes.forEach(node => {
            if (node instanceof HTMLElement && node.classList.contains('p-tieredmenu-overlay')) {
              this.trackOverlay(node);
            }
          });
          mutation.removedNodes.forEach(node => {
            if (node instanceof HTMLElement && this.trackedOverlays.has(node)) {
              this.untrackOverlay(node);
            }
          });
        }
      });

      this.bodyObserver.observe(this.document.body, {childList: true});

      // Track any overlay already present in the DOM.
      this.document.body
        .querySelectorAll<HTMLElement>(':scope > .p-tieredmenu-overlay')
        .forEach(overlay => this.trackOverlay(overlay));

      window.addEventListener('resize', this.onViewportResize, {passive: true});
      window.visualViewport?.addEventListener('resize', this.onViewportResize, {passive: true});
    });
  }

  destroy(): void {
    if (!this.initialized) {
      return;
    }
    this.initialized = false;
    this.bodyObserver?.disconnect();
    this.bodyObserver = null;

    for (const overlay of Array.from(this.trackedOverlays.keys())) {
      this.untrackOverlay(overlay);
    }

    window.removeEventListener('resize', this.onViewportResize);
    window.visualViewport?.removeEventListener('resize', this.onViewportResize);
  }

  private trackOverlay(overlay: HTMLElement): void {
    if (this.trackedOverlays.has(overlay)) {
      return;
    }

    const mutationObserver = new MutationObserver(() => {
      if (this.isClamping) {
        return;
      }
      this.scheduleClamp(overlay, true);
    });
    mutationObserver.observe(overlay, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: ['class'],
    });

    let resizeObserver: ResizeObserver | undefined;
    if (typeof ResizeObserver !== 'undefined') {
      resizeObserver = new ResizeObserver(() => {
        if (this.isClamping) {
          return;
        }
        this.scheduleClamp(overlay, false);
      });
      resizeObserver.observe(overlay);
    }

    this.trackedOverlays.set(overlay, {
      mutationObserver,
      resizeObserver,
      rafId: null,
      followUpRafId: null,
    });

    // Run a two-frame clamp so PrimeNG's onOverlayBeforeEnter / nestedPosition settles first.
    this.scheduleClamp(overlay, true);
  }

  private untrackOverlay(overlay: HTMLElement): void {
    const tracked = this.trackedOverlays.get(overlay);
    if (!tracked) {
      return;
    }
    tracked.mutationObserver.disconnect();
    tracked.resizeObserver?.disconnect();
    if (tracked.rafId !== null) {
      cancelAnimationFrame(tracked.rafId);
    }
    if (tracked.followUpRafId !== null) {
      cancelAnimationFrame(tracked.followUpRafId);
    }
    this.trackedOverlays.delete(overlay);
  }

  private scheduleClamp(overlay: HTMLElement, withFollowUpFrame: boolean): void {
    const tracked = this.trackedOverlays.get(overlay);
    if (!tracked) {
      return;
    }

    if (tracked.rafId !== null) {
      cancelAnimationFrame(tracked.rafId);
    }
    if (tracked.followUpRafId !== null) {
      cancelAnimationFrame(tracked.followUpRafId);
      tracked.followUpRafId = null;
    }

    tracked.rafId = requestAnimationFrame(() => {
      tracked.rafId = null;
      this.runClamp(overlay);
      if (withFollowUpFrame && this.trackedOverlays.has(overlay)) {
        tracked.followUpRafId = requestAnimationFrame(() => {
          tracked.followUpRafId = null;
          this.runClamp(overlay);
        });
      }
    });
  }

  private runClamp(overlay: HTMLElement): void {
    if (!overlay.isConnected) {
      this.untrackOverlay(overlay);
      return;
    }
    this.isClamping = true;
    try {
      clampTieredMenuOverlayToViewport(overlay);
    } finally {
      this.isClamping = false;
    }
  }
}
