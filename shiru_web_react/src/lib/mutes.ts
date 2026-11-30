import type { Article, Mutes } from './api'

export const noMutes: Mutes = { words: [], sources: [] }

/** Lower case, without accents: "Élection" and "election" are the same word */
function plain(text: string): string {
  return text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase()
}

/**
 * Whether `article` is hidden by a mute: one of the muted words starts a word in its
 * title ("voetbal" hides "Voetbalclub wint", not "Zaalvoetbal"; several words in a row
 * hide that phrase), or, with `sources`, its source is muted.
 */
export function isMuted(article: Article, mutes: Mutes, { sources }: { sources: boolean }): boolean {
  if (sources && mutes.sources.includes(article.source)) return true
  if (mutes.words.length === 0) return false
  const title = plain(article.title)
  return mutes.words.some((word) => {
    const w = plain(word.trim())
    if (!w) return false
    for (let at = title.indexOf(w); at !== -1; at = title.indexOf(w, at + 1)) {
      if (at === 0 || !/[\p{L}\p{N}]/u.test(title[at - 1])) return true
    }
    return false
  })
}
