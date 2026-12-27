import {Component, CUSTOM_ELEMENTS_SCHEMA, DoCheck, HostListener, inject, NgZone, OnDestroy, OnInit} from '@angular/core';
import {CommonModule} from '@angular/common';
import {Observable, of, Subject, throwError} from 'rxjs';
import {catchError, map, switchMap, takeUntil, tap} from 'rxjs/operators';
import {BookMark} from '../../../shared/service/book-mark.service';
import {ReaderLoaderService} from './core/loader.service';
import {ReaderViewManagerService} from './core/view-manager.service';
import {ReaderStateService} from './state/reader-state.service';
import {ReaderStyleService} from './core/style.service';
import {ReaderBookmarkService} from './features/bookmarks/bookmark.service';
import {ReaderAnnotationHttpService} from './features/annotations/annotation.service';
import {ReaderProgressService} from './state/progress.service';
import {ReaderSelectionService, SelectionDetail} from './features/selection/selection.service';
import {ReaderSidebarService} from './layout/sidebar/sidebar.service';
import {ReaderLeftSidebarService} from './layout/panel/panel.service';
import {ReaderHeaderService} from './layout/header/header.service';
import {ReaderNoteService} from './features/notes/note.service';
import {BookService} from '../../book/service/book.service';
import {BookFileService} from '../../book/service/book-file.service';
import {ActivatedRoute} from '@angular/router';
import {Book, BookType} from '../../book/model/book.model';
import {ReaderHeaderComponent} from './layout/header/header.component';
import {ReaderSidebarComponent} from './layout/sidebar/sidebar.component';
import {ReaderLeftSidebarComponent} from './layout/panel/panel.component';
import {ReaderNavbarComponent} from './layout/footer/footer.component';
import {ReaderSettingsDialogComponent} from './dialogs/settings-dialog.component';
import {ReaderQuickSettingsComponent} from './layout/header/quick-settings.component';
import {ReaderBookMetadataDialogComponent} from './dialogs/metadata-dialog.component';
import {ReaderHeaderFooterVisibilityManager} from './shared/visibility.util';
import {EpubCustomFontService} from './features/fonts/custom-font.service';
import {TextSelectionAction, TextSelectionPopupComponent} from './shared/selection-popup.component';
import {NoteDialogData, NoteDialogResult, ReaderNoteDialogComponent} from './dialogs/note-dialog.component';
import {EbookShortcutsHelpComponent} from './dialogs/shortcuts-help.component';
import {TranslocoPipe, TranslocoService} from '@jsverse/transloco';
import {MobileBackHandle, MobileBackNavigationService} from '../../../shared/service/mobile-back-navigation.service';
import {WriteProgressService} from '../../../shared/service/write-progress.service';
import {LoadingIndicatorComponent} from '../../../shared/components/loading-indicator/loading-indicator.component';
import {BookmarkTitleDialogComponent} from '../../../shared/components/bookmark-title-dialog/bookmark-title-dialog.component';
import {
  addFullscreenChangeListener,
  exitAppFullscreen,
  isAppFullscreen,
  toggleAppFullscreen
} from '../../../shared/util/fullscreen.util';
import {MobileUxService} from '../../../core/services/mobile-ux.service';
import {
  acquireReaderBrowserZoomLock,
  releaseReaderBrowserZoomLock,
  shouldLockReaderBrowserZoom
} from '../../../shared/util/visual-viewport.util';

type EbookMobileSurface =
  | 'sidebar'
  | 'leftSidebar'
  | 'quickSettings'
  | 'controls'
  | 'metadata'
  | 'noteDialog'
  | 'shortcutsHelp';

