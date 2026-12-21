import { describe, expect, it } from 'vitest'
import { half, splitCategory, splitEntries, splitIdFor, splitMainId, splitWho } from '../src/data/split'
import type { NewTransaction, Transaction } from '../src/data/types'

const dinner: NewTransaction = { kind: 'expense', amount: 600, date: '2026-12-20', time: '21:00', description: 'Dinner', category: 'Eating out', account: 'Bank' }

describe('split expense', () => {
  it('splits into your part and theirs, from the same account', () => {
    const p = splitEntries(dinner, { theirs: 250, who: 'Sister', category: 'Gifts' })!
    expect(p.mine).toMatchObject({ amount: 350, category: 'Eating out', account: 'Bank', description: 'Dinner' })
    expect(p.theirs).toMatchObject({ kind: 'expense', amount: 250, category: 'Gifts', account: 'Bank', date: '2026-12-20', time: '21:00', description: 'Sister · Dinner' })
    expect(p.mine.amount + p.theirs.amount).toBe(600)
    expect(p.theirs.notSpending).toBeUndefined()
  })
  it('keeps their part out of spending when they pay it back', () => {
    expect(splitEntries(dinner, { theirs: 100, who: '', category: 'Gifts', notCounted: true })!.theirs.notSpending).toBe(true)
  })
  it('refuses a part of zero, or the whole amount or more', () => {
    for (const theirs of [0, -5, 600, 700, NaN]) expect(splitEntries(dinner, { theirs, who: '', category: 'Gifts' })).toBeNull()
  })
  it('rounds to the piastre', () => {
    expect(half(99.99)).toBe(50)
    expect(splitEntries({ ...dinner, amount: 100.1 }, { theirs: 33.37, who: '', category: 'Gifts' })!.mine.amount).toBe(66.73)
  })
  it('finds the gifts category, Arabic too', () => {
    expect(splitCategory(['Food', 'Gifts'])).toBe('Gifts')
    expect(splitCategory(['أكل', 'هدايا'])).toBe('هدايا')
    expect(splitCategory(['Food'])).toBe('Gifts')
  })
  it('links the two by id', () => {
    expect(splitIdFor('abc')).toBe('abc-split')
    expect(splitMainId('abc-split')).toBe('abc')
    expect(splitMainId('abc-fee')).toBeNull()
  })
  it('reads who it was for back from the note', () => {
    const part = { id: 'a-split', month: '2026-12', ...splitEntries(dinner, { theirs: 1, who: 'Sister', category: 'Gifts' })!.theirs } as Transaction
    expect(splitWho(part, 'Dinner')).toBe('Sister')
    expect(splitWho({ ...part, description: 'Dinner' }, 'Dinner')).toBe('')
    expect(splitWho({ ...part, description: 'Mum' }, '')).toBe('Mum')
  })
})
