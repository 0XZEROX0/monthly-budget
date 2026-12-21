// Splitting an expense: part of what you paid was yours, part was for someone else (paying
// for a sister's meal too). The two parts are saved as two expenses from the same account,
// so the account still drops by the full amount, but only your part lands in your category.
// Their part is saved next to yours under `{id}-split`, so the two are found, edited and
// deleted together. The watch deletes it with the entry too (wear/.../Budget.kt).
import type { NewTransaction, Transaction } from './types'

/** The id the other person's part is saved under. */
export const splitIdFor = (id: string) => `${id}-split`

/** The entry a split part belongs to, from the part's id; null when it isn't one. */
export const splitMainId = (id: string) => (id.endsWith('-split') ? id.slice(0, -'-split'.length) : null)

/** Where their part goes unless picked otherwise: a gifts category if there is one, else Gifts. */
export const splitCategory = (categories: string[]) => categories.find((c) => /gift|هدي|هدا/i.test(c)) ?? 'Gifts'

const round2 = (n: number) => Math.round(n * 100) / 100

/** Half of an amount, to the piastre, for the "Half" button. */
export const half = (total: number) => round2(total / 2)

/** The other person's part as a note: their name, then the entry's own note. */
export const splitNote = (who: string, note: string) => [who.trim(), note.trim()].filter(Boolean).join(' · ')

/** The name typed for who it was for, read back from their part's note. */
export function splitWho(part: Transaction, mainNote: string): string {
  const d = part.description ?? ''
  const tail = mainNote ? ` · ${mainNote}` : ''
  if (tail && d.endsWith(tail)) return d.slice(0, -tail.length)
  return d === mainNote ? '' : d
}

export interface SplitChoice {
  /** Their part of the total. */
  theirs: number
  who: string
  category: string
  /** They'll pay it back: keep their part out of spending (the account still drops). */
  notCounted?: boolean
}

/**
 * An expense of `main.amount` in all, split in two: your part, with `main`'s category,
 * and theirs. Null when their part isn't between zero and the total.
 */
export function splitEntries(main: NewTransaction, s: SplitChoice): { mine: NewTransaction; theirs: NewTransaction } | null {
  const theirs = round2(s.theirs)
  if (!(theirs > 0) || !(theirs < main.amount)) return null
  const { notSpending: _ns, ...rest } = main
  const mine: NewTransaction = { ...main, amount: round2(main.amount - theirs) }
  const part: NewTransaction = {
    ...rest,
    kind: 'expense',
    amount: theirs,
    category: s.category,
    description: splitNote(s.who, main.description),
    ...(s.notCounted ? { notSpending: true } : {}),
  }
  return { mine, theirs: part }
}