@Component({
  selector: 'app-ebook-reader',
  standalone: true,
  imports: [
    CommonModule,
    ReaderHeaderComponent,
    ReaderSettingsDialogComponent,
    ReaderQuickSettingsComponent,
    ReaderBookMetadataDialogComponent,
    ReaderSidebarComponent,
    ReaderLeftSidebarComponent,
    ReaderNavbarComponent,
    TextSelectionPopupComponent,
    ReaderNoteDialogComponent,
    EbookShortcutsHelpComponent,
    TranslocoPipe,
    LoadingIndicatorComponent,
    BookmarkTitleDialogComponent
  ],
  schemas: [CUSTOM_ELEMENTS_SCHEMA],
  providers: [
    ReaderLoaderService,
    ReaderViewManagerService,
    ReaderStateService,
    ReaderStyleService,
    ReaderBookmarkService,
    ReaderAnnotationHttpService,
    ReaderProgressService,
    ReaderSelectionService,
    ReaderSidebarService,
    ReaderLeftSidebarService,
    ReaderHeaderService,
    ReaderNoteService
  ],
  templateUrl: './ebook-reader.component.html',
  styleUrls: ['./ebook-reader.component.scss']
})
export class EbookReaderComponent implements OnInit, OnDestroy, DoCheck {
  private destroy$ = new Subject<void>();
  private loaderService = inject(ReaderLoaderService);
  private styleService = inject(ReaderStyleService);
  private bookService = inject(BookService);
  private bookFileService = inject(BookFileService);
  private route = inject(ActivatedRoute);
  private epubCustomFontService = inject(EpubCustomFontService);
  private annotationService = inject(ReaderAnnotationHttpService);
  private progressService = inject(ReaderProgressService);
  private selectionService = inject(ReaderSelectionService);
  private headerService = inject(ReaderHeaderService);
  private noteService = inject(ReaderNoteService);
  private mobileBackNavigation = inject(MobileBackNavigationService);
  private readonly t = inject(TranslocoService);
  private writeProgressService = inject(WriteProgressService);
  private readonly mobileUx = inject(MobileUxService);
  private readonly ngZone = inject(NgZone);
  private readerBrowserZoomLocked = false;
  private latestBookmarks: BookMark[] = [];
  private removeMouseMoveListener: (() => void) | null = null;

  public sidebarService = inject(ReaderSidebarService);
  public leftSidebarService = inject(ReaderLeftSidebarService);
  public viewManager = inject(ReaderViewManagerService);
  public stateService = inject(ReaderStateService);

  protected bookId!: number;
  protected altBookType?: string;

  private hasLoadedOnce = false;
  private _fileUrl: string | null = null;
  private visibilityManager!: ReaderHeaderFooterVisibilityManager;
  private relocateTimeout: ReturnType<typeof setTimeout> | null = null;
  private sectionFractionsTimeout: ReturnType<typeof setTimeout> | null = null;
  private mobileBackHandles: Partial<Record<EbookMobileSurface, MobileBackHandle>> = {};
  private removeFullscreenChangeListener: (() => void) | null = null;

  isLoading = true;
  showQuickSettings = false;
  showControls = false;
  showMetadata = false;
  isCurrentCfiBookmarked = false;
  forceNavbarVisible = false;
  headerVisible = false;
  book: Book | null = null;
  sectionFractions: number[] = [];

  showSelectionPopup = false;
  popupPosition = {x: 0, y: 0};
  showPopupBelow = false;
  overlappingAnnotationId: number | null = null;
  selectedText = '';

  showNoteDialog = false;
  noteDialogData: NoteDialogData | null = null;
  isFullscreen = false;
  showShortcutsHelp = false;
  showBookmarkDialog = false;
  bookmarkTitle = '';
  bookmarkDefaultTitle = '';

  get currentProgressData(): FoliateRelocateDetail | null {
    return this.progressService.currentProgressData;
  }

