import { existsSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { BRANDS, brandFor, normalize } from '../src/data/brands'

const id = (text: string, category?: string) => brandFor(text, category)?.id

describe('store logos', () => {
  it('finds the company in a note, in any case or spelling', () => {
    expect(id('LC Waikiki jeans')).toBe('lcwaikiki')
    expect(id('LCWAIKIKI CITY STARS')).toBe('lcwaikiki')
    expect(id('defacto')).toBe('defacto')
    expect(id('De Facto shirt')).toBe('defacto')
    expect(id('ZARA')).toBe('zara')
    expect(id("McDonald's")).toBe('mcdonalds')
    expect(id('Pull&Bear')).toBe('pullbear')
    expect(id('H&M')).toBe('hm')
    expect(id('Vodafone bill')).toBe('vodafone')
    expect(id('Netflix')).toBe('netflix')
    expect(id('CARREFOUR MAADI')).toBe('carrefour')
  })

  it('knows the installment companies and debt names', () => {
    expect(id('Debt TRU')).toBe('tru')
    expect(id('Debt Valu')).toBe('valu')
    expect(id('True Value')).toBe('tru')
    expect(id('Halan')).toBe('halan')
    expect(id('Highland installment')).toBe('halan')
  })

  it('reads Arabic names', () => {
    expect(id('فودافون كاش')).toBe('vodafone')
    expect(id('كارفور')).toBe('carrefour')
    expect(id('طلبات')).toBe('talabat')
    expect(id('فاليو')).toBe('valu')
  })

  it('prefers the longer name and skips look-alikes', () => {
    expect(id('Uber Eats dinner')).toBe('ubereats')
    expect(id('Uber to work')).toBe('uber')
    expect(id('Orange juice', 'Food')).toBeUndefined()
    expect(id('Orange recharge', 'Bills')).toBe('orange')
    expect(id('we had lunch')).toBeUndefined()
    expect(id('WE internet')).toBe('we')
    expect(id('WE')).toBe('we')
    expect(id('Metro ticket')).toBeUndefined()
    expect(id('Groceries')).toBeUndefined()
    expect(id('contact lenses')).toBeUndefined()
  })

  it('has a logo file for every brand and unique ids', () => {
    const ids = BRANDS.map((b) => b.id)
    expect(new Set(ids).size).toBe(ids.length)
    for (const b of BRANDS) expect(existsSync(`public/logos/${b.id}.webp`), b.id).toBe(true)
  })

  it('normalizes Arabic letter forms', () => {
    expect(normalize('أحمد إسلام آمنة')).toBe('احمد اسلام امنه')
  })
})
