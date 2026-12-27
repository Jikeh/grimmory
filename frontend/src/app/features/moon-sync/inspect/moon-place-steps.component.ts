import {ChangeDetectionStrategy, Component, computed, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';

import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import type {MoonInspection} from '../data/moon-sync.models';
import {MoonPercentPipe} from '../moon-percent.pipe';
import {MoonExcerptComponent} from './moon-excerpt.component';
import {MoonFactComponent} from './moon-fact.component';

/** Each step from Moon+'s position to the place in Grimmory, and why there is none after the one that leads nowhere. */
@Component({
  selector: 'app-moon-place-steps',
  imports: [TranslocoDirective, AppMessageComponent, MoonExcerptComponent, MoonFactComponent, MoonPercentPipe],
  host: {class: 'block @container'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'moonSync.inspect'">
      @let position = inspection().position;
      @let conversion = inspection().conversion;
      @if (inspection().bookError; as error) {
        <app-message color="red">{{ t('bookError') }} <span class="break-words">{{ error }}</span></app-message>
      }
      @if (position && conversion) {
        <ol class="m-0 flex list-none flex-col divide-y divide-border p-0">
          @if (inspection().renderMode; as mode) {
            <li class="py-3 first:pt-0">
              <h4 class="m-0 mb-1 text-sm font-semibold text-text-strong">{{ t('step.renderMode') }}</h4>
              <p class="m-0">{{ t(mode.trimBlankSpace ? 'renderMode.trimmed' : 'renderMode.untrimmed') }} {{ t(mode.calibrated ? 'renderMode.calibrated' : 'renderMode.assumed') }}</p>
            </li>
          }
          @if (steps()?.chapter; as chapter) {
            <li class="py-3">
              <h4 class="m-0 mb-1 text-sm font-semibold text-text-strong">{{ t('step.chapter', {chapter: position.chapter}) }}</h4>
              <dl class="m-0">
                <div appMoonFact [label]="t('chapterTitle')">{{ chapter.title ?? t('unknown') }}</div>
                <div appMoonFact [label]="t('chapterFiles')">
                  @for (file of chapter.files; track file.index) {
                    <div>{{ t('fileFrom', {file: fileName(file), from: file.htmlFrom}) }}</div>
                  } @empty {
                    {{ t('noFiles') }}
                  }
                </div>
                <div appMoonFact [label]="t('chunks')">{{ chapter.chunks }}</div>
              </dl>
            </li>
          }
          @if (steps()?.chunk; as chunk) {
            <li class="py-3">
              <h4 class="m-0 mb-1 text-sm font-semibold text-text-strong">{{ t('step.chunk', {chunk: position.split}) }}</h4>
              <dl class="m-0">
                <div appMoonFact [label]="t('chunkHtml')">{{ t('range', {from: chunk.htmlStart, to: chunk.htmlEnd}) }}</div>
                <div appMoonFact [label]="t('renderedOffset')">{{ t('offsetOf', {offset: position.offset, length: chunk.renderedLength}) }}</div>
                <div appMoonFact [label]="t('plainOffset')">{{ chunk.plainOffset }}</div>
                <div appMoonFact [label]="t('textThere')"><app-moon-excerpt [text]="chunk.text" /></div>
              </dl>
              @if ((position.offset ?? 0) > chunk.renderedLength) {
                <app-message class="mt-2" color="amber">{{ t('pastTheEnd') }}</app-message>
              }
              @if (chunk.inexactFrom !== null) {
                <app-message class="mt-2" color="neutral">{{ t('inexactFrom', {from: chunk.inexactFrom}) }} {{ chunk.inexactReason }}</app-message>
              }
            </li>
          }
          @if (steps()?.section; as section) {
            <li class="py-3">
              <h4 class="m-0 mb-1 text-sm font-semibold text-text-strong">{{ t('step.section') }}</h4>
              <dl class="m-0">
                <div appMoonFact [label]="t('file')">{{ fileName(section) }}</div>
                <div appMoonFact [label]="t('sectionOffset')">{{ section.offset }}</div>
                <div appMoonFact [label]="t('textThere')"><app-moon-excerpt [text]="section.text" /></div>
              </dl>
            </li>
          }
          @if (steps()?.place; as place) {
            <li class="py-3">
              <h4 class="m-0 mb-1 text-sm font-semibold text-text-strong">{{ t('step.place') }}</h4>
              <dl class="m-0">
                <div appMoonFact label="CFI"><code class="break-all">{{ place.cfi }}</code></div>
                @if (place.href) {
                  <div appMoonFact [label]="t('href')"><code class="break-all">{{ place.href }}</code></div>
                }
                <div appMoonFact [label]="t('exact')">{{ t(place.exact ? 'isExact' : 'isInexact') }}</div>
              </dl>
            </li>
          }
          @if (steps()?.failure; as failure) {
            <li class="py-3">
              <app-message color="amber">
                {{ t('failure.' + failure) }}
                @if (steps()?.detail; as detail) {
                  <span class="break-words">{{ detail }}</span>
                }
              </app-message>
            </li>
          }
          @if (inspection().type === 'PDF' && conversion.page === null && !inspection().bookError) {
            <li class="py-3">
              <app-message color="amber">{{ t('noPage') }}</app-message>
            </li>
          }
          <li class="py-3 last:pb-0">
            <h4 class="m-0 mb-1 text-sm font-semibold text-text-strong">{{ t('step.result') }}</h4>
            <dl class="m-0">
              @if (conversion.page !== null) {
                <div appMoonFact [label]="t('page')">{{ conversion.page }}</div>
              }
              <div appMoonFact [label]="t('percent')">{{ conversion.percent | moonPercent }}</div>
            </dl>
            @for (key of caveats(); track key) {
              <app-message class="mt-2" color="amber">{{ t(key) }}</app-message>
            }
          </li>
        </ol>
      } @else if (!inspection().bookError) {
        <p class="m-0 text-text-secondary">{{ t('noPosition') }}</p>
      }
    </ng-container>
  `,
})
export class MoonPlaceStepsComponent {
  readonly inspection = input.required<MoonInspection>();
  protected readonly steps = computed(() => this.inspection().conversion?.steps ?? null);

  /** Why a sync doesn't bring Grimmory to that place. */
  protected readonly caveats = computed(() => {
    const {synced, dryRun, exact, conversion} = this.inspection();
    if (!synced) {
      return ['notSynced'];
    }
    const found = exact && (conversion?.steps?.place ?? conversion?.page) != null;
    return [...(dryRun ? ['dryRun'] : []), ...(found ? [] : [exact ? 'percentAlone' : 'exactIsOff'])];
  });

  /** A MOBI book's sections have no names. */
  protected fileName({index, href}: {readonly index: number; readonly href: string}): string {
    return href ? `${index}: ${href}` : `${index}`;
  }
}