  ngOnInit() {
    this.lockReaderBrowserZoomIfNeeded();
    this.writeProgressService.clear();
    this.removeFullscreenChangeListener = addFullscreenChangeListener(() => this.syncFullscreenFromBrowser());
    this.syncFullscreenFromBrowser();
    this.visibilityManager = new ReaderHeaderFooterVisibilityManager(window.innerHeight);
    this.visibilityManager.onStateChange((state) => {
      this.ngZone.run(() => {
        this.headerVisible = state.headerVisible;
        this.headerService.setForceVisible(state.headerVisible);
        this.forceNavbarVisible = state.footerVisible;
      });
    });

    this.ngZone.runOutsideAngular(() => {
      const onMouseMove = (event: MouseEvent) => {
        this.visibilityManager.handleMouseMove(event.clientY);
      };
      document.addEventListener('mousemove', onMouseMove, {passive: true});
      this.removeMouseMoveListener = () => document.removeEventListener('mousemove', onMouseMove);
    });

    this.sidebarService.bookmarks$
      .pipe(takeUntil(this.destroy$))
      .subscribe(bookmarks => {
        this.latestBookmarks = bookmarks;
        this.updateBookmarkIndicator();
      });

    this.selectionService.state$
      .pipe(takeUntil(this.destroy$))
      .subscribe(state => {
        this.showSelectionPopup = state.visible;
        this.popupPosition = state.position;
        this.showPopupBelow = state.showBelow;
        this.overlappingAnnotationId = state.overlappingAnnotationId;
        this.selectedText = state.selectedText;
      });

    this.sidebarService.showMetadata$
      .pipe(takeUntil(this.destroy$))
      .subscribe(() => this.showMetadata = true);

    this.sidebarService.bookmarkNameRequest$
      .pipe(takeUntil(this.destroy$))
      .subscribe(({defaultTitle}) => {
        this.bookmarkDefaultTitle = defaultTitle;
        this.bookmarkTitle = '';
        this.showBookmarkDialog = true;
      });

    this.noteService.dialogState$
      .pipe(takeUntil(this.destroy$))
      .subscribe(state => {
        this.showNoteDialog = state.visible;
        this.noteDialogData = state.data;
      });

    this.headerService.showControls$
      .pipe(takeUntil(this.destroy$))
      .subscribe(() => this.showQuickSettings = true);

    this.headerService.showMetadata$
      .pipe(takeUntil(this.destroy$))
      .subscribe(() => this.showMetadata = true);

    this.headerService.toggleFullscreen$
      .pipe(takeUntil(this.destroy$))
      .subscribe(() => this.toggleFullscreen());

    this.headerService.showShortcutsHelp$
      .pipe(takeUntil(this.destroy$))
      .subscribe(() => this.showShortcutsHelp = true);

    this.isLoading = true;
    this.initializeFoliate().pipe(
      switchMap(() => this.epubCustomFontService.loadAndCacheFonts()),
      tap(() => this.stateService.refreshCustomFonts()),
      switchMap(() => this.setupView()),
      tap(() => {
        this.subscribeToViewEvents();
        this.subscribeToStateChanges();
      }),
      switchMap(() => this.loadBookFromAPI()),
      tap(() => {
        this.isLoading = false;
        this.syncFullscreenFromBrowser();
      }),
      catchError(() => {
        this.isLoading = false;
        return of(null);
      }),
      takeUntil(this.destroy$)
    ).subscribe();
  }

  ngDoCheck(): void {
    this.syncMobileBackRegistrations();
  }

  ngOnDestroy(): void {
    if (this.relocateTimeout) {
      clearTimeout(this.relocateTimeout);
      this.relocateTimeout = null;
    }
    if (this.sectionFractionsTimeout) {
      clearTimeout(this.sectionFractionsTimeout);
      this.sectionFractionsTimeout = null;
    }
    this.removeMouseMoveListener?.();
    this.removeMouseMoveListener = null;
    this.unlockReaderBrowserZoomIfNeeded();
    this.removeFullscreenChangeListener?.();
    this.removeFullscreenChangeListener = null;
    this.releaseAllMobileBackRegistrations(false);
    this.destroy$.next();
    this.destroy$.complete();
    this.viewManager.destroy();
    this.annotationService.reset();
    this.progressService.endSession();
    this.progressService.reset();
    this.selectionService.reset();
    this.sidebarService.reset();
    this.leftSidebarService.reset();
    this.headerService.reset();
    this.noteService.reset();
    this.epubCustomFontService.cleanup();

    if (this._fileUrl) {
      URL.revokeObjectURL(this._fileUrl);
      this._fileUrl = null;
    }

    this.writeProgressService.complete(this.t.translate('book.browser.toast.readingProgressUpdated'));
  }

