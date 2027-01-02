import {provideZonelessChangeDetection} from '@angular/core';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {getTranslocoModule} from '../../../../core/testing/transloco-testing';
import {TextSelectionPopupComponent} from './selection-popup.component';

describe('TextSelectionPopupComponent', () => {
  const action = vi.fn();
  let fixture: ComponentFixture<TextSelectionPopupComponent>;

  beforeEach(() => {
    setTouchScreen(false);
    TestBed.configureTestingModule({imports: [TextSelectionPopupComponent, getTranslocoModule()], providers: [provideZonelessChangeDetection()]});
  });

  afterEach(() => {
    TestBed.resetTestingModule();
    vi.resetAllMocks();
  });

  function setTouchScreen(isTouchScreen: boolean): void {
    vi.stubGlobal('matchMedia', (query: string) => ({matches: isTouchScreen && query === '(pointer: coarse)'}));
  }

  function show(inputs: {lookupText: string; linkUrl?: string; overlappingAnnotationId?: number}): void {
    fixture = TestBed.createComponent(TextSelectionPopupComponent);
    for (const [name, value] of Object.entries(inputs)) fixture.componentRef.setInput(name, value);
    fixture.componentRef.setInput('visible', true);
    fixture.componentInstance.action.subscribe(action);
    fixture.detectChanges();
  }

  const buttons = () => [...(fixture.nativeElement as HTMLElement).querySelectorAll<HTMLButtonElement>('.text-selection-popup button')];
  const titles = () => buttons().map(button => button.title);

  it('has Define after the buttons it had, and before Delete', () => {
    show({lookupText: 'house', linkUrl: 'chapter2.xhtml', overlappingAnnotationId: 8});

    expect(titles()).toEqual(['Copy Text', 'Go to Link', 'Search in book', 'Annotate', 'Add Note', 'Define', 'Delete Annotation']);
  });

  it('asks for a definition', () => {
    show({lookupText: 'house'});

    buttons().at(-1)!.click();

    expect(action).toHaveBeenCalledExactlyOnceWith({type: 'define'});
  });

  it.each([
    'house', 'look up', 'up to date', '“Well, well, well!”', 'well-known old don’ts', 'house —', 'e.g.', '我很高兴', 'می\u200Cخواهم خانه بزرگ',
  ])('defines up to three words: %s', lookupText => {
    show({lookupText});

    expect(titles()).toContain('Define');
  });

  it.each([
    '', '—', '…!', 'on the other hand', 'yes—no—maybe—so', '我不知道你在说什么但是我很高兴', 'ฉันไม่รู้ว่าคุณกำลังพูดอะไร',
  ])('defines nothing else: %s', lookupText => {
    show({lookupText});

    expect(titles()).toEqual(['Copy Text', 'Search in book', 'Annotate', 'Add Note']);
  });

  describe('on a touch screen', () => {
    beforeEach(() => setTouchScreen(true));

    it('has one button for all lookups', () => {
      show({lookupText: 'house', overlappingAnnotationId: 8});
      expect(titles()).toEqual(['Copy Text', 'Search in book', 'Annotate', 'Add Note', 'Look up', 'Delete Annotation']);

      buttons()[4].click();

      expect(action).toHaveBeenCalledExactlyOnceWith({type: 'lookup'});
    });

    it('has none when no lookup applies', () => {
      show({lookupText: 'on the other hand'});

      expect(titles()).not.toContain('Look up');
    });
  });
});
