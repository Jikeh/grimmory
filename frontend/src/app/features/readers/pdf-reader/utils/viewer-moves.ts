/** In milliseconds without news from the viewer: a page that it names after that isn't from where it was sent any more. */
const SETTLED_AFTER = 1000;

/**
 * Tells the pages that someone went to from those that a viewer only names because the reader sent it somewhere, or laid its pages out
 * in another way: of several in the window it can name another one than that it was sent to. Anything that can't be told counts as gone
 * to, as a page that was read and isn't saved is worse than one next to it.
 */
export class ViewerMoves {
  private wasTouched = false;
  private isSettled = false;
  private named: number | null = null;
  private settling?: ReturnType<typeof setTimeout>;

  /** The reader sent the viewer to a page, or is about to change its layout. */
  sent(): void {
    this.wasTouched = false;
    this.isSettled = false;
    this.settle();
  }

  /** Someone did anything that can move the pages. */
  touched(): void {
    this.wasTouched = true;
  }

  /** To be asked about each page that the viewer names, also when that is the same one again. */
  isGoneTo(page: number): boolean {
    const isNew = page !== this.named;
    this.named = page;
    if (!this.isSettled) {
      this.settle();
    }
    return this.wasTouched || this.isSettled && isNew;
  }

  stop(): void {
    clearTimeout(this.settling);
  }

  private settle(): void {
    clearTimeout(this.settling);
    this.settling = setTimeout(() => {
      this.isSettled = true;
    }, SETTLED_AFTER);
  }
}
