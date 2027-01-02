import { useState } from 'react'
import { brandFor, logoUrl, type Brand } from '../data/brands'
import { hasCustomIcon } from '../data/icons'
import type { Transaction } from '../data/types'

/** The company in a debt's, bill's or account's name, unless the user picked an icon for it. */
export const nameBrand = (name: string | undefined) => (name && !hasCustomIcon(name) ? brandFor(name) : undefined)

/** The company an entry was with: from its note first, then its category, debt or account name. */
export function txnBrand(t: Transaction): Brand | undefined {
  if (t.kind === 'transfer') return undefined
  return (
    brandFor(t.description, t.kind === 'expense' || t.kind === 'income' ? t.category : '') ??
    (t.kind === 'expense' || t.kind === 'income' ? nameBrand(t.category) : nameBrand(t.debt ?? (t.kind === 'adjust' ? t.account : undefined)))
  )
}

/** A company's logo in the round icon tile, or the emoji when there's no logo (or it didn't load). */
export function EntryIcon({ brand, icon, className = '' }: { brand?: Brand; icon: string; className?: string }) {
  const [broken, setBroken] = useState<string>()
  if (brand && broken !== brand.id)
    return (
      <span className={`cat-icon logo ${className}`} title={brand.name}>
        <img src={logoUrl(brand)} alt="" loading="lazy" decoding="async" onError={() => setBroken(brand.id)} />
      </span>
    )
  return <span className={`cat-icon ${className}`}>{icon}</span>
}
