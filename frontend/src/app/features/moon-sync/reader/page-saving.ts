import type {ReaderSaving} from './moon-reader.service';

/** A reader's saving of the pages it shows, which can be held back while {@link MoonReaderService} looks for Moon+'s place. */
export abstract class PageSaving<Page> implements ReaderSaving {
  /** The page that is shown; null while the next one is only just coming. */
  private shown: Page | null = null;
  /** While pages aren't saved: whether someone turned to the one that is shown, and whether that is enough to save it. */
  private held: {turned: boolean; untilTurned: boolean} | null = null;

  protected abstract write(page: Page): void;

  /** Also a page that was the last one written here. Settles once Grimmory has it. */
  protected abstract writeAgain(page: Page): Promise<void>;

  hold({isLeaving = false} = {}): void {
    this.held = {turned: false, untilTurned: false};
    if (isLeaving) {
      this.shown = null;
    }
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
      this.shown = null;
    }
  }

  release({saveShown}: {saveShown: boolean}): void {
    const isHeld = this.held !== null;
    this.held = null;
    if (saveShown && isHeld && this.shown) {
      this.write(this.shown);
    }
  }

  async releaseAndSaveAgain(): Promise<void> {
    this.held = null;
    if (this.shown) {
      await this.writeAgain(this.shown);
    }
  }

  protected save(page: Page): void {
    this.shown = page;
    if (this.held) {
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
    this.shown = null;
  }

  private saveIfTurned(): void {
    if (this.held?.untilTurned && this.held.turned && this.shown) {
      this.release({saveShown: true});
    }
  }
}
