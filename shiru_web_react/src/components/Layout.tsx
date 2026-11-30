import { type Location, Link, Navigate, Route, Routes, useLocation } from 'react-router'
import { useState } from 'react'
import { ArticlesContext, type ArticlesState, CardContext } from '../lib/articles'
import { GoContext, ListLocationContext, useLatest, useStableNavigate } from '../lib/navigation'
import { PageActiveContext } from '../lib/pageActive'
import LatestPage from '../pages/LatestPage'
import ReaderPage from '../pages/ReaderPage'
import SavedPage from '../pages/SavedPage'
import SourcePage from '../pages/SourcePage'
import SourcesPage from '../pages/SourcesPage'
import { useScrollPerPage } from '../lib/scroll'
import { timeAgo } from '../lib/time'
import { useArticleData } from '../lib/useArticleData'
import TabBar from './TabBar'

export default function Layout() {
  const context = useArticleData()
  useScrollPerPage()
  const go = useStableNavigate()
  const location = useLocation()
  const reading = location.pathname === '/read'
  // The list an article was opened from stays in the page, hidden, while you read it.
  // Back shows it again as it was: same images (no reloading flicker), same search,
  // same pages loaded with "Load more", same scroll position. None when an article
  // was opened directly (a link, a reload without history).
  const list: Location | undefined = reading ? (location.state as { from?: Location } | null)?.from : location
  const active = list && LIST_PAGE.test(list.pathname) ? list : undefined

  // The last few pages visited stay in the page too, hidden: going back to a tab is
  // instant, with its search, its loaded articles and its scroll position as they were.
  // `kept` is in the order they were first opened (moving them would cost work); `recent`
  // has the newest first, to know which to drop. Updated while rendering, which React
  // redoes at once, before anything reaches the screen.
  const [kept, setKept] = useState<Location[]>([])
  const [recent, setRecent] = useState<string[]>([])
  if (active) {
    const i = kept.findIndex((l) => l.pathname === active.pathname)
    if (i === -1 || kept[i] !== active) {
      const order = [active.pathname, ...recent.filter((p) => p !== active.pathname)]
      const next = i === -1 ? [...kept, active] : kept.with(i, active)
      setKept(next.filter((l) => order.indexOf(l.pathname) < KEEP))
      if (recent[0] !== active.pathname) setRecent(order.slice(0, KEEP))
    }
  }

  return (
    <ArticlesContext value={context}>
      <CardContext value={context.card}>
      <GoContext value={go}>
      {/* The installed iPhone app draws under a see-through status bar (black-translucent),
          so articles scrolling up would run behind the clock. This strip, as tall as the
          status bar (0 everywhere else), keeps the paper behind it. */}
      <div aria-hidden className="fixed inset-x-0 top-0 z-50 h-[env(safe-area-inset-top)] bg-paper" />
      {/* Phones: brand and status; the dock floats at the bottom.
          Wide screens: brand, dock and status in one row. Brand and status take what
          they need; the dock fits the space between, so they can never overlap. */}
      <header className="mx-auto flex max-w-2xl items-center justify-between gap-3 pl-[max(1rem,env(safe-area-inset-left))] pr-[max(1rem,env(safe-area-inset-right))] pt-[calc(14px+env(safe-area-inset-top)+var(--top-edge))] pb-1.5 phone-landscape:max-w-none md:grid md:grid-cols-[auto_minmax(0,1fr)_auto] md:py-3">
        <Link to="/" className="flex w-fit items-center gap-[9px] text-[19px] font-bold tracking-[-0.01em]">
          {/* The pixel-art newspaper (54 × 34 art pixels) at half size: one art pixel per
              screen pixel on a 2x display. pixelated keeps the edges sharp when scaled. */}
          <img src="/logo.png" alt="" width={27} height={17} className="[image-rendering:pixelated]" />
          Shiru
        </Link>
        <TabBar />
        <Status data={context} />
      </header>

      {/* Bottom padding lets the last item scroll clear of the floating dock (not shown
          on phones while reading an article). */}
      <main
        className={`mx-auto max-w-2xl pl-[max(1rem,env(safe-area-inset-left))] phone-landscape:max-w-none pr-[max(1rem,env(safe-area-inset-right))] pt-1 md:pb-10 ${
          reading ? 'pb-[calc(24px+env(safe-area-inset-bottom))]' : 'pb-[calc(96px+env(safe-area-inset-bottom))]'
        }`}
      >
        {kept.map((page) => {
          const shown = !reading && page.pathname === active?.pathname
          return (
            // kept-hidden (index.css): out of sight and out of reach, but its layout kept
            <div key={page.pathname} className={shown ? undefined : 'kept-hidden'} inert={!shown}>
              <PageActiveContext value={shown}>
                <KeptPage page={page} />
              </PageActiveContext>
            </div>
          )
        })}
        {reading && <ReaderPage />}
        {!reading && !active && <Navigate to="/" replace />}
      </main>
      </GoContext>
      </CardContext>
    </ArticlesContext>
  )
}

/** One list page, at its location (which may not be the address bar's: see above) */
function KeptPage({ page }: { page: Location }) {
  const location = useLatest(page)
  return (
    <ListLocationContext value={location}>
      <Routes location={page}>
        <Route index element={<LatestPage />} />
        <Route path="sources" element={<SourcesPage />} />
        <Route path="sources/:name" element={<SourcePage />} />
        <Route path="saved" element={<SavedPage />} />
      </Routes>
    </ListLocationContext>
  )
}

/** The list pages: Latest, Sources, one source, Saved */
const LIST_PAGE = /^\/(sources(\/[^/]+)?|saved)?$/
/** How many list pages stay in the page at most */
const KEEP = 5

/** "Updated 5 minutes ago"; tap it to have the server fetch the feeds now */
function Status({ data }: { data: ArticlesState }) {
  const updated = data.updatedAt ? `Updated ${timeAgo(data.updatedAt, data.loadedAt)}` : ''
  const busy = { label: '', dot: 'bg-spot shadow-[0_0_0_2px_var(--ink)] animate-blink', text: 'text-ink' }
  const { label, dot, text } = data.refreshing
    ? { ...busy, label: 'Refreshing…' }
    : {
        loading: { ...busy, label: 'Loading…' },
        error: { label: 'Offline', dot: 'bg-alert', text: 'text-alert' },
        ready: { label: updated, dot: 'bg-tone', text: 'text-ink-2' },
      }[data.status]

  return (
    <button
      type="button"
      onClick={data.status === 'error' ? data.reload : data.refresh}
      disabled={data.status === 'loading' || data.refreshing}
      title="Fetch the feeds now"
      className={`flex items-center gap-2 py-1.5 text-[13.5px] whitespace-nowrap md:justify-self-end ${text}`}
    >
      <i className={`size-2 flex-none rounded-full ${dot}`} aria-hidden />
      {label}
    </button>
  )
}
