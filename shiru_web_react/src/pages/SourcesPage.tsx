import { ChevronRight, X } from 'lucide-react'
import { type FormEvent, useMemo, useState } from 'react'
import { Link } from 'react-router'
import PageTitle from '../components/PageTitle'
import { secondaryButton, textField } from '../components/buttons'
import Problem from '../components/Problem'
import StatusMessage from '../components/StatusMessage'
import { useArticles } from '../lib/articles'
import { summarizeSources } from '../lib/sources'
import { timeAgo } from '../lib/time'

export default function SourcesPage() {
  const { articles, feeds, status, error, reload, loadedAt, mutes } = useArticles()
  const sources = useMemo(() => summarizeSources(articles, feeds), [articles, feeds])

  const failingCount = sources.filter((s) => s.failing).length

  return (
    <>
      <PageTitle title="Sources" />
      {status === 'error' ? (
        <StatusMessage
          title="Couldn't load sources"
          detail={error}
          action={{ label: 'Try again', onClick: reload }}
        />
      ) : status === 'ready' && sources.length === 0 ? (
        <StatusMessage title="No sources yet" detail="Add feeds to feeds.toml in the API." />
      ) : (
        <>
          {failingCount > 0 && (
            <Problem>
              {failingCount === 1 ? '1 feed isn’t' : `${failingCount} feeds aren’t`} updating. The
              articles from {failingCount === 1 ? 'its' : 'their'} last successful fetch are still shown.
            </Problem>
          )}
          <ul className="border-t border-rule">
            {sources.map((s) => (
              <li key={s.name} className="border-b border-rule">
                <Link
                  to={`/sources/${encodeURIComponent(s.name)}`}
                  className="group grid grid-cols-[52px_1fr_auto] items-center gap-3.5 py-3.5"
                >
                  {/* Inked panel with screentone */}
                  <span className="screentone relative grid aspect-square place-items-center rounded-[3px] border-[1.5px] border-frame text-2xl font-bold text-ink transition-[transform,box-shadow] duration-150 [text-shadow:0_0_6px_var(--paper),0_0_2px_var(--paper)] [@media(hover:hover)]:group-hover:-translate-0.5 [@media(hover:hover)]:group-hover:shadow-[4px_4px_0_var(--ink)]">
                    {s.name.charAt(0)}
                    {s.failing && (
                      <i
                        className="absolute -top-1.5 -right-1.5 size-3.5 rounded-full border-2 border-paper bg-alert"
                        aria-hidden
                      />
                    )}
                  </span>
                  <span className="min-w-0">
                    <span className="block truncate text-base leading-[1.3] font-bold">{s.name}</span>
                    {s.failing ? (
                      <span className="mt-0.5 block text-[13.5px] text-alert">
                        Not updating
                        {s.failing.lastSuccess
                          ? `, last worked ${timeAgo(s.failing.lastSuccess, loadedAt)}`
                          : ', has never worked'}
                      </span>
                    ) : (
                      <span className="mt-0.5 block text-[13.5px] text-ink-2">
                        {mutes.sources.includes(s.name)
                          ? 'Hidden from Latest'
                          : `${s.count} ${s.count === 1 ? 'article' : 'articles'}${s.latest ? `, newest ${timeAgo(s.latest, loadedAt)}` : ''}`}
                      </span>
                    )}
                  </span>
                  <ChevronRight className="size-5 text-ink-2" strokeWidth={1.9} aria-hidden />
                </Link>
              </li>
            ))}
          </ul>
          <MutedWords />
          <AndroidApp />
        </>
      )}
    </>
  )
}

/** On an Android phone: where to get the app (built by shiru_android/build-apk.sh) */
function AndroidApp() {
  if (!/Android/i.test(navigator.userAgent)) return null
  return (
    <p className="mt-9 text-sm text-ink-2">
      Shiru is also an Android app.{' '}
      <a href="/android/shiru.apk" download className="font-bold text-link underline underline-offset-2">
        Download it
      </a>
    </p>
  )
}

/** The words that hide articles, to add to and remove from */
function MutedWords() {
  const { mutes, setMutes } = useArticles()
  const [word, setWord] = useState('')

  function add(e: FormEvent) {
    e.preventDefault()
    const w = word.trim()
    if (!w) return
    if (!mutes.words.some((m) => m.toLowerCase() === w.toLowerCase())) setMutes({ ...mutes, words: [...mutes.words, w] })
    setWord('')
  }

  return (
    <section id="muted" className="mt-9 scroll-mt-6">
      <h2 className="text-[17px] font-bold">Muted words</h2>
      <p className="mt-1 mb-3 max-w-[62ch] text-sm text-ink-2">
        Articles with one of these in the title are hidden from Latest and the source pages. A word also hides
        longer words that start with it. To hide a whole source from Latest, open it above.
      </p>
      <form onSubmit={add} className="flex gap-2">
        <input
          value={word}
          onChange={(e) => setWord(e.target.value)}
          placeholder="A word or a few, e.g. voetbal"
          aria-label="Word to mute"
          maxLength={80}
          enterKeyHint="done"
          className={`flex-1 ${textField}`}
        />
        <button type="submit" disabled={!word.trim()} className={secondaryButton}>
          Mute
        </button>
      </form>
      {mutes.words.length > 0 && (
        <ul className="mt-3 flex flex-wrap gap-2">
          {mutes.words.map((w) => (
            <li key={w} className="flex items-center rounded-full border-[1.5px] border-frame bg-sheet py-0.5 pl-3 text-sm font-bold">
              {w}
              <button
                type="button"
                onClick={() => setMutes({ ...mutes, words: mutes.words.filter((m) => m !== w) })}
                aria-label={`Unmute ${w}`}
                className="grid size-8 place-items-center rounded-full text-ink-2 active:bg-rule"
              >
                <X className="size-4" strokeWidth={2.2} aria-hidden />
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}
