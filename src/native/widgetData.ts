import { balanceWithParts, nestedAccounts } from '../data/accounts'
import { goalProgress } from '../data/goals'
import { categoryIcon } from '../data/icons'
import { formatWhole, monthLabel, shiftDay, showTime, today } from '../data/month'
import { countsAsSpending, newestFirst, type MonthSummary } from '../data/summary'
import type { Settings, Transaction } from '../data/types'
import { isRtl, t as tr } from '../i18n'
import { formatDateWith, signedMoney } from '../data/month'

/**
 * What the home screen widgets show, already formatted. The native side
 * (android/.../BoardWidget.java and its subclasses) only lays these strings out.
 */
export interface WidgetData {
  /** "November 2026" */
  month: string
  /** "2026-11": once the phone's month moves past it, the widgets say the numbers are last month's. */
  monthKey: string
  hidden: boolean
  plan: {
    income: string
    /** Empty when nothing is planned. */
    incomePlanned: string
    incomePct: number
    spent: string
    spentPlanned: string
    spentPct: number
    over: boolean
    /** "Left to spend" or "Over budget by" */
    leftLabel: string
    left: string
    saved: string
    savedPct: string
  }
  categories: { icon: string; name: string; spent: string; budget: string; pct: number; over: boolean }[]
  /** `sub` is the whole second line as of now; `where`, `date` (YYYY-MM-DD) and `time` let the widget word the day itself, so "Today" turns into "Yesterday" without the app being opened. */
  recent: { icon: string; title: string; sub: string; amount: string; where: string; date: string; time: string }[]
  /** Savings goals: saved / target, and a line like "40% · EGP 2,000/month to reach it by 31 Dec 2026". */
  goals: { icon: string; name: string; saved: string; target: string; pct: number; sub: string; late: boolean }[]
  accounts: { icon: string; name: string; value: string }[]
  /** Cash + bank */
  liquidity: string
  capital: string
  debts: string
}

const HIDDEN = '•••••'

/** How a date reads on a widget: Today, Yesterday, or Mon 3 Nov. */
function when(t: Transaction, clock12?: boolean) {
  const now = today()
  const day = t.date === now ? tr('Today') : t.date === shiftDay(now, -1) ? tr('Yesterday') : formatDateWith(new Date(t.date + 'T00:00'), { weekday: 'short', day: 'numeric', month: 'short' })
  return t.time ? `${day}, ${showTime(t.time, clock12)}` : day
}

export function widgetData(month: string, s: MonthSummary, settings: Settings, txns: Transaction[], hidden: boolean): WidgetData {
  const money = (n: number) => (hidden ? HIDDEN : formatWhole(n, settings.currency))
  const pct = (a: number, b: number) => (b > 0 ? Math.min(100, Math.round((a / b) * 100)) : 0)
  const budget = s.planned.expense
  const left = budget - s.actual.expense

  const categories = s.rows.expense
    .filter((r) => r.planned > 0 || r.actual > 0)
    .map((r) => ({
      icon: categoryIcon(r.category),
      name: r.category,
      spent: money(r.actual),
      budget: r.planned > 0 ? money(r.planned) : tr('No budget'),
      pct: r.planned > 0 ? pct(r.actual, r.planned) : 100,
      over: r.planned > 0 ? r.actual > r.planned : r.actual > 0,
    }))
    .slice(0, 40)

  const recent = txns
    .filter(countsAsSpending)
    .sort(newestFirst)
    .slice(0, 20)
    .map((t) => ({
      icon: categoryIcon(t.category || t.debt || ''),
      title: t.description || t.category || t.debt || tr('Expense'),
      sub: [t.category || t.debt, when(t, settings.clock12)].filter(Boolean).join(' · '),
      amount: hidden ? HIDDEN : signedMoney('−', t.amount, settings.currency),
      where: t.category || t.debt || '',
      date: t.date,
      time: t.time ? showTime(t.time, settings.clock12) : '',
    }))

  // Parts are listed under their parent, which shows the two added together.
  const accounts = nestedAccounts(settings.accounts).map(({ account: a, child }) => {
    const end = child ? (s.end.accounts[a.name] ?? 0) : balanceWithParts(settings.accounts, s.end.accounts, a.name)
    const interest = a.type === 'investment' ? (end * (a.interestPct ?? 0)) / 100 : 0
    return { icon: categoryIcon(a.name), name: child ? (isRtl() ? '↲ ' : '↳ ') + a.name : a.name, value: money(end + interest) }
  })
  const dateLabel = (iso: string) => formatDateWith(new Date(iso + 'T00:00'), { day: 'numeric', month: 'short', year: 'numeric' })
  const goals = (settings.goals ?? []).map((g) => {
    const p = goalProgress(g, s.end, undefined, settings.accounts.map((a) => a.name))
    const done = p.left <= 0
    const late = !done && p.daysLeft !== null && p.daysLeft < 0
    const status = done
      ? tr('Reached!')
      : late
        ? tr('Deadline passed {date}', { date: dateLabel(g.deadline!) })
        : p.perMonth !== null
          ? tr('{amount}/month to reach it by {date}', { amount: money(p.perMonth), date: dateLabel(g.deadline!) })
          : tr('{amount} to go', { amount: money(p.left) })
    return {
      icon: done ? '🎉' : g.total ? '💎' : categoryIcon(g.accounts[0] ?? 'saving'),
      name: g.name,
      saved: money(p.saved),
      target: money(g.target),
      pct: Math.round(p.pct),
      sub: `${Math.round(p.pct)}% · ${status}`,
      late,
    }
  })
  const owed = Object.values(s.end.debts).reduce((a, b) => a + Math.max(0, b), 0)

  return {
    month: monthLabel(month),
    monthKey: month,
    hidden,
    plan: {
      income: money(s.actual.income),
      incomePlanned: s.planned.income > 0 ? money(s.planned.income) : '',
      incomePct: pct(s.actual.income, s.planned.income),
      spent: money(s.actual.expense),
      spentPlanned: budget > 0 ? money(budget) : '',
      spentPct: pct(s.actual.expense, budget),
      over: budget > 0 && left < 0,
      leftLabel: budget <= 0 ? tr('No budget set') : left >= 0 ? tr('Left to spend') : tr('Over budget by'),
      left: budget <= 0 ? '' : money(Math.abs(left)),
      saved: money(s.saved),
      savedPct: s.savingsPct == null || hidden ? '' : `${Math.round(s.savingsPct)}%`,
    },
    categories,
    recent,
    goals,
    accounts,
    liquidity: money(s.liquidityEnd),
    capital: money(s.capital),
    debts: owed > 0 ? money(owed) : '',
  }
}