  private lockReaderBrowserZoomIfNeeded(): void {
    if (this.readerBrowserZoomLocked) {
      return;
    }
    if (!shouldLockReaderBrowserZoom({
      isPhone: this.mobileUx.isPhone,
      hasTouchInput: this.mobileUx.hasTouchInput,
    })) {
      return;
    }
    acquireReaderBrowserZoomLock();
    this.readerBrowserZoomLocked = true;
  }

  private unlockReaderBrowserZoomIfNeeded(): void {
    if (!this.readerBrowserZoomLocked) {
      return;
    }
    releaseReaderBrowserZoomLock();
    this.readerBrowserZoomLocked = false;
  }

  private syncMobileBackRegistrations(): void {
    this.syncMobileBackSurface('sidebar', this.sidebarService.isOpen, () => this.sidebarService.close());
    this.syncMobileBackSurface('leftSidebar', this.leftSidebarService.isOpen, () => this.leftSidebarService.close());
    this.syncMobileBackSurface('quickSettings', this.showQuickSettings, () => {
      this.showQuickSettings = false;
    });
    this.syncMobileBackSurface('controls', this.showControls, () => {
      this.showControls = false;
    });
    this.syncMobileBackSurface('metadata', this.showMetadata, () => {
      this.showMetadata = false;
    });
    this.syncMobileBackSurface('noteDialog', this.showNoteDialog, () => {
      this.noteService.closeDialog();
    });
    this.syncMobileBackSurface('shortcutsHelp', this.showShortcutsHelp, () => {
      this.showShortcutsHelp = false;
    });
  }

  private syncMobileBackSurface(surface: EbookMobileSurface, isOpen: boolean, close: () => void): void {
    const existingHandle = this.mobileBackHandles[surface];

    if (isOpen) {
      if (!existingHandle) {
        this.mobileBackHandles[surface] = this.mobileBackNavigation.register(close);
      }
      return;
    }

    existingHandle?.release();
    delete this.mobileBackHandles[surface];
  }

  private releaseAllMobileBackRegistrations(removeHistoryEntry: boolean): void {
    const surfaces = Object.keys(this.mobileBackHandles) as EbookMobileSurface[];
    for (const surface of surfaces) {
      this.mobileBackHandles[surface]?.release(removeHistoryEntry);
      delete this.mobileBackHandles[surface];
    }
  }

  private initializeFoliate(): Observable<void> {
    return this.loaderService.loadFoliateScript().pipe(
      switchMap(() => this.loaderService.waitForCustomElement())
    );
  }

  private setupView(): Observable<void> {
    const container = document.getElementById('foliate-container');
    if (!container) {
      return throwError(() => new Error('Container not found'));
    }
    container.setAttribute('tabindex', '0');
    this.viewManager.createView(container);
    return of(undefined);
  }

