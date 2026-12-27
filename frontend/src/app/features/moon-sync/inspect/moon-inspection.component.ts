import {DatePipe} from '@angular/common';
import {ChangeDetectionStrategy, Component, computed, input} from '@angular/core';
import {TranslocoDirective, TranslocoPipe} from '@jsverse/transloco';

import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import type {MoonInspection, MoonPoint} from '../data/moon-sync.models';
import {MoonPercentPipe} from '../moon-percent.pipe';
import {MoonExcerptComponent} from './moon-excerpt.component';
import {MoonFactComponent} from './moon-fact.component';
import {MoonPlaceStepsComponent} from './moon-place-steps.component';

/** One linked book file: Moon+'s side and Grimmory's next to each other, now and at the last sync, and the steps between them. */
@Component({
  selector: 'app-moon-inspection',
  imports: [
    DatePipe, TranslocoDirective, TranslocoPipe, AppMessageComponent, MoonExcerptComponent, MoonFactComponent, MoonPercentPipe,
    MoonPlaceStepsComponent,
  ],
  host: {class: 'block'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col gap-4 text-sm" *transloco="let t; prefix: 'moonSync'">
      @let it = inspection();
      <div>
        <h2 class="m-0 break-words text-lg font-semibold text-text-strong">{{ it.fileName }}</h2>
        @if (it.moonFileName !== it.fileName) {
          <p class="m-0 break-words text-text-secondary">{{ t('inspect.onThePhone', {file: it.moonFileName}) }}</p>
        }
      </div>
      @if (it.problem; as problem) {
        <app-message color="red">{{ t('problem.' + problem) }}</app-message>
      }

      <div class="grid gap-4 lg:grid-cols-2">
        <section [class]="card">
          <h3 [class]="cardTitle">{{ t('inspect.moonNow') }}</h3>
          @if (it.positionFile; as file) {
            <dl class="m-0">
              <div appMoonFact [label]="t('inspect.file')">{{ file.name }}</div>
              <div appMoonFact [label]="t('inspect.modifiedAt')">{{ file.modifiedAt | date: 'medium' }}</div>
              <div appMoonFact label="MD5"><code class="break-all">{{ file.md5 }}</code></div>
              <div appMoonFact [label]="t('inspect.content')"><code class="break-all">{{ file.text }}</code></div>
              @if (it.position; as position) {
                <div appMoonFact [label]="t('inspect.device')">{{ position.deviceId }} {{ position.sentByGrimmory ? t('inspect.sentByGrimmory') : '' }}</div>
                <div appMoonFact [label]="t('inspect.place')">
                  {{ position.page === null ? t('inspect.moonPlace', {chapter: position.chapter, chunk: position.split, offset: position.offset}) : t('inspect.moonPage', {page: position.page}) }}
                </div>
                <div appMoonFact [label]="t('inspect.percent')">{{ position.percent }}%</div>
                @if (position.webViewScrollOffset !== null) {
                  <div appMoonFact [label]="t('inspect.webView')">{{ position.webViewScrollOffset }}</div>
                }
              }
            </dl>
            @if (file.error) {
              <app-message class="mt-2" color="amber">{{ t('inspect.notUnderstood') }} <span class="break-words">{{ file.error }}</span></app-message>
            }
          } @else {
            <p class="m-0 text-text-secondary">{{ t(it.problem ? 'inspect.notRead' : 'inspect.noFile') }}</p>
          }
        </section>

        <section [class]="card">
          <h3 [class]="cardTitle">{{ t('inspect.grimmoryNow') }}</h3>
          @if (it.grimmory.file; as place) {
            <dl class="m-0">
              <div appMoonFact [label]="t('inspect.place')"><code class="break-all">{{ place.position ?? t('inspect.onlyPercent') }}</code></div>
              @if (place.href) {
                <div appMoonFact [label]="t('inspect.href')"><code class="break-all">{{ place.href }}</code></div>
              }
              <div appMoonFact [label]="t('inspect.percent')">{{ place.percent | moonPercent }}</div>
              <div appMoonFact [label]="t('inspect.readAt')">{{ place.readAt | date: 'medium' }}</div>
              @if (it.renderMode && place.position) {
                <div appMoonFact [label]="t('inspect.textThere')">
                  @if (it.grimmory.text; as text) {
                    <app-moon-excerpt [text]="text" />
                  } @else {
                    {{ t('inspect.noCertainPlace') }}
                  }
                </div>
                <div appMoonFact [label]="t('inspect.inMoon')">
                  @if (it.grimmory.inMoon; as point) {
                    <code>{{ key(point) }}</code> {{ point.exact ? '' : t('inspect.isInexact') }}
                  } @else {
                    {{ t('inspect.notInMoon') }}
                  }
                </div>
              } @else if (it.type === 'PDF' && !it.bookError) {
                <div appMoonFact [label]="t('inspect.inMoon')">
                  {{ it.grimmory.pageInMoon === null ? t('inspect.notInMoon') : t('inspect.moonPage', {page: it.grimmory.pageInMoon}) }}
                </div>
              }
            </dl>
          } @else {
            <p class="m-0 text-text-secondary">{{ t('inspect.notReadHere') }}</p>
          }
          @if (sharedElsewhere(); as place) {
            <h4 class="m-0 mb-1 mt-3 text-sm font-semibold text-text-strong">{{ t('inspect.shared') }}</h4>
            <dl class="m-0">
              <div appMoonFact [label]="t('inspect.place')"><code class="break-all">{{ place.position ?? t('inspect.onlyPercent') }}</code></div>
              <div appMoonFact [label]="t('inspect.percent')">{{ place.percent | moonPercent }}</div>
              <div appMoonFact [label]="t('inspect.bookReadAt')">{{ place.readAt | date: 'medium' }}</div>
            </dl>
          }
        </section>

        <section [class]="card">
          <h3 [class]="cardTitle">{{ t('inspect.moonThen') }}</h3>
          @if (it.state; as state) {
            <dl class="m-0">
              <div appMoonFact [label]="t('inspect.lastPosition')"><code class="break-all">{{ state.moonPosition }}</code></div>
              <div appMoonFact [label]="t('inspect.lastFile')">{{ state.moonModifiedAt | date: 'medium' }}, MD5 <code class="break-all">{{ state.moonMd5 }}</code></div>
              <div appMoonFact [label]="t('inspect.unresolvable')">{{ yesOrNo(state.positionUnresolvable) | transloco }}</div>
              <div appMoonFact [label]="t('inspect.skippedPlace')">{{ state.skippedPlace ?? t('inspect.none') }}</div>
            </dl>
          } @else {
            <p class="m-0 text-text-secondary">{{ t('inspect.neverSynced') }}</p>
          }
        </section>

        <section [class]="card">
          <h3 [class]="cardTitle">{{ t('inspect.grimmoryThen') }}</h3>
          @if (it.state; as state) {
            <dl class="m-0">
              @if (state.grimmoryPercent === null) {
                <div appMoonFact [label]="t('inspect.place')">{{ t('inspect.notReadHere') }}</div>
              } @else {
                <div appMoonFact [label]="t('inspect.place')"><code class="break-all">{{ state.grimmoryPosition ?? t('inspect.onlyPercent') }}</code></div>
                <div appMoonFact [label]="t('inspect.percent')">{{ state.grimmoryPercent | moonPercent }}</div>
              }
              <div appMoonFact [label]="t('inspect.inStep')">{{ yesOrNo(state.inStep) | transloco }}</div>
              <div appMoonFact [label]="t('inspect.overwriteMoon')">{{ yesOrNo(state.overwriteMoon) | transloco }}</div>
            </dl>
          } @else {
            <p class="m-0 text-text-secondary">{{ t('inspect.neverSynced') }}</p>
          }
          @if (it.opened; as opened) {
            <h4 class="m-0 mb-1 mt-3 text-sm font-semibold text-text-strong">{{ t('inspect.opened') }}</h4>
            <dl class="m-0">
              <div appMoonFact [label]="t('inspect.place')"><code class="break-all">{{ opened.position ?? t('inspect.onlyPercent') }}</code></div>
              <div appMoonFact [label]="t('inspect.percent')">{{ opened.percent | moonPercent }}</div>
              <div appMoonFact [label]="t('inspect.unsent')">{{ yesOrNo(opened.unsent) | transloco }}</div>
            </dl>
          }
        </section>
      </div>

      <section [class]="card">
        <h3 [class]="cardTitle">{{ t('inspect.steps') }}</h3>
        <app-moon-place-steps [inspection]="it" />
      </section>

      <section [class]="card">
        <h3 [class]="cardTitle">{{ t('inspect.notes') }}</h3>
        @if (it.notesFile; as file) {
          <p class="m-0 mb-2 break-words text-text-secondary">{{ file.name }}, {{ file.modifiedAt | date: 'medium' }}</p>
          @if (file.error) {
            <app-message class="mb-2" color="amber">{{ t('inspect.notUnderstood') }} <span class="break-words">{{ file.error }}</span></app-message>
          }
          @if (file.text !== null) {
            <pre class="m-0 max-h-96 overflow-auto rounded-md border border-border bg-page p-3 text-xs" role="region" tabindex="0" [attr.aria-label]="t('inspect.notes')">{{ file.text }}</pre>
          }
        } @else {
          <p class="m-0 text-text-secondary">{{ t(it.problem ? 'inspect.notRead' : 'inspect.noFile') }}</p>
        }
      </section>
    </div>
  `,
})
export class MoonInspectionComponent {
  readonly inspection = input.required<MoonInspection>();

  protected readonly card = 'min-w-0 rounded-lg border border-border bg-card p-4 @container';
  protected readonly cardTitle = 'm-0 mb-2 text-base font-semibold text-text-strong';

  /** Where the reader opens the file, when that isn't where the file was read: another one of the book was read last. */
  protected readonly sharedElsewhere = computed(() => {
    const {file, book} = this.inspection().grimmory;
    // Reading a PDF of the book changes the percentage here, too, but not where the reader goes.
    const same = book?.position === file?.position && (book?.position != null || book?.percent === file?.percent);
    return same ? null : book;
  });

  protected key({chapter, split, offset}: MoonPoint): string {
    return `${chapter}@${split}#${offset}`;
  }

  protected yesOrNo(value: boolean): string {
    return value ? 'common.yes' : 'common.no';
  }
}
