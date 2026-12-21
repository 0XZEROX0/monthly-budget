import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'

// scripts/voice-bridge/Parse.gs is plain Apps Script; load it the way Apps Script would.
const src = readFileSync(new URL('../scripts/voice-bridge/Parse.gs', import.meta.url), 'utf8')
const mod: { exports: Record<string, unknown> } = { exports: {} }
new Function('module', src)(mod)
type Parsed = { kind?: string; amount?: number; category?: string; account?: string; description?: string; error?: string }
const vbParse = mod.exports.vbParse as (t: string, s: unknown, d?: string) => Parsed
const vbIsBudgetTask = mod.exports.vbIsBudgetTask as (t: string, l: string) => boolean

const settings = {
  categories: {
    expense: ['Food', 'Transportation', 'Eating out', 'Personal', 'Other'],
    income: ['Salary', 'Bonus', 'Other income'],
  },
  accounts: [
    { name: 'Bank', type: 'bank' },
    { name: 'Bank Car', type: 'bank', parent: 'Bank' },
    { name: 'Cash', type: 'cash' },
    { name: 'Thndr', type: 'investment' },
  ],
}

describe('voice bridge: which tasks are budget entries', () => {
  it('takes a money word plus a number from any list', () => {
    expect(vbIsBudgetTask('Expense 50 food', 'My Tasks')).toBe(true)
    expect(vbIsBudgetTask('spent 120 on lunch', 'My Tasks')).toBe(true)
    expect(vbIsBudgetTask('Income 5000 salary', 'My Tasks')).toBe(true)
    expect(vbIsBudgetTask('مصروف ٥٠ أكل', 'My Tasks')).toBe(true)
  })
  it('leaves ordinary tasks alone', () => {
    expect(vbIsBudgetTask('Call mom at 5', 'My Tasks')).toBe(false)
    expect(vbIsBudgetTask('Buy milk', 'My Tasks')).toBe(false)
    expect(vbIsBudgetTask('Expense report', 'My Tasks')).toBe(false)
  })
  it('takes anything with a number in a list called Budget', () => {
    expect(vbIsBudgetTask('50 food', 'Budget')).toBe(true)
    expect(vbIsBudgetTask('food', 'Budget')).toBe(false)
  })
})

describe('voice bridge: understanding the words', () => {
  it('reads "expense 50 food" as 50 on Food from Cash', () => {
    expect(vbParse('Expense 50 food', settings)).toEqual({ kind: 'expense', amount: 50, category: 'Food', account: 'Cash', description: '' })
  })
  it('handles currency words and signs', () => {
    expect(vbParse('Add an expense with £50 in food', settings)).toMatchObject({ amount: 50, category: 'Food', kind: 'expense' })
    expect(vbParse('spent 75 EGP on food', settings)).toMatchObject({ amount: 75, category: 'Food' })
    expect(vbParse('spent 75 pounds on transportation', settings)).toMatchObject({ amount: 75, category: 'Transportation' })
  })
  it('picks the named account, longest name first', () => {
    expect(vbParse('expense 200 food from bank', settings).account).toBe('Bank')
    expect(vbParse('expense 200 food from bank car', settings).account).toBe('Bank Car')
  })
  it('uses the default account when none is named', () => {
    expect(vbParse('expense 30 food', settings, 'Bank').account).toBe('Bank')
    expect(vbParse('expense 30 food', settings, 'Nope').account).toBe('Cash')
  })
  it('keeps what else was said as the description', () => {
    expect(vbParse('spent 120 on lunch with Sara in eating out from cash', settings)).toMatchObject({
      amount: 120, category: 'Eating out', account: 'Cash', description: 'Lunch with sara',
    })
  })
  it('finds a category by a related word', () => {
    expect(vbParse('expense 80 uber', settings).category).toBe('Transportation')
    expect(vbParse('expense 400 groceries', settings).category).toBe('Food')
  })
  it('falls back to Other when no category fits', () => {
    expect(vbParse('expense 15 something', settings)).toMatchObject({ category: 'Other', description: 'Something' })
  })
  it('reads income', () => {
    expect(vbParse('income 5000 salary into bank', settings)).toMatchObject({ kind: 'income', amount: 5000, category: 'Salary', account: 'Bank' })
    expect(vbParse('received 1.5k bonus', settings)).toMatchObject({ kind: 'income', amount: 1500, category: 'Bonus' })
  })
  it('reads Arabic digits and words', () => {
    const ar = { ...settings, categories: { expense: ['أكل', 'مواصلات'], income: ['مرتب'] }, accounts: [{ name: 'كاش', type: 'cash' }] }
    expect(vbParse('مصروف ٥٠ أكل', ar)).toMatchObject({ kind: 'expense', amount: 50, category: 'أكل', account: 'كاش' })
    expect(vbParse('دخل ٣٠٠٠ مرتب', ar)).toMatchObject({ kind: 'income', amount: 3000, category: 'مرتب' })
  })
  it('handles thousands separators and k', () => {
    expect(vbParse('expense 1,250 food', settings).amount).toBe(1250)
    expect(vbParse('expense 2k food', settings).amount).toBe(2000)
  })
  it('says so when there is no amount', () => {
    expect(vbParse('expense food', settings)).toEqual({ error: 'no amount' })
  })
})
