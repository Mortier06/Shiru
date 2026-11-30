import { useSyncExternalStore } from 'react'
import { type Article, articleKey } from './api'

/**
 * One yes/no per article that the user changes (saved, read), as changed here ahead of
 * the server's next answer. Each card follows only its own article (`useFlag`), so a
 * change redraws one card, not all of them; lists that count follow `version`.
 */
export class FlagStore {
  private changes = new Map<string, boolean>()
  private listeners = new Set<() => void>()
  private flag: 'saved' | 'read'
  private send: (article: Article, on: boolean) => Promise<void>
  /** Bumped at every change */
  version = 0

  /** `send` tells the server; when it fails, the change is undone here too */
  constructor(flag: 'saved' | 'read', send: (article: Article, on: boolean) => Promise<void>) {
    this.flag = flag
    this.send = send
  }

  subscribe = (listener: () => void) => {
    this.listeners.add(listener)
    return () => {
      this.listeners.delete(listener)
    }
  }

  get = (article: Article): boolean => this.changes.get(articleKey(article)) ?? article[this.flag]

  set = (article: Article, on: boolean) => {
    if (this.get(article) === on) return
    const key = articleKey(article)
    this.change([key], on)
    // Offline or refused: flip it back, so what you see is what the server has
    this.send(article, on).catch(() => this.change([key], !on))
  }

  toggle = (article: Article) => this.set(article, !this.get(article))

  /** Here only: for changes the server makes itself (mark all read) */
  setLocal = (articles: Article[], on: boolean) =>
    this.change(
      articles.filter((a) => this.get(a) !== on).map(articleKey),
      on,
    )

  /** Back to what the articles themselves say */
  forget = (articles: Article[]) => {
    articles.forEach((a) => this.changes.delete(articleKey(a)))
    this.notify()
  }

  private change(keys: string[], on: boolean) {
    if (keys.length === 0) return
    keys.forEach((key) => this.changes.set(key, on))
    this.notify()
  }

  private notify() {
    this.version++
    this.listeners.forEach((listener) => listener())
  }
}

/** Whether `article` has the flag, redrawing only when that changes */
export function useFlag(article: Article, store: FlagStore): boolean {
  return useSyncExternalStore(store.subscribe, () => store.get(article))
}

/** Redraws at every change in the store (for counts over many articles) */
export function useFlagVersion(store: FlagStore): number {
  return useSyncExternalStore(store.subscribe, () => store.version)
}
