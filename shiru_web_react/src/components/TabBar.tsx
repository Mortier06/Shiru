import { Bookmark, Newspaper, Rss } from 'lucide-react'
import { NavLink, useLocation } from 'react-router'
import { useHideOnScroll } from '../lib/scroll'

const tabs = [
  { to: '/', label: 'Latest', icon: Newspaper, end: true },
  { to: '/sources', label: 'Sources', icon: Rss, end: false },
  { to: '/saved', label: 'Saved', icon: Bookmark, end: true },
]

/**
 * Phones: a dock pinned above the home indicator that slides away while you scroll
 * down and comes back when you scroll up. Wide screens: part of the header.
 */
export default function TabBar() {
  const hidden = useHideOnScroll()
  // Reading an article on a phone: no dock over the text (the article has Back buttons)
  const { pathname } = useLocation()
  const reading = pathname === '/read'

  return (
    <nav
      aria-label="Sections"
      className={`fixed bottom-[calc(14px+env(safe-area-inset-bottom))] left-1/2 z-50 grid w-[min(360px,calc(100%-32px))] -translate-x-1/2 grid-cols-3 gap-1 rounded-full bg-dock p-[5px] shadow-[0_10px_30px_rgb(0_0_0/28%),0_2px_6px_rgb(0_0_0/18%)] transition-[translate,opacity] duration-300 ease-out md:static md:w-full md:max-w-[360px] md:translate-x-0 md:justify-self-center md:shadow-none ${reading ? 'max-md:hidden' : ''} ${
        hidden ? 'max-md:pointer-events-none max-md:translate-y-[calc(100%+20px+env(safe-area-inset-bottom))] max-md:opacity-0' : ''
      }`}
    >
      {tabs.map(({ to, label, icon: Icon, end }) => (
        <NavLink
          key={to}
          to={to}
          end={end}
          // Tapping the tab you're on goes back to the top, as in other iPhone apps
          onClick={(e) => {
            if (pathname !== to) return
            e.preventDefault()
            window.scrollTo({ top: 0, behavior: 'smooth' })
          }}
          className={({ isActive }) =>
            `flex h-[46px] items-center justify-center gap-[7px] rounded-full text-sm font-bold transition-colors duration-200 focus-visible:outline-spot ${
              isActive ? 'bg-spot text-on-spot' : 'text-dock-text active:bg-white/10'
            }`
          }
        >
          <Icon className="size-5 flex-none" strokeWidth={1.9} aria-hidden />
          {label}
        </NavLink>
      ))}
    </nav>
  )
}
