/**
 * Active abort controllers keyed by conversation or mission id.
 * A finishing run may only release its own controller, never a newer one
 * that replaced it while it was winding down.
 */
export function setController(
  controllers: Map<string, AbortController>,
  id: string,
  controller: AbortController
): void {
  const previous = controllers.get(id);
  controllers.set(id, controller);
  if (previous && previous !== controller) previous.abort();
}

export function releaseController(
  controllers: Map<string, AbortController>,
  id: string,
  controller: AbortController
): void {
  if (controllers.get(id) === controller) controllers.delete(id);
}

export function abortController(controllers: Map<string, AbortController>, id: string): boolean {
  const controller = controllers.get(id);
  if (!controller) return false;
  controller.abort();
  return true;
}
