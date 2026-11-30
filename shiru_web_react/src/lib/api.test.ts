// @vitest-environment jsdom
// (clean() uses the browser's DOMParser)
import { describe, expect, it } from 'vitest'
import { type Article, articleKey, clean, keepUnchanged, plainText, readerPath, uniqueArticles } from './api'

function article(source: string, id: string): Article {
  return { source, id, title: id, link: '', published: null, summary: null, image: null, saved: false, read: false }
}

describe('plainText', () => {
  it('decodes entities and drops tags', () => {
    expect(plainText('Rivals &amp; <b>allies</b> meet')).toBe('Rivals & allies meet')
    expect(plainText('  Café &quot;Zon&quot; &#8217;s  ')).toBe('Café "Zon" ’s')
  })

  it('gives plain text back as it is, only trimmed', () => {
    expect(plainText('  Rivals and allies meet: 3 > 2 ')).toBe('Rivals and allies meet: 3 > 2')
  })

  it('never runs what it parses', () => {
    let ran = false
    ;(globalThis as { pwned?: () => void }).pwned = () => (ran = true)
    expect(plainText('<img src=x onerror="pwned()">hi<script>pwned()</script>')).toBe('hipwned()')
    expect(ran).toBe(false)
  })
})

describe('clean', () => {
  it('turns the feed image into a thumbnail URL and cleans the text', () => {
    const cleaned = clean({
      ...article('BBC', '1'),
      title: 'A &amp; B',
      summary: '<p></p>',
      image: 'https://img.example.com/a b.jpg?w=1&h=2',
    })
    expect(cleaned.title).toBe('A & B')
    expect(cleaned.summary, 'a summary with no text is no summary').toBeNull()
    expect(cleaned.image).toBe('/thumb?url=https%3A%2F%2Fimg.example.com%2Fa%20b.jpg%3Fw%3D1%26h%3D2')
  })

  it('treats a missing saved flag (an old cached answer) as not saved', () => {
    const old = { source: 'BBC', id: '1', title: '', link: '', published: null, summary: null, image: null }
    expect(clean(old).saved).toBe(false)
  })
})

describe('articleKey and uniqueArticles', () => {
  it('tells apart the same id from two sources', () => {
    expect(articleKey(article('A', '1'))).not.toBe(articleKey(article('B', '1')))
  })

  it('keeps the first of each article, in order', () => {
    const newest = [article('A', '3'), article('A', '2')]
    const older = [article('A', '2'), article('B', '2'), article('A', '1')]
    expect(uniqueArticles(newest, older).map(articleKey)).toEqual(
      [article('A', '3'), article('A', '2'), article('B', '2'), article('A', '1')].map(articleKey),
    )
  })
})

describe('readerPath', () => {
  it('keeps ids that are whole URLs intact', () => {
    const path = readerPath(article('VRT NWS', 'https://vrtnws.be/p.a?x=1&y=2#top'))
    const params = new URL(path, 'https://shiru.example').searchParams
    expect(new URL(path, 'https://shiru.example').pathname).toBe('/read')
    expect(params.get('source')).toBe('VRT NWS')
    expect(params.get('id')).toBe('https://vrtnws.be/p.a?x=1&y=2#top')
  })
})

describe('keepUnchanged', () => {
  it('keeps the same list when nothing changed', () => {
    const prev = [article('A', '1'), article('A', '2')]
    expect(keepUnchanged(prev, prev.map((a) => ({ ...a })))).toBe(prev)
  })

  it('keeps the objects of unchanged articles, and takes new and changed ones', () => {
    const prev = [article('A', '1'), article('A', '2')]
    const next = [article('A', '3'), { ...prev[0] }, { ...prev[1], read: true }]
    const result = keepUnchanged(prev, next)
    expect(result).not.toBe(prev)
    expect(result[0]).toBe(next[0])
    expect(result[1]).toBe(prev[0])
    expect(result[2]).toBe(next[2])
  })

  it('a reordered or shorter list is a new list of the same objects', () => {
    const prev = [article('A', '1'), article('A', '2')]
    const result = keepUnchanged(prev, [{ ...prev[1] }])
    expect(result).not.toBe(prev)
    expect(result[0]).toBe(prev[1])
  })
})
