package com.monthlybudget.app

import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.CompactChip
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val ExpenseColor = Color(0xFFFF8A80)
private val IncomeColor = Color(0xFF81C995)
private val TransferColor = Color(0xFF8AB4F8)
private val DebtColor = Color(0xFFFDD663)

/** Expense, income, transfer or debt (repay and borrow), as on the phone's add sheet. */
private fun kindColor(kind: String) = when (kind) {
    "income" -> IncomeColor
    "transfer" -> TransferColor
    "debt", "repay", "borrow" -> DebtColor
    else -> ExpenseColor
}

private fun kindSign(kind: String) = when (kind) {
    "income", "borrow" -> "+"
    "transfer" -> ""
    else -> "−"
}

/** What an entry was for and where the money went, e.g. "Food · Cash" or "Bank → Thndr". */
private fun entryLine(e: Entry) =
    if (e.kind == "transfer") "${e.account} → ${e.toAccount}"
    else listOf(e.category.ifEmpty { e.debt }, e.account).filter { it.isNotEmpty() }.joinToString(" · ")

private fun entryIcon(e: Entry) = if (e.kind == "transfer") "⇄" else categoryIcon(e.category.ifEmpty { e.debt.ifEmpty { "debt" } })

private sealed interface Screen {
    data object Home : Screen
    /** With a bill: its amount wasn't set, so it's typed here and then confirmed. */
    data class Amount(val kind: String, val bill: Bill? = null) : Screen
    /** With [preset]: a bank SMS (or an entry being changed) whose id, account and note are kept. [sms] brings its fee. */
    data class Category(val kind: String, val amount: Double, val preset: Entry? = null, val sms: SmsItem? = null) : Screen
    data object SmsList : Screen
    data class SmsReview(val item: SmsItem) : Screen
    /** With [sms]: a bank SMS saved as a move between accounts instead of income or an expense. */
    data class Transfer(val amount: Double, val sms: SmsItem? = null) : Screen
    data class Debt(val amount: Double) : Screen
    /** A spoken entry, a bill payment or a bank SMS, shown before it's saved; [fee] is saved with it. */
    data class Confirm(val entry: Entry, val title: String, val fee: Entry? = null, val sms: SmsItem? = null) : Screen
    data class Done(val sent: Boolean, val entry: Entry) : Screen
    /** Changing a saved entry, as the phone's edit form does; [original] is it before the changes, [fee] its own fee entry. */
    data class Edit(val entry: Entry, val original: Entry, val fee: Entry?) : Screen
    data class EditAmount(val edit: Edit) : Screen
    data class EditCategory(val edit: Edit) : Screen
}

