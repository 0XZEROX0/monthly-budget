import { describe, expect, it } from 'vitest'
import { balanceWithParts, childrenOf, nestedAccounts, parentOf, removeAccount, setParent, syncPartTypes } from '../src/data/accounts'
import { summarize } from '../src/data/summary'
import type { Account, Settings } from '../src/data/types'

const base: Account[] = [
  { name: 'Cash', type: 'cash' },
  { name: 'Bank', type: 'bank' },
  { name: 'Thndr', type: 'investment', interestPct: 5.2 },
  { name: 'Bank Car', type: 'wallet' },
]

describe('parent and child accounts', () => {
  it('sets a parent and takes its type', () => {
    const accs = setParent(base, 'Bank Car', 'Bank')
    expect(accs.find((a) => a.name === 'Bank Car')).toEqual({ name: 'Bank Car', type: 'bank', parent: 'Bank' })
    expect(childrenOf(accs, 'Bank').map((a) => a.name)).toEqual(['Bank Car'])
    expect(nestedAccounts(accs).map((x) => [x.account.name, x.child])).toEqual([['Cash', false], ['Bank', false], ['Bank Car', true], ['Thndr', false]])
  })

  it('clears a parent', () => {
    const accs = setParent(setParent(base, 'Bank Car', 'Bank'), 'Bank Car', undefined)
    expect(accs.find((a) => a.name === 'Bank Car')!.parent).toBeUndefined()
  })

  it('copies an investment parent’s rate, and follows later changes', () => {
    let accs = setParent(base, 'Bank Car', 'Thndr')
    expect(accs.find((a) => a.name === 'Bank Car')).toMatchObject({ type: 'investment', interestPct: 5.2 })
    accs = syncPartTypes(accs.map((a) => (a.name === 'Thndr' ? { ...a, type: 'bank', interestPct: undefined } : a)))
    expect(accs.find((a) => a.name === 'Bank Car')!.type).toBe('bank')
  })

  it('adds parts to the parent balance', () => {
    const accs = setParent(base, 'Bank Car', 'Bank')
    expect(balanceWithParts(accs, { Bank: 1000, 'Bank Car': 250 }, 'Bank')).toBe(1250)
    expect(balanceWithParts(accs, { Bank: 1000, 'Bank Car': 250 }, 'Bank Car')).toBe(250)
  })

  it('ignores cycles, self parents and missing parents', () => {
    const accs: Account[] = [
      { name: 'A', type: 'bank', parent: 'B' },
      { name: 'B', type: 'bank', parent: 'A' },
      { name: 'C', type: 'bank', parent: 'C' },
      { name: 'D', type: 'bank', parent: 'Gone' },
    ]
    expect(accs.map((a) => parentOf(accs, a)?.name)).toEqual([undefined, undefined, undefined, undefined])
    expect(nestedAccounts(accs)).toHaveLength(4)
  })

  it('frees the parts when their parent is removed', () => {
    const accs = removeAccount(setParent(base, 'Bank Car', 'Bank'), 'Bank')
    expect(accs.find((a) => a.name === 'Bank Car')!.parent).toBeUndefined()
  })

  it('leaves capital and savings unchanged when money is set aside', () => {
    const settings = {
      currency: 'EGP',
      categories: { expense: ['Car'], income: [] },
      accounts: setParent(base, 'Bank Car', 'Bank'),
      debts: [],
      opening: { month: '2026-12', accounts: { Bank: 1000 }, debts: {} },
    } as Settings
    const plan = { planned: { expense: {}, income: {} } }
    const start = { accounts: { Bank: 1000 }, debts: {} }
    const s = summarize(plan, settings, [{ id: '1', kind: 'transfer', date: '2026-12-01', month: '2026-12', amount: 300, description: '', category: '', account: 'Bank', toAccount: 'Bank Car' }], start)
    expect(s.liquidityEnd).toBe(1000)
    expect(s.capital).toBe(1000)
    expect(s.saved).toBe(0)
  })
})
