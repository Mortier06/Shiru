import { Bookmark } from 'lucide-react'
import { memo, useContext, useId, useLayoutEffect, useRef, useState } from 'react'
import { type Article, readerPath } from '../lib/api'
import { isNew, useCardInfo } from '../lib/articles'
import { useFlag } from '../lib/flags'
import { ListLocationContext, useLinkClick } from '../lib/navigation'
import { observeSize } from '../lib/observeSize'
import { loadReadable } from '../lib/readable'
import { timeAgo } from '../lib/time'

type Props = {
  article: Article
  showSource?: boolean
}

/** Only redraws when its article, the time or its saved state changes (memo, CardContext,
 * useFlag). Nothing here follows the location: see lib/navigation. */
export default memo(function ArticleCard({ article, showSource = true }: Props) {
  const { loadedAt, newSince, saved: savedStore, read: readStore } = useCardInfo()
  const saved = useFlag(article, savedStore)
  const read = useFlag(article, readStore)
  const listLocation = useContext(ListLocationContext)
  const href = readerPath(article)
  const open = useLinkClick(href, () => ({ state: { article, from: listLocation() } }))

  return (
    // The title's link covers the whole card (its ::after); the bookmark and the
    // description's "more" sit above it. A button inside a link isn't valid HTML, and
    // would open the article when tapped. The link opens the reader view.
    <article className="group relative grid grid-cols-[minmax(0,1fr)_auto] items-start gap-3.5 py-3.5">
      <div>
        <div className="flex items-start justify-between gap-2">
          {/* One line: a source name too long for it ends in "…", so the time and the
              bookmark always fit */}
          <p className="flex min-w-0 text-[13.5px] whitespace-nowrap text-ink-2">
            {showSource && <b className="truncate text-ink">{article.source}</b>}
            {article.published && (
              <span className="flex-none">
                {showSource && '\u00a0·\u00a0'}
                <time
                  dateTime={article.published}
                  className={isNew(article, newSince) && !read ? 'rounded-[2px] bg-spot px-1 text-on-spot' : ''}
                >
                  {/* Below 360 px (iPhone SE) the short form, so "VRT NWS" isn't cut */}
                  <span className="max-[359px]:hidden">{timeAgo(article.published, loadedAt)}</span>
                  <span className="min-[360px]:hidden">{timeAgo(article.published, loadedAt, 'short')}</span>
                </time>
              </span>
            )}
          </p>
          <button
            type="button"
            onClick={() => savedStore.toggle(article)}
            aria-pressed={saved}
            aria-label={saved ? 'Remove from Saved' : 'Save'}
            title={saved ? 'Remove from Saved' : 'Save'}
            className={`relative z-10 -mt-2 -mr-2 grid size-9 flex-none place-items-center rounded-full active:bg-rule ${
              saved ? 'text-ink' : 'text-ink-2'
            }`}
          >
            <Bookmark
              className={`size-[18px] ${saved ? 'fill-spot' : ''}`}
              strokeWidth={saved ? 2.2 : 1.9}
              aria-hidden
            />
          </button>
        </div>
        {/* Read: the title fades, so what's new stands out */}
        <h2 className={`mt-0.5 text-base leading-[1.3] font-bold text-pretty ${read ? 'text-ink-2' : ''}`}>
          {/* The article goes along, so the reader shows its title at once, and the list
              it's opened from, which stays in the page underneath (see Layout) */}
          <a
            href={href}
            onClick={open}
            // The server starts fetching the text as soon as a finger (or mouse button)
            // goes down, while the tap is still going on
            onPointerDown={() => loadReadable(article).catch(() => {})}
            className="underline-offset-2 group-hover:underline after:absolute after:-inset-x-2 after:inset-y-0 after:rounded-md after:transition-colors after:duration-150 active:after:bg-ink/[0.05]"
          >
            {article.title}
          </a>
        </h2>
        {article.summary && <Summary text={article.summary} />}
      </div>
      {article.image && <Thumbnail src={article.image} faded={read} />}
    </article>
  )
})

/**
 * The description, two lines at most. When it's longer, a tap on it shows all of it
 * (and a second tap folds it again) instead of opening the article.
 */
function Summary({ text }: { text: string }) {
  const [open, setOpen] = useState(false)
  const [cut, setCut] = useState(false)
  const ref = useRef<HTMLParagraphElement>(null)
  const id = useId()

  // Whether two lines are too few depends on the width and the font: check again when
  // the width changes, and once the app's font has loaded (it's wider than the fallback,
  // and the clamped box keeps its height, so the observer doesn't see that)
  useLayoutEffect(() => {
    const el = ref.current
    if (!el || open) return
    let active = true
    const check = () => active && setCut(el.scrollHeight > el.clientHeight + 1)
    check()
    document.fonts.ready.then(check)
    const stop = observeSize(el, check)
    return () => {
      active = false
      stop()
    }
  }, [text, open])

  // The text stays the same element throughout (the observer watches it); when it's
  // cut short, a button over it shows the rest
  return (
    <div className="relative mt-1 text-sm text-ink-2">
      <p ref={ref} id={id} className={open ? '' : 'line-clamp-2'}>
        {text}
        {open && <b className="text-ink"> less</b>}
      </p>
      {(cut || open) && (
        <button
          type="button"
          onClick={() => setOpen(!open)}
          aria-expanded={open}
          aria-controls={id}
          aria-label={open ? 'Show less of the description' : 'Show the whole description'}
          className="absolute inset-0 z-10 cursor-pointer"
        />
      )}
      {cut && !open && (
        // Over the end of the second line, fading the text out under it
        <b
          aria-hidden
          className="pointer-events-none absolute right-0 bottom-0 bg-[linear-gradient(to_right,transparent,var(--paper)_2.2em)] pl-11 text-ink"
        >
          more
        </b>
      )}
    </div>
  )
}

/** The article's image in an inked frame, screentone showing until it loads. */
function Thumbnail({ src, faded }: { src: string; faded: boolean }) {
  const [failed, setFailed] = useState(false)
  if (failed) return null

  return (
    // pointer-events-none: a tap on the image goes to the article link underneath
    <span className={`screentone pointer-events-none relative mt-1 block aspect-square w-[76px] transition-opacity ${faded ? 'opacity-55' : ''} overflow-hidden rounded-[3px] border-[1.5px] border-frame max-[359px]:w-16 sm:aspect-[4/3] sm:w-28`}>
      <img
        src={src}
        alt=""
        loading="lazy"
        decoding="async"
        onError={() => setFailed(true)}
        className="absolute inset-0 size-full object-cover"
      />
    </span>
  )
}
