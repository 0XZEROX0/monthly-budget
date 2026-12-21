import type { Theme } from './theme'
export type Kind = 'expense' | 'income'

/**
 * expense: paid from `account` in `category`.  income: received into `account`.
 * transfer: `account` -> `toAccount` (e.g. Bank -> Cash, Bank -> Thndr); not spending.
 * repay: `account` pays down `debt`.  borrow: `debt` grows, optionally into `account`.
 * adjust: sets a balance straight (investment value change, or a correction) on
 * `account` or `debt`; `amount` is signed.
 */
export type TxnKind = 'expense' | 'income' | 'transfer' | 'repay' | 'borrow' | 'adjust'

export interface Transaction {
  id: string
  kind: TxnKind
  /** ISO date, YYYY-MM-DD */
  date: string
  /** YYYY-MM the entry counts toward; normally the date's month */
  month: string
  amount: number
  description: string
  category: string
  account?: string
  toAccount?: string
  debt?: string
  /** HH:MM it happened or was added, to order entries within a day. */
  time?: string
  /** Leaves an expense out of spending, or an income out of income, in totals, budgets and charts; the account still changes. */
  notSpending?: boolean
}

export type NewTransaction = Omit<Transaction, 'id' | 'month'> & { month?: string }

/** Cash, bank and e-wallets count as money you can spend; investments as capital. Types the user adds count like a bank. */
export type AccountType = 'cash' | 'bank' | 'wallet' | 'investment' | (string & {})

export interface Account {
  name: string
  type: AccountType
  /** Expected yearly return for investments, in percent; shown as estimated interest. */
  interestPct?: number
  /**
   * The account this one is part of in real life, e.g. "Bank Car" set aside inside "Bank".
   * It keeps its own balance and entries; the parent shows the two added together.
   * One level only: a parent has no parent of its own.
   */
  parent?: string
}

export interface Debt {
  name: string
  limit: number
}

/** Balances at the start of `month`; later months are computed from transactions. */
export interface Opening {
  month: string
  accounts: Record<string, number>
  debts: Record<string, number>
}

/** The plan for one month: planned amount per category. */
export interface MonthPlan {
  /** Unused since balances are computed; kept so older saved plans still load. */
  startingBalance?: number
  planned: Record<Kind, Record<string, number>>
}

export interface Settings {
  currency: string
  categories: Record<Kind, string[]>
  accounts: Account[]
  debts: Debt[]
  /** Show times as 8:30 PM instead of 20:30. */
  clock12?: boolean
  /** App language: English (the default) or Arabic, shown right to left. */
  lang?: 'en' | 'ar'
  /** Show amounts with two decimals; whole numbers otherwise. */
  decimals?: boolean
  /** Icons the user picked, by category or account name. */
  icons?: Record<string, string>
  /** Order of the Summary page's cards, and the ones hidden. */
  summaryLayout?: { order: string[]; hidden: string[] }
  /** Account types the user added, besides Cash, Bank, E-wallet and Investment. */
  accountTypes?: string[]
  opening: Opening
  /** Expense category that debt repayments count toward (e.g. Instalment); none keeps them separate. */
  debtCategory?: string
  /** Bank SMS import in the Android app. */
  sms?: SmsSettings
  /** Accent colour and light/dark choice. */
  theme?: Theme
  /** Monthly bills and instalments to be reminded about. */
  bills?: Bill[]
  /** Savings targets for bank and investment accounts. */
  goals?: Goal[]
  /** Fee templates the user made, shown next to InstaPay and E-wallet. */
  feeTemplates?: FeeTemplate[]
  /** Budget alerts; on at 80% unless turned off. */
  alerts?: { off?: boolean; pct?: number }
  /**
   * First-start setup: 'accounts' while adding accounts and balances, 'guide' while the
   * tour is still to be seen, 'done' after. Missing for people who started before it existed.
   */
  onboarding?: 'accounts' | 'guide' | 'done'
}

