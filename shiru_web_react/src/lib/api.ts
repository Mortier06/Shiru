export type Article = {
  id: string
  title: string
  link: string
  published: string | null
  summary: string | null
  /** Thumbnail URL (served by the API), when the feed provides an image */
  image: string | null
  source: string
  /** In the Saved tab */
  saved: boolean
  /** Opened, or marked read, on any device */
  read: boolean
}

/** Hidden from the lists, the same on every device */
export type Mutes = {
  /** Titles with one of these are hidden from Latest and the source pages */
  words: string[]
  /** Hidden from Latest (their own page still shows them) */
  sources: string[]
}

/** How a feed did at the server's last refresh */
export type FeedStatus = {
  name: string
  /** The last time it was fetched without errors */
  lastSuccess: string | null
  /** Why the last fetch failed; null when it worked */
  error: string | null
  /** How many of its articles the server has (the last 6 months) */
  articles: number
}

export type Snapshot = {
  /** When the server last fetched the feeds; null until its first fetch is done */
  updatedAt: string | null
  feeds: FeedStatus[]
  /** The newest articles */
  articles: Article[]
  /** Where older articles continue (fetchPage); null if there are none */
  nextCursor: string | null
  /** Null in an answer kept (offline) from before the API sent them along */
  mutes: Mutes | null
}

/** A page of older articles, one source's articles, or search results */
export type Page = {
  articles: Article[]
  nextCursor: string | null
  /** How many match in total, over all pages */
  total: number
}

type ApiArticle = Omit<Article, 'saved' | 'read'> & { saved?: boolean; read?: boolean }
type ApiSnapshot = {
  updated_at: string | null
  // Missing in a response cached (offline) from before the API had them
  feeds?: { name: string; last_success: string | null; error: string | null; articles?: number }[]
  next_cursor?: string | null
  articles: ApiArticle[]
  mutes?: Partial<Mutes>
}
type ApiPage = { articles: ApiArticle[]; next_cursor: string | null; total: number }

/** The last /articles answer and its version (ETag) */
let lastSnapshot: { etag: string; snapshot: Snapshot } | null = null

/** GET /articles. When the server's answer is the version already here (the same ETag;
 * the browser then got a 304 and gives back its stored copy), that same Snapshot comes
 * back without reading it again: nothing changes, so nothing redraws. */
export async function fetchArticles(signal?: AbortSignal): Promise<Snapshot> {
  return snapshotFrom(await send('/articles', { signal }))
}

/** POST /refresh: the server fetches the feeds now (at most every 30 s) */
export async function refreshNow(): Promise<Snapshot> {
  return snapshotFrom(await send('/refresh', { method: 'POST' }))
}

async function snapshotFrom(res: Response): Promise<Snapshot> {
  const etag = res.headers.get('ETag')
  if (etag && lastSnapshot?.etag === etag) {
    res.body?.cancel().catch(() => {})
    return lastSnapshot.snapshot
  }
  const snapshot = toSnapshot(await res.json())
  lastSnapshot = etag ? { etag, snapshot } : null
  return snapshot
}

/** GET /articles/page: older articles, one source's, or search results (all newest first) */
export async function fetchPage(
  query: { cursor?: string | null; source?: string; q?: string; limit?: number },
  signal?: AbortSignal,
): Promise<Page> {
  const params = new URLSearchParams()
  if (query.cursor) params.set('cursor', query.cursor)
  if (query.source) params.set('source', query.source)
  if (query.q) params.set('q', query.q)
  params.set('limit', String(query.limit ?? 50))
  const page: ApiPage = await request(`/articles/page?${params}`, { signal })
  return { articles: page.articles.map(clean), nextCursor: page.next_cursor, total: page.total }
}

/** GET /articles/saved */
export async function fetchSaved(signal?: AbortSignal): Promise<Article[]> {
  const articles: ApiArticle[] = await request('/articles/saved', { signal })
  return articles.map(clean)
}

/** PUT /articles/saved */
export async function saveArticle(article: Article, saved: boolean): Promise<void> {
  await request('/articles/saved', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ source: article.source, id: article.id, saved }),
  })
}

/** PUT /articles/seen */
export async function markRead(article: Article, read: boolean): Promise<void> {
  await request('/articles/seen', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ source: article.source, id: article.id, read }),
  })
}

/** POST /articles/seen/all: everything unread the server had at `until` (the list's
 * updatedAt) becomes read; later arrivals stay unread. `stamp` is for undoMarkAll. */
export async function markAllRead(until: string, source?: string): Promise<{ marked: number; stamp: string }> {
  return request('/articles/seen/all', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ until, source }),
  })
}

/** POST /articles/seen/undo */
export async function undoMarkAll(stamp: string): Promise<void> {
  await request('/articles/seen/undo', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ stamp }),
  })
}

/** GET /articles/mutes */
export async function fetchMutes(signal?: AbortSignal): Promise<Mutes> {
  const mutes: Partial<Mutes> = await request('/articles/mutes', { signal })
  return { words: mutes.words ?? [], sources: mutes.sources ?? [] }
}

/** PUT /articles/mutes: replaces them; answers with them cleaned (trimmed, no repeats) */
export async function saveMutes(mutes: Mutes): Promise<Mutes> {
  return request('/articles/mutes', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(mutes),
  })
}

