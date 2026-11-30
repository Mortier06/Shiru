import { ChevronLeft } from 'lucide-react'
import { Link } from 'react-router'

type Props = {
  title: string
  back?: { to: string; label: string }
}

export default function PageTitle({ title, back }: Props) {
  return (
    <div className="mt-[18px] mb-3">
      {back && (
        <Link
          to={back.to}
          className="-ml-1 mb-1 flex w-fit items-center text-sm text-link underline-offset-2 hover:underline"
        >
          <ChevronLeft className="size-4" strokeWidth={2.2} aria-hidden />
          {back.label}
        </Link>
      )}
      <h1 className="text-[22px] leading-tight font-bold tracking-[-0.015em] text-balance">{title}</h1>
    </div>
  )
}
