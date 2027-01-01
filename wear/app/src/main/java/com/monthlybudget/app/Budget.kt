package com.monthlybudget.app

import android.content.ComponentName
import android.content.Context
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

fun currentMonth(): String = LocalDate.now().toString().substring(0, 7)

/** Reads the month and adds entries, straight to Firestore, keeping unsent entries on the watch. */
object Budget {
    private val sending = Mutex()

    /** The saved link, or the one the phone has put on the Data Layer. */
    suspend fun link(context: Context): Link? =
        Store.link(context) ?: runCatching { pullLink(context) }.getOrNull()?.also { Store.saveLink(context, it) }

    /** Sends waiting entries, then reads the settings, this month's plan and changed entries. Throws when offline. */
    suspend fun refresh(context: Context): Glance? = refreshing.withLock { refreshNow(context) }

    // One at a time, so the app, tile and a sync worker starting together read once.
    private val refreshing = Mutex()

    private suspend fun refreshNow(context: Context): Glance? {
        val link = link(context) ?: return null
        flush(context)
        val db = Firestore(link)
        val settingsDoc = db.get("settings/main")
        val settings = parseSettings(settingsDoc)
        Store.saveSettings(context, settings)
        Sms.saveRules(context, settingsDoc)
        val month = currentMonth()
        val plan = db.get("plans/$month")
        // Balances need every entry since the opening balances, and Reports the last twelve
        // months; this month's entries are among them.
        val openingMonth = ((settingsDoc?.get("opening") as? Map<*, *>)?.get("month") as? String)?.takeIf { it <= month }
        val reportFrom = shiftMonth(month, -(2 * Report.PERIOD - 1))
        val since = if (openingMonth != null && openingMonth < reportFrom) openingMonth else reportFrom
        // Only entries changed since the last sync are read; the rest are kept on the watch.
        val history = Ledger.sync(context, db, since, month)
        val txns = history.filter { it["month"] == month }
        val glance = summarize(month, settings, plan, txns) + Store.queue(context)
        Store.saveGlance(context, glance)
        val sinceOpening = if (openingMonth != null) history.filter { (it["month"] as? String ?: "") in openingMonth..month } else txns
        val balances = balances(settingsDoc, sinceOpening)
        val owed = debtsOwed(settingsDoc, sinceOpening)
        Store.saveReport(context, buildReport(month, accountTypes(settingsDoc), settings.debtCategory, history))
        Store.saveDetail(
            context,
            detail(settings, plan, txns).copy(
                balances = balances,
                suggested = suggested(txns),
                due = dueBills(settingsDoc, txns, month),
                goals = goals(settingsDoc, balances, owed),
            ),
        )
        // An open app redraws with the new figures (a sync from the phone's nudge runs in the background).
        Store.notifyChanged()
        return glance
    }

    /**
     * For the tile and complication: the saved figures. The phone's nudge and the hourly sync
     * keep them fresh, so these only read Firestore when that hasn't happened for two hours.
     */
    suspend fun glanceForSurface(context: Context): Glance? {
        val cached = Store.glance(context)
        if (cached != null && cached.month == currentMonth() && System.currentTimeMillis() - cached.updatedAt < 2 * 60 * 60_000) return cached
        return withTimeoutOrNull(10_000) { runCatching { refresh(context) }.getOrNull() } ?: cached
    }

    /** Saves the entry (and its fee, if any) on the watch and sends it. Returns false when it's waiting for a connection. */
    suspend fun add(context: Context, entry: Entry, fee: Entry? = null): Boolean {
        val entries = listOfNotNull(entry, fee)
        sending.withLock { Store.saveQueue(context, Store.queue(context) + entries) }
        // Show it in the figures straight away.
        Store.glance(context)?.let {
            if (it.month != entry.date.substring(0, 7)) return@let
            Store.saveGlance(context, it + entries)
            Store.detail(context)?.let { d -> Store.saveDetail(context, entries.fold(d) { acc, e -> acc + e }) }
        }
        val sent = runCatching { flush(context) }.getOrDefault(false)
        if (!sent) SyncWorker.schedule(context)
        Surfaces.update(context)
        return sent
    }

