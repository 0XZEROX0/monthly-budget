import list from './brands.json'

/**
 * Popular stores, restaurants, installment companies, banks and subscriptions, matched from the
 * words of an entry (its note, or a debt's or bill's name) so the list can show the company's
 * logo instead of the category emoji. The logos live in public/logos/<id>.webp, fetched once by
 * scripts/fetch-logos.py, so they work offline. The watch reads the same brands.json (keep the
 * matching in wear/.../Brands.kt in step with this file).
 */
export interface Brand {
  id: string
  name: string
  domain: string
  /** Words or phrases, any case, matched as whole words after normalize(). */
  match: string[]
  /** Matched exactly as written, for short names that are also common words ("WE"). */
  matchCase?: string[]
  /** Skip the brand when the entry's category contains one of these ("Orange" juice under Food). */
  notIn?: string[]
  appId?: number
}

export const BRANDS = list as Brand[]

/**
 * Lower case, Arabic letter forms folded (أ إ آ → ا, ة → ه, ى → ي, no tashkeel), apostrophes
 * dropped ("McDonald's" → "mcdonalds"), "&" read as "and", everything else that isn't a letter or
 * digit turned into single spaces.
 */
export function normalize(s: string): string {
  return s
    .toLowerCase()
    .replace(/[\u064B-\u0652\u0640]/g, '')
    .replace(/[أإآ]/g, 'ا')
    .replace(/ة/g, 'ه')
    .replace(/ى/g, 'ي')
    .replace(/['’‘`´]/g, '')
    .replace(/&/g, ' and ')
    .replace(/[^\p{L}\p{N}]+/gu, ' ')
    .trim()
}

interface Rule {
  brand: Brand
  /** Normalized phrase, spaces included. */
  phrase: string
  /** The phrase with its spaces removed, to catch "LCWAIKIKI" or "Pull&Bear" written together. */
  joined: string
  notIn: string[]
}

const RULES: Rule[] = BRANDS.flatMap((brand) =>
  brand.match.map((m) => {
    const phrase = normalize(m)
    return { brand, phrase, joined: phrase.replace(/ /g, ''), notIn: (brand.notIn ?? []).map(normalize) }
  }),
).filter((r) => r.phrase)

const CASE_RULES = BRANDS.flatMap((brand) =>
  (brand.matchCase ?? []).map((m) => ({ brand, re: new RegExp(`(?<![\\p{L}\\p{N}])${m.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}(?![\\p{L}\\p{N}])`, 'u') })),
)

const cache = new Map<string, Brand | null>()

/**
 * The brand named in `text`, if any; the longest matching name wins, so "Uber Eats" beats "Uber".
 * `category` keeps fruit out: "Orange" or "Apple" under a food category isn't the company.
 */
export function brandFor(text: string | undefined, category = ''): Brand | undefined {
  if (!text) return undefined
  const key = `${text}\u0000${category}`
  const hit = cache.get(key)
  if (hit !== undefined) return hit ?? undefined
  const words = ` ${normalize(text)} `
  const joined = words.replace(/ /g, '')
  const cat = normalize(category)
  let best: Rule | undefined
  for (const r of RULES) {
    if (best && r.phrase.length <= best.phrase.length) continue
    // Written together, only for names long enough not to turn up inside other words.
    const found = words.includes(` ${r.phrase} `) || (r.joined.length >= 6 && r.phrase.includes(' ') && joined.includes(r.joined))
    if (found && !(cat && r.notIn.some((n) => cat.includes(n)))) best = r
  }
  const brand = best?.brand ?? CASE_RULES.find((r) => r.re.test(text))?.brand
  if (cache.size > 2000) cache.clear()
  cache.set(key, brand ?? null)
  return brand
}

/** Path of a brand's logo, relative like the rest of the app's files. */
export const logoUrl = (b: Brand) => `logos/${b.id}.webp`
