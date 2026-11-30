import { describe, expect, it } from 'vitest'
import type { Article, FeedStatus } from './api'
import { isNew } from './articles'
import { isMuted } from './mutes'
import { summarizeSources } from './sources'
import { timeAgo } from './time'

const NOW = Date.parse('2026-11-29T12:00:00Z')
const ago = (seconds: number) => new Date(NOW - seconds * 1000).toISOString()

function article(source: string, published: string | null): Article {
  return { source, id: `${source}-${published}`, title: '', link: '', published, summary: null, image: null, saved: false, read: false }
}

function feed(name: string, patch: Partial<FeedStatus> = {}): FeedStatus {
  return { name, lastSuccess: ago(60), error: null, articles: 0, ...patch }
}

describe('timeAgo', () => {
  it('uses the largest whole unit', () => {
    expect(timeAgo(ago(20), NOW)).toBe('just now')
    expect(timeAgo(ago(5 * 60), NOW)).toBe('5 minutes ago')
    expect(timeAgo(ago(90 * 60), NOW)).toBe('1 hour ago')
    expect(timeAgo(ago(26 * 3600), NOW)).toBe('yesterday')
    expect(timeAgo(ago(3 * 7 * 86400), NOW)).toBe('3 weeks ago')
  })

  it('has a short form for narrow screens', () => {
    expect(timeAgo(ago(34 * 60), NOW, 'short')).toBe('34m ago')
    expect(timeAgo(ago(26 * 3600), NOW, 'short')).toBe('yesterday')
  })
})

describe('isNew', () => {
  it('is published after the last visit', () => {
    const lastVisit = NOW - 3600 * 1000
    expect(isNew(article('A', ago(10 * 60)), lastVisit)).toBe(true)
    expect(isNew(article('A', ago(2 * 3600)), lastVisit)).toBe(false)
    expect(isNew(article('A', null), lastVisit), 'no date: never new').toBe(false)
  })
})

describe('summarizeSources', () => {
  it('lists every source by name, with its newest article', () => {
    const sources = summarizeSources(
      [article('VRT', ago(60)), article('BBC', ago(600)), article('VRT', ago(3600))],
      [],
    )
    expect(sources.map((s) => [s.name, s.count, s.latest])).toEqual([
      ['BBC', 1, ago(600)],
      ['VRT', 2, ago(60)],
    ])
  })

  it('takes counts from the server when it has sent them', () => {
    const [vrt] = summarizeSources([article('VRT', ago(60))], [feed('VRT', { articles: 1234 })])
    expect(vrt.count).toBe(1234)
  })

  it('includes a failing feed that has no articles, with when it last worked', () => {
    const sources = summarizeSources(
      [article('BBC', ago(60))],
      [feed('BBC'), feed('Nowhere', { error: 'dns error', lastSuccess: null })],
    )
    expect(sources.find((s) => s.name === 'Nowhere')).toEqual({
      name: 'Nowhere',
      count: 0,
      latest: null,
      failing: { lastSuccess: null },
    })
    expect(sources.find((s) => s.name === 'BBC')?.failing).toBeNull()
  })
})

describe('isMuted', () => {
  const titled = (title: string, source = 'VRT NWS') => ({ ...article(source, ago(60)), title })
  const mutes = { words: ['voetbal', 'Champions League', 'élection'], sources: ['BBC World'] }

  it('hides titles where a muted word starts a word, ignoring case and accents', () => {
    expect(isMuted(titled('Voetbalclub wint opnieuw'), mutes, { sources: true })).toBe(true)
    expect(isMuted(titled('Late goal in the champions league final'), mutes, { sources: true })).toBe(true)
    expect(isMuted(titled('Election day in Spain'), mutes, { sources: true }), 'accent-free match').toBe(true)
    expect(isMuted(titled('Zaalvoetbal: een uitslag'), mutes, { sources: true }), 'inside a word: no').toBe(false)
    expect(isMuted(titled('Champions win the league'), mutes, { sources: true }), 'a phrase must be whole').toBe(false)
  })

  it('hides a muted source only where asked (Latest), not on its own page', () => {
    expect(isMuted(titled('Anything', 'BBC World'), mutes, { sources: true })).toBe(true)
    expect(isMuted(titled('Anything', 'BBC World'), mutes, { sources: false })).toBe(false)
  })
})
