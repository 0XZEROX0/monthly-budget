import { Fragment, memo, useEffect, useMemo, useState, type ReactNode } from 'react'
import { balanceWithParts, nestedAccounts, parentOf } from '../data/accounts'
import { categoryIcon } from '../data/icons'
import { EntryIcon, nameBrand } from './EntryIcon'
import { currentMonth, daysInMonth, formatCompact, formatPlain, formatWhole, shiftMonth, shortMonth, today } from '../data/month'
import { budgetAlerts, countsAsIncome, countsAsSpending, savedIn, spentIn, type CategoryRow, type MonthSummary } from '../data/summary'
import type { Account, Backend, Settings, Transaction } from '../data/types'
import { summaryLayout, type SectionKey, type SummaryLayout } from '../data/summaryLayout'
import { BalanceForm } from './BalanceForm'
import { showAlert } from './dialog'
import { LayoutEditor } from './SummaryLayoutEditor'
import { BillsCard } from './Bills'
import { GoalsCard } from './Goals'
import type { ListFocus } from './TransactionList'
import { t } from '../i18n'
import { formatDateWith, signedMoney } from '../data/month'
import { BudgetRing, Legend, MonthsChart, PaceChart, SavedChart, type MonthBar, type PacePoint, type SavedBar } from './charts'

interface Props {
  backend: Backend
  month: string
  summary: MonthSummary
  txns: Transaction[]
  /** Transactions from the opening month (or 6 months back) through this month. */
  history: Transaction[]
  settings: Settings
  hasPlan: boolean
  onPlan: () => void
  onSelectMonth: (month: string) => void
  /** Opens the Transactions tab filtered to a category, account or debt. */
  onOpen: (f: ListFocus) => void
  /** Privacy mode: hide balances, capital, debts, income and spending totals. */
  hidden: boolean
  /** Opens Settings at the savings goals. */
  onEditGoals: () => void
  /** The website's wide dashboard: the cards are laid out in columns. */
  desktop?: boolean
  /** Today's date, so the page redraws (spending so far, bills due) when the day turns over. */
  today: string
}

const TREND_MONTHS = 6
const MASK = '•••••'