/** An article for the reader view, with its text when the server could get it */
export type Readable = {
  article: Article
  content: {
    /** Cleaned on the server: only formatting tags, links and images; nothing that runs */
    html: string
    byline: string | null
    /** Estimated reading time */
    minutes: number
  } | null
  /** Why there is no content (a paywall, a video page, the site refused) */
  problem: string | null
}

/** GET /articles/read: the server fetches the article's page the first time, then keeps it */
export async function fetchReadable(
  article: Pick<Article, 'source' | 'id'>,
  signal?: AbortSignal,
): Promise<Readable> {
  const params = new URLSearchParams({ source: article.source, id: article.id })
  const data: { article: ApiArticle; content: Readable['content']; problem: string | null } = await request(
    `/articles/read?${params}`,
    { signal },
  )
  return { ...data, article: clean(data.article) }
}

/** The app's address of an article's reader view */
export function readerPath(article: Pick<Article, 'source' | 'id'>): string {
  return `/read?${new URLSearchParams({ source: article.source, id: article.id })}`
}

/** Identifies an article: ids are only unique within one source */
export function articleKey(article: Pick<Article, 'source' | 'id'>): string {
  return `${article.source}\u001f${article.id}`
}

/** Lists joined in order, each article once (a newer page can overlap an older one) */
export function uniqueArticles(...lists: Article[][]): Article[] {
  const seen = new Set<string>()
  return lists.flat().filter((article) => {
    const key = articleKey(article)
    if (seen.has(key)) return false
    seen.add(key)
    return true
  })
}

/**
 * `next`, with each article that is the same as in `prev` replaced by `prev`'s object,
 * and `prev` itself when nothing changed. Cards (memo) and the lists computed from the
 * articles then only redo what really changed when the server answers again.
 */
export function keepUnchanged(prev: Article[], next: Article[]): Article[] {
  const before = new Map(prev.map((a) => [articleKey(a), a]))
  let same = prev.length === next.length
  const result = next.map((article, i) => {
    const old = before.get(articleKey(article))
    const kept = old && sameArticle(old, article) ? old : article
    if (kept !== prev[i]) same = false
    return kept
  })
  return same ? prev : result
}

function sameArticle(a: Article, b: Article): boolean {
  return (
    a.title === b.title &&
    a.link === b.link &&
    a.published === b.published &&
    a.summary === b.summary &&
    a.image === b.image &&
    a.saved === b.saved &&
    a.read === b.read
  )
}

/** An error answer from the server; `status` tells e.g. 404 (no such article) apart */
export class HttpError extends Error {
  status: number
  constructor(status: number) {
    super(`Server responded with ${status}`)
    this.status = status
  }
}

/** A request with no answer by then has failed: on a connection that hangs instead of
 * failing, the app shows an error with "Try again" instead of loading forever. Long
 * enough for the server to fetch a slow article page the first time (up to 10 s). */
const TIMEOUT = 20_000

async function request<T>(path: string, init: RequestInit): Promise<T> {
  const res = await send(path, init)
  return res.status === 204 ? (undefined as T) : res.json()
}

/** The server's answer, when it's a success */
async function send(path: string, init: RequestInit): Promise<Response> {
  const timeout = AbortSignal.timeout(TIMEOUT)
  // AbortSignal.any: iOS 17.4 and later; before that, only the caller's signal
  const signal =
    init.signal && typeof AbortSignal.any === 'function' ? AbortSignal.any([init.signal, timeout]) : (init.signal ?? timeout)
  let res: Response
  try {
    res = await fetch(path, { ...init, signal })
  } catch (e) {
    if (timeout.aborted && !init.signal?.aborted) throw new Error('The server took too long to answer', { cause: e })
    throw e
  }
  if (!res.ok) throw new HttpError(res.status)
  return res
}

function toSnapshot(data: ApiSnapshot): Snapshot {
  return {
    updatedAt: data.updated_at,
    feeds: (data.feeds ?? []).map((f) => ({
      name: f.name,
      lastSuccess: f.last_success,
      error: f.error,
      articles: f.articles ?? 0,
    })),
    articles: data.articles.map(clean),
    nextCursor: data.next_cursor ?? null,
    mutes: data.mutes ? { words: data.mutes.words ?? [], sources: data.mutes.sources ?? [] } : null,
  }
}

/** Feeds send text with HTML entities (&amp;) and sometimes tags; cleaned once, here. */
export function clean(article: ApiArticle): Article {
  return {
    ...article,
    title: plainText(article.title),
    summary: article.summary ? plainText(article.summary) || null : null,
    // The API shrinks the feed's original (often 1200px, 300 KB) to a small JPEG
    image: article.image ? `/thumb?url=${encodeURIComponent(article.image)}` : null,
    saved: article.saved ?? false,
    read: article.read ?? false,
  }
}

const parser = new DOMParser()

// Parsing with DOMParser never runs scripts, so this is safe for untrusted feed text.
// Most titles and summaries have no tag or entity at all: those skip the parser, which
// is the slow part of reading 200 articles on a phone.
export function plainText(html: string): string {
  if (!html.includes('&') && !html.includes('<')) return html.trim()
  return parser.parseFromString(html, 'text/html').body.textContent?.trim() ?? ''
}
