import {TestBed} from '@angular/core/testing';
import {of} from 'rxjs';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {ReaderViewManagerService} from '../../core/view-manager.service';
import {ReaderLeftSidebarService} from '../../layout/panel/panel.service';
import {ReaderAnnotationHttpService} from '../annotations/annotation.service';
import {ReaderSelectionService, type SelectionDetail} from '../selection/selection.service';
import {ReaderLookupService} from './lookup.service';

describe('ReaderLookupService', () => {
  const viewManager = {
    addAnnotation: vi.fn(() => of(undefined)),
    deleteAnnotation: vi.fn(() => of(undefined)),
    clearSelection: vi.fn(),
    focusBook: vi.fn(),
  };
  let service: ReaderLookupService;
  let selectionService: ReaderSelectionService;
  let paragraph: HTMLElement;

  beforeEach(() => {
    paragraph = document.createElement('p');
    paragraph.innerHTML = 'disse<br>che no';
    document.body.append(paragraph);
    Range.prototype.getBoundingClientRect = () => new DOMRect(100, 200, 50, 20);
    TestBed.configureTestingModule({
      providers: [
        ReaderLookupService,
        ReaderSelectionService,
        {provide: ReaderViewManagerService, useValue: viewManager},
        {provide: ReaderAnnotationHttpService, useValue: {}},
        {provide: ReaderLeftSidebarService, useValue: {}},
      ],
    });
    service = TestBed.inject(ReaderLookupService);
    selectionService = TestBed.inject(ReaderSelectionService);
    selectionService.initialize(41);
  });

  afterEach(() => {
    Reflect.deleteProperty(Range.prototype, 'getBoundingClientRect');
    paragraph.remove();
    TestBed.resetTestingModule();
    vi.clearAllMocks();
  });

  function selection(cfi = 'epubcfi(/6/2!/4,/2/1:0,/2/3:3)'): SelectionDetail {
    const range = document.createRange();
    range.setStart(paragraph.firstChild!, 0);
    range.setEnd(paragraph.lastChild!, 3);
    return {text: 'disseche', cfi, range, index: 3};
  }

  /** As the reader does for each one that the book reports. */
  function select(detail: SelectionDetail): void {
    if (service.isOpenOn(detail.cfi)) return;
    service.giveWay();
    selectionService.handleTextSelected(detail);
  }

  it('opens the card on the selection, whose popup goes', () => {
    const detail = selection('epubcfi(/6/2!/4/2,/1:0,/1:5)');
    selectionService.setAnnotations([{id: 8, bookId: 41, cfi: 'epubcfi(/6/2!/4/2,/1:2,/1:9)', text: '', color: '#FACC15', style: 'highlight', createdAt: ''}]);
    select(detail);

    service.open('define');

    expect(service.opened()).toEqual({tab: 'define', text: 'disse che', anchor: new DOMRect(100, 200, 50, 20), selection: detail, overlappingAnnotationId: 8});
    expect(selectionService.state().visible).toBe(false);
    expect(viewManager.clearSelection, 'it stays highlighted').not.toHaveBeenCalled();
  });

  it('opens nothing without a selection', () => {
    service.open('define');

    expect(service.opened()).toBeNull();
  });

  it('leaves the book as it was when the card is closed', () => {
    select(selection());
    service.open('define');

    service.close();

    expect(service.opened()).toBeNull();
    expect(viewManager.clearSelection).toHaveBeenCalledOnce();
    expect(viewManager.focusBook).toHaveBeenCalledOnce();
    expect(selectionService.getCurrentSelection()).toBeNull();
  });

  it('stays open when a touch screen reports the same selection again', () => {
    select(selection());
    service.open('define');

    select(selection());

    expect(service.opened()).not.toBeNull();
    expect(selectionService.state().visible).toBe(false);
  });

  it('closes for a new selection, which keeps its popup', () => {
    select(selection());
    service.open('define');
    const another = selection('epubcfi(/6/2!/4,/4/1:0,/4/1:3)');

    select(another);

    expect(service.opened()).toBeNull();
    expect(selectionService.state().visible).toBe(true);
    expect(selectionService.getCurrentSelection()).toBe(another);
    expect(viewManager.clearSelection).not.toHaveBeenCalled();
  });
});
