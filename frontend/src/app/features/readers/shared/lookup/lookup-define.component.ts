import {ChangeDetectionStrategy, Component, DestroyRef, inject, input, signal} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';
import {LucideVolume2} from '@lucide/angular';
import {injectQuery} from '@tanstack/angular-query';

import {AppButtonComponent} from '../../../../shared/ui/button/app-button.component';
import {AppMessageComponent} from '../../../../shared/ui/message/app-message.component';
import {AppSpinnerComponent} from '../../../../shared/ui/spinner/app-spinner.component';
import {FREE_DICTIONARY} from './free-dictionary';
import {LookupQueryService} from './lookup-query.service';

/** What a dictionary says about a word. */
@Component({
  selector: 'app-lookup-define',
  imports: [AppButtonComponent, AppMessageComponent, AppSpinnerComponent, LucideVolume2, TranslocoDirective],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'readerLookup.define'">
      @if (answer.isPending()) {
        <div class="flex items-center gap-2 text-sm text-text-secondary">
          <app-spinner size="sm" [ariaLabel]="t('loading', {provider: dictionary.name})" />
          <span aria-hidden="true">{{ t('loading', {provider: dictionary.name}) }}</span>
        </div>
      } @else if (answer.isError()) {
        <app-message color="red">{{ t('failed', {provider: dictionary.name}) }}</app-message>
      } @else if (answer.data()?.length) {
        <h3 class="m-0 text-xs font-semibold text-text-secondary">{{ dictionary.name }}</h3>
        @if (playFailed()) {
          <app-message class="mt-2" color="red">{{ t('playFailed') }}</app-message>
        }
        @for (entry of answer.data(); track $index) {
          <section class="mt-2 border-border not-first-of-type:mt-4 not-first-of-type:border-t not-first-of-type:pt-3">
            <div class="flex flex-wrap items-center gap-x-2 text-sm">
              <strong class="text-base text-text-strong" lang="en">{{ entry.word }}</strong>
              @if (entry.phonetic) {
                <span class="text-text-secondary">{{ entry.phonetic }}</span>
              }
              @if (entry.audioUrl; as url) {
                <app-button iconOnly size="sm" variant="ghost" [ariaLabel]="t('play')" [title]="t('play')" (clicked)="play(url)">
                  <svg lucideVolume2 aria-hidden="true"></svg>
                </app-button>
              }
            </div>
            @for (meaning of entry.meanings; track $index) {
              <h4 class="mt-2 mb-0 text-sm italic text-text-secondary" lang="en">{{ meaning.partOfSpeech }}</h4>
              <ol class="my-1 list-decimal space-y-1.5 pl-6 text-sm" lang="en">
                @for (sense of meaning.senses; track $index) {
                  <li>
                    {{ sense.definition }}
                    @if (sense.example) {
                      <p class="m-0 italic text-text-secondary">{{ sense.example }}</p>
                    }
                  </li>
                }
              </ol>
            }
          </section>
        }
      } @else {
        <app-message>{{ t('noEntry', {provider: dictionary.name, word: word()}) }}</app-message>
      }
    </ng-container>
  `,
})
export class LookupDefineComponent {
  private readonly lookupQueries = inject(LookupQueryService);

  /** As dictionaries have it, see `wordToDefine()`. */
  readonly word = input.required<string>();

  protected readonly dictionary = FREE_DICTIONARY;
  protected readonly answer = injectQuery(() => this.lookupQueries.define(this.dictionary, this.word()));
  protected readonly playFailed = signal(false);
  private recording: HTMLAudioElement | null = null;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.stop());
  }

  protected play(url: string): void {
    this.stop();
    this.playFailed.set(false);
    const recording = new Audio(url);
    this.recording = recording;
    recording.play().catch(() => {
      // One that was stopped while it was loading fails, too.
      if (this.recording === recording) this.playFailed.set(true);
    });
  }

  private stop(): void {
    this.recording?.pause();
    this.recording = null;
  }
}
