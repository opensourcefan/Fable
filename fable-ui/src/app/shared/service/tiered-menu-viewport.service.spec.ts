import {TestBed} from '@angular/core/testing';
import {afterEach, describe, expect, it} from 'vitest';
import {
  clampTieredMenuOverlayToViewport,
  TieredMenuViewportService,
} from './tiered-menu-viewport.service';

function mockRect(
  el: HTMLElement,
  rect: {left: number; top: number; width: number; height: number}
): void {
  el.getBoundingClientRect = () => ({
    left: rect.left,
    top: rect.top,
    width: rect.width,
    height: rect.height,
    right: rect.left + rect.width,
    bottom: rect.top + rect.height,
    x: rect.left,
    y: rect.top,
    toJSON: () => ({}),
  });
}

describe('TieredMenuViewportService & clampTieredMenuOverlayToViewport', () => {
  afterEach(() => {
    document.querySelectorAll('.p-tieredmenu-overlay').forEach(el => el.remove());
  });

  it('clamps desktop root overlay and nested flyout submenu inside viewport without clipping overflow', () => {
    const overlay = document.createElement('div');
    overlay.className = 'p-tieredmenu p-tieredmenu-overlay';
    overlay.style.top = '560px';
    overlay.style.insetInlineStart = '900px';

    const parentItem = document.createElement('li');
    parentItem.className = 'p-tieredmenu-item';
    const submenu = document.createElement('ul');
    submenu.className = 'p-tieredmenu-submenu';
    submenu.style.top = '0px';
    submenu.style.insetInlineStart = '100%';
    parentItem.appendChild(submenu);
    overlay.appendChild(parentItem);
    document.body.appendChild(overlay);

    // Root overflows bottom (560 + 260 = 820 > 792); submenu overflows bottom (700 + 250 = 950) and right (1100 + 220 = 1320 > 1192)
    mockRect(overlay, {left: 900, top: 560, width: 200, height: 260});
    mockRect(parentItem, {left: 900, top: 700, width: 200, height: 36});
    mockRect(submenu, {left: 1100, top: 700, width: 220, height: 250});

    clampTieredMenuOverlayToViewport(overlay, {width: 1200, height: 800});

    // Root shifted up by 28px (820 -> 792) and keeps overflow visible so flyouts are not clipped
    expect(overlay.style.top).toBe('532px');
    expect(overlay.style.overflowY).toBe('');

    // Submenu shifted upward relative to parent item (792 - 950 = -158px) and flipped to left (-220px)
    expect(submenu.style.top).toBe('-158px');
    expect(submenu.style.insetInlineStart).toBe('-220px');
  });

  it('caps tall leaf desktop submenus to viewport height with internal scroll', () => {
    const overlay = document.createElement('div');
    overlay.className = 'p-tieredmenu p-tieredmenu-overlay';
    overlay.style.top = '100px';

    const parentItem = document.createElement('li');
    const submenu = document.createElement('ul');
    submenu.className = 'p-tieredmenu-submenu';
    Object.defineProperty(submenu, 'scrollHeight', {value: 900, configurable: true});
    parentItem.appendChild(submenu);
    overlay.appendChild(parentItem);
    document.body.appendChild(overlay);

    mockRect(overlay, {left: 100, top: 100, width: 200, height: 240});
    mockRect(parentItem, {left: 100, top: 140, width: 200, height: 36});
    mockRect(submenu, {left: 300, top: 140, width: 220, height: 584});

    clampTieredMenuOverlayToViewport(overlay, {width: 1200, height: 600});

    expect(submenu.style.maxHeight).toBe('584px');
    expect(submenu.style.overflowY).toBe('auto');
    expect(submenu.style.overscrollBehavior).toBe('contain');
    // 140 + 584 = 724 > 592 -> shifts up by -132px to sit cleanly at top=8px
    expect(submenu.style.top).toBe('-132px');
  });

  it('shifts mobile/tablet accordion overlay upward and enables internal scroll when expanded submenu overflows', () => {
    const overlay = document.createElement('div');
    overlay.className = 'p-tieredmenu p-tieredmenu-overlay p-tieredmenu-mobile';
    overlay.style.top = '450px';
    overlay.style.insetInlineStart = '40px';
    Object.defineProperty(overlay, 'scrollHeight', {value: 680, configurable: true});
    document.body.appendChild(overlay);

    mockRect(overlay, {left: 40, top: 450, width: 240, height: 624});

    clampTieredMenuOverlayToViewport(overlay, {width: 800, height: 640});

    expect(overlay.style.maxHeight).toBe('624px');
    expect(overlay.style.overflowY).toBe('auto');
    expect(overlay.style.overscrollBehavior).toBe('contain');
    // 450 + 624 = 1074 > 632 -> shifts up to top=8px (450 - 442 = 8px)
    expect(overlay.style.top).toBe('8px');
  });

  it('tracks overlays added to body and cleanly untracks them when removed', async () => {
    const service = TestBed.inject(TieredMenuViewportService);
    service.initialize();

    const overlay = document.createElement('div');
    overlay.className = 'p-tieredmenu-overlay';
    overlay.style.top = '700px';
    mockRect(overlay, {left: 50, top: 700, width: 200, height: 200});

    document.body.appendChild(overlay);
    await new Promise(resolve => setTimeout(resolve, 40));

    const tracked = (service as unknown as {trackedOverlays: Map<HTMLElement, unknown>}).trackedOverlays;
    expect(tracked.has(overlay)).toBe(true);

    overlay.remove();
    await new Promise(resolve => setTimeout(resolve, 20));
    expect(tracked.has(overlay)).toBe(false);

    service.destroy();
  });
});