  private loadBookFromAPI(): Observable<void> {
    this.bookId = +this.route.snapshot.paramMap.get('bookId')!;
    this.altBookType = this.route.snapshot.queryParamMap.get('bookType') ?? undefined;

    return this.bookService.getBookByIdFromAPI(this.bookId, false).pipe(
      switchMap((book) => {
        this.book = book;

        // Use alternative bookType from query param if provided, otherwise use primary
        const bookType = (this.altBookType as BookType) ?? book.primaryFile?.bookType ?? 'EPUB';;

        // Determine which file ID to use for progress tracking
        let bookFileId: number | undefined;
        if (this.altBookType) {
          // Look for the alternative format file with matching type
          const altFile = book.alternativeFormats?.find(f => f.bookType === this.altBookType);
          bookFileId = altFile?.id;
        } else {
          // Use the primary file
          bookFileId = book.primaryFile?.id;
        }

        return this.stateService.initializeState(this.bookId, bookFileId!).pipe(
          map(() => ({book, bookType, bookFileId}))
        );
      }),
      switchMap(({book, bookType, bookFileId}) => {
        this.progressService.initialize(this.bookId, bookType, bookFileId);
        this.selectionService.initialize(this.bookId, this.destroy$);
        this.headerService.initialize(this.bookId, book.metadata?.title || '', this.destroy$);

        // Use streaming for EPUB if query param is set, blob loading otherwise (default)
        const useStreaming = this.route.snapshot.queryParamMap.get('streaming') === 'true';
        const loadBook$ = bookType === 'EPUB' && useStreaming
          ? this.viewManager.loadEpubStreaming(this.bookId, this.altBookType)
          : this.loadBookBlob();

        return loadBook$.pipe(
          tap(() => {
            this.applyStyles();
            this.sidebarService.initialize(this.bookId, book, this.destroy$);
            this.leftSidebarService.initialize(this.bookId, this.destroy$);
            this.noteService.initialize(this.bookId, this.destroy$);
          }),
          switchMap(() => {
            if (!this.hasLoadedOnce) {
              this.hasLoadedOnce = true;
              
              const targetCfi = this.route.snapshot.queryParamMap.get('cfi');
              const targetPage = this.route.snapshot.queryParamMap.get('page');
              if (targetCfi) {
                if (targetCfi.startsWith('page=')) {
                  const pageNum = Number(targetCfi.split('=')[1]);
                  if (!isNaN(pageNum)) {
                    const targetSpineIndex = Math.max(0, pageNum - 1);
                    return this.viewManager.goTo(targetSpineIndex);
                  }
                }
                return this.viewManager.goTo(targetCfi);
              } else if (targetPage) {
                const targetSpineIndex = Math.max(0, Number(targetPage) - 1);
                return this.viewManager.goTo(targetSpineIndex);
              } else if (book.epubProgress?.cfi) {
                return this.viewManager.goTo(book.epubProgress.cfi);
              } else if (book.epubProgress?.percentage && book.epubProgress.percentage > 0) {
                return this.viewManager.goToFraction(book.epubProgress.percentage / 100);
              } else {
                return this.viewManager.goTo(0);
              }
            }
            return of(undefined);
          })
        );
      })
    );
  }

  private loadBookBlob(): Observable<void> {
    return this.bookFileService.getFileContent(this.bookId, this.altBookType).pipe(
      switchMap(fileBlob => {
        const fileUrl = URL.createObjectURL(fileBlob);
        this._fileUrl = fileUrl;
        return this.viewManager.loadEpub(fileUrl);
      })
    );
  }

  private subscribeToStateChanges(): void {
    this.stateService.state$
      .pipe(takeUntil(this.destroy$))
      .subscribe(() => this.applyStyles());
  }

