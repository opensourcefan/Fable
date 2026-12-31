import {readFileSync} from 'node:fs';
import {join} from 'node:path';
import {ElementRef, SimpleChange} from '@angular/core';
import {ComponentFixture, TestBed} from '@angular/core/testing';
import {of} from 'rxjs';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {ConfirmationService, MessageService} from 'primeng/api';
import {ActivatedRoute, Router} from '@angular/router';
import {TranslocoService} from '@jsverse/transloco';
import {BookCardComponent} from './book-card.component';
import {Book, IsbnDiscoveryStatus} from '../../../model/book.model';
import {BookService} from '../../../service/book.service';
import {BookFileService} from '../../../service/book-file.service';
import {BookMetadataManageService} from '../../../service/book-metadata-manage.service';
import {UserService} from '../../../../settings/user-management/user.service';
import {EmailService} from '../../../../settings/email-v2/email.service';
import {UrlHelperService} from '../../../../../shared/service/url-helper.service';
import {BookDialogHelperService} from '../book-dialog-helper.service';
import {TaskHelperService} from '../../../../settings/task-management/task-helper.service';
import {BookNavigationService} from '../../../service/book-navigation.service';
import {AppSettingsService} from '../../../../../shared/service/app-settings.service';
import {ReadStatusHelper} from '../../../helpers/read-status.helper';
import {MobileUxService} from '../../../../../core/services/mobile-ux.service';
import {BookSelectionService} from '../book-selection.service';
import {FailureNotificationService} from '../../../../../shared/service/failure-notification.service';
import {DialogLauncherService} from '../../../../../shared/services/dialog-launcher.service';
import {ComicPanelFlowService} from '../../../../../shared/service/comic-panel-flow.service';

function createBook(overrides: Partial<Book>): Book {
  return {
    id: overrides.id ?? 1,
    libraryId: overrides.libraryId ?? 1,
    libraryName: overrides.libraryName ?? 'Library',
    ...overrides,
  } as Book;
}