class MainActivity : ComponentActivity() {
    /** Set by the tile's + and − buttons: go straight to the amount. */
    private var start by mutableStateOf<String?>(null)

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        start = startOf(intent)
        Store.settings(this) // loads the decimals setting before any amount is drawn
        Brands.init(this)
        // For the "update ready" notification.
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        UpdateWorker.schedule(this)
        SyncWorker.scheduleHourly(this)
        setContent {
            MaterialTheme {
                App(start, onStarted = { start = null }, finish = ::finish)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        start = startOf(intent)
    }

    /** The tile's expense or income button. */
    private fun startOf(intent: Intent): String? = intent.getStringExtra("kind")
}

@Composable
private fun App(start: String?, onStarted: () -> Unit, finish: () -> Unit) {
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    // The page Home was on, so coming back from adding an entry returns there.
    var homePage by remember { mutableStateOf(0) }
    // Opened from the tile for one entry: close once it's saved.
    var quick by remember { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(start) {
        if (start != null) {
            quick = true
            screen = Screen.Amount(start)
            onStarted()
        }
    }
    val home: () -> Unit = {
        if (quick) finish() else { screen = Screen.Home }
    }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    val save: (Entry, Entry?) -> Unit = { entry, fee ->
        if (!saving) {
            saving = true
            Store.rememberAccount(context, entry.kind, entry.account)
            if (entry.id.startsWith("sms-")) Sms.markAdded(context, entry.id.removePrefix("sms-").substringBefore("-"))
            scope.launch {
                val sent = Budget.add(context, entry, fee)
                saving = false
                screen = Screen.Done(sent, entry)
            }
        }
    }
    val saveEdit: (Screen.Edit, Boolean) -> Unit = { s, delete ->
        if (!saving) {
            saving = true
            scope.launch {
                val sent = if (delete) Budget.delete(context, s.original, s.fee) else Budget.edit(context, s.entry, s.fee)
                saving = false
                screen = Screen.Done(sent, if (delete) s.original.copy(deleted = true) else s.entry)
            }
        }
    }
    when (val s = screen) {
        Screen.Home -> HomeScreen(
            onAdd = { quick = false; screen = Screen.Amount(it) },
            onSave = { save(it, null) },
            onSms = { screen = Screen.SmsList },
            onConfirm = { entry, title -> screen = Screen.Confirm(entry, title) },
            onPickCategory = { kind, amount -> screen = Screen.Category(kind, amount) },
            page = homePage,
            onPage = { homePage = it },
            onEdit = { tapped ->
                // Someone else's part of a split expense opens the expense it was split from, as on the phone.
                val id = tapped.removeSuffix("-split").takeIf { it != tapped && Budget.entryFor(context, it) != null } ?: tapped
                Budget.entryFor(context, id)?.let { e -> screen = Screen.Edit(e, e, Budget.feeOf(context, id)) }
            },
            onPayBill = { bill ->
                val entry = billEntry(context, bill, bill.amount)
                screen = if (bill.amount > 0) Screen.Confirm(entry, tr("Pay ", "ادفع ") + bill.name) else Screen.Amount("expense", bill)
            },
        )
        is Screen.Amount -> {
            BackHandler { home() }
            AmountScreen(s.kind, onNext = { amount ->
                screen = when {
                    s.bill != null -> Screen.Confirm(billEntry(context, s.bill, amount), tr("Pay ", "ادفع ") + s.bill.name)
                    s.kind == "transfer" -> Screen.Transfer(amount)
                    s.kind == "debt" -> Screen.Debt(amount)
                    else -> Screen.Category(s.kind, amount)
                }
            })
        }
        is Screen.Transfer -> {
            BackHandler { screen = s.sms?.let { Screen.SmsReview(it) } ?: Screen.Amount("transfer") }
            TransferScreen(s.amount, s.sms, onSave = save)
        }
        is Screen.Debt -> {
            BackHandler { screen = Screen.Amount("debt") }
            DebtScreen(s.amount, onSave = save)
        }
        is Screen.Category -> {
            BackHandler { screen = s.sms?.let { Screen.SmsReview(it) } ?: Screen.Amount(s.kind) }
            CategoryScreen(s.kind, s.amount, s.preset, s.sms, onSave = save)
        }
        Screen.SmsList -> {
            BackHandler { home() }
            SmsListScreen(onOpen = { screen = Screen.SmsReview(it) }, onEmpty = home)
        }
        is Screen.SmsReview -> {
            BackHandler { screen = Screen.SmsList }
            SmsReviewScreen(
                s.item,
                onAdd = { asTransfer ->
                    val entry = s.item.entry()
                    screen = when {
                        // Money moved between their own accounts, e.g. cash deposited at the bank.
                        asTransfer -> Screen.Transfer(entry.amount, s.item)
                        // No category remembered for this shop: pick one, as on the phone.
                        (entry.kind == "expense" || entry.kind == "income") && entry.category.isEmpty() -> Screen.Category(entry.kind, entry.amount, entry, s.item)
                        else -> Screen.Confirm(entry, s.item.title, smsFeeEntry(s.item, entry, Store.settings(context)), s.item)
                    }
                },
                onSkip = {
                    scope.launch {
                        Sms.skip(context, s.item.smsId)
                        screen = Screen.SmsList
                    }
                },
            )
        }
        is Screen.Confirm -> {
            BackHandler { home() }
            ConfirmScreen(
                s.title,
                s.entry,
                s.fee,
                onSave = { save(s.entry, s.fee) },
                onChange = if (s.entry.debt.isEmpty() && !s.entry.id.startsWith("bill-")) {
                    { screen = Screen.Category(s.entry.kind, s.entry.amount, s.entry.takeIf { it.id.startsWith("sms-") }, s.sms) }
                } else null,
            )
        }
        is Screen.Edit -> {
            BackHandler { home() }
            EditScreen(
                s,
                onChange = { screen = s.copy(entry = it) },
                onAmount = { screen = Screen.EditAmount(s) },
                onCategory = { screen = Screen.EditCategory(s) },
                onSave = { saveEdit(s, false) },
                onDelete = { saveEdit(s, true) },
            )
        }
        is Screen.EditAmount -> {
            BackHandler { screen = s.edit }
            AmountScreen(s.edit.entry.kind, initial = s.edit.entry.amount, onNext = { amount ->
                screen = s.edit.copy(entry = s.edit.entry.copy(amount = amount))
            })
        }
        is Screen.EditCategory -> {
            BackHandler { screen = s.edit }
            PickCategoryScreen(s.edit.entry.kind, s.edit.entry.category, onPick = { category ->
                screen = s.edit.copy(entry = s.edit.entry.copy(category = category))
            })
        }
        is Screen.Done -> {
            val warning = remember(s) { overBudget(context, s.entry) }
            val haptics = LocalHapticFeedback.current
            LaunchedEffect(s) {
                if (warning != null) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                delay(if (warning != null) 3000 else 1200)
                home()
            }
            DoneScreen(s.sent, s.entry, warning)
        }
    }
}

/** The entry that pays a bill: a repayment of its debt, or an expense in its category. */
private fun billEntry(context: android.content.Context, bill: Bill, amount: Double): Entry {
    val settings = Store.settings(context)
    val today = LocalDate.now().toString()
    return Entry(
        id = "bill-${bill.id}-${today.take(7)}",
        kind = if (bill.debt.isNotEmpty()) "repay" else "expense",
        amount = amount,
        category = bill.category.ifEmpty { if (bill.debt.isNotEmpty()) "" else "Other" },
        account = bill.account.ifEmpty { settings.accounts.first() },
        date = today,
        debt = bill.debt,
    )
}

/** After saving an expense: its category, or the month, gone over budget. */
private fun overBudget(context: android.content.Context, e: Entry): String? {
    if (e.kind != "expense" || e.deleted) return null
    val row = Store.detail(context)?.rows?.firstOrNull { it.category == e.category }
    if (row != null && row.planned > 0 && row.actual > row.planned) return tr("${e.category} is ${whole(row.actual - row.planned)} over budget", "${e.category} تجاوزت الميزانية بـ ${whole(row.actual - row.planned)}")
    val g = Store.glance(context) ?: return null
    if (g.planned > 0 && g.left < 0) return tr("This month is ${whole(-g.left)} over budget", "هذا الشهر تجاوز الميزانية بـ ${whole(-g.left)}")
    return null
}

@Composable
private fun HomeScreen(
    onAdd: (String) -> Unit,
    onSave: (Entry) -> Unit,
    onSms: () -> Unit,
    onConfirm: (Entry, String) -> Unit,
    onPickCategory: (String, Double) -> Unit,
    onPayBill: (Bill) -> Unit,
    page: Int,
    onPage: (Int) -> Unit,
    onEdit: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var glance by remember { mutableStateOf(Store.glance(context)) }
    var detail by remember { mutableStateOf(Store.detail(context)) }
    var report by remember { mutableStateOf(Store.report(context)) }
    var link by remember { mutableStateOf(Store.link(context)) }
    var status by remember { mutableStateOf<String?>(null) }
    var hidden by remember { mutableStateOf(Store.hidden(context)) }
    var update by remember { mutableStateOf<WatchRelease?>(null) }
    var updating by remember { mutableStateOf<String?>(null) }
    val waiting = remember(glance) { Store.queue(context).size }
    var favorites by remember { mutableStateOf(Store.favorites(context)) }
    var smsWaiting by remember { mutableStateOf(Sms.pending(context).size) }
    val haptics = LocalHapticFeedback.current
    val pin: (Favorite) -> Unit = { f ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        favorites = if (f in favorites) favorites - f else (listOf(f) + favorites).take(6)
        Store.saveFavorites(context, favorites)
        status = if (f in favorites) tr("Pinned to favorites", "تم التثبيت في المفضلة") else tr("Removed from favorites", "أُزيل من المفضلة")
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // A sync in the background (the phone's nudge after an edit there, the hourly sync) or a
    // new bank SMS: redraw with what it saved, without waiting for the app to be reopened.
    LaunchedEffect(Unit) {
        Store.changes.collect {
            Store.glance(context)?.let { glance = it }
            Store.detail(context)?.let { detail = it }
            Store.report(context)?.let { report = it }
            smsWaiting = Sms.pending(context).size
            link = Store.link(context)
            hidden = Store.hidden(context)
        }
    }
    LaunchedEffect(Unit) {
        // Refresh every time the app comes back on screen.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            smsWaiting = Sms.pending(context).size
            launch {
                Sms.pull(context)
                smsWaiting = Sms.pending(context).size
            }
            status = if (glance == null) tr("Loading…", "جارٍ التحميل…") else null
            status = try {
                glance = Budget.refresh(context)
                detail = Store.detail(context)
                report = Store.report(context)
                null
            } catch (e: SignedOutException) {
                tr("Sign in again in the phone app", "سجّل الدخول مرة أخرى في تطبيق الهاتف")
            } catch (e: QuotaException) {
                tr("Daily sync limit reached. Back at ${e.resetsAt}", "وصلت للحد اليومي للمزامنة. يعود الساعة ${e.resetsAt}")
            } catch (e: Exception) {
                if (glance == null) tr("Can't reach your budget. Check the connection.", "تعذّر الوصول لميزانيتك. تحقق من الاتصال.") else tr("Offline: showing saved figures", "بدون اتصال: تُعرض آخر أرقام محفوظة")
            }
            link = Store.link(context)
            // The phone may have switched privacy mode while the app was closed.
            hidden = Store.hidden(context)
            Surfaces.update(context)
            update = runCatching { Updater.check(context) }.getOrNull()
        }
    }

    val pager = rememberPagerState(initialPage = page) { PAGES.size }
    LaunchedEffect(pager.currentPage) { onPage(pager.currentPage) }
    // Lists start just under the clock instead of centering their second item, which left
    // a big empty space at the top.
    val lists = List(PAGES.size) { rememberScalingLazyListState(initialCenterItemIndex = 0) }
    val toggleHidden = {
        hidden = !hidden
        Store.setHidden(context, hidden)
        Surfaces.update(context)
    }
    val secret = { n: Double -> if (hidden) MASK else whole(n) }
    val pinOf = { t: Txn ->
        if (t.kind == "expense" || t.kind == "income") {
            { pin(Favorite(t.kind, t.amount, t.category, t.account)) }
        } else null
    }
    val installUpdate = { release: WatchRelease ->
        if (updating == null) {
            updating = tr("Downloading…", "جارٍ التنزيل…")
            scope.launch {
                updating = try {
                    Updater.install(context, release) { updating = tr("Downloading ", "جارٍ التنزيل ") + "${(it * 100).toInt()}%" }
                    tr("Installing…", "جارٍ التثبيت…")
                } catch (e: Exception) {
                    null.also { status = tr("Update failed. Try again on Wi-Fi.", "فشل التحديث. حاول مرة أخرى على الواي فاي.") }
                }
            }
        }
    }

    Scaffold(timeText = { TimeText() }, positionIndicator = { PositionIndicator(scalingLazyListState = lists[pager.currentPage]) }) {
        val g = glance
        val d = detail
        // Pages like the phone's tabs, minus Plan: swipe left and right.
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { p ->
            if (link == null) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(tr("Open Monthly Budget on your phone, signed in, to link this watch.", "افتح تطبيق الميزانية الشهرية على هاتفك وأنت مسجّل الدخول لربط هذه الساعة."), textAlign = TextAlign.Center, style = MaterialTheme.typography.body2)
                }
                return@HorizontalPager
            }
            when (PAGES[p]) {
                "Summary" -> Box(Modifier.fillMaxSize()) {
                    if (g != null && g.planned > 0) {
                        CircularProgressIndicator(
                            progress = g.fractionSpent,
                            modifier = Modifier.fillMaxSize().padding(2.dp),
                            startAngle = 300f,
                            endAngle = 240f,
                            indicatorColor = if (g.left < 0) ExpenseColor else MaterialTheme.colors.primary,
                            strokeWidth = 4.dp,
                        )
                    }
                    ScalingLazyColumn(state = lists[p], modifier = Modifier.fillMaxSize(), autoCentering = null, contentPadding = PagePadding) {
                        if (g != null) {
                            item { Text(leftLabel(g), style = MaterialTheme.typography.caption2, color = MaterialTheme.colors.onSurfaceVariant) }
                            item {
                                Text(
                                    if (hidden) MASK else whole(abs(if (g.planned > 0) g.left else g.spent)),
                                    style = MaterialTheme.typography.title1,
                                    color = if (g.left < 0) ExpenseColor else MaterialTheme.colors.onSurface,
                                    // Privacy mode, like the eye on the phone's Summary: tap the number to
                                    // hide or show amounts here, on the tile and on the complication.
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(onClick = toggleHidden)
                                        .padding(horizontal = 8.dp)
                                        .semantics { contentDescription = if (hidden) tr("Show amounts", "إظهار المبالغ") else tr("Hide amounts", "إخفاء المبالغ") },
                                )
                            }
                            item {
                                val pct = (g.fractionSpent * 100).toInt()
                                Text(
                                    if (hidden) "$pct% spent" else "${whole(g.spent)} of ${whole(g.planned)} ${g.currency}",
                                    style = MaterialTheme.typography.caption3,
                                    color = MaterialTheme.colors.onSurfaceVariant,
                                )
                            }
                            // Daily allowance: what's left spread over the rest of the month, today included.
                            // Over budget there's nothing left to spread, so it says so instead.
                            if (g.planned > 0 && g.month == currentMonth()) {
                                val today = LocalDate.now()
                                val days = today.lengthOfMonth() - today.dayOfMonth + 1
                                val daysText = if (days == 1) tr("last day", "آخر يوم") else tr("$days days left", "باقي $days يوم")
                                item {
                                    Text(
                                        when {
                                            g.left <= 0 -> tr("No daily allowance", "لا مصروف يومي متاح") + " · $daysText"
                                            hidden -> daysText
                                            else -> tr("≈ ${whole(g.left / days)} a day", "≈ ${whole(g.left / days)} في اليوم") + " · $daysText"
                                        },
                                        style = MaterialTheme.typography.caption3,
                                        color = if (g.left <= 0) ExpenseColor else MaterialTheme.colors.primary,
                                    )
                                }
                            }
                        }
                        item {
                            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                AddButton("−", tr("Add expense", "إضافة مصروف"), ExpenseColor) { onAdd("expense") }
                                AddButton("+", tr("Add income", "إضافة دخل"), IncomeColor) { onAdd("income") }
                            }
                        }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                AddButton("⇄", tr("Add transfer", "إضافة تحويل"), TransferColor) { onAdd("transfer") }
                                AddButton("💳", tr("Add debt payment or borrowing", "سداد دين أو اقتراض"), DebtColor) { onAdd("debt") }
                            }
                        }
                        if (smsWaiting > 0) {
                            item {
                                Chip(
                                    onClick = onSms,
                                    label = { Text(tr("$smsWaiting bank ${if (smsWaiting == 1) "SMS" else "messages"}", "$smsWaiting رسالة بنك"), maxLines = 1) },
                                    secondaryLabel = { Text(tr("Tap to add or skip", "اضغط للإضافة أو التخطي"), maxLines = 1) },
                                    icon = { Text("✉️", fontSize = 16.sp) },
                                    colors = ChipDefaults.secondaryChipColors(),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        if (waiting > 0) {
                            item { Text(tr("$waiting waiting to sync", "$waiting في انتظار المزامنة"), style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant) }
                        }
                        status?.let { item { Text(it, style = MaterialTheme.typography.caption3, textAlign = TextAlign.Center, color = MaterialTheme.colors.onSurfaceVariant) } }
                        update?.let { release ->
                            item {
                                CompactChip(onClick = { installUpdate(release) }, label = { Text(updating ?: tr("Update watch app", "تحديث تطبيق الساعة")) }, colors = ChipDefaults.primaryChipColors())
                            }
                        }
                        if (d != null && d.due.isNotEmpty()) {
                            item { ListHeader { Text(tr("Due", "مستحق")) } }
                            items(d.due) { bill -> BillLine(bill, onClick = { onPayBill(bill) }) }
                        }
                        if (favorites.isNotEmpty()) {
                            item { ListHeader { Text(tr("Favorites", "المفضلة")) } }
                            items(favorites) { f ->
                                FavoriteLine(
                                    f,
                                    onClick = { onSave(Entry(newId(), f.kind, f.amount, f.category, f.account, LocalDate.now().toString())) },
                                    onLongClick = { pin(f) },
                                )
                            }
                        }
                        if (d != null && g != null) {
                            item { ListHeader { Text(tr("This month", "هذا الشهر")) } }
                            item { Line(tr("Income", "الدخل"), secret(d.income), if (d.incomePlanned > 0) tr("of ", "من ") + secret(d.incomePlanned) else null, IncomeColor) }
                            item { Line(tr("Spent", "المصروف"), secret(g.spent), if (g.planned > 0) tr("of ", "من ") + secret(g.planned) else null, ExpenseColor) }
                            // Category budgets stay visible in privacy mode, as on the phone.
                            items(d.rows) { row -> CategoryLine(row) }
                        }
                        item { PageDots(p) }
                    }
                }

                "Transactions" -> ScalingLazyColumn(state = lists[p], modifier = Modifier.fillMaxSize(), autoCentering = null, contentPadding = PagePadding) {
                    item { ListHeader { Text(monthName(currentMonth())) } }
                    val recent = d?.recent.orEmpty()
                    if (recent.isEmpty()) {
                        item { Text(tr("No entries yet this month", "لا عمليات هذا الشهر بعد"), style = MaterialTheme.typography.caption2, color = MaterialTheme.colors.onSurfaceVariant) }
                    } else {
                        item { Text(tr("Tap an entry to change it, hold to pin it", "اضغط على عملية لتعديلها، ومطولًا لتثبيتها"), style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant, textAlign = TextAlign.Center) }
                    }
                    // Grouped by day, newest first, as on the phone's Transactions tab.
                    for ((day, list) in recent.groupBy { it.date }) {
                        item { Text(dayHeader(day), style = MaterialTheme.typography.caption2, color = MaterialTheme.colors.primary, modifier = Modifier.padding(top = 4.dp)) }
                        items(list) { t -> TxnLine(t, Store.settings(context).clock12, onClick = t.id.takeIf { it.isNotEmpty() }?.let { id -> { onEdit(id) } }, onLongClick = pinOf(t)) }
                    }
                    item { PageDots(p) }
                }

                "Accounts" -> ScalingLazyColumn(state = lists[p], modifier = Modifier.fillMaxSize(), autoCentering = null, contentPadding = PagePadding) {
                    if (d == null || (d.balances.isEmpty() && d.goals.isEmpty())) {
                        item { ListHeader { Text(tr("Accounts", "الحسابات")) } }
                        item { Text(tr("Loading…", "جارٍ التحميل…"), style = MaterialTheme.typography.caption2) }
                    }
                    if (d != null && d.balances.isNotEmpty()) {
                        item { ListHeader { Text(tr("Accounts", "الحسابات")) } }
                        val liquid = d.balances.filter { it.type != "investment" }
                        if (liquid.size > 1) item { Line(tr("Cash + bank", "كاش + بنك"), secret(liquid.sumOf { it.amount }), null, MaterialTheme.colors.onSurface) }
                        // A parent shows what the real account holds: its own balance plus its parts', listed under it.
                        items(d.balances) { b ->
                            val parts = d.balances.filter { it.parent == b.name }
                            val shown = b.amount + parts.sumOf { it.amount }
                            val note = when {
                                b.parent.isNotEmpty() -> tr("part of ${b.parent}", "جزء من ${b.parent}")
                                parts.isNotEmpty() && !hidden -> tr("${whole(b.amount)} free", "${whole(b.amount)} متاح")
                                else -> null
                            }
                            BalanceLine(b, secret(shown), shown, note, child = b.parent.isNotEmpty())
                        }
                    }
                    if (d != null && d.goals.isNotEmpty()) {
                        item { ListHeader { Text(tr("Goals", "الأهداف")) } }
                        items(d.goals) { goal -> GoalLine(goal, hidden) }
                    }
                    item { PageDots(p) }
                }

                "Reports" -> ScalingLazyColumn(state = lists[p], modifier = Modifier.fillMaxSize(), autoCentering = null, contentPadding = PagePadding) {
                    val r = report
                    item { ListHeader { Text(tr("Last ${Report.PERIOD} months", "آخر ${Report.PERIOD} شهور")) } }
                    if (r == null) {
                        item { Text(tr("Loading…", "جارٍ التحميل…"), style = MaterialTheme.typography.caption2) }
                    } else {
                        item { Line(tr("Income", "الدخل"), if (hidden) MASK else compact(r.income), if (hidden) null else "${compact(r.income / Report.PERIOD)}" + tr("/mo", "/شهر"), IncomeColor) }
                        item { Line(tr("Spent", "المصروف"), if (hidden) MASK else compact(r.spent), if (hidden) null else "${compact(r.spent / Report.PERIOD)}" + tr("/mo", "/شهر"), ExpenseColor) }
                        item {
                            Line(
                                if (r.saved >= 0) tr("Saved", "المُدَّخر") else tr("Overspent", "صرف زائد"),
                                compact(abs(r.saved)),
                                r.rate?.let { "${it.toInt()}%" },
                                if (r.saved >= 0) IncomeColor else ExpenseColor,
                            )
                        }
                        item { ListHeader { Text(tr("Income vs spending", "الدخل مقابل المصروف")) } }
                        item {
                            if (hidden) {
                                Text(tr("Hidden in privacy mode", "مخفي في وضع الخصوصية"), style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant)
                            } else {
                                MonthsChart(r.months)
                            }
                        }
                        if (r.categories.isNotEmpty()) {
                            item { ListHeader { Text(tr("By category", "حسب الفئة")) } }
                            val top = r.categories.first().total.takeIf { it > 0 } ?: 1.0
                            items(r.categories) { c -> ReportCategoryLine(c, top) }
                        }
                    }
                    item { PageDots(p) }
                }

                else -> ScalingLazyColumn(state = lists[p], modifier = Modifier.fillMaxSize(), autoCentering = null, contentPadding = PagePadding) {
                    item { ListHeader { Text(tr("Settings", "الإعدادات")) } }
                    item {
                        Chip(
                            onClick = toggleHidden,
                            label = { Text(tr("Hide amounts", "إخفاء المبالغ")) },
                            secondaryLabel = { Text(if (hidden) tr("On · tap the big number too", "مفعّل · أو اضغط على الرقم الكبير") else tr("Off", "متوقف")) },
                            icon = { Text(if (hidden) "🙈" else "👁", fontSize = 16.sp) },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    item {
                        Chip(
                            onClick = {
                                val release = update
                                if (release != null) {
                                    installUpdate(release)
                                } else {
                                    status = tr("Checking…", "جارٍ البحث…")
                                    scope.launch {
                                        update = runCatching { Updater.check(context) }.getOrNull()
                                        status = if (update == null) tr("Up to date", "محدّث") else null
                                    }
                                }
                            },
                            label = { Text(updating ?: if (update != null) tr("Update watch app", "تحديث تطبيق الساعة") else tr("Check for updates", "البحث عن تحديثات")) },
                            secondaryLabel = {
                                Text(update?.let { tr("Build ${it.build} is out", "الإصدار ${it.build} متاح") } ?: tr("Build ", "الإصدار ") + "${Updater.installedBuild(context)}" + (status?.let { " · $it" } ?: ""))
                            },
                            icon = { Text("⬇", fontSize = 16.sp) },
                            colors = if (update != null) ChipDefaults.primaryChipColors() else ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    item {
                        Chip(
                            onClick = {
                                status = tr("Refreshing…", "جارٍ التحديث…")
                                scope.launch {
                                    status = try {
                                        glance = Budget.refresh(context)
                                        detail = Store.detail(context)
                                        report = Store.report(context)
                                        Surfaces.update(context)
                                        tr("Up to date", "محدّث")
                                    } catch (e: SignedOutException) {
                                        tr("Sign in again in the phone app", "سجّل الدخول مرة أخرى في تطبيق الهاتف")
                                    } catch (e: QuotaException) {
                                        tr("Daily sync limit reached. Back at ${e.resetsAt}", "وصلت للحد اليومي للمزامنة. يعود الساعة ${e.resetsAt}")
                                    } catch (e: Exception) {
                                        tr("Can't reach your budget", "تعذّر الوصول لميزانيتك")
                                    }
                                }
                            },
                            label = { Text(tr("Refresh now", "تحديث الآن")) },
                            secondaryLabel = { Text(glance?.let { tr("Updated ", "آخر تحديث ") + timeOf(it.updatedAt) } ?: tr("Not loaded yet", "لم يُحمَّل بعد")) },
                            icon = { Text("↻", fontSize = 16.sp) },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (favorites.isNotEmpty()) {
                        item { ListHeader { Text(tr("Favorites · tap to remove", "المفضلة · اضغط للإزالة")) } }
                        items(favorites) { f -> FavoriteLine(f, onClick = { pin(f) }, onLongClick = { pin(f) }) }
                    }
                    item {
                        Text(
                            tr("Linked to the account signed in on your phone. Sign out there to unlink.", "مرتبطة بالحساب المسجّل على هاتفك. سجّل الخروج هناك لإلغاء الربط."),
                            style = MaterialTheme.typography.caption3,
                            color = MaterialTheme.colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    item { PageDots(p) }
                }
            }
        }
    }
}

private val PagePadding = PaddingValues(start = 10.dp, top = 30.dp, end = 10.dp, bottom = 40.dp)

private val PAGES = listOf("Summary", "Transactions", "Accounts", "Reports", "Settings")

/** Which page this is, and that there are more to either side. */
@Composable
private fun PageDots(current: Int) {
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        for (i in PAGES.indices) {
            Box(
                Modifier
                    .size(if (i == current) 7.dp else 5.dp)
                    .clip(CircleShape)
                    .background(if (i == current) MaterialTheme.colors.onSurface else MaterialTheme.colors.onSurfaceVariant.copy(alpha = 0.5f)),
            )
        }
    }
}

private fun monthName(month: String): String =
    runCatching { java.time.YearMonth.parse(month).format(DateTimeFormatter.ofPattern("MMMM yyyy", watchLocale())) }.getOrDefault(month)

private fun dayHeader(date: String): String {
    val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return date
    return when (d) {
        LocalDate.now() -> tr("Today", "اليوم")
        LocalDate.now().minusDays(1) -> tr("Yesterday", "أمس")
        else -> d.format(DateTimeFormatter.ofPattern(if (arabic) "EEE d MMM" else "EEE, MMM d", watchLocale()))
    }
}

private fun timeOf(millis: Long): String =
    java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
        .format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))

/** Income and spending side by side for each month, newest on the right. */
@Composable
private fun MonthsChart(months: List<MonthBar>) {
    val top = months.maxOfOrNull { maxOf(it.income, it.spent) }?.takeIf { it > 0 } ?: 1.0
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Bottom,
    ) {
        for (m in months) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.height(56.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    for ((v, c) in listOf(m.income to IncomeColor, m.spent to ExpenseColor)) {
                        Box(
                            Modifier
                                .width(6.dp)
                                .height((56 * (v / top)).coerceAtLeast(1.0).dp)
                                .clip(RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
                                .background(c),
                        )
                    }
                }
                Text(monthShort(m.month).take(1), style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ReportCategoryLine(c: ReportCategory, top: Double) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(categoryIcon(c.category) + " ", fontSize = 12.sp)
            Text(c.category, style = MaterialTheme.typography.caption2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(compact(c.total), style = MaterialTheme.typography.caption3)
        }
        Box(Modifier.padding(top = 2.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colors.surface)) {
            Box(Modifier.fillMaxWidth((c.total / top).toFloat().coerceIn(0f, 1f)).height(3.dp).background(MaterialTheme.colors.primary))
        }
        Row {
            Text("${compact(c.perMonth)}" + tr("/mo", "/شهر"), style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant)
            c.change?.let {
                Text(
                    " · ${if (it > 0) "▲" else "▼"} ${abs(it).toInt()}%",
                    style = MaterialTheme.typography.caption3,
                    color = if (it > 0) ExpenseColor else IncomeColor,
                )
            }
        }
    }
}

@Composable
private fun AddButton(label: String, description: String, color: Color, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.size(ButtonDefaults.SmallButtonSize).semantics { contentDescription = description },
        colors = ButtonDefaults.buttonColors(backgroundColor = color, contentColor = Color.Black),
    ) {
        Text(label, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Line(label: String, value: String, of: String?, color: Color) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.Bottom) {
        Text(label, style = MaterialTheme.typography.caption1, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.caption1, color = color)
        of?.let { Text(" $it", style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant) }
    }
}

@Composable
private fun CategoryLine(row: CategoryRow) {
    val over = row.planned > 0 && row.actual > row.planned
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(categoryIcon(row.category) + " ", fontSize = 12.sp)
            Text(row.category, style = MaterialTheme.typography.caption2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(
                if (row.planned > 0) "${compact(row.actual)} / ${compact(row.planned)}" else compact(row.actual),
                style = MaterialTheme.typography.caption3,
                color = if (over) ExpenseColor else MaterialTheme.colors.onSurfaceVariant,
            )
        }
        if (row.planned > 0) {
            Box(Modifier.padding(top = 2.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colors.surface)) {
                Box(
                    Modifier
                        .fillMaxWidth((row.actual / row.planned).toFloat().coerceIn(0f, 1f))
                        .height(3.dp)
                        .background(if (over) ExpenseColor else MaterialTheme.colors.primary),
                )
            }
        }
    }
}

private val dayFormat get() = DateTimeFormatter.ofPattern(if (arabic) "d MMM" else "MMM d", watchLocale())

@Composable
private fun TxnLine(t: Txn, clock12: Boolean, onClick: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null) {
    val color = when (t.sign) {
        "+" -> IncomeColor
        "−" -> ExpenseColor
        else -> MaterialTheme.colors.onSurface
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colors.surface.copy(alpha = 0.5f))
            .combinedClickable(enabled = onClick != null || onLongClick != null, onClick = { onClick?.invoke() }, onLongClick = onLongClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        IconBadge(t.icon, color, brand = Brands.forTxn(t))
        Column(Modifier.weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.caption1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(clock(t.time, clock12), t.sub).filter { it.isNotEmpty() }.joinToString(" · "),
                style = MaterialTheme.typography.caption3,
                color = MaterialTheme.colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(t.sign + whole(t.amount), style = MaterialTheme.typography.caption1, color = color)
    }
}

@Composable
private fun BalanceLine(b: Balance, amount: String, value: Double = b.amount, note: String? = null, child: Boolean = false) {
    val tint = if (b.type == "investment") MaterialTheme.colors.secondary else MaterialTheme.colors.primary
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = if (child) 14.dp else 0.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colors.surface.copy(alpha = 0.5f))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        IconBadge(categoryIcon(b.name), tint, brand = Brands.find(b.name))
        Column(Modifier.weight(1f)) {
            Text(b.name, style = MaterialTheme.typography.caption1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            note?.let { Text(it, style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            // As on the phone: an investment's value includes its expected interest.
            if (b.interestPct > 0 && amount != MASK) {
                val pct = String.format(Locale.US, "%.1f", b.interestPct).removeSuffix(".0")
                Text(tr("incl. ~${whole(b.interest)} interest ($pct%)", "شامل ~${whole(b.interest)} فائدة ($pct%)"), style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant)
            }
        }
        Text(amount, style = MaterialTheme.typography.caption1, color = if (value < 0) ExpenseColor else MaterialTheme.colors.onSurface)
    }
}

@Composable
private fun BillLine(bill: Bill, onClick: () -> Unit) {
    val by = runCatching { LocalDate.parse(bill.dueBy).format(dayFormat) }.getOrDefault(bill.dueBy)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ExpenseColor.copy(alpha = 0.18f))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        IconBadge(if (bill.type == "instalment") "📆" else "💳", ExpenseColor, brand = Brands.find(bill.name) ?: Brands.find(bill.debt))
        Column(Modifier.weight(1f)) {
            Text(bill.name, style = MaterialTheme.typography.caption1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(tr("by $by · tap to pay", "حتى $by · اضغط للدفع"), style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant)
        }
        if (bill.amount > 0) Text(whole(bill.amount), style = MaterialTheme.typography.caption1, color = ExpenseColor)
    }
}

/** Tap to save it again; hold to pin or unpin. */
@Composable
private fun FavoriteLine(f: Favorite, onClick: () -> Unit, onLongClick: () -> Unit) {
    val color = if (f.kind == "income") IncomeColor else ExpenseColor
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colors.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        IconBadge(categoryIcon(f.category), color)
        Column(Modifier.weight(1f)) {
            Text(f.category, style = MaterialTheme.typography.caption1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (f.account.isNotEmpty()) Text(f.account, style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant)
        }
        Text((if (f.kind == "income") "+" else "−") + whole(f.amount), style = MaterialTheme.typography.caption1, color = color)
    }
}

private val monthFormat get() = DateTimeFormatter.ofPattern("MMM yyyy", watchLocale())

@Composable
private fun GoalLine(goal: Goal, hidden: Boolean) {
    val fraction = if (goal.target > 0) (goal.saved / goal.target).toFloat().coerceIn(0f, 1f) else 0f
    val pct = (fraction * 100).toInt()
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (goal.total.isNotEmpty()) "💎 " else "🎯 ", fontSize = 12.sp)
            Text(goal.name, style = MaterialTheme.typography.caption1, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(if (hidden) "$pct%" else "${compact(goal.saved)} / ${compact(goal.target)}", style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant)
        }
        Box(Modifier.padding(top = 2.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colors.surface)) {
            Box(Modifier.fillMaxWidth(fraction).height(4.dp).background(IncomeColor))
        }
        val by = goal.deadline?.let { runCatching { LocalDate.parse(it).format(monthFormat) }.getOrDefault(it) }
        val note = when {
            fraction >= 1f -> tr("Reached 🎉", "تحقق 🎉")
            by != null && goal.perMonth != null && !hidden -> tr("${whole(goal.perMonth)} a month until $by", "${whole(goal.perMonth)} شهريًا حتى $by")
            by != null -> tr("by $by", "حتى $by")
            else -> null
        }
        note?.let { Text(it, style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.primary) }
        // What it counts, as the phone's Summary words it.
        when (goal.total) {
            "capital" -> tr("All accounts", "كل الحسابات")
            "net" -> tr("All accounts minus debts", "كل الحسابات ناقص الديون")
            else -> null
        }?.let { Text(it, style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant) }
    }
}

@Composable
private fun ConfirmScreen(title: String, entry: Entry, fee: Entry?, onSave: () -> Unit, onChange: (() -> Unit)?) {
    val color = kindColor(entry.kind)
    Column(
        Modifier.fillMaxSize().padding(horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Text(title, style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant, maxLines = 2, textAlign = TextAlign.Center)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconBadge(entryIcon(entry), color, 32.dp, Brands.forEntry(entry))
            Text(kindSign(entry.kind) + exact(entry.amount), style = MaterialTheme.typography.title2, color = color)
        }
        Text(entryLine(entry), style = MaterialTheme.typography.caption2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        fee?.let { Text("+ ${exact(it.amount)} ${it.description.substringBefore(" ·")}", style = MaterialTheme.typography.caption2, color = MaterialTheme.colors.onSurfaceVariant, maxLines = 1) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            onChange?.let { CompactChip(onClick = it, label = { Text(tr("Change", "تغيير")) }, colors = ChipDefaults.secondaryChipColors()) }
            CompactChip(onClick = onSave, label = { Text(tr("Save", "حفظ")) }, colors = ChipDefaults.primaryChipColors(backgroundColor = color, contentColor = Color.Black))
        }
    }
}

/** A category's emoji on a soft tinted circle, like the phone app's category icons. */
@Composable
private fun IconBadge(icon: String, tint: Color, size: Dp = 26.dp, brand: String? = null) {
    // A company's logo (Brands.kt) in place of the emoji, on white so its colors show.
    val logo = brand?.let { id -> val context = LocalContext.current; remember(id) { Brands.logo(context, id)?.asImageBitmap() } }
    if (logo != null) {
        Image(logo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(CircleShape).background(Color.White))
        return
    }
    Box(
        Modifier.size(size).clip(CircleShape).background(tint.copy(alpha = 0.22f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(icon, fontSize = (size.value * 0.52f).sp, color = MaterialTheme.colors.onSurface)
    }
}

/**
 * A keypad sized to the screen and kept inside the circle: the bottom row, with . 0 ✓, is
 * narrower so its keys don't fall off the round edge. ⌫ sits next to the amount; hold it to clear.
 */
@Composable
private fun AmountScreen(kind: String, initial: Double = 0.0, onNext: (Double) -> Unit) {
    // An entry being changed starts on its amount: 250 or 99.5.
    var typed by remember { mutableStateOf(if (initial > 0) String.format(Locale.US, "%.2f", initial).trimEnd('0').trimEnd('.') else "") }
    val haptics = LocalHapticFeedback.current
    val color = kindColor(kind)
    val amount = typed.toDoubleOrNull() ?: 0.0
    val screen = LocalConfiguration.current.screenHeightDp.dp
    val keyHeight = screen * 0.145f
    val press: (String) -> Unit = { key ->
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val decimals = typed.substringAfter('.', "")
        when {
            key == "⌫" -> typed = typed.dropLast(1)
            key == "✓" -> onNext(amount)
            key == "." -> if ('.' !in typed) typed = typed.ifEmpty { "0" } + "."
            // Up to two decimals, and nine whole digits.
            '.' in typed -> if (decimals.length < 2) typed += key
            typed.length < 9 && !(typed.isEmpty() && key == "0") -> typed += key
        }
    }
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Text(kindLabel(kind), style = MaterialTheme.typography.caption3, color = color)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(typedAmount(typed), style = MaterialTheme.typography.title2, color = MaterialTheme.colors.onSurface)
            Box(
                Modifier
                    .size(keyHeight * 0.8f)
                    .clip(CircleShape)
                    .background(MaterialTheme.colors.surface.copy(alpha = 0.6f))
                    .combinedClickable(onLongClick = { typed = "" }, onClick = { press("⌫") })
                    .semantics { contentDescription = tr("Delete", "حذف") },
                contentAlignment = Alignment.Center,
            ) { Text("⌫", fontSize = 15.sp) }
        }
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf(".", "0", "✓"))
        for ((i, keys) in rows.withIndex()) {
            val width = screen * (if (i == rows.lastIndex) 0.58f else 0.72f)
            Row(Modifier.width(width), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (key in keys) {
                    val enabled = key != "✓" || amount > 0
                    val background = when {
                        key == "✓" && enabled -> color
                        key == "✓" -> MaterialTheme.colors.surface.copy(alpha = 0.6f)
                        else -> MaterialTheme.colors.surface
                    }
                    Box(
                        Modifier
                            .weight(1f)
                            .height(keyHeight)
                            .clip(RoundedCornerShape(keyHeight / 2))
                            .background(background)
                            .combinedClickable(enabled = enabled, onClick = { press(key) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(key, fontSize = 18.sp, color = if (key == "✓" && enabled) Color.Black else MaterialTheme.colors.onSurface)
                    }
                }
            }
        }
    }
}

/** What's typed so far with thousands separators, keeping a trailing dot or zero: 1,250.5 */
private fun typedAmount(typed: String): String {
    if (typed.isEmpty()) return "0"
    val whole = typed.substringBefore('.').toLongOrNull() ?: 0L
    return String.format(Locale.US, "%,d", whole) + if ('.' in typed) "." + typed.substringAfter('.') else ""
}

/** The fee picked for money going out: none, InstaPay, E-wallet or one of the phone's own. */
private class FeeChoice(private val settings: WatchSettings, account: String, sms: SmsItem? = null) {
    // A bank SMS starts on its own fee (smsFee); one it states can be picked again in the cycle.
    private val stated = sms?.fee?.takeIf { it > 0 }?.let(::statedFee)
    private val choices get() = listOfNotNull(stated) + feeTemplates(settings)
    var id by mutableStateOf(if (sms != null) smsFee(sms, account, settings) else defaultFee(account, settings.fees))
    // A fee the SMS states stays when the account is changed.
    private var touched = stated != null
    val template get() = choices.firstOrNull { it.id == id }

    /** A new account brings its usual fee, unless one was picked by hand. */
    fun follow(account: String) {
        if (!touched) id = defaultFee(account, settings.fees)
    }

    fun next() {
        val ids = listOf<String?>(null) + choices.map { it.id }
        id = ids[(ids.indexOf(id) + 1) % ids.size]
        touched = true
    }

    fun entry(main: Entry) = template?.let { feeEntry(main, it, settings) }
}

@Composable
private fun FeeChip(fee: FeeChoice, amount: Double) {
    CompactChip(
        onClick = fee::next,
        label = { Text(fee.template?.let { "+ ${exact(feeFor(it, amount))} " + feeLabel(it.name) + "  ⇄" } ?: tr("No fee", "بدون رسوم") + "  ⇄", maxLines = 1) },
        colors = ChipDefaults.secondaryChipColors(),
    )
}

/** "Counts as expense" or "Not counted": the phone's "Don't count as expense/income". */
@Composable
private fun CountsChip(kind: String, counts: Boolean, onToggle: () -> Unit) {
    CompactChip(
        onClick = onToggle,
        label = { Text(if (counts) tr("✓ Counts as $kind", if (kind == "income") "✓ يُحسب دخلًا" else "✓ يُحسب مصروفًا") else tr("✗ Not counted as $kind", if (kind == "income") "✗ لا يُحسب دخلًا" else "✗ لا يُحسب مصروفًا"), maxLines = 1) },
        colors = ChipDefaults.secondaryChipColors(),
    )
}

/** Tap a category to save. The chips above switch the account, the fee and whether it counts. */
@Composable
private fun CategoryScreen(kind: String, amount: Double, preset: Entry?, sms: SmsItem?, onSave: (Entry, Entry?) -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val settings = remember { Store.settings(context) }
    // The phone's order: hold and drag a category there to change it.
    val categories = remember { settings.categories(kind) }
    var account by remember {
        mutableStateOf(
            preset?.account?.takeIf { it.isNotEmpty() }
                ?: Store.lastAccount(context, kind)?.takeIf { it in settings.accounts }
                ?: settings.accounts.first(),
        )
    }
    val fee = remember { FeeChoice(settings, account, sms) }
    var counts by remember { mutableStateOf(preset?.notSpending != true) }
    val listState = rememberScalingLazyListState()
    val color = kindColor(kind)

    Scaffold(positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item { Text("${exact(amount)} ${settings.currency}", style = MaterialTheme.typography.title3, color = color) }
            preset?.description?.takeIf { it.isNotEmpty() }?.let { note ->
                item { Text(note, style = MaterialTheme.typography.caption2, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            item {
                CompactChip(
                    onClick = {
                        val i = settings.accounts.indexOf(account)
                        account = settings.accounts[(i + 1) % settings.accounts.size]
                        fee.follow(account)
                    },
                    label = { Text(categoryIcon(account) + (if (kind == "income") tr(" Into ", " إلى ") else tr(" From ", " من ")) + account + if (settings.accounts.size > 1) "  ⇄" else "") },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
            if (kind == "expense") item { FeeChip(fee, amount) }
            item { CountsChip(kind, counts) { counts = !counts } }
            items(categories) { category ->
                Chip(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        val entry = Entry(
                            id = preset?.id ?: newId(),
                            kind = kind,
                            amount = amount,
                            category = category,
                            account = account,
                            date = preset?.date ?: LocalDate.now().toString(),
                            description = preset?.description ?: "",
                            notSpending = !counts,
                        )
                        onSave(entry, if (kind == "expense") fee.entry(entry) else null)
                    },
                    label = { Text(category, style = MaterialTheme.typography.caption1, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    icon = { IconBadge(categoryIcon(category), color) },
                    colors = ChipDefaults.primaryChipColors(backgroundColor = MaterialTheme.colors.surface, contentColor = MaterialTheme.colors.onSurface),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                )
            }
        }
    }
}

/** Moves money between two accounts, investments included. Tap a chip to change the account. */
@Composable
private fun TransferScreen(amount: Double, sms: SmsItem?, onSave: (Entry, Entry?) -> Unit) {
    val context = LocalContext.current
    val settings = remember { Store.settings(context) }
    val accounts = settings.allAccounts
    // A bank SMS fixes its own side: money in lands in its account, money out leaves it.
    val smsAccount = sms?.account?.takeIf { it in accounts }
    val last = Store.lastAccount(context, "transfer")?.takeIf { it in accounts }
    var from by remember {
        mutableStateOf(
            when {
                smsAccount != null && sms?.incoming == true -> last?.takeIf { it != smsAccount } ?: accounts.firstOrNull { it != smsAccount } ?: smsAccount
                smsAccount != null -> smsAccount
                else -> last ?: settings.accounts.firstOrNull { it in accounts } ?: accounts.first()
            },
        )
    }
    var to by remember {
        mutableStateOf(smsAccount?.takeIf { sms?.incoming == true && it != from } ?: accounts.firstOrNull { it != from } ?: "")
    }
    // Only money going out can carry a fee, as the SMS states or the account's usual one.
    val fee = remember { FeeChoice(settings, from, sms) }
    val others = accounts.filter { it != from }
    val listState = rememberScalingLazyListState()
    Scaffold(positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item { Text("${exact(amount)} ${settings.currency}", style = MaterialTheme.typography.title3, color = TransferColor) }
            sms?.description?.takeIf { it.isNotEmpty() }?.let { note ->
                item { Text(note, style = MaterialTheme.typography.caption2, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            item {
                Chip(
                    onClick = {
                        from = accounts[(accounts.indexOf(from) + 1) % accounts.size]
                        if (to == from) to = accounts.firstOrNull { it != from } ?: ""
                        fee.follow(from)
                    },
                    label = { Text(tr("From", "من")) },
                    secondaryLabel = { Text(categoryIcon(from) + " " + from) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Chip(
                    onClick = { if (others.isNotEmpty()) to = others[(others.indexOf(to) + 1) % others.size] },
                    label = { Text(tr("To", "إلى")) },
                    secondaryLabel = { Text(if (to.isEmpty()) tr("Add another account on the phone", "أضف حسابًا آخر من الهاتف") else categoryIcon(to) + " " + to) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item { FeeChip(fee, amount) }
            item {
                CompactChip(
                    onClick = {
                        val entry = Entry(
                            sms?.id ?: newId(), "transfer", amount, "", from, sms?.date ?: LocalDate.now().toString(),
                            toAccount = to, description = sms?.description ?: "",
                        )
                        onSave(entry, fee.entry(entry))
                    },
                    enabled = to.isNotEmpty() && to != from,
                    label = { Text(tr("Save", "حفظ")) },
                    colors = ChipDefaults.primaryChipColors(backgroundColor = TransferColor, contentColor = Color.Black),
                )
            }
        }
    }
}

/** Pays toward a debt, or records money borrowed. Tap a debt to save. */
@Composable
private fun DebtScreen(amount: Double, onSave: (Entry, Entry?) -> Unit) {
    val context = LocalContext.current
    val settings = remember { Store.settings(context) }
    var borrowed by remember { mutableStateOf(false) }
    // Borrowed money doesn't have to go into an account, so it can be "No account".
    val accounts = if (borrowed) settings.accounts + "" else settings.accounts
    var account by remember {
        mutableStateOf(Store.lastAccount(context, "repay")?.takeIf { it in settings.accounts } ?: settings.accounts.first())
    }
    val fee = remember { FeeChoice(settings, account) }
    val listState = rememberScalingLazyListState()
    Scaffold(positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item { Text("${exact(amount)} ${settings.currency}", style = MaterialTheme.typography.title3, color = DebtColor) }
            item {
                CompactChip(
                    onClick = {
                        borrowed = !borrowed
                        if (!borrowed && account.isEmpty()) account = settings.accounts.first()
                    },
                    label = { Text(if (borrowed) tr("I borrowed  ⇄", "اقترضت  ⇄") else tr("I paid  ⇄", "سددت  ⇄")) },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
            item {
                CompactChip(
                    onClick = {
                        account = accounts[(accounts.indexOf(account) + 1) % accounts.size]
                        fee.follow(account)
                    },
                    label = {
                        Text(
                            when {
                                account.isEmpty() -> tr("No account  ⇄", "بدون حساب  ⇄")
                                borrowed -> "${categoryIcon(account)} Into $account  ⇄"
                                else -> "${categoryIcon(account)} From $account  ⇄"
                            },
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
            // A fee only when money goes out.
            if (!borrowed) item { FeeChip(fee, amount) }
            if (settings.debts.isEmpty()) {
                item { Text(tr("Add a debt in the phone app first", "أضف دينًا من تطبيق الهاتف أولًا"), style = MaterialTheme.typography.caption2, textAlign = TextAlign.Center) }
            }
            items(settings.debts) { debt ->
                Chip(
                    onClick = {
                        val entry = Entry(newId(), if (borrowed) "borrow" else "repay", amount, "", account, LocalDate.now().toString(), debt = debt)
                        onSave(entry, if (borrowed) null else fee.entry(entry))
                    },
                    label = { Text(debt, style = MaterialTheme.typography.caption1, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    icon = { IconBadge(categoryIcon(debt), DebtColor, brand = Brands.find(debt)) },
                    colors = ChipDefaults.primaryChipColors(backgroundColor = MaterialTheme.colors.surface, contentColor = MaterialTheme.colors.onSurface),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                )
            }
        }
    }
}

/** Bank messages the phone read and hasn't added yet. Tap one to add or skip it. */
@Composable
private fun SmsListScreen(onOpen: (SmsItem) -> Unit, onEmpty: () -> Unit) {
    val context = LocalContext.current
    // Follows the list as it changes: a message added or skipped on the phone drops off here too.
    val changes by Store.changes.collectAsState()
    val items = remember(changes) { Sms.pending(context) }
    LaunchedEffect(items) { if (items.isEmpty()) onEmpty() }
    val listState = rememberScalingLazyListState()
    Scaffold(positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item { Text(tr("Bank SMS", "رسائل البنك"), style = MaterialTheme.typography.title3) }
            items(items) { item ->
                val color = kindColor(item.kind)
                Chip(
                    onClick = { onOpen(item) },
                    label = { Text(item.title, style = MaterialTheme.typography.caption1, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text("${if (item.incoming) "+" else "−"}${exact(item.amount)} · ${item.sub}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    icon = { IconBadge(if (item.incoming) "↓" else "💳", color) },
                    colors = ChipDefaults.primaryChipColors(backgroundColor = MaterialTheme.colors.surface, contentColor = MaterialTheme.colors.onSurface),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * One bank message: what it says, then add it as income or an expense (picking a category if
 * needed), as a transfer between accounts, or skip it. [onAdd] gets true for a transfer.
 */
@Composable
private fun SmsReviewScreen(item: SmsItem, onAdd: (Boolean) -> Unit, onSkip: () -> Unit) {
    val color = kindColor(item.kind)
    val listState = rememberScalingLazyListState()
    Scaffold(positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item { Text((if (item.incoming) "+" else "−") + exact(item.amount), style = MaterialTheme.typography.title2, color = color) }
            item { Text(item.title, style = MaterialTheme.typography.caption1, textAlign = TextAlign.Center, maxLines = 2) }
            item { Text(item.sub, style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant) }
            if (item.body.isNotEmpty()) {
                item { Text(item.body, style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant, maxLines = 6, overflow = TextOverflow.Ellipsis) }
            }
            if (item.kind == "income" || item.kind == "expense") {
                // Like the phone's add form, which can switch an SMS to a transfer.
                item {
                    Chip(
                        onClick = { onAdd(false) },
                        label = { Text(if (item.kind == "income") tr("Add as income", "إضافة كدخل") else tr("Add as expense", "إضافة كمصروف"), maxLines = 1) },
                        icon = { IconBadge(if (item.incoming) "↓" else "💳", Color.Black.copy(alpha = 0.5f)) },
                        colors = ChipDefaults.primaryChipColors(backgroundColor = color, contentColor = Color.Black),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
                item {
                    Chip(
                        onClick = { onAdd(true) },
                        label = { Text(tr("Transfer", "تحويل"), maxLines = 1) },
                        secondaryLabel = { Text(tr("Between my accounts", "بين حساباتي"), maxLines = 1) },
                        icon = { IconBadge("⇄", TransferColor) },
                        colors = ChipDefaults.secondaryChipColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item { CompactChip(onClick = onSkip, label = { Text(tr("Skip", "تخطي")) }, colors = ChipDefaults.secondaryChipColors()) }
            } else {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        CompactChip(onClick = onSkip, label = { Text(tr("Skip", "تخطي")) }, colors = ChipDefaults.secondaryChipColors())
                        CompactChip(onClick = { onAdd(false) }, label = { Text(tr("Add", "إضافة")) }, colors = ChipDefaults.primaryChipColors(backgroundColor = color, contentColor = Color.Black))
                    }
                }
            }
        }
    }
}

@Composable
private fun DoneScreen(sent: Boolean, entry: Entry, warning: String?) {
    val color = kindColor(entry.kind)
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        IconBadge(entryIcon(entry), color, 52.dp, Brands.forEntry(entry))
        Text(kindSign(entry.kind) + exact(entry.amount), style = MaterialTheme.typography.title2, color = color)
        Text(entryLine(entry), style = MaterialTheme.typography.caption2, color = MaterialTheme.colors.onSurfaceVariant)
        Text(
            when {
                entry.deleted && sent -> tr("✓ Deleted", "✓ تم الحذف")
                entry.deleted -> tr("✓ Deleted · syncs when online", "✓ تم الحذف · يُزامَن عند الاتصال")
                sent -> "✓ Saved"
                else -> "✓ Saved · syncs when online"
            },
            style = MaterialTheme.typography.caption2,
            textAlign = TextAlign.Center,
        )
        warning?.let { Text("⚠ $it", style = MaterialTheme.typography.caption2, color = ExpenseColor, textAlign = TextAlign.Center) }
    }
}

/**
 * A saved entry to change, like the phone's edit form: its amount, category, account and
 * whether it counts, or delete it. The date, time and note stay as they are.
 */
@Composable
private fun EditScreen(
    s: Screen.Edit,
    onChange: (Entry) -> Unit,
    onAmount: () -> Unit,
    onCategory: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val settings = remember { Store.settings(context) }
    val e = s.entry
    val color = kindColor(e.kind)
    var confirming by remember { mutableStateOf(false) }
    val listState = rememberScalingLazyListState()
    Scaffold(positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item { Text(tr("Change entry", "تعديل العملية"), style = MaterialTheme.typography.caption3, color = MaterialTheme.colors.onSurfaceVariant) }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    IconBadge(entryIcon(e), color, 30.dp, Brands.forEntry(e))
                    Text(kindSign(e.kind) + exact(e.amount), style = MaterialTheme.typography.title2, color = color)
                }
            }
            item {
                Text(
                    listOf(dayHeader(e.date), clock(e.time, settings.clock12), e.description.trim()).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.caption3,
                    color = MaterialTheme.colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
            item {
                Chip(
                    onClick = onAmount,
                    label = { Text(tr("Amount", "المبلغ"), maxLines = 1) },
                    secondaryLabel = { Text("${exact(e.amount)} ${settings.currency}", maxLines = 1) },
                    icon = { IconBadge("#", color) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (e.kind == "expense" || e.kind == "income") {
                item {
                    Chip(
                        onClick = onCategory,
                        label = { Text(tr("Category", "الفئة"), maxLines = 1) },
                        secondaryLabel = { Text(e.category.ifEmpty { "—" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        icon = { IconBadge(categoryIcon(e.category), color) },
                        colors = ChipDefaults.secondaryChipColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            when (e.kind) {
                "expense", "repay" -> item { AccountChip(tr(" From ", " من "), e.account, settings.accounts) { onChange(e.copy(account = it)) } }
                "income" -> item { AccountChip(tr(" Into ", " إلى "), e.account, settings.accounts) { onChange(e.copy(account = it)) } }
                "transfer" -> {
                    item { AccountChip(tr(" From ", " من "), e.account, settings.allAccounts) { onChange(e.copy(account = it)) } }
                    item { AccountChip(tr(" To ", " إلى "), e.toAccount, settings.allAccounts) { onChange(e.copy(toAccount = it)) } }
                }
            }
            if (e.kind == "expense" || e.kind == "income" || e.kind == "repay") {
                item { CountsChip(if (e.kind == "repay") "expense" else e.kind, !e.notSpending) { onChange(e.copy(notSpending = !e.notSpending)) } }
            }
            s.fee?.let { fee ->
                item {
                    Text(
                        tr("+ ${exact(fee.amount)} fee, saved as its own entry. It moves and is deleted with this one.", "+ رسوم ${exact(fee.amount)} محفوظة كعملية منفصلة، تنتقل وتُحذف معها."),
                        style = MaterialTheme.typography.caption3,
                        color = MaterialTheme.colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            val accountsOk = e.kind != "transfer" || e.account != e.toAccount
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    CompactChip(
                        onClick = { if (confirming) onDelete() else confirming = true },
                        label = { Text(if (confirming) tr("Delete?", "حذف؟") else tr("Delete", "حذف")) },
                        colors = if (confirming) ChipDefaults.primaryChipColors(backgroundColor = ExpenseColor, contentColor = Color.Black) else ChipDefaults.secondaryChipColors(),
                    )
                    CompactChip(
                        onClick = onSave,
                        enabled = e != s.original && e.amount > 0 && accountsOk,
                        label = { Text(tr("Save", "حفظ")) },
                        colors = ChipDefaults.primaryChipColors(backgroundColor = color, contentColor = Color.Black),
                    )
                }
            }
            if (confirming) {
                item {
                    Text(
                        if (s.fee != null) tr("Tap Delete? again to delete it and its fee", "اضغط حذف؟ مرة أخرى لحذفها مع رسومها") else tr("Tap Delete? again to delete it", "اضغط حذف؟ مرة أخرى لحذفها"),
                        style = MaterialTheme.typography.caption3,
                        color = ExpenseColor,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            if (!accountsOk) {
                item { Text(tr("Pick two different accounts", "اختر حسابين مختلفين"), style = MaterialTheme.typography.caption3, color = ExpenseColor) }
            }
        }
    }
}

/** An entry's account; tap to move to the next one, starting from one that may no longer be listed. */
@Composable
private fun AccountChip(prefix: String, account: String, list: List<String>, pick: (String) -> Unit) {
    val choices = if (account in list || account.isEmpty()) list else listOf(account) + list
    CompactChip(
        onClick = { if (choices.size > 1) pick(choices[(choices.indexOf(account) + 1) % choices.size]) },
        label = { Text(categoryIcon(account) + prefix + account + if (choices.size > 1) "  ⇄" else "", maxLines = 1) },
        colors = ChipDefaults.secondaryChipColors(),
    )
}

/** The category list to change an entry's category; tap one to pick it. */
@Composable
private fun PickCategoryScreen(kind: String, current: String, onPick: (String) -> Unit) {
    val context = LocalContext.current
    val settings = remember { Store.settings(context) }
    val categories = remember { settings.categories(kind).let { if (current.isEmpty() || current in it) it else listOf(current) + it } }
    val color = kindColor(kind)
    val listState = rememberScalingLazyListState()
    Scaffold(positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item { Text(tr("Category", "الفئة"), style = MaterialTheme.typography.title3) }
            items(categories) { category ->
                Chip(
                    onClick = { onPick(category) },
                    label = { Text((if (category == current) "✓ " else "") + category, style = MaterialTheme.typography.caption1, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    icon = { IconBadge(categoryIcon(category), color) },
                    colors = ChipDefaults.primaryChipColors(backgroundColor = MaterialTheme.colors.surface, contentColor = MaterialTheme.colors.onSurface),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                )
            }
        }
    }
}

/** A 20-character id like Firestore's own. */
private fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(20)
