/** Where a range is in this window, if it is in the book's iframe as well as outside of one. */
export function rectInWindow(range: Range): DOMRect {
  const rect = range.getBoundingClientRect();
  const frame = range.startContainer.ownerDocument?.defaultView?.frameElement?.getBoundingClientRect();
  return new DOMRect(rect.left + (frame?.left ?? 0), rect.top + (frame?.top ?? 0), rect.width, rect.height);
}
