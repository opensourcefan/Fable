import {TestBed} from '@angular/core/testing';
import {afterEach, describe, expect, it, vi} from 'vitest';
import {ReaderAnnotationService} from '../features/annotations/annotation-renderer.service';
import {ReaderEventService} from './event.service';

describe('ReaderEventService lifecycle', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it('removes window message listener on destroy and does not duplicate handlers across EPUB opens', () => {
    vi.useFakeTimers();
    TestBed.configureTestingModule({
      providers: [
        ReaderEventService,
        {provide: ReaderAnnotationService, useValue: {}},
      ],
    });
    const service = TestBed.inject(ReaderEventService);

    const emitted: string[] = [];
    const sub = service.events$.subscribe((ev) => emitted.push(ev.type));

    const view = {
      addEventListener: vi.fn(),
      getBoundingClientRect: () => ({left: 0, width: 1000}),
    };
    const callbacks = {
      prev: vi.fn(),
      next: vi.fn(),
      getCFI: vi.fn(() => null),
      getContents: vi.fn(() => []),
    };

    service.initialize(view as never, callbacks);
    window.dispatchEvent(new MessageEvent('message', {data: {type: 'iframe-click', clientX: 500, clientY: 500}}));
    vi.advanceTimersByTime(350);
    expect(emitted).toEqual(['middle-single-tap']);

    service.destroy();
    window.dispatchEvent(new MessageEvent('message', {data: {type: 'iframe-click', clientX: 500, clientY: 500}}));
    vi.advanceTimersByTime(350);
    expect(emitted).toEqual(['middle-single-tap']);

    service.initialize(view as never, callbacks);
    window.dispatchEvent(new MessageEvent('message', {data: {type: 'iframe-click', clientX: 500, clientY: 500}}));
    vi.advanceTimersByTime(350);
    expect(emitted).toEqual(['middle-single-tap', 'middle-single-tap']);

    sub.unsubscribe();
    service.destroy();
  });
});