    /** Sends waiting entries in order. True when none are left. */
    suspend fun flush(context: Context): Boolean = sending.withLock {
        val link = link(context) ?: return@withLock false
        val db = Firestore(link)
        var left = Store.queue(context)
        while (left.isNotEmpty()) {
            val e = left.first()
            db.put(
                "transactions",
                e.id,
                if (e.deleted) mapOf("deleted" to true) else buildMap {
                    put("kind", e.kind)
                    put("date", e.date)
                    if (e.time.isNotEmpty()) put("time", e.time)
                    // An edited entry keeps the month it counted in (an imported one can differ from its date's).
                    put("month", e.month.ifEmpty { e.date.substring(0, 7) })
                    put("amount", e.amount)
                    put("description", e.description)
                    if (e.notSpending) put("notSpending", true)
                    put("category", e.category)
                    // Borrowing can come in without going into an account.
                    if (e.account.isNotEmpty()) put("account", e.account)
                    if (e.toAccount.isNotEmpty()) put("toAccount", e.toAccount)
                    if (e.debt.isNotEmpty()) put("debt", e.debt)
                },
            )
            left = left.drop(1)
            Store.saveQueue(context, left)
        }
        true
    }

    // effects() and balancesBefore() in src/data/summary.ts, up to the end of this month.
    /** Every account as name to type (cash, bank or investment). */
    private fun accountTypes(doc: Map<String, Any?>?): List<Pair<String, String>> =
        (doc?.get("accounts") as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
            .mapNotNull { a -> (a["name"] as? String)?.let { it to (a["type"] as? String ?: "cash") } }
            .ifEmpty { listOf("Cash" to "cash", "Bank" to "bank", "Thndr" to "investment") }

    private fun balances(doc: Map<String, Any?>?, history: List<Map<String, Any?>>): List<Balance> {
        val accountMaps = (doc?.get("accounts") as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
        val saved = accountTypes(doc)
        // Listed with parts under their parent; entries without an account still go to the first saved one.
        val accounts = saved.let { all ->
            val order = nested(accountMaps).mapNotNull { it["name"] as? String }
            if (order.size == all.size) order.mapNotNull { n -> all.firstOrNull { it.first == n } } else all
        }
        val interestPct = accountMaps.associate { (it["name"] as? String) to ((it["interestPct"] as? Double) ?: 0.0) }
        val parents = parents(accountMaps)
        val opening = ((doc?.get("opening") as? Map<*, *>)?.get("accounts") as? Map<*, *>) ?: emptyMap<String, Any?>()
        val total = mutableMapOf<String, Double>()
        for ((k, v) in opening) if (k is String && v is Double) total[k] = v
        for (t in history) for ((k, v) in accountEffects(t, saved.first().first)) total[k] = (total[k] ?: 0.0) + v
        // Investments show their value with the expected interest, as the phone's Summary does.
        return accounts.map { (name, type) ->
            val end = total[name] ?: 0.0
            val pct = if (type == "investment") interestPct[name] ?: 0.0 else 0.0
            val interest = end * pct / 100
            Balance(name, type, end + interest, interest, pct, parents[name] ?: "")
        }
    }

    /**
     * Account name to the account it's part of (parentOf in src/data/accounts.ts): the parent
     * has to exist and be top level itself, so there's only ever one level.
     */
    private fun parents(accounts: List<Map<*, *>>): Map<String, String> {
        val named = accounts.mapNotNull { a -> (a["name"] as? String)?.let { it to (a["parent"] as? String) } }.toMap()
        fun topLevel(name: String) = named[name].let { p -> p.isNullOrEmpty() || p == name || p !in named }
        return named.mapNotNull { (name, parent) ->
            if (parent.isNullOrEmpty() || parent == name || parent !in named || !topLevel(parent)) null else name to parent
        }.toMap()
    }

    /** Accounts in their saved order with each one's parts right after it (nestedAccounts in accounts.ts). */
    private fun nested(accounts: List<Map<*, *>>): List<Map<*, *>> {
        val parents = parents(accounts)
        return accounts.filter { (it["name"] as? String) !in parents }.flatMap { top ->
            listOf(top) + accounts.filter { parents[it["name"] as? String] == top["name"] }
        }
    }

    /** What's still owed on each debt: opening debts plus borrowing, minus repayments (effects() in summary.ts). */
    private fun debtsOwed(doc: Map<String, Any?>?, history: List<Map<String, Any?>>): Double {
        val opening = ((doc?.get("opening") as? Map<*, *>)?.get("debts") as? Map<*, *>) ?: emptyMap<String, Any?>()
        val total = mutableMapOf<String, Double>()
        for ((k, v) in opening) if (k is String && v is Double) total[k] = v
        for (t in history) {
            val debt = t["debt"] as? String
            if (debt.isNullOrEmpty()) continue
            val amount = (t["amount"] as? Double) ?: 0.0
            when (t["kind"]) {
                "repay" -> total[debt] = (total[debt] ?: 0.0) - amount
                "borrow", "adjust" -> total[debt] = (total[debt] ?: 0.0) + amount
            }
        }
        return total.values.sumOf { maxOf(0.0, it) }
    }

    private fun parseSettings(doc: Map<String, Any?>?): WatchSettings {
        val d = WatchSettings.DEFAULT
        if (doc == null) return d
        val cats = doc["categories"] as? Map<*, *>
        fun strings(v: Any?) = (v as? List<*>)?.filterIsInstance<String>()
        // Parts come right after the account they belong to, as in the phone's add form.
        val accountMaps = nested((doc["accounts"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty())
        val accounts = accountMaps.filter { it["type"] != "investment" }.mapNotNull { it["name"] as? String }.takeIf { doc["accounts"] is List<*> }
        return WatchSettings(
            currency = doc["currency"] as? String ?: d.currency,
            expense = strings(cats?.get("expense")) ?: d.expense,
            income = strings(cats?.get("income")) ?: d.income,
            accounts = accounts?.takeIf { it.isNotEmpty() } ?: d.accounts,
            // Like withDefaults in the web app: missing means the default.
            debtCategory = if (doc.containsKey("debtCategory")) doc["debtCategory"] as? String else d.debtCategory,
            clock12 = doc["clock12"] == true,
            allAccounts = accountMaps.mapNotNull { it["name"] as? String }.takeIf { it.isNotEmpty() } ?: d.allAccounts,
            debts = (doc["debts"] as? List<*>)?.mapNotNull { (it as? Map<*, *>)?.get("name") as? String }.orEmpty(),
            decimals = doc["decimals"] == true,
            arabic = doc["lang"] == "ar",
            fees = (doc["feeTemplates"] as? List<*>)?.mapNotNull { it as? Map<*, *> }?.mapNotNull { f ->
                val id = f["id"] as? String ?: return@mapNotNull null
                FeeTemplate(id, f["name"] as? String ?: id, (f["pct"] as? Double) ?: 0.0, f["min"] as? Double, f["max"] as? Double)
            }.orEmpty(),
        )
    }

    // The same sums as summarize() in src/data/summary.ts: planned is every expense row's
    // plan, spent is expenses plus repayments when they count toward the debt category.
    private fun summarize(month: String, s: WatchSettings, plan: Map<String, Any?>?, txns: List<Map<String, Any?>>): Glance {
        val debtRow = s.debtCategory?.takeIf { it in s.expense }
        val actualBy = mutableMapOf<String, Double>()
        for (t in txns) {
            val cat = when (t["kind"]) {
                // "Don't count as an expense" entries leave the account but not the budget.
                "expense" -> if (t["notSpending"] == true) null else t["category"] as? String
                "repay" -> if (t["notSpending"] == true) null else debtRow
                else -> null
            } ?: continue
            actualBy[cat] = (actualBy[cat] ?: 0.0) + ((t["amount"] as? Double) ?: 0.0)
        }
        val plannedBy = ((plan?.get("planned") as? Map<*, *>)?.get("expense") as? Map<*, *>) ?: emptyMap<String, Any?>()
        val rows = s.expense + actualBy.keys.filter { it !in s.expense }
        val planned = rows.sumOf { (plannedBy[it] as? Double) ?: 0.0 }
        return Glance(month, s.currency, planned, actualBy.values.sum(), System.currentTimeMillis())
    }

    private fun detail(s: WatchSettings, plan: Map<String, Any?>?, txns: List<Map<String, Any?>>): Detail {
        val planned = plan?.get("planned") as? Map<*, *>
        fun plannedFor(kind: String) = (planned?.get(kind) as? Map<*, *>) ?: emptyMap<String, Any?>()
        val debtRow = s.debtCategory?.takeIf { it in s.expense }
        val actualBy = mutableMapOf<String, Double>()
        var income = 0.0
        for (t in txns) {
            val amount = (t["amount"] as? Double) ?: 0.0
            when (t["kind"]) {
                "income" -> if (t["notSpending"] != true) income += amount
                "expense" -> if (t["notSpending"] != true) (t["category"] as? String)?.let { actualBy[it] = (actualBy[it] ?: 0.0) + amount }
                "repay" -> if (t["notSpending"] != true) debtRow?.let { actualBy[it] = (actualBy[it] ?: 0.0) + amount }
            }
        }
        val plannedExpense = plannedFor("expense")
        val rows = (s.expense + actualBy.keys.filter { it !in s.expense })
            .map { CategoryRow(it, (plannedExpense[it] as? Double) ?: 0.0, actualBy[it] ?: 0.0) }
            .filter { it.planned > 0 || it.actual > 0 }
        val incomePlanned = s.income.sumOf { (plannedFor("income")[it] as? Double) ?: 0.0 }
        // Newest first; the web app has no time of day, so same-day entries keep Firestore's order.
        // Newest first; the web app has no time of day, so same-day entries keep Firestore's order.
        // Newest first by date, then time, as the phone sorts them.
        val recent = txns.sortedByDescending { (it["date"] as? String ?: "") + " " + (it["time"] as? String ?: "") }.take(100).map(::txn)
        return Detail(incomePlanned, income, rows, recent)
    }

    // Bills in their reminder days that aren't paid yet; the phone app (Settings › Bills)
    // marks one paid with the entry id bill-{id}-{month}, or a repayment of its debt counts.
    private fun dueBills(doc: Map<String, Any?>?, txns: List<Map<String, Any?>>, month: String): List<Bill> {
        val today = LocalDate.now()
        val last = today.lengthOfMonth()
        return (doc?.get("bills") as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.mapNotNull { b ->
            val id = b["id"] as? String ?: return@mapNotNull null
            val type = b["type"] as? String ?: "card"
            val day = ((b["day"] as? Double)?.toInt() ?: 1).coerceIn(1, 31)
            val window = (b["windowDays"] as? Double)?.toInt() ?: if (type == "instalment") 5 else 1
            val start = minOf(day, last)
            val end = minOf(day + window - 1, last).coerceAtLeast(start)
            if (today.dayOfMonth !in start..end) return@mapNotNull null
            val debt = b["debt"] as? String
            val paid = txns.any {
                it["__id"] == "bill-$id-$month" || (!debt.isNullOrEmpty() && it["kind"] == "repay" && it["debt"] == debt)
            }
            if (paid) return@mapNotNull null
            Bill(
                id,
                b["name"] as? String ?: "Bill",
                type,
                (b["amount"] as? Double) ?: 0.0,
                debt ?: "",
                b["account"] as? String ?: "",
                b["category"] as? String ?: "",
                today.withDayOfMonth(end).toString(),
            )
        }
    }

    // goalSaved() in src/data/goals.ts: chosen accounts, or every account for total capital,
    // and for net worth every account minus what's still owed on debts.
    private fun goals(doc: Map<String, Any?>?, balances: List<Balance>, owed: Double): List<Goal> {
        val month = LocalDate.now().withDayOfMonth(1)
        return (doc?.get("goals") as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.map { g ->
            val total = (g["total"] as? String)?.takeIf { it == "capital" || it == "net" } ?: ""
            val accounts = (g["accounts"] as? List<*>).orEmpty().filterIsInstance<String>()
            val saved = when (total) {
                "capital" -> balances.sumOf { it.amount }
                "net" -> balances.sumOf { it.amount } - owed
                else -> balances.filter { it.name in accounts }.sumOf { it.amount }
            }
            val target = (g["target"] as? Double) ?: 0.0
            val deadline = (g["deadline"] as? String)?.takeIf { it.length >= 7 }
            // Months left including this one, as the phone counts them.
            val perMonth = deadline?.let {
                val end = LocalDate.parse(it.take(7) + "-01")
                val months = ((end.year - month.year) * 12 + end.monthValue - month.monthValue + 1).coerceAtLeast(1)
                maxOf(0.0, target - saved) / months
            }
            Goal(g["name"] as? String ?: "Goal", accounts, saved, target, deadline, perMonth, total)
        }
    }

    /** The expense or income entries made at least twice this month, most repeated first. */
    private fun suggested(txns: List<Map<String, Any?>>): List<Favorite> =
        txns.mapNotNull { t ->
            val kind = t["kind"] as? String
            val category = t["category"] as? String
            val amount = t["amount"] as? Double
            if ((kind == "expense" || kind == "income") && t["notSpending"] != true && !category.isNullOrEmpty() && amount != null) {
                Favorite(kind, amount, category, t["account"] as? String ?: "")
            } else null
        }
            .groupingBy { it }.eachCount()
            .filter { it.value >= 2 }
            .entries.sortedByDescending { it.value }
            .take(4)
            .map { it.key }

    // Mirrors describe() in src/components/TransactionList.tsx.
    private fun txn(t: Map<String, Any?>): Txn {
        fun str(key: String) = t[key] as? String ?: ""
        val note = str("description").trim()
        val category = str("category")
        val account = str("account")
        val debt = str("debt")
        val amount = (t["amount"] as? Double) ?: 0.0
        val date = str("date")
        val kind = str("kind")
        val catSub = (if (t["notSpending"] == true) tr("Not counted · ", "لا يُحسب · ") else "") + if (note.isNotEmpty()) "$category · " else ""
        val time = str("time")
        val shown = when (kind) {
            "expense" -> Txn(date, amount, note.ifEmpty { category }, catSub + account, categoryIcon(category), "−", kind, category, account, time)
            "income" -> Txn(date, amount, note.ifEmpty { category }, "${catSub}into $account", categoryIcon(category), "+", kind, category, account, time)
            "transfer" -> Txn(date, amount, "$account → ${str("toAccount")}", note.ifEmpty { tr("Transfer", "تحويل") }, "⇄", "", time = time)
            "repay" -> Txn(date, amount, note.ifEmpty { tr("Paid $debt", "سداد $debt") }, tr("Debt payment · ", "سداد دين · ") + account, categoryIcon(debt.ifEmpty { "debt" }), "−", time = time).let { if (t["notSpending"] == true) it.copy(sub = tr("Not counted · ", "لا يُحسب · ") + it.sub) else it }
            "borrow" -> Txn(date, amount, note.ifEmpty { tr("Borrowed · ", "اقتراض · ") + debt }, if (account.isNotEmpty()) tr("into ", "إلى ") + account else tr("Debt", "دين"), categoryIcon(debt.ifEmpty { "debt" }), "", time = time)
            else -> Txn(date, kotlin.math.abs(amount), note.ifEmpty { tr("Balance update", "تعديل رصيد") }, debt.ifEmpty { account }, categoryIcon(debt.ifEmpty { account }), if (amount >= 0) "+" else "−", time = time)
        }
        // Balance updates are changed from the phone's Accounts, not as an entry.
        return if (kind in EDITABLE) shown.copy(id = str("__id")) else shown
    }

    /** Kinds of entry the watch can change or delete, like the phone's Transactions tab. */
    val EDITABLE = setOf("expense", "income", "transfer", "repay", "borrow")

    /**
     * The entry behind [id] as this watch has it: one still waiting to send, else the synced
     * copy. Null when it's gone (deleted here or on the phone).
     */
    fun entryFor(context: Context, id: String): Entry? {
        Store.queue(context).lastOrNull { it.id == id }?.let { return it.takeIf { e -> !e.deleted } }
        val t = Ledger.rows(context).firstOrNull { it["__id"] == id } ?: return null
        fun str(key: String) = t[key] as? String ?: ""
        val kind = str("kind").takeIf { it in EDITABLE } ?: return null
        return Entry(
            id = id,
            kind = kind,
            amount = (t["amount"] as? Double) ?: 0.0,
            category = str("category"),
            account = str("account"),
            date = str("date"),
            debt = str("debt"),
            time = str("time"),
            toAccount = str("toAccount"),
            description = str("description"),
            notSpending = t["notSpending"] == true,
            month = str("month"),
        )
    }

    /** The fee saved next to an entry (its own expense, id {id}-fee), if it has one. */
    fun feeOf(context: Context, id: String): Entry? = entryFor(context, "$id-fee")

    /**
     * Saves a changed entry over the old one, as the phone's edit form does. Its fee keeps its
     * amount and follows the entry's account (feeFollowing in src/data/fees.ts). Returns false
     * when it's waiting for a connection.
     */
    suspend fun edit(context: Context, entry: Entry, fee: Entry?): Boolean {
        // A split part (someone else's share, src/data/split.ts) is paid from the same account too.
        val moved = listOfNotNull(fee, splitOf(context, entry.id))
            .filter { entry.account.isNotEmpty() && it.account != entry.account }
            .map { it.copy(account = entry.account) }
        return write(context, listOf(entry) + moved)
    }

    /** Someone else's part of a split expense (its own expense, id {id}-split), if it has one. */
    fun splitOf(context: Context, id: String): Entry? = entryFor(context, "$id-split")

    /** Deletes an entry with its fee and split part, leaving the marker the phone leaves so every device drops it. */
    suspend fun delete(context: Context, entry: Entry, fee: Entry?): Boolean =
        write(context, listOfNotNull(entry, fee, splitOf(context, entry.id)).map { it.copy(deleted = true) })

    private suspend fun write(context: Context, entries: List<Entry>): Boolean {
        sending.withLock { Store.saveQueue(context, Store.queue(context) + entries) }
        // Show the change in the list straight away; the figures follow with the sync below.
        Store.detail(context)?.let { d ->
            val byId = entries.associateBy { it.id }
            val recent = d.recent.mapNotNull { t ->
                val e = byId[t.id] ?: return@mapNotNull t
                if (e.deleted) null else txn(e)
            }
            Store.saveDetail(context, d.copy(recent = recent))
            Store.notifyChanged()
        }
        val sent = runCatching { flush(context) }.getOrDefault(false)
        if (sent) runCatching { refresh(context) } else SyncWorker.schedule(context)
        Surfaces.update(context)
        return sent
    }

    private fun txn(e: Entry) = txn(
        mapOf(
            "__id" to e.id, "kind" to e.kind, "date" to e.date, "amount" to e.amount, "category" to e.category,
            "account" to e.account, "toAccount" to e.toAccount, "debt" to e.debt, "time" to e.time,
            "description" to e.description, "notSpending" to e.notSpending,
        ),
    )

    private operator fun Detail.plus(e: Entry): Detail {
        val txn = txn(e)
        val sign = if (e.kind == "income" || e.kind == "borrow") 1 else -1
        val balances = balances.map {
            when (it.name) {
                e.account -> it.copy(amount = it.amount + sign * e.amount)
                e.toAccount -> it.copy(amount = it.amount + e.amount)
                else -> it
            }
        }
        // A bill paid from the watch stops showing as due.
        val base = copy(recent = listOf(txn) + recent, balances = balances, due = due.filter { e.id != "bill-${it.id}-${e.date.take(7)}" })
        return when (e.kind) {
            "income" -> if (e.notSpending) base else base.copy(income = income + e.amount)
            "expense" -> if (e.notSpending) base else {
                val has = rows.any { it.category == e.category }
                val rows = (if (has) rows else rows + CategoryRow(e.category, 0.0, 0.0))
                    .map { if (it.category == e.category) it.copy(actual = it.actual + e.amount) else it }
                base.copy(rows = rows)
            }
            else -> base
        }
    }

    /** Adds entries that Firestore doesn't have yet. */
    private operator fun Glance.plus(entries: List<Entry>) =
        copy(spent = spent + entries.filter { it.kind == "expense" && !it.notSpending && !it.deleted && it.date.startsWith(month) }.sumOf { it.amount })
}

/** Redraws the tile and complication. */
object Surfaces {
    fun update(context: Context) {
        TileService.getUpdater(context).requestUpdate(BudgetTileService::class.java)
        updateComplication(context)
    }

    fun updateComplication(context: Context) {
        ComplicationDataSourceUpdateRequester
            .create(context, ComponentName(context, LeftToSpendComplicationService::class.java))
            .requestUpdateAll()
    }
}

/**
 * Syncs with Firestore: sends entries made offline once the watch (or its phone) is back
 * online, and fetches what changed. Runs every hour, and straight away when the phone app
 * says something changed (LinkListenerService), so the watch is current without opening it.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            Budget.refresh(applicationContext)
            Surfaces.update(applicationContext)
            Result.success()
        } catch (e: SignedOutException) {
            Result.failure()
        } catch (e: QuotaException) {
            // Retrying won't help until the daily limit resets; the hourly sync tries again.
            Result.failure()
        } catch (e: Exception) {
            Result.retry()
        }

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Once, as soon as there's a connection. */
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).build()
            WorkManager.getInstance(context).enqueueUniqueWork("sync", ExistingWorkPolicy.KEEP, request)
        }

        /** After the phone's nudge: runs after any sync already going, so its changes aren't missed. */
        fun scheduleSoon(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).build()
            WorkManager.getInstance(context).enqueueUniqueWork("pull", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        /**
         * A second look two minutes after the phone's nudge, for a change that reached Firestore
         * after the first sync had read (it would otherwise wait for the hourly sync).
         */
        fun scheduleFollowUp(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).setInitialDelay(2, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniqueWork("pull-later", ExistingWorkPolicy.REPLACE, request)
        }

        /** Every hour while the watch has a connection; a sync where nothing changed costs about three reads. */
        fun scheduleHourly(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS).setConstraints(online).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("hourly-sync", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
