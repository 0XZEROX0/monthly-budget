import { msg } from '../i18n'
import type { Account, AccountType } from './types'

/** A sensible type for an account named on the fly; it can be changed in Settings. */
export const guessType = (name: string): AccountType =>
  /wallet|vodafone|orange|etisalat|e&|we ?pay|محفظ/i.test(name)
    ? 'wallet'
    : /cash|pocket/i.test(name)
      ? 'cash'
      : /invest|thndr|thandr|thunder|stock|fund|gold/i.test(name)
        ? 'investment'
        : 'bank'

export const ACCOUNT_TYPES: { id: AccountType; label: string }[] = [
  { id: 'cash', label: msg('Cash') },
  { id: 'bank', label: msg('Bank') },
  { id: 'wallet', label: msg('E-wallet') },
  { id: 'investment', label: msg('Investment') },
]

// Thndr gets spelled several ways (Static's other app says "Thandr").
const key = (name: string) => {
  const k = name.toLowerCase().replace(/[^a-z0-9؀-ۿ]/g, '')
  return /^(thndr|thandr|thunder|thndar)$/.test(k) ? 'thndr' : k
}

/** The existing account this name means, ignoring case, spaces and Thndr's spellings. */
export const findAccount = (accounts: Account[], name: string) => accounts.find((a) => key(a.name) === key(name))

/** The account `a` is part of, if it names one that exists and is not itself part of another. */
export const parentOf = (accounts: Account[], a: Account): Account | undefined => {
  if (!a.parent || a.parent === a.name) return undefined
  const p = accounts.find((x) => x.name === a.parent)
  // The parent must itself be top level: no parent, or one that names nothing.
  return p && (!p.parent || p.parent === p.name || !accounts.some((x) => x.name === p.parent)) ? p : undefined
}

/** Accounts that are part of `name`. */
export const childrenOf = (accounts: Account[], name: string): Account[] => accounts.filter((a) => a.parent === name && parentOf(accounts, a))

/** Accounts in their saved order, with each one's parts listed right after it. */
export function nestedAccounts(accounts: Account[]): { account: Account; child: boolean; children: Account[] }[] {
  const out: { account: Account; child: boolean; children: Account[] }[] = []
  for (const a of accounts) {
    if (parentOf(accounts, a)) continue
    const children = childrenOf(accounts, a.name)
    out.push({ account: a, child: false, children })
    for (const c of children) out.push({ account: c, child: true, children: [] })
  }
  return out
}

/** An account's own balance plus the balances of the accounts that are part of it. */
export const balanceWithParts = (accounts: Account[], balances: Record<string, number>, name: string) =>
  (balances[name] ?? 0) + childrenOf(accounts, name).reduce((sum, c) => sum + (balances[c.name] ?? 0), 0)

/** Sets or clears the parent of account `name`; a part takes its parent's type and rate so totals stay right. */
export function setParent(accounts: Account[], name: string, parent: string | undefined): Account[] {
  const p = parent ? accounts.find((a) => a.name === parent) : undefined
  const next = accounts.map((a) => {
    if (a.name !== name) return a
    const { parent: _old, ...rest } = a
    return p && p.name !== name ? { ...rest, parent: p.name } : rest
  })
  return syncPartTypes(next)
}

/** After a parent's type or interest rate changes, its parts follow it. */
export const syncPartTypes = (accounts: Account[]): Account[] =>
  accounts.map((a) => {
    const p = parentOf(accounts, a)
    if (!p || (p.type === a.type && p.interestPct === a.interestPct)) return a
    const { interestPct: _i, ...rest } = a
    return { ...rest, type: p.type, ...(p.interestPct !== undefined ? { interestPct: p.interestPct } : {}) }
  })

/** Removes an account; accounts that were part of it become accounts of their own. */
export const removeAccount = (accounts: Account[], name: string): Account[] =>
  accounts.filter((a) => a.name !== name).map((a) => (a.parent === name ? (({ parent: _p, ...rest }) => rest)(a) : a))