export const SummaryView = memo(function SummaryView({ backend, month, summary: s, txns, history, settings, hasPlan, onPlan, onSelectMonth, onOpen, hidden, onEditGoals, desktop, today: day }: Props) {
  const { currency } = settings
  const money = (n: number) => formatWhole(n, currency)
  const compact = (n: number) => formatCompact(n, currency)
  // Hero tiles are narrow, so they drop the currency the headline already shows.
  const plain = (n: number) => (hidden ? MASK : formatPlain(n))
  // Wealth figures that privacy mode hides; budgets and categories stay visible.
  const secret = (n: number) => (hidden ? MASK : money(n))
  const [updating, setUpdating] = useState<Account | null>(null)
  const [editing, setEditing] = useState(false)
  const plannedSpend = s.planned.expense
  const left = plannedSpend - s.actual.expense
  const pctSpent = plannedSpend > 0 ? (s.actual.expense / plannedSpend) * 100 : 0

  // eslint-disable-next-line react-hooks/exhaustive-deps -- `day`: the line stops at today
  const pace = useMemo(() => pacePoints(month, txns, plannedSpend), [month, txns, plannedSpend, day])

  const trend = useMemo(() => {
    const from = shiftMonth(month, -(TREND_MONTHS - 1))
    return Array.from({ length: TREND_MONTHS }, (_, i) => {
      const m = shiftMonth(from, i)
      const list = history.filter((t) => t.month === m)
      return {
        month: m,
        label: shortMonth(m),
        income: list.filter(countsAsIncome).reduce((a, t) => a + t.amount, 0),
        expense: spentIn(list),
        saved: savedIn(list, settings),
        any: list.length > 0,
      }
    })
  }, [history, month, settings])
  const hasTrend = trend.filter((b) => b.any).length > 1

  const spending = s.rows.expense.filter((r) => r.planned || r.actual).sort((a, b) => b.actual - a.actual || b.planned - a.planned)
  const income = s.rows.income.filter((r) => r.planned || r.actual).sort((a, b) => b.actual - a.actual)
  const debts = settings.debts.filter((d) => (s.end.debts[d.name] ?? 0) > 0 || (s.start.debts[d.name] ?? 0) > 0)
  const totalDebt = debts.reduce((a, d) => a + (s.end.debts[d.name] ?? 0), 0)
  const alerts = settings.alerts?.off ? [] : budgetAlerts(s, settings.alerts?.pct ?? 80)

  // Each Summary card by its key, so the user can reorder and hide them.
  const sections: Record<SectionKey, ReactNode> = {
    hero: (
      <>
      <section className="hero">
        <div className="hero-main">
          <div>
            <span className="hero-label">{plannedSpend > 0 ? (left >= 0 ? t('Left to spend') : t('Over budget by')) : t('Cash + bank')}</span>
            <div className="hero-value">{plannedSpend > 0 ? money(Math.abs(left)) : secret(s.liquidityEnd)}</div>
            <span className="hero-sub">
              {plannedSpend > 0 ? t('{spent} spent of {budget} budget', { spent: secret(s.actual.expense), budget: money(plannedSpend) }) : t('Capital {amount}', { amount: secret(s.capital) })}
            </span>
          </div>
          {plannedSpend > 0 && <BudgetRing pct={pctSpent} />}
        </div>
        <div className="stats">
          <Stat label={t('Income')} value={plain(s.actual.income)} color="var(--income)" />
          <Stat label={t('Spent')} value={plain(s.spent)} color="var(--expense)" />
          <Stat
            label={s.saved >= 0 ? t('Saved') : t('Overspent')}
            value={formatPlain(Math.abs(s.saved))}
            tone={s.saved >= 0 ? 'good' : 'bad'}
            sub={s.savingsPct !== null ? t('{pct}% of income', { pct: `${s.savingsPct >= 0 ? '+' : ''}${s.savingsPct.toFixed(0)}` }) : undefined}
          />
        </div>
      </section>
      </>
    ),
    alerts: (
      <>
      {alerts.length > 0 && (
        <section className="card alerts">
          <div className="card-head">
            <h2>{t('Budget alerts')}</h2>
          </div>
          <ul className="plain-list">
            {alerts.map((a) => (
              <li key={a.category ?? '*'}>
                <button className="row-link grow" onClick={() => (a.category ? onOpen({ kind: 'category', value: a.category }) : onPlan())}>
                  <span className="cat-icon">{a.level === 'over' ? '⚠️' : a.category ? categoryIcon(a.category) : '📊'}</span>
                  <span className="grow list-main">
                    <span>{a.category ?? t('Whole budget')}</span>
                    <span className={`small ${a.level === 'over' ? 'status-critical' : 'status-warning'}`}>
                      {a.level === 'over' ? t('Over by {amount}', { amount: money(a.actual - a.planned) }) : t('{pct}% used · {amount} left', { pct: Math.round((a.actual / a.planned) * 100), amount: money(a.planned - a.actual) })}
                    </span>
                  </span>
                  <span className="chevron" aria-hidden>›</span>
                </button>
              </li>
            ))}
          </ul>
        </section>
      )}
      </>
    ),
    bills: (
      <>
      <BillsCard backend={backend} settings={settings} month={month} txns={txns} />
      </>
    ),
    accounts: (
      <>
      <section className="card">
        <div className="card-head">
          <h2>{t('Accounts')}</h2>
          <span className="muted small">{t('Capital {amount}', { amount: secret(s.capital) })}</span>
        </div>
        <ul className="plain-list accounts">
          {nestedAccounts(settings.accounts).map(({ account: a, child, children }) => {
            // A parent shows what the real account holds: its own balance plus its parts'.
            const own = s.end.accounts[a.name] ?? 0
            const end = child ? own : balanceWithParts(settings.accounts, s.end.accounts, a.name)
            const delta = end - (child ? (s.start.accounts[a.name] ?? 0) : balanceWithParts(settings.accounts, s.start.accounts, a.name))
            const interest = a.type === 'investment' ? (end * (a.interestPct ?? 0)) / 100 : 0
            return (
              <li key={a.name} className={child ? 'account-part' : undefined}>
                <button className="row-link grow" onClick={() => onOpen({ kind: 'account', value: a.name })}>
                <EntryIcon brand={nameBrand(a.name)} icon={categoryIcon(a.name)} />
                <span className="grow list-main">
                  <span>{a.name}</span>
                  <span className="muted small">
                    {hidden ? t('Amount hidden') : delta === 0 ? t('No change') : t('{amount} this month', { amount: signedMoney(delta > 0 ? '+' : '−', Math.abs(delta), currency) })}
                    {interest > 0 && !hidden && ' · ' + t('includes ~{amount} interest ({pct}%)', { amount: money(interest), pct: a.interestPct ?? 0 })}
                    {children.length > 0 && !hidden && ' · ' + t('{amount} free', { amount: money(own) })}
                    {child && ' · ' + t('part of {name}', { name: a.parent ?? '' })}
                  </span>
                </span>
                </button>
                <span className="account-end">
                  {/* Investments show their value with the expected interest, as the sheet's capital does. */}
                  <strong>{secret(end + interest)}</strong>
                  {a.type === 'investment' && (
                    <button className="link small" onClick={() => setUpdating(a)}>
                      {t('Update value')}
                    </button>
                  )}
                </span>
              </li>
            )
          })}
        </ul>
        <div className="liquidity">
          <span className="muted small">{t('Cash + bank')}</span>
          <span>
            <span className="muted">{secret(s.liquidityStart)}</span> → <strong>{secret(s.liquidityEnd)}</strong>
          </span>
        </div>
      </section>
      </>
    ),
    goals: (
      <>
      <GoalsCard settings={settings} balances={s.end} hidden={hidden} onEdit={onEditGoals} />
      </>
    ),
    pace: (
      <>
      <section className="card">
        <div className="card-head">
          <h2>{t('Spending this month')}</h2>
          <span className="muted small">{secret(s.spent)}</span>
        </div>
        <Legend
          items={[
            { label: t('Spent so far'), color: 'var(--expense)' },
            ...(plannedSpend > 0 ? [{ label: t('Budget pace'), color: 'var(--pace)', line: true }] : []),
          ]}
        />
        <PaceChart
          points={pace}
          format={money}
          axisFormat={compact}
          dayName={(d) => formatDateWith(new Date(`${month}-${String(d).padStart(2, '0')}T00:00`), { day: 'numeric', month: 'short' })}
        />
      </section>
      </>
    ),
    categories: (
      <>
      <section className="card">
        <div className="card-head">
          <h2>{t('Where your money went')}</h2>
          <span className="muted small">{t('vs budget')}</span>
        </div>
        {spending.length === 0 && !s.debtPayments ? (
          <p className="muted small">{t('No expenses yet. Tap + to add one.')}</p>
        ) : (
          <>
            {spending.map((r) => (
              <CategoryBar key={r.category} row={r} money={money} onOpen={() => onOpen({ kind: 'category', value: r.category })} />
            ))}
            {s.debtPayments > 0 && !settings.categories.expense.includes(settings.debtCategory ?? '') && <CategoryBar row={{ category: t('Debt payments'), planned: 0, actual: s.debtPayments, diff: 0 }} money={money} note={t('Paid back on your debts')} onOpen={() => onOpen({ kind: 'debtPayments' })} />}
          </>
        )}
      </section>
      </>
    ),
    debts: (
      <>
      {debts.length > 0 && (
        <section className="card">
          <div className="card-head">
            <h2>{t('Debts')}</h2>
            <span className="muted small">{t('{amount} owed', { amount: secret(totalDebt) })}</span>
          </div>
          {debts.map((d) => {
            const owed = s.end.debts[d.name] ?? 0
            const paid = txns.filter((t) => t.kind === 'repay' && t.debt === d.name).reduce((a, t) => a + t.amount, 0)
            const scale = Math.max(d.limit, owed, 1)
            return (
              <button className="cat-row row-link" key={d.name} onClick={() => onOpen({ kind: 'debt', value: d.name })}>
                <EntryIcon brand={nameBrand(d.name)} icon={categoryIcon(d.name)} />
                <div className="cat-body">
                  <div className="cat-line">
                    <span>{d.name}</span>
                    <span>
                      <strong>{secret(owed)}</strong>
                      {d.limit > 0 && <span className="muted"> / {money(d.limit)}</span>}
                    </span>
                  </div>
                  <div className="meter">
                    <div className="meter-plan debt-track" style={{ width: `${(d.limit / scale) * 100}%` }} />
                    <div className="meter-fill debt-fill" style={{ width: `${(owed / scale) * 100}%` }} />
                  </div>
                  <span className="small muted">
                    {paid > 0 ? t('Paid {amount} this month', { amount: money(paid) }) : t('No payment this month')}
                    {d.limit > 0 && ' · ' + t('{amount} available', { amount: secret(Math.max(0, d.limit - owed)) })}
                  </span>
                </div>
              </button>
            )
          })}
        </section>
      )}
      </>
    ),
    saved: (
      <>
      {hasTrend && (
        <section className="card">
          <div className="card-head">
            <h2>{t('Saved each month')}</h2>
            <span className="muted small">{t('Tap a month to open it')}</span>
          </div>
          <Legend
            items={[
              { label: t('Saved'), color: 'var(--income)' },
              { label: t('Overspent'), color: 'var(--expense)' },
            ]}
          />
          <SavedChart bars={trend as SavedBar[]} current={month} format={money} axisFormat={compact} onSelect={onSelectMonth} />
        </section>
      )}
      </>
    ),
    trend: (
      <>
      {hasTrend && (
        <section className="card">
          <div className="card-head">
            <h2>{t('Income vs spending')}</h2>
            <span className="muted small">{t('Last {n} months', { n: TREND_MONTHS })}</span>
          </div>
          <Legend
            items={[
              { label: t('Income'), color: 'var(--income)' },
              { label: t('Spent'), color: 'var(--expense)' },
            ]}
          />
          {hidden ? (
            <p className="muted small">{t('Hidden in privacy mode.')}</p>
          ) : (
            <MonthsChart bars={trend as MonthBar[]} current={month} format={money} axisFormat={compact} onSelect={onSelectMonth} />
          )}
        </section>
      )}
      </>
    ),
    income: (
      <>
      {income.length > 0 && (
        <section className="card">
          <div className="card-head">
            <h2>{t('Income')}</h2>
            <span className="muted small">{secret(s.actual.income)}</span>
          </div>
          <ul className="plain-list">
            {income.map((r) => (
              <li key={r.category}>
                <button className="row-link grow" onClick={() => onOpen({ kind: 'category', value: r.category })}>
                  <span className="cat-icon">{categoryIcon(r.category)}</span>
                  <span className="grow">{r.category}</span>
                  <span className="muted small">{r.planned ? t('of {amount}', { amount: money(r.planned) }) : ''}</span>
                  <strong>{secret(r.actual)}</strong>
                </button>
              </li>
            ))}
          </ul>
        </section>
      )}
      </>
    ),
  }
  const layout = summaryLayout(settings)
  const shown = layout.order.filter((k) => !layout.hidden.includes(k))
  const saveLayout = (l: SummaryLayout) => backend.saveSettings({ ...settings, summaryLayout: l }).catch((e: Error) => showAlert(t('Could not save: {error}', { error: e.message })))

  if (editing) return <LayoutEditor layout={layout} onChange={saveLayout} onDone={() => setEditing(false)} />

  return (
    <div className="stack">
      <div className="summary-tools">
        <button className="link small" onClick={() => setEditing(true)}>
          ✎ {t('Edit layout')}
        </button>
      </div>
      {!hasPlan && (
        <button className="card hint" onClick={onPlan}>
          <span className="hint-icon">✎</span>
          <span>
            <strong>{t('Set a budget for this month')}</strong>
            <span className="muted small">{t("Choose how much you plan to spend per category, or copy last month's.")}</span>
          </span>
        </button>
      )}

      {desktop ? (
        <DeskColumns
          keys={shown}
          sections={sections}
          weight={(k) => SECTION_WEIGHT[k] ?? ({ alerts: 1 + alerts.length, accounts: 2 + settings.accounts.length, categories: 2 + spending.length, debts: 1 + debts.length, income: 1 + income.length, bills: 2 + (settings.bills?.length ?? 0), goals: 2 + (settings.goals?.length ?? 0) * 1.5 } as Partial<Record<SectionKey, number>>)[k] ?? 4}
        />
      ) : (
        shown.map((k) => <Fragment key={k}>{sections[k]}</Fragment>)
      )}

      {updating && (
        <BalanceForm
          backend={backend}
          account={updating}
          month={month}
          // A parent is updated to its real total; the difference lands on the parent itself.
          current={parentOf(settings.accounts, updating) ? (s.end.accounts[updating.name] ?? 0) : balanceWithParts(settings.accounts, s.end.accounts, updating.name)}
          settings={settings}
          onClose={() => setUpdating(null)}
        />
      )}
    </div>
  )
})

