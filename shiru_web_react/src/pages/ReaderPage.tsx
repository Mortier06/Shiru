import { Bookmark, Check, ChevronLeft, ExternalLink, Share } from 'lucide-react'
import { useEffect, useMemo, useState } from 'react'
import { useLocation, useNavigate, useSearchParams } from 'react-router'
import { iconButton, primaryButton, secondaryButton } from '../components/buttons'
import Problem from '../components/Problem'
import StatusMessage from '../components/StatusMessage'
import { type Article, plainText } from '../lib/api'
import { useArticles } from '../lib/articles'
import { useFlag } from '../lib/flags'
import { timeAgo } from '../lib/time'
import { useReadable } from '../lib/useReadable'

/**
 * An article as clean text: fetched from its web page by the server, without the site's
 * menus, ads and cookie banners. /read?source=…&id=…
 */
export default function ReaderPage() {
  const [params] = useSearchParams()
  const source = params.get('source') ?? ''
  const id = params.get('id') ?? ''
  const reader = useReadable(source, id)
  const back = useBack()
  // From the list: shown at once, while the text loads
  const passed = (useLocation().state as { article?: Article } | null)?.article
  const article = reader.readable?.article ?? (passed?.source === source && passed.id === id ? passed : undefined)
  const content = reader.readable?.content ?? null

  // Opening an article marks it read, on every device
  const { read } = useArticles()
  useEffect(() => {
    if (article) read.set(article, true)
  }, [article, read])

  if (!article) {
    if (reader.status === 'loading') return <><Back /><Placeholder title /></>
    return (
      <>
        <Back />
        {reader.notFound ? (
          <StatusMessage
            title="This article isn’t stored anymore"
            detail="Articles are kept for 6 months, saved ones for good."
          />
        ) : (
          <StatusMessage
            title="Couldn’t load the article"
            detail="Is the server reachable?"
            action={{ label: 'Try again', onClick: reader.retry }}
          />
        )}
      </>
    )
  }

  return (
    // At most a comfortable line length, also on a phone held sideways (full width there)
    <article className="mx-auto max-w-2xl pb-4">
      <Back />
      <Header article={article} minutes={content?.minutes} byline={content?.byline ?? null} />

      {/* The feed's description, in full, when the text below doesn't start with it */}
      <Standfirst summary={article.summary} html={content?.html} loading={reader.status === 'loading'} />

      {reader.status === 'loading' && <Placeholder />}
      {reader.status === 'error' && (
        <Problem>
          <p className="font-bold">Couldn’t load the article’s text.</p>
          <p className="mt-1">
            Offline, or the server didn’t answer.{' '}
            <button type="button" onClick={reader.retry} className="font-bold underline underline-offset-2">
              Try again
            </button>
          </p>
        </Problem>
      )}
      {reader.status === 'ready' && !content && (
        <Problem>
          <p className="font-bold">Shiru couldn’t get this article’s text; read it on {site(article.link)}.</p>
          {reader.readable?.problem && <p className="mt-1 break-words">{reader.readable.problem}</p>}
        </Problem>
      )}

      {/* Cleaned by the server (only formatting tags, links and images survive), and the
          page's Content-Security-Policy blocks scripts as a second guard */}
      {content && <div className="reader mt-5" dangerouslySetInnerHTML={{ __html: content.html }} />}

      {/* There's no dock while reading on a phone, and no back gesture in the installed app */}
      {reader.status !== 'loading' && (
        <div className="mt-7 flex gap-2">
          <button type="button" onClick={back} className={`flex flex-none items-center gap-1 ${secondaryButton}`}>
            <ChevronLeft className="size-[18px]" strokeWidth={2.2} aria-hidden />
            Back
          </button>
          <a
            href={article.link}
            target="_blank"
            rel="noreferrer"
            className={`flex min-w-0 flex-1 items-center justify-center gap-2 ${content ? secondaryButton : primaryButton}`}
          >
            <span className="truncate">{content ? site(article.link) : `Read on ${site(article.link)}`}</span>
            <ExternalLink className="size-4 flex-none" strokeWidth={2.2} aria-hidden />
          </a>
        </div>
      )}
    </article>
  )
}