  private subscribeToViewEvents(): void {
    this.viewManager.events$
      .pipe(takeUntil(this.destroy$))
      .subscribe(event => {
        switch (event.type) {
          case 'load':
            this.applyStyles();
            this.sidebarService.updateChapters();
            this.updateSectionFractions();
            break;
          case 'relocate':
            if (this.relocateTimeout) clearTimeout(this.relocateTimeout);
            this.relocateTimeout = setTimeout(() => {
              this.progressService.handleRelocateEvent(event.detail as FoliateRelocateDetail);
              this.updateBookmarkIndicator();
            }, 100);

            if (this.sectionFractionsTimeout) clearTimeout(this.sectionFractionsTimeout);
            this.sectionFractionsTimeout = setTimeout(() => {
              this.updateSectionFractions();
            }, 500);
            break;
          case 'middle-single-tap':
            this.toggleHeaderNavbarPinned();
            break;
          case 'text-selected':
            this.selectionService.handleTextSelected(event.detail as SelectionDetail, event.popupPosition);
            break;
          case 'toggle-fullscreen':
            this.toggleFullscreen();
            break;
          case 'toggle-shortcuts-help':
            this.showShortcutsHelp = !this.showShortcutsHelp;
            break;
          case 'go-first-section':
            this.viewManager.goToSection(0).subscribe();
            break;
          case 'go-last-section': {
            const s = this.progressService.currentProgressData?.section;
            if (s && s.total > 0) {
              this.viewManager.goToSection(s.total - 1).subscribe();
            }
            break;
          }
          case 'toggle-toc':
            this.sidebarService.toggle('chapters');
            break;
          case 'toggle-search':
            this.leftSidebarService.toggle('search');
            break;
          case 'toggle-notes':
            this.leftSidebarService.toggle('notes');
            break;
          case 'escape-pressed':
            if (this.showShortcutsHelp) {
              this.showShortcutsHelp = false;
            } else if (this.showNoteDialog) {
              this.noteService.closeDialog();
            } else if (this.showControls) {
              this.showControls = false;
            } else if (this.showQuickSettings) {
              this.showQuickSettings = false;
            } else if (this.showMetadata) {
              this.showMetadata = false;
            } else if (this.isFullscreen) {
              this.exitFullscreen();
            }
            break;
        }
      });
  }

  private updateSectionFractions(): void {
    this.sectionFractions = this.viewManager.getSectionFractions();
  }

  private updateBookmarkIndicator(): void {
    const currentCfi = this.progressService.currentCfi;
    this.isCurrentCfiBookmarked = currentCfi
      ? this.latestBookmarks.some(b => b.cfi === currentCfi)
      : false;
    this.headerService.setCurrentCfiBookmarked(this.isCurrentCfiBookmarked);
  }

  private applyStyles(): void {
    const renderer = this.viewManager.getRenderer();
    if (renderer) {
      this.styleService.applyStylesToRenderer(renderer, this.stateService.currentState);
      if (this.stateService.currentState.flow) {
        renderer.setAttribute?.('flow', this.stateService.currentState.flow);
      }
    }
  }

  private syncFullscreenFromBrowser(): void {
    this.isFullscreen = isAppFullscreen();
    this.headerService.setFullscreen(this.isFullscreen);
  }

  toggleFullscreen(): void {
    void toggleAppFullscreen().finally(() => this.syncFullscreenFromBrowser());
  }

  private exitFullscreen(): void {
    void exitAppFullscreen().finally(() => this.syncFullscreenFromBrowser());
  }

  onProgressChange(fraction: number): void {
    this.viewManager.goToFraction(fraction)
      .pipe(takeUntil(this.destroy$))
      .subscribe();
  }

  private toggleHeaderNavbarPinned(): void {
    this.visibilityManager.togglePinned();
  }

  @HostListener('document:mouseleave', ['$event'])
  onMouseLeave(_event: MouseEvent): void {
    this.visibilityManager.handleMouseLeave();
  }

  @HostListener('window:resize', ['$event'])
  onWindowResize(_event: Event): void {
    this.visibilityManager.updateWindowHeight(window.innerHeight);
  }

  onHeaderTriggerZoneEnter(): void {
    this.visibilityManager.handleHeaderZoneEnter();
  }

  onFooterTriggerZoneEnter(): void {
    this.visibilityManager.handleFooterZoneEnter();
  }

  handleSelectionAction(action: TextSelectionAction): void {
    if (action.type === 'note') {
      this.noteService.openNewNoteDialog();
    } else {
      this.selectionService.handleAction(action);
    }
  }

  onNoteSave(result: NoteDialogResult): void {
    this.noteService.saveNote(result);
  }

  onNoteCancel(): void {
    this.noteService.closeDialog();
  }

  onBookmarkSave(title: string): void {
    this.showBookmarkDialog = false;
    this.bookmarkTitle = '';
    this.sidebarService.createBookmark(title);
  }

  onBookmarkCancel(): void {
    this.showBookmarkDialog = false;
    this.bookmarkTitle = '';
  }
}
