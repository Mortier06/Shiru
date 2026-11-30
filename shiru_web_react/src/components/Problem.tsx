import type { ReactNode } from 'react'

/** A red note with a bar on the left: something isn't working. */
export default function Problem({ children }: { children: ReactNode }) {
  return (
    <div
      role="status"
      className="mb-3.5 border-l-[3px] border-alert bg-alert/8 px-3 py-2.5 text-[13.5px] text-alert"
    >
      {children}
    </div>
  )
}