/**
 * instalment: a pay-later company (TRU, Valu) due on `day`, reminded for `windowDays` days.
 * card: a bank or credit card paid on one chosen day.
 */
export type BillType = 'instalment' | 'card'

/**
 * A bill counts as paid for a month when the transaction `bill-{id}-{YYYY-MM}` exists, or
 * when it has a `debt` and any repayment to that debt was made that month (src/data/bills.ts).
 * The Galaxy Watch app reads these from settings/main too.
 */
export interface Bill {
  id: string
  name: string
  type: BillType
  /** 0 when it changes month to month; asked for when marking it paid. */
  amount: number
  /** Day of the month it's due, 1-31; past the month's end means its last day. */
  day: number
  /** Reminders on `day` and the days after it, this many in all. */
  windowDays: number
  /** The debt it pays down, e.g. Debt TRU; paying then records a repayment. */
  debt?: string
  /** Account it's paid from. */
  account?: string
  /** Expense category when there's no debt. */
  category?: string
}

export interface Goal {
  id: string
  name: string
  /** Bank and investment accounts whose balances count toward it (unused when `total` is set). */
  accounts: string[]
  /**
   * Count everything instead of chosen accounts: 'capital' adds up every account,
   * 'net' takes what you still owe on debts off that (what you're worth).
   */
  total?: 'capital' | 'net'
  target: number
  /** YYYY-MM-DD, optional. */
  deadline?: string
}

/** Where a card's spending goes: an account (`account:Bank`) or a debt (`debt:Debt TRU`). */
export type SmsTarget = `account:${string}` | `debt:${string}`

export interface SmsSettings {
  /** Senders turned on by hand: banks the app doesn't know, e.g. a new bank's sender name. */
  senders: string[]
  /** Senders turned off, including known banks. */
  excluded?: string[]
  /** Last four card digits -> where that card's payments go. */
  cards: Record<string, SmsTarget>
  /** For messages without a known card. */
  defaultTarget?: SmsTarget
  /** Merchant (lowercased) -> category last picked for it. */
  merchants: Record<string, string>
  /** YYYY-MM-DD; messages from before this day are not offered. */
  since: string
}

export type Unsubscribe = () => void

export interface ImportData {
  settings: Settings
  plans: Record<string, MonthPlan>
  transactions: Transaction[]
}

export interface Backend {
  /** 'local' keeps data in this browser only; 'cloud' syncs through Firestore. */
  mode: 'local' | 'cloud'
  /** `fresh`: nothing has ever been saved for this user (the server confirmed it), so it's a first start. */
  watchSettings(cb: (s: Settings, fresh: boolean) => void): Unsubscribe
  saveSettings(s: Settings): Promise<void>
  watchPlan(month: string, cb: (p: MonthPlan | null) => void): Unsubscribe
  savePlan(month: string, p: MonthPlan): Promise<void>
  watchTransactions(month: string, cb: (t: Transaction[]) => void): Unsubscribe
  /** Transactions for an inclusive range of months, e.g. for balances and trends. */
  watchRange(from: string, to: string, cb: (t: Transaction[]) => void): Unsubscribe
  addTransaction(t: NewTransaction): Promise<void>
  /** Creates or replaces the transaction with this id. */
  updateTransaction(id: string, t: NewTransaction): Promise<void>
  deleteTransaction(id: string): Promise<void>
  /** Writes imported data; transactions keep their ids so a re-import replaces them. */
  importAll(data: ImportData): Promise<void>
  /** Everything, for a backup file. */
  exportAll(): Promise<ImportData>
  /** Deletes every transaction and plan, and resets settings. */
  clearAll(): Promise<void>
}

/** A fee worked out as a percentage of the amount, kept between an optional minimum and maximum. */
export interface FeeTemplate {
  id: string
  name: string
  pct: number
  min?: number
  max?: number
}
