import {A11yModule} from '@angular/cdk/a11y';
import {ChangeDetectionStrategy, Component, computed, inject, input, output, type OutputEmitterRef} from '@angular/core';
import {TranslocoDirective, TranslocoService} from '@jsverse/transloco';
import {intlFormatDistance, min} from 'date-fns';

import type {MoonReaderPlace} from '../data/moon-sync.models';
import {MoonPercentPipe} from '../moon-percent.pipe';
import {skippedAs} from '../skipped-as';

/** Asks in a reader whether to go where Moon+ is, or to stay where Grimmory is. */
@Component({
  selector: 'app-moon-jump-prompt',
  imports: [A11yModule, MoonPercentPipe, TranslocoDirective],
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: './moon-jump-prompt.component.scss',
  template: `
    <!-- The reader turns pages and closes things by keys that reach the document. -->
    <div class="overlay" tabindex="-1" cdkTrapFocus cdkTrapFocusAutoCapture *transloco="let t; prefix: 'moonSync.reader'"
         (keydown)="$event.stopPropagation()" (keydown.escape)="later.emit()">
      @let moon = place().percent | moonPercent;
      @let grimmory = grimmoryPercent() | moonPercent;
      @let moonPage = place().page;
      @let grimmoryPage = shownPage();
      <!-- Not a button first: whoever is turning pages with the space bar or Enter would press it. -->
      <div class="dialog" role="dialog" aria-modal="true" aria-labelledby="moon-jump-title" aria-describedby="moon-jump-text" tabindex="-1" cdkFocusInitial>
        <h2 id="moon-jump-title">{{ t('title') }}</h2>
        <div id="moon-jump-text" class="text">
          <dl>
            <dt>Moon+</dt>
            <dd>
              <strong>{{ moon }}</strong>
              @if (place().chapter; as chapter) {
                <span class="chapter">{{ chapter }}</span>
              } @else if (moonPage !== null) {
                <span class="chapter">{{ t('atPage', {page: moonPage}) }}</span>
              }
              <span class="muted">{{ t('saved', {ago: ago()}) }}</span>
            </dd>
            <dt>Grimmory</dt>
            <dd>
              <strong>{{ grimmory }}</strong>
              @if (grimmoryPage !== null) {
                <span class="chapter">{{ t('atPage', {page: grimmoryPage}) }}</span>
              }
            </dd>
          </dl>
          @if (skipped(); as reason) {
            <p>{{ t('skipped.' + reason) }}</p>
          }
          @if (place().dryRun) {
            <p>{{ t('dryRun') }}</p>
          } @else if (place().sentToMoon) {
            <p>{{ t('sentToMoon') }}</p>
          }
        </div>
        <div class="buttons">
          <button type="button" class="stay" [attr.aria-disabled]="jumping()" (click)="answer(stay)">{{ grimmoryPage === null ? t('stay', {grimmory}) : t('stayOnPage', {page: grimmoryPage}) }}</button>
          <button type="button" class="jump" [attr.aria-disabled]="jumping()" [attr.aria-busy]="jumping()" (click)="answer(jump)">{{ moonPage === null ? t('jump', {moon}) : t('jumpToPage', {page: moonPage}) }}</button>
        </div>
      </div>
    </div>
  `,
})
export class MoonJumpPromptComponent {
  private readonly transloco = inject(TranslocoService);

  readonly place = input.required<MoonReaderPlace>();
  /** Where the reader is, or is about to open. */
  readonly grimmoryPercent = input.required<number>();
  /** The same in a PDF, if it is known. */
  readonly shownPage = input<number | null>(null);
  readonly jumping = input(false);

  readonly jump = output();
  readonly stay = output();
  /** Neither, for now. */
  readonly later = output();

  protected readonly skipped = computed(() => {
    const {skipped, percent, moonPlace} = this.place();
    return skipped && skippedAs({result: skipped, incomingPercent: percent, moonPlace});
  });

  /** The buttons aren't disabled while jumping: the focus would leave the dialog, and keys would turn pages again. */
  protected answer(chosen: OutputEmitterRef<void>): void {
    if (!this.jumping()) {
      chosen.emit();
    }
  }

  protected readonly ago = computed(() => {
    const now = new Date();
    // The phone's clock can be ahead.
    return intlFormatDistance(min([this.place().readAt, now]), now, {locale: this.transloco.getActiveLang(), numeric: 'auto'});
  });
}
