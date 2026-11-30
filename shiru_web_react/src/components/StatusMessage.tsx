import { primaryButton } from './buttons'

type Props = {
  title: string
  detail?: string
  action?: { label: string; onClick: () => void }
}

export default function StatusMessage({ title, detail, action }: Props) {
  return (
    <div className="px-4 py-12 text-center text-ink-2">
      <p className="font-bold text-ink">{title}</p>
      {detail && <p className="mt-1 text-sm">{detail}</p>}
      {action && (
        <button type="button" onClick={action.onClick} className={`mt-3.5 ${primaryButton}`}>
          {action.label}
        </button>
      )}
    </div>
  )
}
