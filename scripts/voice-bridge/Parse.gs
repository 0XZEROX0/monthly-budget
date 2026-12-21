// Understands a spoken budget entry such as "expense 50 food", "spent 120 on lunch from cash"
// or "income 5000 salary into bank", using the categories and accounts in the app's settings.
// Pure functions only (no Apps Script services), so tests/voice-bridge.test.ts can run them.

/** Words that mark a task as money spent. */
var VB_EXPENSE_WORDS = ['expenses', 'expense', 'spent', 'spend', 'paid', 'bought', 'مصروف', 'مصاريف', 'صرفت', 'دفعت', 'اشتريت']
/** Words that mark a task as money received. */
var VB_INCOME_WORDS = ['income', 'received', 'earned', 'got paid', 'دخل', 'قبضت', 'استلمت']
/** Income categories that say it's income on their own, when no expense word is there. */
var VB_INCOME_HINTS = /\b(salary|bonus|wage)\b|مرتب|راتب/
var VB_CURRENCY = /(^|[^\p{L}])(egp|l\.e\.?|le|pounds?|guineas?|جنيه(ات)?|جنيها|ج\.م)(?=$|[^\p{L}])|[£$]/gu
var VB_FILLER = ['add', 'an', 'a', 'the', 'my', 'of', 'in', 'on', 'for', 'from', 'to', 'into', 'with', 'by', 'at', 'as', 'and', 'please', 'budget', 'category', 'account', 'في', 'من', 'على', 'ل', 'الى', 'إلى']

// Same table as src/data/icons.ts (keep in step): lets "groceries" find Food and "uber" Transportation.
var VB_ICONS = [
  [/^cash$/i, '💵'], [/^bank$/i, '🏦'], [/thndr|thunder|stock|invest/i, '📈'], [/loan to|lend/i, '🤝'],
  [/debt|loan|credit|tru|valu/i, '💳'], [/coffee|caf[eé]/i, '☕'], [/fee/i, '🧾'], [/instal/i, '📆'],
  [/^car$/i, '🚙'], [/food|grocer|restaurant|eat/i, '🛒'], [/gift/i, '🎁'], [/health|medical|doctor|pharma/i, '💊'],
  [/home|rent|house|mortgage/i, '🏠'], [/transport|car|fuel|gas|taxi|uber/i, '🚗'], [/personal|clothes|shopping/i, '🛍️'],
  [/pet/i, '🐾'], [/utilit|electric|water|internet|phone|bill/i, '💡'], [/travel|holiday|vacation|flight/i, '✈️'],
  [/debt|loan|credit/i, '💳'], [/saving/i, '🏦'], [/pay|salary|wage/i, '💼'], [/bonus/i, '🎉'],
  [/interest|invest|dividend/i, '📈'], [/educat|school|course/i, '📚'], [/entertain|fun|movie|game/i, '🎬'],
  [/kid|child|baby/i, '🧸'], [/charity|donat/i, '🤝'], [/sub(scription)?s?\b|stream/i, '📺'], [/other|misc/i, '📦'],
  [/قهوة|كافيه/, '☕'], [/اكل|أكل|طعام|مطعم/, '🛒'], [/مواصلات|مترو|توكتوك|تاكسي|اوبر/, '🚗'],
  [/عربية|عربيه|بنزين|سيارة/, '🚙'], [/صحة|علاج/, '💊'], [/شخصي/, '🛍️'], [/سلفة|سلف/, '🤝'], [/أخرى|اخرى/, '📦'],
  [/قسط|اقساط|أقساط/, '📆'], [/مرتب|راتب/, '💼'], [/هدوم|ملابس/, '🛍️'], [/جمعية|جمعيه/, '🤝'],
  [/عيدية|هدية|هدايا/, '🎁'], [/عمولة|رسوم/, '🧾'], [/كورس|دراسة|مدرسة|تعليم/, '📚'],
  [/فاتورة|فواتير|مرافق|كهرباء|مياه/, '💡'], [/ماما|بابا|اهل|أهل|بيت/, '🏠'], [/دكتور|دوا|صيدلية/, '💊'], [/مصاريف/, '💸'],
]

function vbIcon(name, custom) {
  if (custom && custom[name]) return custom[name]
  for (var i = 0; i < VB_ICONS.length; i++) if (VB_ICONS[i][0].test(name)) return VB_ICONS[i][1]
  return ''
}