/** Back to where you came from; to Latest when the article was opened directly */
function useBack() {
  const navigate = useNavigate()
  const fromApp = useLocation().key !== 'default'
  return () => (fromApp ? navigate(-1) : navigate('/'))
}

function Back() {
  const back = useBack()
  return (
    <div className="mt-[18px] mb-1">
      <button
        type="button"
        onClick={back}
        className="-ml-1 flex items-center text-sm text-link underline-offset-2 hover:underline"
      >
        <ChevronLeft className="size-4" strokeWidth={2.2} aria-hidden />
        Back
      </button>
    </div>
  )
}

function Header({ article, minutes, byline }: { article: Article; minutes?: number; byline: string | null }) {
  const { loadedAt, saved: store } = useArticles()
  const saved = useFlag(article, store)
  const [copied, setCopied] = useState(false)

  // The iPhone's share sheet (Messages, Notes, …); where there's none, the link is copied
  async function share() {
    if (navigator.share) {
      await navigator.share({ title: article.title, url: article.link }).catch(() => {}) // closed: fine
      return
    }
    await navigator.clipboard.writeText(article.link)
    setCopied(true)
    setTimeout(() => setCopied(false), 1800)
  }
  const meta = [article.published && timeAgo(article.published, loadedAt), minutes && `${minutes} min read`]

  return (
    <header>
      <p className="text-[13.5px] text-ink-2">
        <b className="text-ink">{article.source}</b>
        {meta.filter(Boolean).map((m) => (
          <span key={String(m)} className="whitespace-nowrap">
            {' · '}
            {m}
          </span>
        ))}
      </p>
      <h1 className="mt-1.5 text-[25px] leading-[1.2] font-bold tracking-[-0.015em] text-pretty">{article.title}</h1>
      {byline && <p className="mt-2 text-sm text-ink-2">{/^by\s/i.test(byline) ? byline : `By ${byline}`}</p>}
      <div className="mt-4 flex gap-2">
        <button
          type="button"
          onClick={() => store.toggle(article)}
          aria-pressed={saved}
          className={`flex items-center gap-2 ${secondaryButton}`}
        >
          <Bookmark className={`size-[18px] ${saved ? 'fill-spot' : ''}`} strokeWidth={saved ? 2.2 : 1.9} aria-hidden />
          {saved ? 'Saved' : 'Save'}
        </button>
        <a
          href={article.link}
          target="_blank"
          rel="noreferrer"
          className={`flex items-center gap-2 ${secondaryButton}`}
        >
          <ExternalLink className="size-[18px]" strokeWidth={1.9} aria-hidden />
          Original
        </a>
        <button
          type="button"
          onClick={share}
          aria-label={copied ? 'Link copied' : 'Share'}
          title={copied ? 'Link copied' : 'Share'}
          className={iconButton}
        >
          {copied ? (
            <Check className="size-[18px]" strokeWidth={2.2} aria-hidden />
          ) : (
            <Share className="size-[18px]" strokeWidth={1.9} aria-hidden />
          )}
        </button>
      </div>
    </header>
  )
}

function Standfirst({ summary, html, loading }: { summary: string | null; html?: string; loading: boolean }) {
  // The text of the article, to see whether it already begins with the description
  const text = useMemo(() => (html ? squash(plainText(html)) : ''), [html])
  if (!summary || loading) return null
  if (text.includes(squash(summary).slice(0, 60))) return null
  return <p className="mt-5 text-[17px] leading-[1.6] text-ink">{summary}</p>
}

/** Lines in screentone while the server fetches the article */
function Placeholder({ title = false }: { title?: boolean }) {
  return (
    <div className="mt-6 space-y-2.5" aria-label="Loading the article">
      {title && <div className="screentone mb-6 h-7 w-4/5 rounded-[2px]" />}
      {[11, 12, 10, 12, 7].map((w, i) => (
        <div key={i} className="screentone h-4 rounded-[2px]" style={{ width: `${(w / 12) * 100}%` }} />
      ))}
    </div>
  )
}

/** "bbc.co.uk" for https://www.bbc.co.uk/news/… */
function site(link: string): string {
  try {
    return new URL(link).hostname.replace(/^www\./, '')
  } catch {
    return 'the website'
  }
}

function squash(text: string): string {
  return text.replace(/\s+/g, ' ').trim()
}
