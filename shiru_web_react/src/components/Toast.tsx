import { useEffect } from 'react'

type Props = {
  text: string
  action?: { label: string; onClick: () => void }
  onClose: () => void
}

/** A short note above the dock ("Marked 40 as read · Undo"); goes away by itself */
export default function Toast({ text, action, onClose }: Props) {
  useEffect(() => {
    const timer = setTimeout(onClose, 6000)
    return () => clearTimeout(timer)
  }, [text, onClose])

  return (
    <div
      role="status"
      className="fixed bottom-[calc(84px+env(safe-area-inset-bottom))] left-1/2 z-50 flex max-w-[calc(100%-32px)] -translate-x-1/2 items-center gap-1 rounded-full bg-dock py-1.5 pr-1.5 pl-4 text-sm whitespace-nowrap text-white shadow-[0_10px_30px_rgb(0_0_0/28%)] md:bottom-6"
    >
      <span className="truncate">{text}</span>
      {action && (
        <button
          type="button"
          onClick={() => {
            action.onClick()
            onClose()
          }}
          className="min-h-9 rounded-full px-3 font-bold text-spot active:bg-white/10"
        >
          {action.label}
        </button>
      )}
    </div>
  )
}
