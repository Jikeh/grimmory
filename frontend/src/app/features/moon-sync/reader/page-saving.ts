import type {ReaderSaving} from './moon-reader.service';

/** A reader's saving of the pages it shows, which can be held back while {@link MoonReaderService} looks for Moon+'s place. */
export abstract class PageSaving<Page> implements ReaderSaving {
  /** While pages aren't saved: the one that is shown, whether someone turned to it, and whether that is enough to save it. */
  private held: {shown: Page | null; turned: boolean; untilTurned: boolean} | null = null;

  protected abstract write(page: Page): void;

  hold(): void {
    this.held = {shown: null, turned: false, untilTurned: false};
  }

  holdOpenedOnly(): boolean {
    if (!this.held) {
      return false;
    }
    this.held.untilTurned = true;
    const {turned} = this.held;
    this.saveIfTurned();
    return !turned;
  }

  /** Someone went to another page, which comes with the next {@link save}. */
  turned(): void {
    if (this.held && !this.held.turned) {
      this.held.turned = true;
      this.held.shown = null;
    }
  }

  release({saveShown}: {saveShown: boolean}): void {
    const shown = this.held?.shown;
    this.held = null;
    if (saveShown && shown) {
      this.write(shown);
    }
  }

  protected save(page: Page): void {
    if (this.held) {
      this.held.shown = page;
      this.saveIfTurned();
    } else {
      this.write(page);
    }
  }

  /** The reader is closing: a page that someone turned to is saved after all. */
  protected releaseIfTurned(): void {
    if (this.held?.turned) {
      this.release({saveShown: true});
    }
  }

  /** Whether the page that is shown is only the one that was opened, and isn't to be saved. */
  protected get holdsOpened(): boolean {
    return this.held !== null && !this.held.turned;
  }

  protected forget(): void {
    this.held = null;
  }

  private saveIfTurned(): void {
    if (this.held?.untilTurned && this.held.turned && this.held.shown) {
      this.release({saveShown: true});
    }
  }
}
