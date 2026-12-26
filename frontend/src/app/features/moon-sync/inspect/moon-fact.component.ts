import {ChangeDetectionStrategy, Component, input} from '@angular/core';

/** One line of a `dl`: what it is, and as content, what that is right now. */
@Component({
  // eslint-disable-next-line @angular-eslint/component-selector -- SAFETY: attribute selector so the line renders into its host <div>, the only element a <dl> can group with.
  selector: 'div[appMoonFact]',
  host: {class: 'grid gap-x-4 py-1 @sm:grid-cols-[10rem_minmax(0,1fr)]'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <dt class="text-text-secondary">{{ label() }}</dt>
    <dd class="m-0 min-w-0 break-words text-text"><ng-content /></dd>
  `,
})
export class MoonFactComponent {
  readonly label = input.required<string>();
}
