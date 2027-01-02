import {provideZonelessChangeDetection} from '@angular/core';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import type {MoonReaderPlace} from '../data/moon-sync.models';
import {MoonJumpPromptComponent} from './moon-jump-prompt.component';

const NOW = new Date('2026-12-25T12:00:00Z');
const PLACE: MoonReaderPlace = {
  undone: false, ask: true, moonPlace: '15@0#24956', cfi: 'epubcfi(/6/8!/4/6)', page: null, percent: 34.24, chapter: 'Cyclops', readAt: '2026-12-25T10:00:00Z', skipped: null,
  grimmoryPercent: 12, readerPlaceKept: true, sentToMoon: true, pagesSentToMoon: true, dryRun: false,
};

describe('MoonJumpPromptComponent', () => {
  let fixture: ComponentFixture<MoonJumpPromptComponent>;
  const answers = {jump: vi.fn(), stay: vi.fn(), later: vi.fn()};
  const onDocument = vi.fn();

  beforeEach(() => {
    vi.useFakeTimers({now: NOW, toFake: ['Date']});
    TestBed.configureTestingModule({imports: [MoonJumpPromptComponent, getTranslocoModule()], providers: [provideZonelessChangeDetection()]});
    document.addEventListener('keydown', onDocument);
  });

  afterEach(() => {
    document.removeEventListener('keydown', onDocument);
    TestBed.resetTestingModule();
    vi.useRealTimers();
    vi.clearAllMocks();
  });

  function show(place: Partial<MoonReaderPlace> = {}, grimmoryPercent = 12, shownPage: number | null = null): void {
    fixture = TestBed.createComponent(MoonJumpPromptComponent);
    document.body.append(element());
    fixture.componentRef.setInput('place', {...PLACE, ...place});
    fixture.componentRef.setInput('grimmoryPercent', grimmoryPercent);
    fixture.componentRef.setInput('shownPage', shownPage);
    fixture.componentInstance.jump.subscribe(answers.jump);
    fixture.componentInstance.stay.subscribe(answers.stay);
    fixture.componentInstance.later.subscribe(answers.later);
    fixture.detectChanges();
  }

  const element = () => fixture.nativeElement as HTMLElement;
  const dialog = () => element().querySelector<HTMLElement>('[role=dialog]')!;
  const text = () => dialog().textContent.replace(/\s+/g, ' ').trim();
  const button = (label: string) => [...element().querySelectorAll('button')].find(candidate => candidate.textContent.trim() === label)!;
  const press = (key: string) => dialog().dispatchEvent(new KeyboardEvent('keydown', {key, bubbles: true}));

  it('says where both sides are, and since when', () => {
    show();

    expect(text()).toContain('Moon+ is at another place in this book');
    expect(text()).toMatch(/Moon\+ ?34\.2% ?Cyclops ?Saved 2 hours ago ?Grimmory ?12%/);
    expect(text()).toContain('If you stay, Grimmory\'s position is sent to Moon+.');
  });

  it('gives the pages of a PDF', () => {
    show({moonPlace: '99', cfi: null, page: 100, percent: 29.6, chapter: null}, 6.8, 23);

    expect(text()).toMatch(/Moon\+ ?29\.6% ?Page 100 ?Saved 2 hours ago ?Grimmory ?6\.8% ?Page 23/);
    expect(button('Jump to page 100')).toBeDefined();
    expect(button('Stay on page 23')).toBeDefined();
  });

  it('leaves out what isn\'t known, or doesn\'t happen', () => {
    show({chapter: null, sentToMoon: false, readAt: '2026-12-25T12:05:00Z'}, 0);

    expect(text()).toMatch(/Moon\+ ?34\.2% ?Saved now ?Grimmory ?0% ?Stay at 0%/);
  });

  it.each([
    ['BACKWARDS', 0.4, 'Moon+ is back at the start of the book.'],
    ['BACKWARDS', 34.2, 'Moon+ is behind, and may have opened the book without knowing'],
    ['APART', 34.2, 'Neither side knew the other\'s place when you read on there.'],
    ['STALE', 34.2, 'Moon+ was there once before.'],
  ] as const)('says why a position would be left alone: %s at %d%%', (skipped, percent, reason) => {
    show({skipped, percent});

    expect(text()).toContain(reason);
  });

  it('says in a dry run that nothing happens', () => {
    show({dryRun: true});

    expect(text()).toContain('This is a dry run');
    expect(text()).not.toContain('is sent to Moon+');
  });

  it('jumps or stays', () => {
    show();

    button('Jump to 34.2%').click();
    expect(answers.jump).toHaveBeenCalledOnce();
    button('Stay at 12%').click();
    expect(answers.stay).toHaveBeenCalledOnce();
  });

  it('can\'t be answered twice', () => {
    show();
    fixture.componentRef.setInput('jumping', true);
    fixture.detectChanges();

    for (const again of [button('Jump to 34.2%'), button('Stay at 12%')]) {
      expect(again.getAttribute('aria-disabled')).toBe('true');
      expect(again.disabled, 'would lose the focus').toBe(false);
      again.click();
    }
    expect(answers.jump).not.toHaveBeenCalled();
    expect(answers.stay).not.toHaveBeenCalled();
  });

  it('closes with Escape, and keeps every key from the reader', () => {
    show();

    press(' ');
    press('ArrowRight');
    expect(answers.later).not.toHaveBeenCalled();
    press('Escape');

    expect(answers.later).toHaveBeenCalledOnce();
    expect(onDocument).not.toHaveBeenCalled();
  });

  it('has a name and a description', () => {
    show();

    for (const attribute of ['aria-labelledby', 'aria-describedby']) {
      expect(document.getElementById(dialog().getAttribute(attribute)!)?.textContent).toBeTruthy();
    }
  });
});