function vbEscape(s) {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

/** Whole word or phrase, also in Arabic (where \b doesn't work). */
function vbHas(text, word) {
  return new RegExp('(^|[^\\p{L}\\p{N}])' + vbEscape(word.toLowerCase()) + '(?=$|[^\\p{L}\\p{N}])', 'u').test(text)
}

function vbRemove(text, word) {
  return text.replace(new RegExp('(^|[^\\p{L}\\p{N}])' + vbEscape(word.toLowerCase()) + '(?=$|[^\\p{L}\\p{N}])', 'gu'), '$1 ')
}

/** Arabic and Persian digits to 0-9, lower case, tidy spaces. */
function vbNormalize(text) {
  return String(text || '')
    .replace(/[٠-٩]/g, function (d) { return String(d.charCodeAt(0) - 0x660) })
    .replace(/[۰-۹]/g, function (d) { return String(d.charCodeAt(0) - 0x6f0) })
    .replace(/٫/g, '.')
    .replace(/٬/g, ',')
    .toLowerCase()
    .replace(/\s+/g, ' ')
    .trim()
}

/**
 * Whether a task is meant for the budget: anything with a number in a list named Budget,
 * or, in any other list, a number plus a word like "expense", "spent" or "income".
 */
function vbIsBudgetTask(title, listTitle) {
  var text = vbNormalize(title)
  if (!/\d/.test(text)) return false
  if (/budget|ميزاني|مصاريف|مصروف/i.test(String(listTitle || ''))) return true
  return VB_EXPENSE_WORDS.concat(VB_INCOME_WORDS).some(function (w) { return vbHas(text, w) })
}

/**
 * The category named in the text: its full name first, then one of its words, then a word
 * that gets the same icon. Same order as the watch's old voice parser.
 */
function vbCategory(text, categories, icons) {
  var full = categories.filter(function (c) { return vbHas(text, c) })
  if (full.length) return full.sort(function (a, b) { return b.length - a.length })[0]
  var words = text.match(/[\p{L}]{3,}/gu) || []
  for (var i = 0; i < categories.length; i++) {
    var parts = categories[i].toLowerCase().match(/[\p{L}]{3,}/gu) || []
    var hit = parts.some(function (p) {
      return words.some(function (w) { return w.indexOf(p.slice(0, 4)) === 0 || (w.length >= 4 && p.indexOf(w.slice(0, 4)) === 0) })
    })
    if (hit) return categories[i]
  }
  for (var j = 0; j < words.length; j++) {
    var icon = vbIcon(words[j], null)
    if (!icon) continue
    for (var k = 0; k < categories.length; k++) if (vbIcon(categories[k], icons) === icon) return categories[k]
  }
  return null
}

/**
 * settings: the app's settings/main ({categories: {expense, income}, accounts: [{name, type}], icons}).
 * defaultAccount: used when no account is named (optional).
 * Returns {kind, amount, category, account, description} or {error}.
 */
function vbParse(title, settings, defaultAccount) {
  var text = vbNormalize(title)
  var cats = (settings && settings.categories) || {}
  var expenseCats = cats.expense || []
  var incomeCats = cats.income || []
  var accounts = ((settings && settings.accounts) || []).map(function (a) { return a.name })
  var icons = (settings && settings.icons) || {}

  var m = text.replace(VB_CURRENCY, '$1 ').match(/(\d[\d,]*(?:\.\d+)?)(?:\s*(k|thousand|الف|ألف)(?![\p{L}]))?/u)
  if (!m) return { error: 'no amount' }
  var amount = Number(m[1].replace(/,/g, ''))
  if (m[2]) amount *= 1000
  if (!(amount > 0)) return { error: 'no amount' }

  var saidExpense = VB_EXPENSE_WORDS.some(function (w) { return vbHas(text, w) })
  var saidIncome = VB_INCOME_WORDS.some(function (w) { return vbHas(text, w) })
  var incomeMatch = vbCategory(text, incomeCats, icons)
  var kind = 'expense'
  if (saidIncome && !saidExpense) kind = 'income'
  else if (!saidExpense && !saidIncome && (VB_INCOME_HINTS.test(text) || (incomeMatch && !vbCategory(text, expenseCats, icons)))) kind = 'income'
  var list = kind === 'income' ? incomeCats : expenseCats
  var category = vbCategory(text, list, icons)
  if (!category) {
    category = list.filter(function (c) { return /^(other|misc)|أخرى|اخرى/i.test(c) })[0] || list[0] || ''
  }

  var named = accounts.filter(function (a) { return vbHas(text, a) }).sort(function (a, b) { return b.length - a.length })[0]
  var cashAccount = ((settings && settings.accounts) || []).filter(function (a) { return a.type === 'cash' })[0]
  var account = named || (defaultAccount && accounts.indexOf(defaultAccount) >= 0 ? defaultAccount : null) ||
    (cashAccount && cashAccount.name) || accounts[0] || ''

  // What's left once the amount, the money words and the names are taken out, e.g. "lunch with Sara".
  var rest = ' ' + text.replace(VB_CURRENCY, '$1 ').replace(m[0], ' ') + ' '
  VB_EXPENSE_WORDS.concat(VB_INCOME_WORDS).forEach(function (w) { rest = vbRemove(rest, w) })
  if (named) rest = vbRemove(rest, named)
  if (vbHas(text, category)) rest = vbRemove(rest, category)
  var words = rest.replace(/[.,!?؟،:;]+/g, ' ').split(' ').filter(Boolean)
  while (words.length && VB_FILLER.indexOf(words[0]) >= 0) words.shift()
  while (words.length && VB_FILLER.indexOf(words[words.length - 1]) >= 0) words.pop()
  var description = words.join(' ')
  if (description) description = description.charAt(0).toUpperCase() + description.slice(1)

  return { kind: kind, amount: amount, category: category, account: account, description: description }
}

if (typeof module !== 'undefined') module.exports = { vbParse: vbParse, vbIsBudgetTask: vbIsBudgetTask }