// Rough card heights, in list rows, for balancing the desktop columns. Cards whose height
// depends on the data are worked out in SummaryView.
const SECTION_WEIGHT: Partial<Record<SectionKey, number>> = { pace: 7, saved: 6, trend: 7 }

/**
 * The desktop Summary: the "Left to spend" card across the top, then the rest of the cards
 * in the user's order, each one going to the shortest column so far.
 */
function DeskColumns({ keys, sections, weight }: { keys: SectionKey[]; sections: Record<SectionKey, ReactNode>; weight: (k: SectionKey) => number }) {
  // Columns follow the space this page actually has, which the Reports panel narrows.
  const [width, setWidth] = useState(0)
  const [box, setBox] = useState<HTMLDivElement | null>(null)
  useEffect(() => {
    if (!box) return
    const ro = new ResizeObserver(([e]) => setWidth(e.contentRect.width))
    ro.observe(box)
    return () => ro.disconnect()
  }, [box])
  const cols = width >= 1150 ? 3 : width >= 640 ? 2 : 1
  const top = keys.filter((k) => k === 'hero')
  const columns: SectionKey[][] = Array.from({ length: cols }, () => [])
  const heights = new Array(cols).fill(0)
  for (const k of keys) {
    if (k === 'hero') continue
    const i = heights.indexOf(Math.min(...heights))
    columns[i].push(k)
    heights[i] += weight(k)
  }
  return (
    <>
      {top.map((k) => (
        <div className="desk-hero" key={k}>
          {sections[k]}
        </div>
      ))}
      <div className="desk-columns" ref={setBox} style={{ gridTemplateColumns: `repeat(${cols}, minmax(0, 1fr))` }}>
        {columns.map((list, i) => (
          <div className="stack" key={i}>
            {list.map((k) => (
              <Fragment key={k}>{sections[k]}</Fragment>
            ))}
          </div>
        ))}
      </div>
    </>
  )
}