describe('BookCardComponent', () => {
  let bookServiceMock: {
    updateBookReadStatus: ReturnType<typeof vi.fn>;
    readBook: ReturnType<typeof vi.fn>;
    getBookByIdFromAPI: ReturnType<typeof vi.fn>;
    resetProgress: ReturnType<typeof vi.fn>;
    patchAiPanelDataInState: ReturnType<typeof vi.fn>;
  };
  let comicPanelFlowMock: {
    scanBooksPanelFlow: ReturnType<typeof vi.fn>;
    deletePanelFlow: ReturnType<typeof vi.fn>;
  };
  let bookDialogHelperMock: {
    openShelfAssignerDialog: ReturnType<typeof vi.fn>;
    openBookTypeAssignerDialog: ReturnType<typeof vi.fn>;
    openCustomSendDialog: ReturnType<typeof vi.fn>;
    openMetadataRefreshDialog: ReturnType<typeof vi.fn>;
    openBookDetailsDialog: ReturnType<typeof vi.fn>;
    openFileMoverDialog: ReturnType<typeof vi.fn>;
  };
  let dialogLauncherMock: {
    openIsbnDiscoveryDialog: ReturnType<typeof vi.fn>;
  };

  afterEach(() => {
    document.querySelectorAll('.book-card-mobile-preview-portal-host').forEach(host => host.remove());
    document.body.style.overflow = '';
    document.body.style.touchAction = '';
    document.documentElement.style.overflow = '';
    document.documentElement.style.touchAction = '';
  });

  beforeEach(async () => {
    document.body.style.overflow = '';
    document.body.style.touchAction = '';
    document.documentElement.style.overflow = '';
    document.documentElement.style.touchAction = '';

    bookServiceMock = {
      updateBookReadStatus: vi.fn(() => of(null)),
      readBook: vi.fn(),
      getBookByIdFromAPI: vi.fn(() => of(null)),
      resetProgress: vi.fn(() => of(null)),
      patchAiPanelDataInState: vi.fn(),
    };
    comicPanelFlowMock = {
      scanBooksPanelFlow: vi.fn(() => of({
        started: true,
        totalEligibleBooks: 1,
        missingBooks: 1,
        alreadyScannedBooks: 0,
        message: 'Started AI panel scan in the background.',
      })),
      deletePanelFlow: vi.fn(() => of(void 0)),
    };
    bookDialogHelperMock = {
      openShelfAssignerDialog: vi.fn(),
      openBookTypeAssignerDialog: vi.fn(),
      openCustomSendDialog: vi.fn(),
      openMetadataRefreshDialog: vi.fn(),
      openBookDetailsDialog: vi.fn(),
      openFileMoverDialog: vi.fn(),
    };
    dialogLauncherMock = {
      openIsbnDiscoveryDialog: vi.fn(),
    };

    Object.defineProperty(window, 'matchMedia', {
      writable: true,
      value: vi.fn().mockImplementation(() => ({
        matches: false,
        media: '',
        onchange: null,
        addListener: vi.fn(),
        removeListener: vi.fn(),
        addEventListener: vi.fn(),
        removeEventListener: vi.fn(),
        dispatchEvent: vi.fn(),
      })),
    });

    await TestBed.configureTestingModule({
      imports: [BookCardComponent],
      providers: [
        { provide: BookService, useValue: bookServiceMock },
        { provide: BookFileService, useValue: {} },
        { provide: BookMetadataManageService, useValue: {} },
        { provide: TaskHelperService, useValue: {} },
        {
          provide: UserService,
          useValue: {
            userState$: of({
              loaded: true,
              user: {
                userSettings: {},
                permissions: {
                  canDownload: false,
                  canDeleteBook: false,
                },
              },
            }),
          },
        },
        { provide: EmailService, useValue: {} },
        { provide: MessageService, useValue: { add: vi.fn() } },
        { provide: Router, useValue: { navigate: vi.fn() } },
        { provide: ActivatedRoute, useValue: {} },
        {
          provide: UrlHelperService,
          useValue: {
            getThumbnailUrl: vi.fn(() => 'thumb'),
            getBookPrimaryReadingUrl: vi.fn(() => '/book/1/read'),
            getAudiobookThumbnailUrl: vi.fn(() => 'audio-thumb'),
            getCoverUrl: vi.fn(() => 'cover'),
            getAudiobookCoverUrl: vi.fn(() => 'audio-cover'),
          },
        },
        { provide: ConfirmationService, useValue: { confirm: vi.fn() } },
        { provide: BookDialogHelperService, useValue: bookDialogHelperMock },
        { provide: BookNavigationService, useValue: {} },
        {
          provide: AppSettingsService,
          useValue: {
            appSettings$: of({diskType: 'LOCAL'}),
            getEnabledMetadataProviderNames: vi.fn(() => ['Google']),
          },
        },
        {provide: DialogLauncherService, useValue: dialogLauncherMock},
        {
          provide: TranslocoService,
          useValue: {
            translate: vi.fn((key: string, params?: Record<string, unknown>) => params?.['title'] ? `${key}:${params['title']}` : key),
            getActiveLang: vi.fn(() => 'en'),
            langChanges$: of('en'),
            _loadDependencies: vi.fn(() => of({})),
            config: {
              reRenderOnLangChange: false,
            },
          },
        },
        {
          provide: ReadStatusHelper,
          useValue: {
            getReadStatusIcon: vi.fn(() => ''),
            getReadStatusClass: vi.fn(() => ''),
            getReadStatusTooltip: vi.fn(() => ''),
            shouldShowStatusIcon: vi.fn(() => true),
          },
        },
        {provide: FailureNotificationService, useValue: {reportSafe: vi.fn()}},
        {provide: ComicPanelFlowService, useValue: comicPanelFlowMock},
      ],
    }).compileComponents();
  });

  function createComponent(): BookCardComponent {
    const fixture = TestBed.createComponent(BookCardComponent);
    return fixture.componentInstance;
  }

  function createFixture(): ComponentFixture<BookCardComponent> {
    return TestBed.createComponent(BookCardComponent);
  }

  function createTouchEvent(x: number, y: number): TouchEvent {
    const touchPoint = [{ clientX: x, clientY: y }] as unknown as TouchList;
    return {
      touches: touchPoint,
      changedTouches: touchPoint,
    } as unknown as TouchEvent;
  }

  it('recomputes the displayed title when showSubtitle changes', () => {
    const component = createComponent();
    component.book = createBook({
      metadata: {
        title: 'Main Title',
        subtitle: 'Subtitle',
      } as Book['metadata'],
      primaryFile: { id: 1, bookId: 1, fileName: 'main-title.cbz', bookType: 'CBX' },
    });
    component.showSubtitle = false;
    component.ngOnInit();

    expect(component.displayTitle).toBe('Main Title');

    component.showSubtitle = true;
    component.ngOnChanges({
      showSubtitle: new SimpleChange(false, true, false),
    });

    expect(component.displayTitle).toBe('Main Title : Subtitle');
  });

  it('emits a single checkbox selection event when toggled', () => {
    const component = createComponent();
    const emitted = vi.fn();

    component.book = createBook({ id: 12 });
    component.index = 4;
    component.isCheckboxEnabled = true;
    component.checkboxClick.subscribe(emitted);

    component.toggleCardSelection(true);

    expect(emitted).toHaveBeenCalledOnce();
    expect(emitted).toHaveBeenCalledWith({
      index: 4,
      book: component.book,
      selected: true,
      shiftKey: false,
    });
  });

  it('emits the book when the interactive title area is activated', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;
    const emitted = vi.fn();

    component.book = createBook({
      id: 22,
      metadata: { title: 'Interactive Mobile Title' } as Book['metadata'],
      primaryFile: { id: 1, bookId: 22, fileName: 'interactive-mobile-title.cbz', bookType: 'CBX' },
    });
    component.titleAreaInteractive = true;
    component.titleAreaActivated.subscribe(emitted);

    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    titleContainer.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    fixture.detectChanges();

    expect(emitted).toHaveBeenCalledOnce();
    expect(emitted).toHaveBeenCalledWith(component.book);
    expect(component.isInlineMobilePreviewOpen).toBe(false);
  });

  it('opens the inline mobile preview on mobile when no external title handler is attached', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;

    component.book = createBook({
      id: 24,
      metadata: {
        title: 'Landscape Mobile Title',
        subtitle: 'Issue One',
      } as Book['metadata'],
      primaryFile: { id: 1, bookId: 24, fileName: 'landscape-mobile-title.cbz', bookType: 'CBX' },
    });
    component.screenWidth = 915;
    component.screenHeight = 412;
    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    expect(titleContainer.getAttribute('role')).toBe('button');

    titleContainer.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    fixture.detectChanges();

    const preview = document.body.querySelector('.book-card-mobile-preview') as HTMLElement;
    expect(preview).toBeTruthy();
    expect(preview.textContent).toContain('Landscape Mobile Title');
    expect(preview.textContent).toContain('Issue One');
    expect(preview.textContent).toContain('1 / 1');
    expect(fixture.nativeElement.querySelector('.book-card-mobile-preview')).toBeNull();
    expect((preview.querySelector('.book-card-mobile-preview-cover') as HTMLImageElement).getAttribute('src')).toBe('cover');
    expect(document.body.style.overflow).toBe('hidden');
    expect(document.documentElement.style.overflow).toBe('hidden');

    const overlayMenuButton = document.body.querySelector('.book-card-mobile-preview-menu-button') as HTMLElement;
    expect(overlayMenuButton).toBeTruthy();
    expect(document.body.querySelector('.book-card-mobile-preview-cover-controls .book-card-mobile-preview-menu-button')).toBeTruthy();
    expect(document.body.querySelector('.book-card-mobile-preview-status-button')).toBeTruthy();

    const titleToggle = document.body.querySelector('.book-card-mobile-preview-title-toggle') as HTMLButtonElement;
    titleToggle.click();
    fixture.detectChanges();

    expect(document.body.querySelector('.book-card-mobile-preview')).toBeNull();
    expect(document.body.style.overflow).toBe('');
    expect(document.documentElement.style.overflow).toBe('');
  });

  it('turns the details control into an orange review action when requested by Staging Review', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;
    const book = createBook({
      id: 81,
      metadata: {title: 'Needs Review'} as Book['metadata'],
      primaryFile: {id: 1, bookId: 81, fileName: 'needs-review.epub', bookType: 'EPUB'},
    });
    component.book = book;
    component.reviewActionEnabled = true;
    const reviewSpy = vi.spyOn(component.reviewRequested, 'emit');

    fixture.detectChanges();

    const reviewHost = fixture.nativeElement.querySelector('.info-btn--review') as HTMLElement;
    const reviewButton = reviewHost.querySelector('button') as HTMLButtonElement;
    expect(reviewHost).toBeTruthy();
    expect(reviewButton.querySelector('.pi-info')).toBeTruthy();
    expect(reviewButton.getAttribute('aria-label')).toBe('book.browser.tooltip.openMetadataReview');

    const translationsPath = join(process.cwd(), 'src/i18n/en/book.json');
    const translations = JSON.parse(readFileSync(translationsPath, 'utf8')) as {
      browser: {tooltip: {openMetadataReview: string}};
    };
    expect(translations.browser.tooltip.openMetadataReview).toBe('Open metadata review dialog');

    const scssPath = join(process.cwd(), 'src/app/features/book/components/book-browser/book-card/book-card.component.scss');
    const scss = readFileSync(scssPath, 'utf8');
    expect(scss).toMatch(/\.info-btn--review[\s\S]*border-color:\s*#f59e0b;[\s\S]*background:\s*#f59e0b;/);

    reviewButton.click();

    expect(reviewSpy).toHaveBeenCalledWith(book);
    expect(bookDialogHelperMock.openBookDetailsDialog).not.toHaveBeenCalled();
  });

  it('keeps the normal details action in Phone Mode', () => {
    const mobileUx = TestBed.inject(MobileUxService);
    const phoneSpy = vi.spyOn(mobileUx, 'isPhone', 'get').mockReturnValue(true);
    const fixture = createFixture();
    const component = fixture.componentInstance;
    component.book = createBook({
      id: 82,
      metadata: {title: 'Phone Details'} as Book['metadata'],
      primaryFile: {id: 1, bookId: 82, fileName: 'phone-details.epub', bookType: 'EPUB'},
    });
    component.reviewActionEnabled = true;

    fixture.detectChanges();

    expect(component.isReviewActionEnabled).toBe(false);
    expect(fixture.nativeElement.querySelector('.info-btn--review')).toBeNull();
    expect(fixture.nativeElement.querySelector('.info-btn .pi-info')).toBeTruthy();
    phoneSpy.mockRestore();
  });

  it('shows the amber ISBN-not-found badge only when enabled by the Staged browser', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;
    component.book = createBook({
      id: 83,
      isbnDiscoveryStatus: IsbnDiscoveryStatus.NOT_FOUND,
      isbnDiscoveryDetail: 'No checksum-valid ISBN found',
      isbnDiscoveryCheckedAt: '2026-07-21T06:00:00Z',
    });
    component.showStagingIsbnProblem = true;

    fixture.detectChanges();

    const badge = fixture.nativeElement.querySelector(
      '.staging-isbn-problem-overlay--not-found'
    ) as HTMLElement;
    expect(badge).toBeTruthy();
    expect(badge.querySelector('.pi-barcode')).toBeTruthy();
    expect(badge.getAttribute('aria-label')).toContain('No checksum-valid ISBN found');
    expect(badge.parentElement?.classList.contains('cover-container')).toBe(true);
    expect(badge.closest('.top-left-overlay-stack')).toBeNull();

    const scssPath = join(process.cwd(), 'src/app/features/book/components/book-browser/book-card/book-card.component.scss');
    const scss = readFileSync(scssPath, 'utf8');
    expect(scss).toMatch(/\.staging-isbn-problem-overlay\s*\{[\s\S]*left:\s*50%;[\s\S]*bottom:\s*0\.85rem;[\s\S]*border:\s*2px solid #111827;/);
    expect(scss).toMatch(/&--not-found\s*\{[\s\S]*background:\s*#ff5a00;[\s\S]*border-color:\s*#6b2100;/);

    fixture.componentRef.setInput('showStagingIsbnProblem', false);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.staging-isbn-problem-overlay')).toBeNull();
  });

  it('shows a red ISBN-error badge but suppresses it in Phone Mode', () => {
    const mobileUx = TestBed.inject(MobileUxService);
    const phoneSpy = vi.spyOn(mobileUx, 'isPhone', 'get').mockReturnValue(false);
    const fixture = createFixture();
    const component = fixture.componentInstance;
    component.book = createBook({
      id: 84,
      isbnDiscoveryStatus: IsbnDiscoveryStatus.ERROR,
      isbnDiscoveryDetail: 'OCR sidecar unavailable',
    });
    component.showStagingIsbnProblem = true;

    fixture.detectChanges();

    const badge = fixture.nativeElement.querySelector(
      '.staging-isbn-problem-overlay--error'
    ) as HTMLElement;
    expect(badge).toBeTruthy();
    expect(badge.querySelector('.pi-exclamation-triangle')).toBeTruthy();
    expect(badge.parentElement?.classList.contains('cover-container')).toBe(true);

    const scssPath = join(process.cwd(), 'src/app/features/book/components/book-browser/book-card/book-card.component.scss');
    const scss = readFileSync(scssPath, 'utf8');
    expect(scss).toMatch(/&--error\s*\{[\s\S]*background:\s*#e0002b;[\s\S]*border-color:\s*#4c0519;/);

    phoneSpy.mockReturnValue(true);
    fixture.componentRef.setInput('showStagingIsbnProblem', false);
    fixture.detectChanges();
    fixture.componentRef.setInput('showStagingIsbnProblem', true);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.staging-isbn-problem-overlay')).toBeNull();
    phoneSpy.mockRestore();
  });

  it('closes the inline mobile preview on popstate for Android back gesture support', () => {
    const originalWidth = window.innerWidth;
    const originalHeight = window.innerHeight;

    Object.defineProperty(window, 'innerWidth', { configurable: true, writable: true, value: 915 });
    Object.defineProperty(window, 'innerHeight', { configurable: true, writable: true, value: 412 });

    try {
      const fixture = createFixture();
      const component = fixture.componentInstance;

      component.book = createBook({
        id: 29,
        metadata: {
          title: 'Back Gesture Preview Title',
        } as Book['metadata'],
        primaryFile: { id: 1, bookId: 29, fileName: 'back-gesture-preview-title.cbz', bookType: 'CBX' },
      });
      component.screenWidth = 915;
      component.screenHeight = 412;
      fixture.detectChanges();

      const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
      titleContainer.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
      fixture.detectChanges();

      expect(component.isInlineMobilePreviewOpen).toBe(true);
      expect(document.body.querySelector('.book-card-mobile-preview')).toBeTruthy();

      window.dispatchEvent(new PopStateEvent('popstate'));
      fixture.detectChanges();

      expect(component.isInlineMobilePreviewOpen).toBe(false);
      expect(document.body.querySelector('.book-card-mobile-preview')).toBeNull();
      expect(document.body.style.overflow).toBe('');
      expect(document.documentElement.style.overflow).toBe('');
    } finally {
      Object.defineProperty(window, 'innerWidth', { configurable: true, writable: true, value: originalWidth });
      Object.defineProperty(window, 'innerHeight', { configurable: true, writable: true, value: originalHeight });
    }
  });

  it('supports horizontal swipe navigation inside the inline mobile preview', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;

    const firstBook = createBook({
      id: 26,
      metadata: {
        title: 'First Swipe Title',
      } as Book['metadata'],
      primaryFile: { id: 1, bookId: 26, fileName: 'first-swipe-title.cbz', bookType: 'CBX' },
    });

    const secondBook = createBook({
      id: 27,
      metadata: {
        title: 'Second Swipe Title',
      } as Book['metadata'],
      primaryFile: { id: 2, bookId: 27, fileName: 'second-swipe-title.cbz', bookType: 'CBX' },
    });

    component.book = firstBook;
    component.mobileViewerBooksContext = [firstBook, secondBook];
    component.screenWidth = 915;
    component.screenHeight = 412;
    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    titleContainer.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    fixture.detectChanges();

    expect(component.inlineMobileViewerIndex).toBe(0);
    expect((document.body.querySelector('.book-card-mobile-preview') as HTMLElement).textContent).toContain('First Swipe Title');

    component.onInlineViewerTouchStart(createTouchEvent(320, 220));
    component.onInlineViewerTouchMove(createTouchEvent(240, 220));
    component.onInlineViewerTouchEnd(createTouchEvent(240, 220));
    fixture.detectChanges();

    expect(component.inlineMobileViewerIndex).toBe(1);
    expect((document.body.querySelector('.book-card-mobile-preview') as HTMLElement).textContent).toContain('Second Swipe Title');

    component.onInlineViewerTouchStart(createTouchEvent(220, 220));
    component.onInlineViewerTouchMove(createTouchEvent(320, 220));
    component.onInlineViewerTouchEnd(createTouchEvent(320, 220));
    fixture.detectChanges();

    expect(component.inlineMobileViewerIndex).toBe(0);
    expect((document.body.querySelector('.book-card-mobile-preview') as HTMLElement).textContent).toContain('First Swipe Title');
  });

  it('does not open the inline mobile preview outside mobile interaction mode', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;

    component.book = createBook({
      id: 25,
      metadata: {
        title: 'Desktop Title',
      } as Book['metadata'],
      primaryFile: { id: 1, bookId: 25, fileName: 'desktop-title.cbz', bookType: 'CBX' },
    });
    component.screenWidth = 1400;
    component.screenHeight = 900;
    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    expect(titleContainer.getAttribute('role')).toBeNull();

    titleContainer.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    fixture.detectChanges();

    expect(component.isInlineMobilePreviewOpen).toBe(false);
    expect(document.body.querySelector('.book-card-mobile-preview')).toBeNull();
  });

  it('reuses the original overlay badge classes inside the inline mobile preview', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;

    component.book = createBook({
      id: 31,
      hasAiPanelData: true,
      seriesCount: 3,
      metadata: {
        title: 'Badge Viewer Title',
        comicMetadata: { issueNumber: '7' },
      } as Book['metadata'],
      primaryFile: { id: 1, bookId: 31, fileName: 'badge-viewer-title.cbz', bookType: 'CBX', extension: 'cbz' },
    });
    component.screenWidth = 915;
    component.screenHeight = 412;
    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    titleContainer.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    fixture.detectChanges();

    const preview = document.body.querySelector('.book-card-mobile-preview') as HTMLElement;
    expect(preview.querySelector('.book-type-pill-overlay.book-type-cbz')).toBeTruthy();
    expect(preview.querySelector('.ai-panel-overlay')).toBeTruthy();
    expect(preview.querySelector('.series-number-overlay')).toBeTruthy();
    expect(preview.querySelector('.series-items-count-overlay')).toBeTruthy();
    expect(preview.querySelector('.book-card-mobile-preview-badge--primary')).toBeNull();
  });

  it('binds the inline mobile preview menu button click from the DOM', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;
    const menuSpy = vi.spyOn(component, 'onInlineViewerMenuToggle');

    component.book = createBook({
      id: 33,
      metadata: { title: 'Menu Button Title' } as Book['metadata'],
      primaryFile: { id: 1, bookId: 33, fileName: 'menu-button-title.cbz', bookType: 'CBX' },
    });
    component.screenWidth = 915;
    component.screenHeight = 412;
    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    titleContainer.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    fixture.detectChanges();

    const menuButton = document.body.querySelector('.book-card-mobile-preview-menu-button') as HTMLButtonElement;
    menuButton.click();

    expect(menuSpy).toHaveBeenCalledOnce();
  });

  it('builds inline mobile preview menu actions for the active swiped book', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;

    const firstBook = createBook({
      id: 36,
      metadata: { title: 'First Menu Context Title' } as Book['metadata'],
      primaryFile: { id: 1, bookId: 36, fileName: 'first-menu-context-title.cbz', bookType: 'CBX' },
    });
    const secondBook = createBook({
      id: 37,
      metadata: { title: 'Second Menu Context Title' } as Book['metadata'],
      primaryFile: { id: 2, bookId: 37, fileName: 'second-menu-context-title.cbz', bookType: 'CBX' },
    });

    component.book = firstBook;
    component.mobileViewerBooksContext = [firstBook, secondBook];
    component.screenWidth = 915;
    component.screenHeight = 412;
    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    titleContainer.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    fixture.detectChanges();

    component.onInlineViewerTouchStart(createTouchEvent(320, 220));
    component.onInlineViewerTouchMove(createTouchEvent(240, 220));
    component.onInlineViewerTouchEnd(createTouchEvent(240, 220));
    fixture.detectChanges();

    const menuButton = document.body.querySelector('.book-card-mobile-preview-menu-button') as HTMLButtonElement;
    menuButton.click();
    fixture.detectChanges();

    component.items?.[0].command?.({} as never);

    expect(bookDialogHelperMock.openShelfAssignerDialog).toHaveBeenCalledWith(secondBook, null);
  });

  it('closes an open card read status menu before entering the inline mobile preview', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;
    const statusSpy = vi.spyOn(component, 'toggleReadStatusMenu');

    component.book = createBook({
      id: 40,
      metadata: { title: 'Card Status To Preview Title' } as Book['metadata'],
      primaryFile: { id: 1, bookId: 40, fileName: 'card-status-to-preview-title.cbz', bookType: 'CBX' },
    });
    component.screenWidth = 915;
    component.screenHeight = 412;
    fixture.detectChanges();

    const statusButton = fixture.nativeElement.querySelector('.read-status-indicator') as HTMLDivElement;
    statusButton.click();
    fixture.detectChanges();

    const readStatusMenu = statusSpy.mock.calls[0]?.[1] as { hide: () => void };
    const hideSpy = vi.spyOn(readStatusMenu, 'hide');

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    titleContainer.click();
    fixture.detectChanges();

    expect(hideSpy).toHaveBeenCalledOnce();
    expect(document.body.querySelector('.book-card-mobile-preview')).toBeTruthy();
  });

  it('binds the inline mobile preview read status button click from the DOM', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;
    const statusSpy = vi.spyOn(component, 'toggleInlineViewerReadStatusMenu');

    component.book = createBook({
      id: 34,
      metadata: { title: 'Status Button Title' } as Book['metadata'],
      primaryFile: { id: 1, bookId: 34, fileName: 'status-button-title.cbz', bookType: 'CBX' },
    });
    component.screenWidth = 915;
    component.screenHeight = 412;
    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    titleContainer.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    fixture.detectChanges();

    const statusButton = document.body.querySelector('.book-card-mobile-preview-status-button') as HTMLButtonElement;
    statusButton.click();

    expect(statusSpy).toHaveBeenCalledOnce();
  });

  it('builds inline mobile preview read status actions for the active swiped book', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;

    const firstBook = createBook({
      id: 38,
      metadata: { title: 'First Status Context Title' } as Book['metadata'],
      primaryFile: { id: 1, bookId: 38, fileName: 'first-status-context-title.cbz', bookType: 'CBX' },
    });
    const secondBook = createBook({
      id: 39,
      metadata: { title: 'Second Status Context Title' } as Book['metadata'],
      primaryFile: { id: 2, bookId: 39, fileName: 'second-status-context-title.cbz', bookType: 'CBX' },
    });

    component.book = firstBook;
    component.mobileViewerBooksContext = [firstBook, secondBook];
    component.screenWidth = 915;
    component.screenHeight = 412;
    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    titleContainer.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    fixture.detectChanges();

    component.onInlineViewerTouchStart(createTouchEvent(320, 220));
    component.onInlineViewerTouchMove(createTouchEvent(240, 220));
    component.onInlineViewerTouchEnd(createTouchEvent(240, 220));
    fixture.detectChanges();

    const statusButton = document.body.querySelector('.book-card-mobile-preview-status-button') as HTMLButtonElement;
    statusButton.click();
    fixture.detectChanges();

    component.readStatusMenuItems[0].command?.({} as never);

    expect(bookServiceMock.updateBookReadStatus).toHaveBeenCalledWith(39, expect.any(String));
  });

  it('closes an open inline preview read status menu before opening the inline preview action menu', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;
    const statusSpy = vi.spyOn(component, 'toggleInlineViewerReadStatusMenu');

    component.book = createBook({
      id: 41,
      metadata: { title: 'Preview Menu Handoff Title' } as Book['metadata'],
      primaryFile: { id: 1, bookId: 41, fileName: 'preview-menu-handoff-title.cbz', bookType: 'CBX' },
    });
    component.screenWidth = 915;
    component.screenHeight = 412;
    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    titleContainer.click();
    fixture.detectChanges();

    const statusButton = document.body.querySelector('.book-card-mobile-preview-status-button') as HTMLButtonElement;
    statusButton.click();
    fixture.detectChanges();

    const readStatusMenu = statusSpy.mock.calls[0]?.[1] as { hide: () => void };
    const hideSpy = vi.spyOn(readStatusMenu, 'hide');

    const menuButton = document.body.querySelector('.book-card-mobile-preview-menu-button') as HTMLButtonElement;
    menuButton.click();
    fixture.detectChanges();

    expect(hideSpy).toHaveBeenCalledOnce();
  });

  it('closes an open inline preview action menu when the preview is dismissed from the title', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;
    const menuSpy = vi.spyOn(component, 'onInlineViewerMenuToggle');

    component.book = createBook({
      id: 42,
      metadata: { title: 'Preview Close Title' } as Book['metadata'],
      primaryFile: { id: 1, bookId: 42, fileName: 'preview-close-title.cbz', bookType: 'CBX' },
    });
    component.screenWidth = 915;
    component.screenHeight = 412;
    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLDivElement;
    titleContainer.click();
    fixture.detectChanges();

    const menuButton = document.body.querySelector('.book-card-mobile-preview-menu-button') as HTMLButtonElement;
    menuButton.click();
    fixture.detectChanges();

    const actionMenu = menuSpy.mock.calls[0]?.[1] as { hide: () => void };
    const hideSpy = vi.spyOn(actionMenu, 'hide');

    const titleToggle = document.body.querySelector('.book-card-mobile-preview-title-toggle') as HTMLButtonElement;
    titleToggle.click();
    fixture.detectChanges();

    expect(hideSpy).toHaveBeenCalled();
    expect(document.body.querySelector('.book-card-mobile-preview')).toBeNull();
  });

  it('renders the interactive title branch without a tooltip directive and keeps the passive tooltip branch', () => {
    const templatePath = join(process.cwd(), 'src/app/features/book/components/book-browser/book-card/book-card.component.html');
    const template = readFileSync(templatePath, 'utf8');
    const titleContainerBlock = template.match(/<div class="book-title-container"[\s\S]*?<\/div>\n\s{2}\}/);

    expect(titleContainerBlock?.[0]).toContain('@if (isTitleAreaInteractive) {');
    expect(titleContainerBlock?.[0]).toMatch(/@if \(isTitleAreaInteractive\) \{[\s\S]*?<h4 class="book-title"[\s\S]*?\{\{ displayTitle \}\}[\s\S]*?<\/h4>[\s\S]*?\} @else \{/);
    expect(titleContainerBlock?.[0]).toMatch(/\} @else \{[\s\S]*?\[pTooltip\]="titleTooltip"/);

    const interactiveOnly = titleContainerBlock?.[0].split('} @else {')[0] ?? '';
    expect(interactiveOnly).not.toContain('[pTooltip]');
  });

  it('renders title area bindings as attributes instead of leaking them into title text', () => {
    const fixture = createFixture();
    const component = fixture.componentInstance;

    component.book = createBook({
      id: 30,
      metadata: {
        title: 'Mobile Viewer Title',
      } as Book['metadata'],
      primaryFile: { id: 1, bookId: 30, fileName: 'mobile-viewer-title.cbz', bookType: 'CBX' },
    });
    component.titleAreaInteractive = true;

    fixture.detectChanges();

    const titleContainer = fixture.nativeElement.querySelector('.book-title-container') as HTMLElement;
    expect(titleContainer?.getAttribute('role')).toBe('button');
    expect(titleContainer?.getAttribute('tabindex')).toBe('0');
    expect(titleContainer?.textContent).not.toContain('[attr.role]');
    expect(titleContainer?.textContent).toContain('Mobile Viewer Title');
  });

  it('configures inline mobile popup menus with an explicit base z-index above the preview backdrop', () => {
    const templatePath = join(process.cwd(), 'src/app/features/book/components/book-browser/book-card/book-card.component.html');
    const template = readFileSync(templatePath, 'utf8');
    const component = createComponent();

    expect(component.inlineMobileMenuBaseZIndex).toBeGreaterThan(995);
    expect(component.inlineMobileMenuBaseZIndex).toBeLessThan(1101);
    expect(template).toMatch(/#mobileReadStatusMenu[\s\S]*?\[baseZIndex\]="inlineMobileMenuBaseZIndex"/);
    expect(template).toMatch(/#mobileMenu[\s\S]*?\[baseZIndex\]="inlineMobileMenuBaseZIndex"/);
  });

  it('anchors the popup menu to the inner button element rather than the button host wrapper', () => {
    const component = createComponent();
    component.book = createBook({ id: 12, primaryFile: { id: 1, bookId: 12, bookType: 'CBX' } });
    component.ngOnInit();
    (component as unknown as { user: { permissions: { canDownload: boolean; canDeleteBook: boolean } } }).user = {
      permissions: {
        canDownload: false,
        canDeleteBook: false,
      },
    };

    const triggerHost = document.createElement('span');
    const trigger = document.createElement('button');
    const nestedTarget = document.createElement('span');
    triggerHost.appendChild(trigger);
    trigger.appendChild(nestedTarget);
    (component as unknown as { menuTriggerRef?: { nativeElement: HTMLElement } }).menuTriggerRef = { nativeElement: triggerHost };

    const toggle = vi.fn();
    const stopPropagation = vi.fn();

    component.onMenuToggle({
      target: nestedTarget,
      currentTarget: nestedTarget,
      stopPropagation,
    } as unknown as Event, { toggle } as unknown as never);

    expect(stopPropagation).toHaveBeenCalled();
    expect(toggle).toHaveBeenCalledWith(expect.objectContaining({
      currentTarget: trigger,
      target: trigger,
    }));
  });

  it('templates touch range-select handlers on isTouchRangeSelectEnabled (not phone-only geometry)', () => {
    const templatePath = join(process.cwd(), 'src/app/features/book/components/book-browser/book-card/book-card.component.html');
    const template = readFileSync(templatePath, 'utf8');
    expect(template).toMatch(/\(touchstart\)="isTouchRangeSelectEnabled \? onTouchStart\(\$event\) : null"/);
    expect(template).toMatch(/\(contextmenu\)="isTouchRangeSelectEnabled \? onContextMenu\(\$event\) : null"/);
    expect(template).toContain('(pointerdown)="onCardPointerDown($event)"');
    expect(template).toContain('[class.book-card--touch-chrome]="isTouchDigitizerChrome"');
  });

  it('enables touch range select for tablet/desktop layout outside phone geometry', () => {
    const component = createComponent();
    component.screenWidth = 1156;
    component.screenHeight = 840;
    expect(component.isMobileInteractionMode).toBe(false);

    const mobileUx = TestBed.inject(MobileUxService);
    vi.spyOn(mobileUx, 'isTablet', 'get').mockReturnValue(true);
    vi.spyOn(mobileUx, 'isDesktop', 'get').mockReturnValue(false);
    expect(component.isTouchRangeSelectEnabled).toBe(true);

    vi.spyOn(mobileUx, 'isTablet', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isDesktop', 'get').mockReturnValue(true);
    expect(component.isTouchRangeSelectEnabled).toBe(true);
  });

  it('keeps touch range select on phone geometry even when tablet/desktop flags are false', () => {
    const component = createComponent();
    component.screenWidth = 390;
    component.screenHeight = 844;
    const mobileUx = TestBed.inject(MobileUxService);
    vi.spyOn(mobileUx, 'isTablet', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isDesktop', 'get').mockReturnValue(false);
    expect(component.isMobileInteractionMode).toBe(true);
    expect(component.isTouchRangeSelectEnabled).toBe(true);
  });

  it('enables touch-digitizer chrome on tablet/desktop with touch, not Phone Mode', () => {
    const component = createComponent();
    component.screenWidth = 1156;
    component.screenHeight = 840;
    expect(component.isMobileInteractionMode).toBe(false);

    const mobileUx = TestBed.inject(MobileUxService);
    vi.spyOn(mobileUx, 'isPhone', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isTablet', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isDesktop', 'get').mockReturnValue(true);
    vi.spyOn(mobileUx, 'hasTouchInput', 'get').mockReturnValue(true);
    expect(component.isTouchDigitizerChrome).toBe(true);
    expect(component.tieredMenuAutoDisplay).toBe(false);

    vi.spyOn(mobileUx, 'hasTouchInput', 'get').mockReturnValue(false);
    expect(component.isTouchDigitizerChrome).toBe(false);
    expect(component.tieredMenuAutoDisplay).toBe(true);

    component.screenWidth = 390;
    component.screenHeight = 844;
    vi.spyOn(mobileUx, 'hasTouchInput', 'get').mockReturnValue(true);
    vi.spyOn(mobileUx, 'isPhone', 'get').mockReturnValue(true);
    expect(component.isMobileInteractionMode).toBe(true);
    expect(component.isTouchDigitizerChrome).toBe(false);
    expect(component.tieredMenuAutoDisplay).toBe(true);
  });

  it('templates TieredMenu autoDisplay from tieredMenuAutoDisplay (desktop-touch click open)', () => {
    const templatePath = join(process.cwd(), 'src/app/features/book/components/book-browser/book-card/book-card.component.html');
    const template = readFileSync(templatePath, 'utf8');
    expect(template).toContain('[autoDisplay]="tieredMenuAutoDisplay"');
    expect(template).not.toMatch(/\[autoDisplay\]="true"/);
  });

  it('emits cover preview on touch pointerdown when touch-digitizer chrome is active', () => {
    const component = createComponent();
    component.screenWidth = 1156;
    component.screenHeight = 840;
    component.book = createBook({id: 77, title: 'Touch Preview'});

    const mobileUx = TestBed.inject(MobileUxService);
    vi.spyOn(mobileUx, 'isPhone', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isTablet', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isDesktop', 'get').mockReturnValue(true);
    vi.spyOn(mobileUx, 'hasTouchInput', 'get').mockReturnValue(true);

    const card = document.createElement('div');
    card.className = 'book-card';
    const focusSpy = vi.spyOn(card, 'focus');
    const host = (component as unknown as {hostEl: ElementRef<HTMLElement>}).hostEl.nativeElement;
    vi.spyOn(host, 'querySelector').mockReturnValue(card);

    const emitSpy = vi.spyOn(component.bookClicked, 'emit');
    component.onCardPointerDown({pointerType: 'touch'} as PointerEvent);
    expect(focusSpy).toHaveBeenCalledWith({preventScroll: true});
    expect(emitSpy).toHaveBeenCalledWith(component.book);

    emitSpy.mockClear();
    focusSpy.mockClear();
    component.onCardPointerDown({pointerType: 'mouse'} as PointerEvent);
    expect(emitSpy).not.toHaveBeenCalled();
    expect(focusSpy).not.toHaveBeenCalled();
  });

  it('scopes touch-chrome styles to focus-within without phone media overrides', () => {
    const scssPath = join(process.cwd(), 'src/app/features/book/components/book-browser/book-card/book-card.component.scss');
    const scss = readFileSync(scssPath, 'utf8');
    expect(scss).toContain('.book-card--touch-chrome:focus-within');
    expect(scss).toMatch(/\.book-card--touch-chrome:focus-within\s*\{[\s\S]*\.info-btn/);
    expect(scss).not.toMatch(/\.book-card--touch-chrome\s*\{\s*\.info-btn/);
    expect(scss).not.toMatch(/body\.layout-phone[^{]*\{[^}]*book-card--touch-chrome/);
  });

  it('preserves read/info button centering transforms under touch-digitizer press', () => {
    const scssPath = join(process.cwd(), 'src/app/features/book/components/book-browser/book-card/book-card.component.scss');
    const scss = readFileSync(scssPath, 'utf8');
    expect(scss).toContain(':host-context(body.touch-digitizer)');
    expect(scss).toMatch(
      /:host-context\(body\.touch-digitizer\)\s*\{[\s\S]*\.read-btn:active[\s\S]*transform:\s*translateX\(-50%\)/
    );
    expect(scss).toMatch(
      /\.cover-container\.center-info-btn \.info-btn:active\s*\{[\s\S]*transform:\s*translate\(-50%,\s*-50%\)/
    );
  });

  it('long-press emits range select (shiftKey) when a selection is already active', () => {
    vi.useFakeTimers();
    const component = createComponent();
    component.isCheckboxEnabled = true;
    component.isSelected = false;
    component.index = 3;
    component.book = createBook({id: 33});
    const emitSpy = vi.spyOn(component.checkboxClick, 'emit');
    const selection = TestBed.inject(BookSelectionService);
    vi.spyOn(selection, 'hasSelection').mockReturnValue(true);

    component.onTouchStart(createTouchEvent(40, 40));
    vi.advanceTimersByTime(500);

    expect(emitSpy).toHaveBeenCalledWith(expect.objectContaining({
      index: 3,
      selected: true,
      shiftKey: true
    }));
    vi.useRealTimers();
  });

  it('desktop mouse Shift+click ranges when a selection is already active', () => {
    const component = createComponent();
    component.screenWidth = 1156;
    component.screenHeight = 840;
    component.isCheckboxEnabled = true;
    component.isSelected = false;
    component.index = 5;
    component.book = createBook({id: 55});

    const mobileUx = TestBed.inject(MobileUxService);
    vi.spyOn(mobileUx, 'isPhone', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isTablet', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isDesktop', 'get').mockReturnValue(true);
    vi.spyOn(mobileUx, 'hasTouchInput', 'get').mockReturnValue(false);

    const selection = TestBed.inject(BookSelectionService);
    vi.spyOn(selection, 'hasSelection').mockReturnValue(true);
    const emitSpy = vi.spyOn(component.checkboxClick, 'emit');

    component.onCardClick({
      shiftKey: true,
      ctrlKey: false,
      metaKey: false,
      preventDefault: vi.fn(),
      stopPropagation: vi.fn(),
    } as unknown as MouseEvent);

    expect(emitSpy).toHaveBeenCalledWith(expect.objectContaining({
      index: 5,
      book: component.book,
      selected: true,
      shiftKey: true,
    }));
  });

  it('desktop mouse Ctrl+click still toggles when a selection is already active', () => {
    const component = createComponent();
    component.screenWidth = 1156;
    component.screenHeight = 840;
    component.isCheckboxEnabled = true;
    component.isSelected = false;
    component.index = 6;
    component.book = createBook({id: 66});

    const mobileUx = TestBed.inject(MobileUxService);
    vi.spyOn(mobileUx, 'isPhone', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isTablet', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isDesktop', 'get').mockReturnValue(true);
    vi.spyOn(mobileUx, 'hasTouchInput', 'get').mockReturnValue(false);

    const selection = TestBed.inject(BookSelectionService);
    vi.spyOn(selection, 'hasSelection').mockReturnValue(true);
    const emitSpy = vi.spyOn(component.checkboxClick, 'emit');

    component.onCardClick({
      shiftKey: false,
      ctrlKey: true,
      metaKey: false,
      preventDefault: vi.fn(),
      stopPropagation: vi.fn(),
    } as unknown as MouseEvent);

    expect(emitSpy).toHaveBeenCalledWith(expect.objectContaining({
      index: 6,
      selected: true,
      shiftKey: false,
    }));
  });

  it('desktop mouse plain click does not steal selection when not a touch digitizer', () => {
    const component = createComponent();
    component.screenWidth = 1156;
    component.screenHeight = 840;
    component.isCheckboxEnabled = true;
    component.isSelected = false;
    component.index = 7;
    component.book = createBook({id: 77});

    const mobileUx = TestBed.inject(MobileUxService);
    vi.spyOn(mobileUx, 'isPhone', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isTablet', 'get').mockReturnValue(false);
    vi.spyOn(mobileUx, 'isDesktop', 'get').mockReturnValue(true);
    vi.spyOn(mobileUx, 'hasTouchInput', 'get').mockReturnValue(false);

    const selection = TestBed.inject(BookSelectionService);
    vi.spyOn(selection, 'hasSelection').mockReturnValue(true);
    const emitSpy = vi.spyOn(component.checkboxClick, 'emit');

    component.onCardClick({
      shiftKey: false,
      ctrlKey: false,
      metaKey: false,
      preventDefault: vi.fn(),
      stopPropagation: vi.fn(),
    } as unknown as MouseEvent);

    expect(emitSpy).not.toHaveBeenCalled();
  });

  it('captures shift from checkbox mousedown before onChange', () => {
    const templatePath = join(process.cwd(), 'src/app/features/book/components/book-browser/book-card/book-card.component.html');
    const template = readFileSync(templatePath, 'utf8');
    expect(template).toContain('(mousedown)="captureMouseEvent($event)"');
    expect(template).toContain('(click)="captureMouseEvent($event)"');
  });

  it('checkbox toggleSelection preserves shiftKey from captured mouse event', () => {
    const component = createComponent();
    component.isCheckboxEnabled = true;
    component.index = 2;
    component.book = createBook({id: 22});
    const emitSpy = vi.spyOn(component.checkboxClick, 'emit');

    component.captureMouseEvent({shiftKey: true} as MouseEvent);
    component.toggleSelection({checked: true} as never);

    expect(emitSpy).toHaveBeenCalledWith(expect.objectContaining({
      index: 2,
      selected: true,
      shiftKey: true,
    }));
  });

  it('adds Scan AI Panels to More Actions for CBX comics only when AI panel detection is enabled', () => {
    const component = createComponent();
    (component as unknown as {aiPanelDetectionEnabled: boolean}).aiPanelDetectionEnabled = true;

    const comicBook = createBook({
      id: 401,
      primaryFile: {id: 1, bookId: 401, bookType: 'CBX'},
      hasAiPanelData: false,
    });
    const epubBook = createBook({
      id: 402,
      primaryFile: {id: 2, bookId: 402, bookType: 'EPUB'},
    });

    const initMenu = (component as unknown as {initMenu: (book: Book) => void}).initMenu.bind(component);

    initMenu(epubBook);
    const epubMore = component.items?.find(item => item.label === 'book.card.menu.moreActions')?.items ?? [];
    expect(epubMore.some(item => item.label === 'book.card.menu.scanAiPanels')).toBe(false);

    initMenu(comicBook);
    const comicMore = component.items?.find(item => item.label === 'book.card.menu.moreActions')?.items ?? [];
    const scanItem = comicMore.find(item => item.label === 'book.card.menu.scanAiPanels');
    expect(scanItem).toBeDefined();
    expect(comicMore.some(item => item.label === 'book.card.menu.deleteAiPanelData')).toBe(false);

    scanItem?.command?.({} as never);
    expect(comicPanelFlowMock.scanBooksPanelFlow).toHaveBeenCalledWith([401], false);

    initMenu({...comicBook, hasAiPanelData: true});
    const scannedMore = component.items?.find(item => item.label === 'book.card.menu.moreActions')?.items ?? [];
    const rescanItem = scannedMore.find(item => item.label === 'book.card.menu.rescanAiPanels');
    expect(rescanItem).toBeDefined();
    expect(scannedMore.some(item => item.label === 'book.card.menu.deleteAiPanelData')).toBe(true);

    rescanItem?.command?.({} as never);
    expect(comicPanelFlowMock.scanBooksPanelFlow).toHaveBeenCalledWith([401], true);
  });

});
