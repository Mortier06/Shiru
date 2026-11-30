import { createContext, useContext } from 'react'
import type { Article, FeedStatus, Mutes } from './api'
import type { FlagStore } from './flags'

export type ArticlesState = {
  /** The newest articles, then any older ones loaded with loadOlder */
  articles: Article[]
  /** How each feed did at the server's last refresh */
  feeds: FeedStatus[]
  /** When the server last fetched the feeds */
  updatedAt: string | null
  /** When the articles arrived here; relative times are measured from this. */
  loadedAt: number
  /** Articles published after this time are new (since your last visit) */
  newSince: number
  status: 'loading' | 'error' | 'ready'
  error?: string
  reload: () => void

  /** Whether there are older articles to load */
  hasOlder: boolean
  loadingOlder: boolean
  loadOlder: () => void

  /** The server fetches the feeds now */
  refresh: () => void
  refreshing: boolean

  /** Saved or not, per article; follow one with `useFlag` */
  saved: FlagStore
  /** Read or not, per article (opening one in the reader marks it read) */
  read: FlagStore
  /** Everything unread the server had when this list was loaded becomes read. Resolves
   * to how many, and a function that makes exactly those unread again. */
  markAllRead: () => Promise<{ marked: number; undo: () => void } | null>

  /** Words and sources hidden from the lists */
  mutes: Mutes
  setMutes: (mutes: Mutes) => void

  /** What every article card needs, as one object that only changes when they do */
  card: CardInfo
}

export type CardInfo = Pick<ArticlesState, 'loadedAt' | 'newSince' | 'saved' | 'read'>

/** Provided by <Layout>, which loads the articles */
export const ArticlesContext = createContext<ArticlesState | null>(null)

/** The articles loaded by <Layout>, shared with every page. */
export function useArticles(): ArticlesState {
  const state = useContext(ArticlesContext)
  if (!state) throw new Error('useArticles is only for pages inside <Layout>')
  return state
}

/** For article cards: changes far less often than ArticlesState (not when a page loads
 * more, or a refresh starts), so 200 cards don't redraw for nothing */
export const CardContext = createContext<CardInfo | null>(null)

export function useCardInfo(): CardInfo {
  const info = useContext(CardContext)
  if (!info) throw new Error('useCardInfo is only for cards inside <Layout>')
  return info
}

/** Published after `newSince` (since your last visit) */
export function isNew(article: Article, newSince: number): boolean {
  return article.published !== null && new Date(article.published).getTime() > newSince
}
