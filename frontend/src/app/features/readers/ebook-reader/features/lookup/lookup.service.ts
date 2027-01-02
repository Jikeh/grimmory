import {inject, Injectable, signal} from '@angular/core';

import type {LookupTab} from '../../../shared/lookup/lookup.models';
import type {PopupPosition} from '../../core/event.service';
import {ReaderViewManagerService} from '../../core/view-manager.service';
import {rectInWindow} from '../../shared/range-rect.util';
import {ReaderSelectionService, type SelectionDetail} from '../selection/selection.service';

/** What the lookup card is open for. */
interface OpenedLookup {
  tab: LookupTab;
  text: string;
  /** Where the selection was in the window. */
  anchor: DOMRect;
  /** Kept here, as the selection service forgets it once the selection is gone. */
  selection: SelectionDetail;
  /** This one it forgets once the popup is hidden. */
  overlappingAnnotationId: number | null;
}

@Injectable()
export class ReaderLookupService {
  private readonly selectionService = inject(ReaderSelectionService);
  private readonly viewManager = inject(ReaderViewManagerService);

  private readonly _opened = signal<OpenedLookup | null>(null);
  readonly opened = this._opened.asReadonly();

  /** In place of the popup. The selection stays. */
  open(tab: LookupTab): void {
    const selection = this.selectionService.getCurrentSelection();
    if (!selection) return;
    // Before the popup is hidden, which clears the highlight that the selection overlaps.
    const {lookupText, overlappingAnnotationId} = this.selectionService.state();
    this._opened.set({tab, text: lookupText, anchor: rectInWindow(selection.range), selection, overlappingAnnotationId});
    this.selectionService.hidePopup();
  }

  close(): void {
    this._opened.set(null);
    this.selectionService.handleAction({type: 'dismiss'});
    this.viewManager.focusBook();
  }

  /** A new selection closes the card and gets the popup. Touch screens report a selection again a bit later, when its card can be open already. */
  handleTextSelected(detail: SelectionDetail, popupPosition?: PopupPosition): void {
    if (this._opened()?.selection.cfi === detail.cfi) return;
    this._opened.set(null);
    this.selectionService.handleTextSelected(detail, popupPosition);
  }
}
