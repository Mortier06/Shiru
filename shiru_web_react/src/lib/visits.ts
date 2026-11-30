// Remembers when you last looked, so articles published since then can be marked new.
// Kept in this browser only; if storage is unavailable (private mode) every visit is a first one.

const KEY = 'shiru:last-visit'

/** Time away after which coming back to the app counts as a new visit */
export const NEW_VISIT_AFTER = 30 * 60 * 1000

export function readLastVisit(): number | null {
  try {
    const time = Number(localStorage.getItem(KEY))
    return time > 0 ? time : null
  } catch {
    return null
  }
}

export function saveLastVisit(time: number) {
  try {
    localStorage.setItem(KEY, String(time))
  } catch {
    // Nothing to remember it in
  }
}
