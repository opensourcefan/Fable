import {Component, EventEmitter, OnDestroy, OnInit, Output, inject} from '@angular/core';
import {filter, Subject, Subscription} from 'rxjs';
import {takeUntil} from 'rxjs/operators';
import {NavigationEnd, Router} from '@angular/router';
import {ProgressSpinner} from 'primeng/progressspinner';
import {DirectoryTreeService, DirectoryRootNode} from '../../service/directory-tree.service';
import {DirectoryFilterService, DirectorySelection} from '../../service/directory-filter.service';
import {BookService} from '../../service/book.service';
import {DirectoryTreeNodeComponent} from '../directory-tree-node/directory-tree-node.component';
import {Book} from '../../model/book.model';
import {BookState} from '../../model/state/book-state.model';

@Component({
  selector: 'app-directory-mobile-panel',
  standalone: true,
  imports: [ProgressSpinner, DirectoryTreeNodeComponent],
  template: `
    <div class="dir-mobile-panel">
      <div class="dir-mobile-panel__close-header">
        <span class="dir-mobile-panel__close-title">Folders</span>
        <div class="dir-mobile-panel__header-actions">
          @if (selectedPath !== null) {
            <button type="button" class="dir-mobile-panel__clear-btn" (click)="clearDirectoryFilter()" aria-label="Clear folder filter">
              <i class="pi pi-undo" aria-hidden="true"></i>
              <span>Clear</span>
            </button>
          }
          <button type="button" class="dir-mobile-panel__close-btn" (click)="panelClose.emit()" aria-label="Close">
            <i class="pi pi-times"></i>
          </button>
        </div>
      </div>
      @if (loading) {
        <div class="dir-mobile-panel__loading">
          <p-progress-spinner strokeWidth="4" styleClass="dir-panel-spinner"></p-progress-spinner>
        </div>
      } @else if (tree.length === 0) {
        <div class="dir-mobile-panel__empty">No folders found</div>
      } @else {
        @for (root of tree; track root.libraryPathId) {
          <div class="dir-tree-root">
            <div class="dir-tree-root__row">
              @if (root.children && root.children.length > 0) {
                <button type="button"
                        class="dir-tree-root__toggle"
                        (click)="toggleRoot(root, $event)"
                        [attr.aria-label]="isRootExpanded(root) ? 'Collapse' : 'Expand'">
                  {{ isRootExpanded(root) ? '−' : '+' }}
                </button>
              } @else {
                <span class="dir-tree-root__toggle-slot" aria-hidden="true"></span>
              }

              <button type="button"
                      class="dir-tree-root__header"
                      [class.dir-tree-root__header--branch]="root.children && root.children.length > 0"
                      [class.dir-tree-root__header--selected]="isRootSelected(root)"
                      (click)="onRootRowClick(root, $event)">
                <span class="dir-tree-root__label">
                  @if (!isLibraryRoute) {
                    <span class="dir-tree-root__libname">{{ root.libraryName }}: </span>
                  }{{ getShortPath(root.rootPath) }}
                </span>
              </button>
            </div>

            @if (isRootExpanded(root) && root.children && root.children.length > 0) {
              <ul class="dir-tree-children">
                @for (child of root.children; track child.path) {
                  <app-directory-tree-node
                    [node]="child"
                    [libraryPathId]="root.libraryPathId"
                    [selectedPath]="selectedPath"
                    [selectedLibraryPathId]="selectedLibraryPathId"
                    (nodeSelected)="onNodeSelected($event)">
                  </app-directory-tree-node>
                }
              </ul>
            }
          </div>
        }
      }
    </div>
  `,
  styles: [`
    :host {
      display: flex;
      flex-direction: column;
      height: 100%;
      width: 100%;
      --dir-tree-row-height: 2rem;
      --dir-tree-row-radius: 8px;
      --dir-tree-row-font-size: 0.95rem;
      --dir-tree-toggle-slot-width: 1.35rem;
      --dir-tree-row-gap: 0.35rem;
      --dir-tree-row-padding-inline: 0.65rem;
      --dir-tree-indent: 1rem;
      --dir-tree-hover-background: color-mix(in srgb, var(--p-primary-color) 10%, transparent);
      --dir-tree-branch-background: color-mix(in srgb, var(--p-primary-color) 5%, transparent);
      --dir-tree-selected-background: color-mix(in srgb, var(--p-primary-color) 15%, transparent);
    }

    .dir-mobile-panel {
      flex: 1 1 auto;
      height: 100%;
      overflow-y: auto;
      min-width: 220px;
      max-width: 320px;
    }
    .dir-mobile-panel__close-header {
      display: flex;
      align-items: center;
      justify-content: space-between;
      padding: 0.5rem 0.75rem;
      border-bottom: 1px solid var(--p-content-border-color);
      margin-bottom: 0.5rem;
    }
    .dir-mobile-panel__close-title {
      font-weight: 600;
      font-size: 1rem;
      color: var(--p-text-color);
    }
    .dir-mobile-panel__header-actions {
      display: inline-flex;
      align-items: center;
      gap: 0.35rem;
    }
    .dir-mobile-panel__clear-btn {
      display: inline-flex;
      align-items: center;
      gap: 0.3rem;
      min-height: 32px;
      padding: 0 0.55rem;
      border: 1px solid var(--p-content-border-color);
      border-radius: 999px;
      background: transparent;
      color: var(--p-primary-color);
      font-size: 0.8rem;
      font-weight: 600;
      cursor: pointer;

      i {
        font-size: 0.78rem;
      }
    }
    .dir-mobile-panel__close-btn {
      background: transparent;
      border: none;
      color: var(--p-text-muted-color);
      cursor: pointer;
      font-size: 1.1rem;
      display: flex;
      align-items: center;
      justify-content: center;
      width: 36px;
      height: 36px;
      min-width: 36px;
      padding: 0;
      border-radius: 50%;
      transition: background 0.2s;
      &:hover {
        background: var(--p-surface-800);
        color: var(--p-text-color);
      }
    }
    .dir-mobile-panel__loading,
    .dir-mobile-panel__empty {
      padding: 1.5rem;
      text-align: center;
      color: var(--p-text-muted-color, #9ca3af);
      font-size: 0.82rem;
    }

    .dir-tree-root {
      margin-bottom: 0.2rem;
    }

    .dir-tree-root__row {
      display: grid;
      grid-template-columns: var(--dir-tree-toggle-slot-width) minmax(0, 1fr);
      align-items: center;
      column-gap: var(--dir-tree-row-gap);
      margin: 0 0.25rem;
    }

    .dir-tree-root__toggle,
    .dir-tree-root__toggle-slot {
      width: var(--dir-tree-toggle-slot-width);
      height: var(--dir-tree-toggle-slot-width);
      display: inline-flex;
      align-items: center;
      justify-content: center;
      flex-shrink: 0;
    }

    .dir-tree-root__toggle {
      border: none;
      background: none;
      padding: 0;
      cursor: pointer;
      color: var(--p-text-muted-color, #6b7280);
      font-size: 1.2rem;
      font-weight: 700;
      line-height: 1;
    }

    .dir-tree-root__header {
      display: flex;
      align-items: center;
      justify-content: flex-start;
      gap: 0.5rem;
      min-height: var(--dir-tree-row-height);
      width: 100%;
      padding: 0 var(--dir-tree-row-padding-inline);
      border: none;
      border-radius: var(--dir-tree-row-radius);
      background: none;
      color: var(--p-text-color);
      font-size: var(--dir-tree-row-font-size);
      font-weight: 600;
      text-align: left;
      cursor: pointer;

      &--branch {
        background: var(--dir-tree-branch-background);
      }
    }

    .dir-tree-root__header:hover {
      background: var(--dir-tree-hover-background);
      color: var(--p-text-color);
    }

    .dir-tree-root__header--selected {
      background: var(--dir-tree-selected-background);
      color: var(--p-primary-color);
    }

    .dir-tree-root__label {
      display: block;
      flex: 1;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
      text-align: left;
      line-height: 1.35;
    }

    .dir-tree-root__libname {
      color: var(--p-text-muted-color, #6b7280);
      font-weight: 400;
    }

    .dir-tree-children {
      list-style: none;
      margin: 0;
      padding: 0;
      padding-left: var(--dir-tree-indent);
    }
  `]
})
export class DirectoryMobilePanelComponent implements OnInit, OnDestroy {
  @Output() panelClose = new EventEmitter<void>();
  tree: DirectoryRootNode[] = [];
  loading = false;
  selectedPath: string | null = null;
  selectedLibraryPathId: number | null = null;
  currentLibraryId: number | null = null;
  isLibraryRoute = false;
  private expandedRootIds = new Set<number>();
  private lastTreeSignature = '';
  private pendingReload = false;
  private loadSubscription?: Subscription;