function Stat({ label, value, color, tone, sub }: { label: string; value: string; color?: string; tone?: 'good' | 'bad'; sub?: string }) {
  return (
    <div className="stat">
      <span className="stat-label">
        {color && <i className="key-dot" style={{ background: color }} />}
        {label}
      </span>
      <strong className={tone ?? ''}>{value}</strong>
      {sub && <span className="stat-sub">{sub}</span>}
    </div>
  )
}

function CategoryBar({ row, money, note, onOpen }: { row: CategoryRow; money: (n: number) => string; note?: string; onOpen: () => void }) {
  const scale = Math.max(row.planned, row.actual, 1)
  const over = row.planned > 0 && row.actual > row.planned
  return (
    <button className="cat-row row-link" onClick={onOpen} aria-label={t('{name}: see transactions', { name: row.category })}>
      <span className="cat-icon">{categoryIcon(row.category)}</span>
      <div className="cat-body">
        <div className="cat-line">
          <span>{row.category}</span>
          <span>
            <strong>{money(row.actual)}</strong>
            {row.planned > 0 && <span className="muted"> / {money(row.planned)}</span>}
          </span>
        </div>
        <div className="meter" title={t('{amount} of {total}', { amount: money(row.actual), total: money(row.planned) })}>
          {row.planned > 0 && <div className="meter-plan" style={{ width: `${(row.planned / scale) * 100}%` }} />}
          <div className={`meter-fill ${over ? 'over' : ''}`} style={{ width: `${(row.actual / scale) * 100}%` }} />
        </div>
        {note ? (
          <span className="small muted">{note}</span>
        ) : over ? (
          <span className="small status-critical">⚠ {t('Over by {amount}', { amount: money(row.actual - row.planned) })}</span>
        ) : row.planned > 0 ? (
          <span className="small muted">{t('{amount} left', { amount: money(row.planned - row.actual) })}</span>
        ) : (
          <span className="small muted">{t('No budget set')}</span>
        )}
      </div>
      <span className="chevron" aria-hidden>›</span>
    </button>
  )
}

function pacePoints(month: string, txns: Transaction[], plannedSpend: number): PacePoint[] {
  const days = daysInMonth(month)
  const now = currentMonth()
  // Future months have nothing spent yet; the current month stops at today.
  const lastDay = month < now ? days : month > now ? 0 : Number(today().slice(8, 10))
  const byDay = new Array<number>(days + 1).fill(0)
  for (const t of txns) {
    if (!countsAsSpending(t)) continue
    // Entries dated outside the month (e.g. late last month) count on day 1.
    const day = t.date.startsWith(month) ? Number(t.date.slice(8, 10)) : 1
    byDay[day] += t.amount
  }
  let total = 0
  return Array.from({ length: days }, (_, i) => {
    const day = i + 1
    total += byDay[day]
    return { day, spent: day <= lastDay ? total : null, pace: (plannedSpend * day) / days }
  })
}
