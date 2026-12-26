package org.classicbudget.patch;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.math.BigDecimal;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;

/** Inbox for notification hints. Marking one seen leaves it available to bank matching. */
public final class NotificationReviewActivity extends PlusScreen {
    private static String tr(String en, String pl) { return PlusLang.tr(en, pl); }
    private final Handler handler = new Handler();
    private LinearLayout page;
    private LinearLayout rows;
    private TextView status;
    /** The view of this screen: what waits, all notifications, tools. */
    private static final int OPEN = 0, HISTORY = 1, TOOLS = 2;
    private int view = OPEN;
    private boolean showReviewed;
    private LinearLayout navigation, tools;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> {
        if (key == null || "seen".equals(key) || UnknownAlerts.KEY.equals(key)) renderRows();
        updateStatus();
    };
    private final Runnable pulse = new Runnable() {
        @Override public void run() {
            updateStatus();
            handler.postDelayed(this, 2000);
        }
    };

    @Override protected void onCreate(Bundle state) {
        AddonTheme.apply(this);
        super.onCreate(state);
        PlusUi.bar(this);
        if (state != null && state.getStringArrayList(SKIPPED) != null) {
            skipped = state.getStringArrayList(SKIPPED);
            skippedUnknown = UnknownAlerts.decode(state.getString(SKIPPED_UNKNOWN));
        }
        setTitle(tr("To review", "Do przejrzenia"));
        ScrollView scroll = new ScrollView(this);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        page.setPadding(pad, pad, pad, pad);
        scroll.addView(page);
        setContentView(scroll);
        if (state != null) view = state.getInt(VIEW, OPEN);
        showReviewed = view == HISTORY;
        navigation = new LinearLayout(this);
        LinearLayout.LayoutParams under = new LinearLayout.LayoutParams(-1, -2);
        under.bottomMargin = dp(12);
        page.addView(navigation, under);
        tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.VERTICAL);
        page.addView(tools);
        hiddenBanner = new LinearLayout(this);
        hiddenBanner.setOrientation(LinearLayout.VERTICAL);
        PlusUi.id(hiddenBanner, "notification-inbox-hidden");
        page.addView(hiddenBanner);
        status = text(tools, "");
        PlusUi.id(status, "notification-inbox-status");
        status.setTextSize(13);
        // Same rows as the Plus menus and settings.
        // Shown only while Android hides code-like notifications from Plus: on top, not at the end of a long dialog.
        shizukuMenu = PlusUi.card(this);
        tools.addView(shizukuMenu, PlusUi.cardParams(this));
        LinearLayout menu = PlusUi.card(this);
        tools.addView(menu, PlusUi.cardParams(this));
        PlusUi.row(menu, tr("Bank import · Enable Banking (EU)", "Import z banku · Enable Banking"), null, null, 0, "notification-inbox-import",
            () -> startActivity(new Intent(this, EnableBankingActivity.class)));
        PlusUi.row(menu, tr("Check recent notifications", "Sprawdź ostatnie powiadomienia"), null, null, 0, "notification-inbox-rescan", () -> rescan(menu));
        PlusUi.row(menu, tr("Always ignored titles", "Zawsze ignorowane tytuły"), null, null, 0, "notification-inbox-muted", this::showMuted);
        PlusUi.row(menu, tr("Notification diagnostics", "Diagnostyka odbioru"), null, null, 0, "notification-inbox-diagnostics", this::showDiagnostics);
        PlusUi.row(menu, tr("Notification fields", "Pola powiadomień"), null, null, 0, "notification-inbox-fields", () -> showFields(menu));
        PlusUi.row(menu, tr("Notification profiles", "Profile powiadomień"), null, null, 0, "notification-inbox-settings",
            () -> startActivity(new Intent(this, AlertProfilesActivity.class)));
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        page.addView(rows);
    }

    @Override protected void onResume() {
        super.onResume();
        MerchantStore.prefs(this).registerOnSharedPreferenceChangeListener(listener);
        refreshHiddenBanner();
        // A profile imported or edited since (catalog update) may read the cards in "Not recognized" now.
        int recognized = UnknownAlerts.reread(this);
        if (recognized > 0) Toast.makeText(this, tr("Recognized again with the current profile: ", "Rozpoznane ponownie według obecnego profilu: ") + recognized, Toast.LENGTH_LONG).show();
        renderRows();
        handler.post(pulse);
        String[] changed = NotificationEntry.changedPayee;
        NotificationEntry.changedPayee = null;
        if (changed != null) RuleDialog.rememberChosen(this, changed[0], changed[1], changed[2], text -> renderRows());
    }

    @Override protected void onPause() {
        handler.removeCallbacks(pulse);
        MerchantStore.prefs(this).unregisterOnSharedPreferenceChangeListener(listener);
        super.onPause();
    }

    private boolean rendering;
    /** Budget entries the open notifications may already be, by notification id; refreshed with every render. */
    private final java.util.Map<String, NotificationEntry.InBudget> inBudget = new java.util.HashMap<>();
    /** Notifications saved into the budget (memo marker), by id: History says "In YNAB" for them, not "Reviewed". */
    private final java.util.Set<String> saved = new java.util.HashSet<>();

    private void renderRows() {
        if (rows == null || rendering) return;
        // The tabs and the tools need no budget: they are here also while the cards wait for a sync.
        renderTabs();
        setTitle(view == HISTORY ? tr("Notification history", "Historia powiadomień") : view == TOOLS ? tr("Notification tools", "Narzędzia powiadomień")
            : tr("To review", "Do przejrzenia"));
        if (drawnView != view) rows.removeAllViews();
        drawnView = view;
        whenBudgetFree(rows, true, this::renderRowsNowMatched);
    }

    /** The tab whose cards are on the screen. */
    private int drawnView = -1;
    /** Cards drawn at once: History may have 300, and each of them asks the budget. */
    private static final int PAGE = 50;
    private int limit = PAGE;

    private void renderRowsNowMatched() {
        rendering = true;
        try {
            matchBudget();
            renderRowsNow();
        } finally {
            rendering = false;
        }
    }

    /**
     * Pairs open notifications with budget entries, one entry per notification, oldest notification first. One imported
     * from the bank (Enable Banking) closes the notification by itself; one entered by hand is only shown on the card.
     */
    private void matchBudget() {
        inBudget.clear();
        saved.clear();
        BankImportStore store;
        try {
            store = BankImportStore.open(this);
        } catch (Exception closed) {
            return; // No open budget: the cards stay as they were.
        }
        inBudget.putAll(NotificationEntry.match(this, store));
        try {
            saved.addAll(NotificationEntry.saved(store));
        } catch (RuntimeException unreadable) {
            // Only the label: such a card says "Reviewed" as before.
        }
    }

    private void renderTabs() {
        navigation.removeAllViews();
        navigation.addView(PlusUi.segments(this, new String[]{tr("To review", "Do przejrzenia"), tr("History", "Historia"), tr("Tools", "Narzędzia")},
            new String[]{"notification-inbox-open", "notification-inbox-history", "notification-inbox-tools"}, view, index -> {
                view = index;
                limit = PAGE;
                showReviewed = index == HISTORY;
                renderRows();
            }), new LinearLayout.LayoutParams(-1, -2));
        tools.setVisibility(view == TOOLS ? View.VISIBLE : View.GONE);
        rows.setVisibility(view == TOOLS ? View.GONE : View.VISIBLE);
    }

    private void renderRowsNow() {
        rows.removeAllViews();
        List<MerchantNames.Seen> entries = MerchantStore.list(this);
        payeeRules = RuleDialog.load(this);
        try {
            rulesStore = BankImportStore.open(this);
        } catch (Exception closed) {
            rulesStore = null; // No open budget: only rules for every account.
        }
        int bars = 0, drawn = 0, older = 0;
        // The question about an imported profile is asked once per profile, on its newest card at the top of the list.
        java.util.Set<String> questioned = new java.util.HashSet<>();
        if (!showReviewed) {
            List<UnknownAlerts.Entry> unknown = UnknownAlerts.list(this);
            addSkipBar(entries, unknown);
            bars = rows.getChildCount();
            java.util.Set<String> profiles = new java.util.HashSet<>();
            for (int index = entries.size() - 1; index >= 0; index--) {
                MerchantNames.Seen entry = entries.get(index);
                if (entry.reviewed || !waitsForConfirmation(entry.source) || !profiles.add(entry.source)) continue;
                questioned.add(entry.id);
                addCard(entry, true);
            }
            for (int index = unknown.size() - 1; index >= 0; index--) addUnknownCard(unknown.get(index));
        }
        for (int index = entries.size() - 1; index >= 0; index--) {
            MerchantNames.Seen entry = entries.get(index);
            if (entry.reviewed && !showReviewed || questioned.contains(entry.id)) continue;
            if (drawn++ < limit) addCard(entry, false); else older++;
        }
        if (older > 0) {
            Button more = PlusUi.textAction(this, tr("Show older", "Pokaż starsze") + " (" + older + ")", () -> {
                limit += PAGE;
                renderRows();
            });
            PlusUi.id(more, "notification-inbox-more");
            rows.addView(more, new LinearLayout.LayoutParams(-1, dp(48)));
        }
        if (rows.getChildCount() == bars) {
            text(rows, showReviewed ? tr("No notifications yet.", "Brak powiadomień.") : tr("Nothing to review.", "Brak operacji do przejrzenia."));
            text(rows, tr("Payments read from the notifications of your bank come here. Choose the banks in Tools → Notification profiles.",
                "Tu trafiają płatności odczytane z powiadomień banku. Banki wybierzesz w Narzędzia → Profile powiadomień.")).setTextSize(13);
        }
    }

    /** An imported profile that is on and was not confirmed yet. Switched off by "Doesn't match", it asks again when it is back on. */
    private boolean waitsForConfirmation(String source) {
        SharedPreferences profiles = AlertProfileListener.prefs(this);
        return !source.isEmpty() && profiles.getBoolean(AlertProfilesActivity.CONFIRM + source, false) && profiles.getBoolean("on/" + source, false);
    }

    /** From this many open cards on, they can be skipped together. */
    private static final int MANY = 3;
    private static final String VIEW = "view", SKIPPED = "skipped", SKIPPED_UNKNOWN = "skipped-unknown";
    /** What "Skip older…" closed last, for its "Undo"; kept until the screen is left. */
    private java.util.ArrayList<String> skipped = new java.util.ArrayList<>();
    private List<UnknownAlerts.Entry> skippedUnknown = new java.util.ArrayList<>();

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt(VIEW, view);
        state.putStringArrayList(SKIPPED, skipped);
        state.putString(SKIPPED_UNKNOWN, UnknownAlerts.encode(skippedUnknown));
    }

    private void addSkipBar(List<MerchantNames.Seen> entries, List<UnknownAlerts.Entry> unknown) {
        int gone = skipped.size() + skippedUnknown.size();
        if (gone > 0) {
            skipRow(tr("Skipped: ", "Pominięte: ") + gone + tr(". The budget has not changed.", ". Budżet bez zmian."), tr("Undo", "Cofnij"), "notification-inbox-skip-undo", () -> {
                List<String> ids = skipped;
                List<UnknownAlerts.Entry> back = skippedUnknown;
                skipped = new java.util.ArrayList<>();
                skippedUnknown = new java.util.ArrayList<>();
                UnknownAlerts.restore(this, back);
                MerchantStore.setReviewed(this, ids, false);
                renderRows();
            });
        }
        int open = unknown.size();
        for (MerchantNames.Seen entry : entries) if (!entry.reviewed) open++;
        if (open >= MANY) skipRow(tr("Waiting: ", "Czeka: ") + open, tr("Skip older…", "Pomiń starsze…"), "notification-inbox-skip-older", this::chooseSkip);
    }

    private void skipRow(String text, String label, String id, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        rows.addView(row, new LinearLayout.LayoutParams(-1, -2));
        line(row, text, 14, PlusUi.secondary(this)).setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        Button button = PlusUi.textAction(this, label, action);
        PlusUi.id(button, id);
        row.addView(button, new LinearLayout.LayoutParams(-2, dp(48)));
    }

    private void chooseSkip() {
        final String today = BankImportStore.today(0), week = BankImportStore.today(7);
        int all = openBefore(null), beforeToday = openBefore(today), beforeWeek = openBefore(week);
        final List<String> labels = new java.util.ArrayList<>();
        final List<Runnable> actions = new java.util.ArrayList<>();
        if (beforeWeek > 0 && beforeWeek < beforeToday) {
            labels.add(tr("Older than 7 days", "Starsze niż 7 dni") + " (" + beforeWeek + ")");
            actions.add(() -> skipBefore(week));
        }
        if (beforeToday > 0 && beforeToday < all) {
            labels.add(tr("Before today", "Sprzed dzisiaj") + " (" + beforeToday + ")");
            actions.add(() -> skipBefore(today));
        }
        labels.add(tr("Before a date…", "Sprzed wybranej daty…"));
        actions.add(() -> PlusUi.pickDate(this, "", null, this::skipBefore));
        labels.add(tr("All", "Wszystkie") + " (" + all + ")");
        actions.add(() -> skipBefore(null));
        new PlusTheme.Plain(this).setTitle(tr("Skip notifications", "Pomiń powiadomienia"))
            .setItems(labels.toArray(new String[0]), (d, i) -> actions.get(i).run())
            .setNegativeButton(tr("Cancel", "Anuluj"), null).show();
    }

    private static String dayOf(long millis) {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(new Date(millis));
    }

    /** Open cards dated before [date] (null: all of them). */
    private int openBefore(String date) {
        int count = 0;
        for (MerchantNames.Seen entry : MerchantStore.list(this)) if (!entry.reviewed && (date == null || entry.date.compareTo(date) < 0)) count++;
        for (UnknownAlerts.Entry entry : UnknownAlerts.list(this)) if (date == null || dayOf(entry.at).compareTo(date) < 0) count++;
        return count;
    }

    private void skipBefore(String date) {
        java.util.ArrayList<String> ids = new java.util.ArrayList<>();
        List<UnknownAlerts.Entry> unknown = new java.util.ArrayList<>();
        for (MerchantNames.Seen entry : MerchantStore.list(this)) if (!entry.reviewed && (date == null || entry.date.compareTo(date) < 0)) ids.add(entry.id);
        for (UnknownAlerts.Entry entry : UnknownAlerts.list(this)) if (date == null || dayOf(entry.at).compareTo(date) < 0) unknown.add(entry);
        if (ids.isEmpty() && unknown.isEmpty()) {
            Toast.makeText(this, tr("Nothing before ", "Nic sprzed ") + PlusUi.day(date) + ".", Toast.LENGTH_LONG).show();
            return;
        }
        skipped = ids;
        skippedUnknown = unknown;
        UnknownAlerts.removeAll(this, unknown);
        MerchantStore.setReviewed(this, ids, true);
        renderRows();
    }

    /** Name → YNAB payee assignments, read once per render; the card shows the payee the form will get. */
    private List<PayeeRules.Rule> payeeRules = java.util.Collections.emptyList();
    private BankImportStore rulesStore;

    /** What the form will get, or null without an open budget (or with another currency): the card then has less to show. */
    private NotificationEntry.Plan planFor(MerchantNames.Seen entry, boolean category) {
        if (rulesStore == null) return null;
        try {
            return NotificationEntry.plan(rulesStore, entry, payeeRules, category);
        } catch (Exception unavailable) {
            return null;
        }
    }

    private void addCard(MerchantNames.Seen entry, boolean confirm) {
        boolean dark = AddonTheme.dark(this);
        int warning = dark ? 0xFFFFD27A : 0xFF8A5A00;
        LinearLayout card = card();
        LinearLayout transaction = new LinearLayout(this);
        transaction.setOrientation(LinearLayout.VERTICAL);
        transaction.setPadding(dp(16), dp(12), dp(16), 0);
        TypedValue touch = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, touch, true)) {
            transaction.setBackgroundResource(touch.resourceId);
        }
        PlusUi.id(transaction, "notification-inbox-add");
        transaction.setFocusable(true);
        transaction.setOnClickListener(v -> NotificationEntry.show(this, entry));
        card.addView(transaction);

        boolean linked = MerchantStore.claimOf(this, entry.id) != null;
        // Already in the budget: no "Add expense" (a tap only says where it is, NotificationEntry.show).
        boolean inYnab = entry.reviewed && (linked || saved.contains(entry.id));
        NotificationEntry.InBudget found = entry.reviewed ? null : inBudget.get(entry.id);
        NotificationEntry.Plan plan = planFor(entry, !inYnab);
        PayeeRules.Rule rule = plan == null ? PayeeRules.find(entry.name, payeeRules) : null;
        String name = plan != null && !plan.payee.isEmpty() ? plan.payee : rule != null ? rule.payee : entry.name;

        LinearLayout first = new LinearLayout(this);
        transaction.addView(first);
        TextView title = line(first, name, 16, AddonTheme.titleColor(this));
        title.setTypeface(null, Typeface.BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        TextView amount = line(first, amount(entry), 16, AddonTheme.titleColor(this));
        amount.setTypeface(null, Typeface.BOLD);
        amount.setPadding(dp(12), 0, 0, 0);
        if (rule != null || plan != null && plan.fromRule) {
            TextView source = line(transaction, tr("From the notification: ", "Z powiadomienia: ") + entry.name, 13, PlusUi.secondary(this));
            source.setMaxLines(2);
            source.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        if (found != null) line(transaction, tr("Already in YNAB? ", "Już w YNAB? ") + found.describe(), 14, warning);
        else if (plan != null && !inYnab) line(transaction, destination(plan, warning), 14, AddonTheme.titleColor(this));
        if (entry.reviewed) line(transaction, inYnab ? tr("In YNAB", "W YNAB") : tr("Reviewed", "Przejrzano"), 13, PlusUi.secondary(this));

        LinearLayout origin = new LinearLayout(this);
        origin.setGravity(Gravity.CENTER_VERTICAL);
        origin.setPadding(dp(16), 0, dp(4), 0);
        origin.setMinimumHeight(dp(32));
        card.addView(origin);
        line(origin, origin(entry), 13, PlusUi.secondary(this)).setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        if (confirm) {
            line(transaction, entry.inflow ? tr("Add inflow", "Dodaj wpływ") : tr("Add expense", "Dodaj wydatek"), 14, AddonTheme.actionColor(this))
                .setTypeface(null, Typeface.BOLD);
            confirmFirst(card, entry);
            return;
        }
        if (!entry.reviewed) {
            Button rules = PlusUi.textAction(this, tr("Account and payee…", "Konto i płatnik…"), () -> NotificationRules.editReceipt(this, entry, this::renderRows));
            PlusUi.id(rules, "notification-inbox-rules");
            rules.setTextSize(13);
            rules.setPadding(dp(12), 0, dp(12), 0);
            origin.addView(rules, new LinearLayout.LayoutParams(-2, dp(48)));
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(dp(16), dp(4), dp(16), dp(14));
        card.addView(actions);
        String add = entry.inflow ? tr("Add inflow…", "Dodaj wpływ…") : tr("Add expense…", "Dodaj wydatek…");
        if (inYnab) {
            // A wrong "That's it" or a wrong automatic match can be undone; the card comes back to review.
            if (linked) action(actions, tr("Unlink", "Odłącz"), "notification-inbox-unlink", false, true, () -> NotificationEntry.unlink(this, entry));
        } else if (found != null) {
            action(actions, tr("That's it", "To ten wpis"), "notification-inbox-in-budget", true, true, () -> NotificationEntry.link(this, entry, found));
            action(actions, tr("Add anyway…", "Dodaj mimo to…"), "notification-inbox-add-anyway", false, false, () -> NotificationEntry.showAnyway(this, entry));
        } else {
            action(actions, add, "notification-inbox-add-button", !entry.reviewed, true, () -> NotificationEntry.show(this, entry));
            if (!entry.reviewed) action(actions, tr("Skip", "Pomiń"), "notification-inbox-mark", false, false, () -> MerchantStore.markReviewed(this, entry.id));
        }
    }

    /** "Groceries · Checking" as the form will open; a part to choose there stands out. */
    private CharSequence destination(NotificationEntry.Plan plan, int warning) {
        android.text.SpannableStringBuilder out = new android.text.SpannableStringBuilder();
        boolean needsCategory = plan.peer == null && (plan.account == null || plan.account.onBudget);
        if (needsCategory) {
            boolean missing = plan.category <= 0;
            out.append(missing ? tr("No category", "Brak kategorii") : rulesStore.categoryName(plan.category));
            if (missing) out.setSpan(new android.text.style.ForegroundColorSpan(warning), 0, out.length(), 0);
            out.append(" · ");
        }
        int start = out.length();
        out.append(plan.account == null ? tr("Account to choose", "Konto do wyboru") : plan.account.name);
        if (plan.account == null) out.setSpan(new android.text.style.ForegroundColorSpan(warning), start, out.length(), 0);
        return out;
    }

    /** "21 gru 2026 · Demo Bank ..4821" */
    private String origin(MerchantNames.Seen entry) {
        String out = PlusUi.day(entry.date);
        if (!entry.inflow && !entry.transferTitleHash.isEmpty()) out += tr(" · Bank transfer", " · Przelew");
        if (!entry.source.isEmpty()) out += " · " + appName(entry.source);
        if (NotificationRules.validMask(entry.accountMask)) out += " " + entry.accountMask;
        return out;
    }

    private TextView line(LinearLayout parent, CharSequence content, float size, int color) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setPadding(0, dp(2), 0, dp(2));
        parent.addView(view);
        return view;
    }

    /** [wide]: takes the free width of the row; the other button is as wide as its label. */
    private void action(LinearLayout parent, String label, String id, boolean main, boolean wide, Runnable action) {
        Button button = PlusUi.button(this, label, main, action);
        PlusUi.id(button, id);
        button.setPadding(dp(14), 0, dp(14), 0);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(wide ? 0 : -2, dp(48), wide ? 1 : 0);
        if (parent.getChildCount() > 0) size.leftMargin = dp(8);
        parent.addView(button, size);
    }

    /** A notification of a profiled app that no rule read: learn a rule from it or dismiss it (an advert, a notice). */
    private void addUnknownCard(UnknownAlerts.Entry entry) {
        LinearLayout card = card();
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(12), dp(16), dp(4));
        card.addView(content);
        boolean dark = AddonTheme.dark(this);
        TextView title = text(content, tr("Not recognized", "Nierozpoznane") + "  ·  " + appName(entry.source));
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(dark ? 0xFFF1F3F4 : 0xFF22282C);
        // Without empty lines: the card shows six, and the line a rule stumbled on may be further down.
        TextView body = text(content, (entry.title.isEmpty() ? "" : entry.title + "\n") + entry.body.replaceAll("\\n\\s*\\n", "\n"));
        body.setTextSize(13);
        body.setMaxLines(8);
        body.setEllipsize(android.text.TextUtils.TruncateAt.END);
        String why = UnknownAlerts.why(this, entry);
        if (!why.isEmpty()) {
            TextView reason = text(content, tr("Why: ", "Powód: ") + ReceiptCheck.shown(why));
            reason.setTextSize(13);
            reason.setTextColor(PlusUi.secondary(this));
            PlusUi.id(reason, "notification-inbox-unknown-why");
        }
        text(content, PlusUi.time(entry.at)).setTextSize(13);
        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(dp(16), dp(4), dp(16), dp(14));
        card.addView(actions);
        action(actions, tr("Create a rule", "Utwórz regułę"), "notification-inbox-learn", false, true, () ->
            startActivity(new Intent(this, AlertProfilesActivity.class).putExtra(AlertProfilesActivity.EXTRA_UNKNOWN, entry.id)));
        action(actions, tr("Ignore", "Ignoruj"), "notification-inbox-ignore", false, false, () -> {
            if (entry.title.isEmpty()) {
                UnknownAlerts.remove(this, entry.id);
                return;
            }
            String[] choices = {tr("Ignore this one", "Ignoruj to jedno"),
                tr("Always ignore “", "Zawsze ignoruj „") + entry.title + "”"};
            new PlusTheme.Plain(this).setItems(choices, (d, n) -> {
                if (n == 0) UnknownAlerts.remove(this, entry.id);
                else UnknownAlerts.mute(this, entry);
            }).setNegativeButton(tr("Cancel", "Anuluj"), null).show();
        });
    }

    /** "Always ignore" undone: tap a title to receive its notifications in "To review" again. */
    private void showMuted() {
        List<UnknownAlerts.Muted> muted = UnknownAlerts.muted(this);
        if (muted.isEmpty()) {
            new PlusTheme.Plain(this).setTitle(tr("Always ignored titles", "Zawsze ignorowane tytuły"))
                .setMessage(tr("Nothing is ignored.", "Nic nie jest ignorowane.")).setPositiveButton("OK", null).show();
            return;
        }
        String[] labels = new String[muted.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = muted.get(i).title + " · " + appName(muted.get(i).source);
        new PlusTheme.Plain(this).setTitle(tr("Tap to stop ignoring", "Dotknij, aby przestać ignorować"))
            .setItems(labels, (d, n) -> {
                UnknownAlerts.unmute(this, muted.get(n));
                Toast.makeText(this, tr("New notifications with this title will show again.", "Nowe powiadomienia z tym tytułem znów się pojawią."), Toast.LENGTH_LONG).show();
            })
            .setNegativeButton(tr("Close", "Zamknij"), null).show();
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(AddonTheme.cardSurface(this));
        LinearLayout.LayoutParams cardSize = new LinearLayout.LayoutParams(-1, -2);
        cardSize.bottomMargin = dp(12);
        rows.addView(card, cardSize);
        return card;
    }

    /**
     * First reading of an imported profile (catalog, file or pasted): the rules were written on another phone or from a
     * description, so the user confirms amount and payee once before the entry is treated like any other.
     */
    private void confirmFirst(LinearLayout card, MerchantNames.Seen entry) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), 0, dp(16), 0);
        card.addView(box);
        text(box, tr("New profile: " + appName(entry.source) + ". Do the amount, payee and account on this card match the notification? Asked once for the whole profile.",
            "Nowy profil: " + appName(entry.source) + ". Czy kwota, płatnik i konto na tej karcie zgadzają się z powiadomieniem? Pytanie jest jedno dla całego profilu."))
            .setTextSize(13);
        LinearLayout actions = new LinearLayout(this);
        card.addView(actions);
        textButton(actions, tr("Looks right", "Zgadza się"), "notification-inbox-confirm", v -> {
            AlertProfileListener.prefs(this).edit().remove(AlertProfilesActivity.CONFIRM + entry.source).apply();
            renderRows();
        }).setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        textButton(actions, tr("Doesn't match", "Nie zgadza się"), "notification-inbox-wrong", v -> {
            // Stop reading with the wrong rules; the entry leaves the list and the profile opens for a fix
            // ("Dodaj regułę z przykładu…" learns from the next notification).
            new PlusTheme.Alert(this).setTitle(tr("Stop reading ", "Wyłączyć odczyt: ") + appName(entry.source) + "?")
                .setMessage(tr("The profile reads the notifications wrongly, so Plus will stop reading them until you fix its rules and switch it on again.",
                    "Profil źle odczytuje powiadomienia, więc Plus przestanie je czytać, dopóki nie poprawisz reguł i nie włączysz go ponownie."))
                .setPositiveButton(tr("Switch off and fix", "Wyłącz i popraw"), (d, w) -> {
                    AlertProfileListener.prefs(this).edit().putBoolean("on/" + entry.source, false).apply();
                    MerchantStore.markReviewed(this, entry.id);
                    startActivity(new Intent(this, AlertProfilesActivity.class).putExtra("profile", entry.source));
                })
                .setNegativeButton(tr("Cancel", "Anuluj"), null).show();
        }).setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
    }

    static String amount(MerchantNames.Seen entry) {
        return PlusUi.money(entry.amount, entry.inflow, entry.currency);
    }

    /** The app's name ("Demo Bank") instead of its package, when Android still knows the app. */
    private String appName(String pkg) {
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception gone) {
            return pkg;
        }
    }

    private void rescan(View button) {
        button.setEnabled(false);
        new Thread(() -> {
            String result = AlertProfileListener.rescan();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                button.setEnabled(true);
                new PlusTheme.Plain(this).setMessage(result).setPositiveButton("OK", null).show();
            });
        }, "Notification review").start();
    }

    /** Every field of the bank notifications in the status bar: to see where an app put a text Plus does not read. */
    private void showFields(View button) {
        button.setEnabled(false);
        new Thread(() -> {
            String result = AlertProfileListener.fields();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                button.setEnabled(true);
                TextView body = new TextView(this);
                body.setText(result);
                body.setTextIsSelectable(true);
                body.setTextSize(12);
                int pad = Math.round(16 * getResources().getDisplayMetrics().density);
                body.setPadding(pad, pad, pad, pad);
                android.widget.ScrollView scroll = new android.widget.ScrollView(this);
                scroll.addView(body);
                new PlusTheme.Plain(this).setTitle(tr("Notification fields", "Pola powiadomień")).setView(scroll)
                    .setNeutralButton(tr("Copy (digits hidden)", "Kopiuj (bez cyfr)"), (d, w) -> {
                        android.content.ClipboardManager clip = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (clip != null) clip.setPrimaryClip(android.content.ClipData.newPlainText("notification fields", NotificationFields.masked(result)));
                        android.widget.Toast.makeText(this, tr("Copied. Every digit is now 0.", "Skopiowano. Każda cyfra to teraz 0."), android.widget.Toast.LENGTH_LONG).show();
                    })
                    .setPositiveButton("OK", null).show();
            });
        }, "Notification fields").start();
    }

    private LinearLayout hiddenBanner;

    /** Android hid a payment notification from Plus: say so above the list, with the one-tap fix. */
    private LinearLayout shizukuMenu;

    void refreshHiddenBanner() {
        if (shizukuMenu != null) {
            shizukuMenu.removeAllViews();
            boolean hides = Boolean.FALSE.equals(NotificationFields.sensitiveAllowed(this));
            shizukuMenu.setVisibility(hides ? View.VISIBLE : View.GONE);
            if (hides) PlusUi.row(shizukuMenu, tr("Allow via Shizuku", "Zezwól przez Shizuku"),
                tr("Android hides notifications that look like codes from Plus", "Android ukrywa przed Plusem powiadomienia podobne do kodów"),
                tr("Hidden", "Ukryte"), PlusUi.PILL_WARN, "notification-inbox-shizuku", () -> ShizukuGrant.start(this));
        }
        if (hiddenBanner == null) return;
        hiddenBanner.removeAllViews();
        String app = ShizukuGrant.hiddenPending(this);
        hiddenBanner.setVisibility(app == null ? View.GONE : View.VISIBLE);
        if (app == null) return;
        LinearLayout card = PlusUi.card(this);
        hiddenBanner.addView(card, PlusUi.cardParams(this));
        LinearLayout head = PlusUi.heading(this, tr("Android hid a payment from " + app, "Android ukrył płatność z " + app),
            tr("Android took the notification for a one-time code and hid its content from Plus, so the payment was not read. "
                + "Add it by hand, and let Plus read such notifications: once, with Shizuku or a command.",
                "Android wziął powiadomienie za kod jednorazowy i ukrył jego treść przed Plusem, więc płatność nie została odczytana. "
                + "Dopisz ją ręcznie i pozwól Plusowi czytać takie powiadomienia: raz, przez Shizuku albo polecenie."));
        card.addView(head);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(dp(14), 0, dp(14), dp(14));
        card.addView(actions);
        android.widget.Button allow = PlusUi.button(this, tr("Allow via Shizuku", "Zezwól przez Shizuku"), true, () -> ShizukuGrant.start(this));
        PlusUi.id(allow, "notification-inbox-hidden-shizuku");
        actions.addView(allow, PlusUi.buttonParams(this));
        android.widget.Button copy = PlusUi.button(this, tr("Copy the command (computer or Termux)", "Kopiuj polecenie (komputer lub Termux)"), false, () -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("adb", NotificationFields.allowCommand(this)));
            Toast.makeText(this, tr("Command copied.", "Skopiowano polecenie."), Toast.LENGTH_SHORT).show();
        });
        PlusUi.id(copy, "notification-inbox-hidden-command");
        actions.addView(copy, PlusUi.buttonParams(this));
    }

    private void updateStatus() {
        if (status == null) return;
        String current = status(this, false);
        if (!current.contentEquals(status.getText())) status.setText(current);
    }

    private void showDiagnostics() {
        SharedPreferences store = MerchantStore.prefs(this);
        // The checklist first (what to tap), the raw counters below for a bug report.
        String report = ReceiptCheck.report(this, accessGranted(this), AlertProfileListener.connected)
            + tr("\n\nDetails\n", "\n\nSzczegóły\n")
            + "YNAB Plus · Android " + android.os.Build.VERSION.RELEASE
            + "\n" + status(this)
            + tr("\nTo review · ", "\nDo przejrzenia · ") + MerchantStore.unread(this)
            + tr("\nReceived automatically since switched on", "\nAutomatyczny odbiór od włączenia")
            + tr("\nNew ", "\nNowe ") + store.getInt("profile_received_NEW", 0) + tr(" · known ", " · znane ") + store.getInt("profile_received_KNOWN", 0)
            + tr(" · skipped ", " · pominięte ") + store.getInt("profile_received_SKIPPED", 0) + tr(" · errors ", " · błędy ") + store.getInt("profile_received_FAILED", 0)
            + tr("\nMatched rule number · ", "\nNumer dopasowanej reguły · ") + store.getString("last_fields", tr("none", "brak"))
            + tr("\nManual check · ", "\nRęczne sprawdzenie · ") + diagnosticRescan(store)
            + recentSkips();
        AlertDialog.Builder dialog = new PlusTheme.Plain(this).setTitle(tr("Notification diagnostics", "Diagnostyka odbioru")).setMessage(report)
            .setNegativeButton(tr("Cancel", "Anuluj"), null)
            .setPositiveButton(tr("Copy status", "Kopiuj stan odbioru"), (shown, button) -> copyStatus(report));
        dialog.show();
    }

    /** Payment-like notifications that no rule read, newest first: why a payment did not arrive. */
    private String recentSkips() {
        List<String[]> skips = MerchantStore.skips(this);
        if (skips.isEmpty()) return "";
        StringBuilder out = new StringBuilder(tr("\n\nRecently skipped", "\n\nOstatnio pominięte"));
        for (String[] skip : skips) {
            long time;
            try {
                time = Long.parseLong(skip[0]);
            } catch (NumberFormatException malformed) {
                continue;
            }
            out.append("\n").append(formatTime(time)).append(" · ").append(ReceiptCheck.shown(skip[1]));
        }
        return out.toString();
    }

    private static String diagnosticRescan(SharedPreferences store) {
        long date = store.getLong("last_rescan", 0);
        return date == 0 ? tr("not checked yet", "jeszcze nie sprawdzano")
            : formatTime(date) + "\n" + store.getString("last_rescan_result", "");
    }

    private void copyStatus(String report) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText("status", report));
        Toast.makeText(this, tr("Status copied.", "Skopiowano stan odbioru."), Toast.LENGTH_SHORT).show();
    }

    static String status(Activity activity) { return status(activity, true); }

    /** [command]: also how to let Plus read hidden notifications; the Tools view has its own row for that. */
    private static String status(Activity activity, boolean command) {
        String connection = AlertProfileListener.connected ? tr("The listener is connected.", "Odbiornik jest połączony.")
            : accessGranted(activity) ? tr("Android granted access. The listener is waiting to connect.", "Android przyznał dostęp. Odbiornik czeka na połączenie.")
            : tr("Android has not granted notification access.", "Android nie przyznał dostępu do powiadomień.");
        if (command && Boolean.FALSE.equals(NotificationFields.sensitiveAllowed(activity))) connection += tr(
            "\nAndroid hides notifications it takes for one-time codes (sometimes bank payments too). To let Plus read them, tap Tools → Allow via Shizuku or run once: "
                + NotificationFields.allowCommand(activity),
            "\nAndroid ukrywa powiadomienia, które bierze za kody jednorazowe (czasem też płatności z banku). Żeby Plus je czytał, dotknij Narzędzia → Zezwól przez Shizuku albo wpisz raz: "
                + NotificationFields.allowCommand(activity));
        SharedPreferences prefs = MerchantStore.prefs(activity);
        long received = prefs.getLong("last_received", 0);
        if (received == 0) return connection + tr("\nNo result for the last notification yet.", "\nBrak wyniku ostatniego powiadomienia.");
        return connection + tr("\nLast received · ", "\nOstatni automatyczny odbiór · ") + formatTime(received)
            + "\n" + ReceiptCheck.shown(prefs.getString("last_result", ""));
    }

    private static String formatTime(long millis) {
        return PlusUi.time(millis);
    }

    private static boolean accessGranted(Activity activity) {
        ComponentName component = new ComponentName(activity, AlertProfileListener.class);
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            NotificationManager manager = (NotificationManager) activity.getSystemService(NOTIFICATION_SERVICE);
            return manager != null && manager.isNotificationListenerAccessGranted(component);
        }
        String enabled = Settings.Secure.getString(activity.getContentResolver(), "enabled_notification_listeners");
        if (enabled == null) return false;
        for (String item : enabled.split(":")) if (component.equals(ComponentName.unflattenFromString(item))) return true;
        return false;
    }

    private TextView text(LinearLayout parent, String content) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(16);
        int vertical = dp(8);
        view.setPadding(0, vertical, 0, vertical);
        parent.addView(view);
        return view;
    }

    private Button button(LinearLayout parent, String label, String id, View.OnClickListener action) {
        return addButton(parent, new Button(this), label, id, action);
    }

    private Button textButton(LinearLayout parent, String label, String id, View.OnClickListener action) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        return addButton(parent, button, label, id, action);
    }

    private static Button addButton(LinearLayout parent, Button button, String label, String id, View.OnClickListener action) {
        button.setText(label);
        PlusUi.id(button, id);
        button.setOnClickListener(action);
        parent.addView(button);
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