  private destroy$ = new Subject<void>();
  private router = inject(Router);
  private treeService = inject(DirectoryTreeService);
  private filterService = inject(DirectoryFilterService);
  private bookService = inject(BookService);

  ngOnInit(): void {
    // 1. Initialize route
    this.onRouteChange();

    // 2. Track route changes
    this.router.events.pipe(
      filter(e => e instanceof NavigationEnd),
      takeUntil(this.destroy$)
    ).subscribe(() => this.onRouteChange());

    // 3. Track selected filter
    this.filterService.filter$.pipe(takeUntil(this.destroy$)).subscribe(f => {
      this.syncSelectionFromFilter(f);
    });

    // 4. Track book state changes
    this.bookService.bookState$.pipe(takeUntil(this.destroy$)).subscribe(state => {
      this.handleBookStateChanged(state);
    });
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
    this.loadSubscription?.unsubscribe();
  }

  clearDirectoryFilter(): void {
    const scopeKey = this.filterService.getScopeKeyFromUrl(this.router.url);
    if (scopeKey) {
      this.filterService.clearScope(scopeKey);
    } else {
      this.filterService.clear();
    }
    this.panelClose.emit();
  }

  onNodeSelected(event: {libraryPathId: number; fileSubPath: string}): void {
    const scopeKey = this.filterService.getScopeKeyFromUrl(this.router.url);
    if (!scopeKey) {
      return;
    }

    this.filterService.setFilter({...event, scopeKey});
    this.panelClose.emit();
  }

