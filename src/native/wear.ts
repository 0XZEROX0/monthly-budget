import { Capacitor, registerPlugin } from '@capacitor/core'
import type { User } from 'firebase/auth'

/** The native side is android/app/src/main/java/com/monthlybudget/app/WearPlugin.java. */
interface WearPlugin {
  /** Without refreshToken it unlinks the watch. */
  share(opts: { refreshToken?: string; uid?: string; apiKey?: string; projectId?: string; hidden?: boolean }): Promise<void>
  /** Tells the watch the budget changed, so it fetches just the changes. */
  ping(): Promise<void>
  /** Bank SMS waiting to be added, as a JSON array of WatchSms. */
  shareSms(opts: { items: string; seen: number }): Promise<void>
  /** SMS ids skipped on the watch. */
  smsSkipped(): Promise<{ ids: string[] }>
}

/** A bank SMS for the watch, filled in like the add form would be (wear/.../Sms.kt reads it). */
export interface WatchSms {
  smsId: string
  title: string
  sub: string
  body: string
  kind: string
  amount: number
  account: string
  debt: string
  category: string
  description: string
  date: string
  /** The fee the SMS states, else 0. */
  fee: number
  transfer: boolean
  /** An InstaPay (instant) transfer. */
  instant: boolean
  wallet: string
}

const Wear = registerPlugin<WearPlugin>('Wear')

let state: { user: User | null; hidden: boolean } = { user: null, hidden: false }

/**
 * Keeps the Galaxy Watch app signed in to the same account and following privacy mode.
 * The watch gets the Firebase refresh token over the Wear OS Data Layer, which only
 * delivers to the watch app with this package and signing key.
 */
export function shareWithWatch(change: Partial<typeof state>) {
  state = { ...state, ...change }
  if (!Capacitor.isNativePlatform()) return
  const { user, hidden } = state
  Wear.share(
    user
      ? {
          refreshToken: user.refreshToken,
          uid: user.uid,
          apiKey: import.meta.env.VITE_FIREBASE_API_KEY,
          projectId: import.meta.env.VITE_FIREBASE_PROJECT_ID,
          hidden,
        }
      : {},
  ).catch(() => {})
}

let pingTimer: ReturnType<typeof setTimeout> | undefined

/**
 * After an edit on the phone, nudges the watch to sync now instead of waiting for its hourly
 * check. Several edits in a row send one nudge.
 *
 * Pass the write's promise: the nudge then goes once Firestore has the change. Sent any
 * earlier, the watch can ask for changes before the write lands (common right after the app
 * opens from a bank SMS notification, while Firestore is still connecting) and then not look
 * again for an hour.
 */
export function notifyWatch(after?: Promise<unknown>) {
  if (!Capacitor.isNativePlatform()) return
  const nudge = () => {
    clearTimeout(pingTimer)
    pingTimer = setTimeout(() => Wear.ping().catch(() => {}), 1_000)
  }
  if (after) void after.then(nudge, nudge)
  else nudge()
}

let lastSms = ''

/**
 * Sends the bank SMS waiting to be added to the watch, so they can be added or skipped there.
 * `seen` is the newest inbox message id this list took into account; the phone passes newer
 * messages to the watch as they arrive (WearSms.java), and the watch reads those itself.
 */
export function shareSmsWithWatch(items: WatchSms[], seen: number) {
  if (!Capacitor.isNativePlatform()) return
  const json = JSON.stringify(items)
  if (json + seen === lastSms) return
  lastSms = json + seen
  Wear.shareSms({ items: json, seen }).catch(() => {})
}

/** SMS ids skipped on the watch, to skip on the phone too. */
export async function smsSkippedOnWatch(): Promise<string[]> {
  if (!Capacitor.isNativePlatform()) return []
  try {
    return (await Wear.smsSkipped()).ids
  } catch {
    return []
  }
}