  selectRoot(root: DirectoryRootNode): void {
    const fileSubPath = '';
    const scopeKey = this.filterService.getScopeKeyFromUrl(this.router.url);
    if (!scopeKey) {
      return;
    }

    this.filterService.setFilter({libraryPathId: root.libraryPathId, fileSubPath, scopeKey});
    this.panelClose.emit();
  }

  isRootSelected(root: DirectoryRootNode): boolean {
    return this.selectedLibraryPathId === root.libraryPathId && this.selectedPath === '';
  }

  isRootExpanded(root: DirectoryRootNode): boolean {
    return this.expandedRootIds.has(root.libraryPathId);
  }

  onRootRowClick(root: DirectoryRootNode, event: MouseEvent): void {
    event.stopPropagation();
    this.selectRoot(root);
  }

  toggleRoot(root: DirectoryRootNode, event: MouseEvent): void {
    event.stopPropagation();
    if (this.isRootExpanded(root)) {
      this.expandedRootIds.delete(root.libraryPathId);
      return;
    }
    this.expandedRootIds.add(root.libraryPathId);
  }

  getShortPath(fullPath: string): string {
    const parts = fullPath.replace(/\\/g, '/').split('/');
    return parts[parts.length - 1] || fullPath;
  }

  private onRouteChange(): void {
    const url = this.router.url.split('?')[0].split('#')[0];
    const libraryMatch = url.match(/^\/library\/(\d+)\/books/);
    let libraryIdChanged = false;

    if (libraryMatch) {
      const newLibId = parseInt(libraryMatch[1], 10);
      this.isLibraryRoute = true;
      if (newLibId !== this.currentLibraryId) {
        this.currentLibraryId = newLibId;
        this.tree = [];
        this.expandedRootIds.clear();
        libraryIdChanged = true;
      }
    } else {
      this.isLibraryRoute = false;
      if (this.currentLibraryId !== null) {
        this.currentLibraryId = null;
        this.tree = [];
        this.expandedRootIds.clear();
        libraryIdChanged = true;
      }
    }

    if (libraryIdChanged || this.tree.length === 0) {
      this.loadTree();
    }

    this.syncSelectionFromFilter(this.filterService.currentFilter);
  }

  private handleBookStateChanged(state: BookState): void {
    if (!state.loaded || state.error) {
      return;
    }

    const nextSignature = this.buildTreeSignature(state.books || []);
    if (!this.lastTreeSignature) {
      this.lastTreeSignature = nextSignature;
      return;
    }

    if (nextSignature === this.lastTreeSignature) {
      return;
    }

    this.lastTreeSignature = nextSignature;
    this.treeService.invalidateAll();
    this.refreshTree();
  }

  private buildTreeSignature(books: Book[]): string {
    const uniquePaths = new Set<string>();
    for (const book of books) {
      if (book.primaryFile) {
        const libId = book.libraryId ?? -1;
        const pathId = book.libraryPath?.id ?? -1;
        const subPath = book.primaryFile.fileSubPath ?? '';
        const isFolder = book.primaryFile.folderBased ? '1' : '0';
        const folderName = book.primaryFile.folderBased ? (book.primaryFile.fileName ?? '') : '';
        uniquePaths.add(`${libId}|${pathId}|${subPath}|${isFolder}|${folderName}`);
      }
    }
    return Array.from(uniquePaths).sort().join('\n');
  }

  private refreshTree(): void {
    if (this.loading) {
      this.pendingReload = true;
      return;
    }

    this.loadTree();
  }

  private flushPendingReload(): void {
    if (!this.pendingReload) {
      return;
    }

    this.pendingReload = false;
    this.loadTree();
  }

  private loadTree(): void {
    this.loadSubscription?.unsubscribe();
    this.loading = true;
    const obs = this.currentLibraryId !== null
      ? this.treeService.getTreeForLibrary(this.currentLibraryId)
      : this.treeService.getAllLibrariesTree();
    this.loadSubscription = obs.pipe(takeUntil(this.destroy$)).subscribe({
      next: tree => {
        this.tree = tree;
        this.expandedRootIds.forEach(rootId => {
          if (!tree.some(root => root.libraryPathId === rootId)) {
            this.expandedRootIds.delete(rootId);
          }
        });
        this.loading = false;
        this.flushPendingReload();
      },
      error: () => {
        this.tree = [];
        this.loading = false;
        this.flushPendingReload();
      }
    });
  }

  private syncSelectionFromFilter(filter: DirectorySelection | null): void {
    const scopeKey = this.filterService.getScopeKeyFromUrl(this.router.url);
    const scopedFilter = this.filterService.getScopedFilter(scopeKey, filter);
    this.selectedPath = scopedFilter?.fileSubPath ?? null;
    this.selectedLibraryPathId = scopedFilter?.libraryPathId ?? null;
  }
}
