package org.classicbudget.patch;

import android.app.AlertDialog;
import android.content.Intent;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Actions on one monthly category cell, with the existing BudgetStore write path. */
final class BudgetCellActions {
    interface Chosen { void accept(BudgetStore.Row row); }
    private final BudgetActivity activity;
    private final BudgetGoals goals;

    BudgetCellActions(BudgetActivity activity, BudgetGoals goals) {
        this.activity = activity;
        this.goals = goals;
    }

    private static String tr(String en, String pl) { return BudgetActivity.tr(en, pl); }

    void show(BudgetStore.Row row) {
        LinearLayout body = BudgetUi.column(activity, 24);
        body.addView(BudgetUi.text(activity, row.group, 13, BudgetUi.muted(activity), false));
        LinearLayout amounts = new LinearLayout(activity);
        amounts.setPadding(activity.px(12), activity.px(8), activity.px(12), activity.px(8));
        amounts.setBackground(activity.shape(BudgetUi.box(activity), 0, 8));
        String[] names = {tr("Budgeted", "Budżet"), tr("Activity", "Wydatki"), tr("Available", "Dostępne")};
        long[] values = {row.budgeted, row.activity, row.balance};
        for (int i = 0; i < 3; i++) {
            LinearLayout one = BudgetUi.column(activity, 0);
            one.setPadding(0, 0, activity.px(4), 0);
            one.addView(BudgetUi.text(activity, names[i], 12, BudgetUi.muted(activity), false));
            TextView value = BudgetUi.text(activity, activity.shown(values[i]), 13,
                i == 2 && row.balance < 0 ? BudgetUi.red(activity) : BudgetUi.text(activity), true);
            value.setSingleLine(true);
            activity.fitAmount(value, (BudgetUi.inner(activity) - activity.px(24)) / 3 - activity.px(4));
            value.setGravity(android.view.Gravity.START);
            one.addView(value);
            amounts.addView(one, new LinearLayout.LayoutParams(0, -2, 1));
        }
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
        place.topMargin = activity.px(8);
        body.addView(amounts, place);
        AlertDialog[] dialog = new AlertDialog[1];
        body.addView(BudgetUi.heading(activity, activity.monthLabel(activity.month)));
        item(body, dialog, tr("Change amount…", "Zmień kwotę…"), "amount", () -> activity.edit(row));
        item(body, dialog, tr("Move money to another category…", "Przenieś pieniądze do innej kategorii…"), "move", () -> move(row));
        item(body, dialog, tr("Transactions", "Transakcje"), "transactions", () -> activity(row));
        item(body, dialog, tr("When money runs out…", "Gdy zabraknie pieniędzy…"), "overspending", () -> overspending(row));
        item(body, dialog, tr("Note for this month…", "Notatka do tego miesiąca…"), "month-note", () -> note(row));
        body.addView(BudgetUi.heading(activity, tr("Category", "Kategoria")));
        item(body, dialog, tr("Goal…", "Cel…"), "goal", () -> goals.edit(row));
        item(body, dialog, tr("Category note…", "Notatka kategorii…"), "note", () -> activity.categories.note(row));
        item(body, dialog, tr("Rename category…", "Zmień nazwę kategorii…"), "rename", () -> activity.categories.rename(row));
        item(body, dialog, tr("Hide category…", "Ukryj kategorię…"), "hide", () -> activity.categories.hide(row));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(body);
        dialog[0] = new PlusTheme.Alert(activity).setTitle(row.name).setView(scroll)
            .setNegativeButton(tr("Close", "Zamknij"), null).show();
    }

    private void item(LinearLayout body, AlertDialog[] dialog, String name, String id, Runnable action) {
        TextView t = BudgetUi.text(activity, name, 16, BudgetUi.text(activity), false);
        t.setGravity(android.view.Gravity.CENTER_VERTICAL);
        t.setMinHeight(activity.px(46));
        t.setOnClickListener(v -> { dialog[0].dismiss(); action.run(); });
        PlusUi.id(t, "budget-menu-" + id);
        body.addView(t);
    }

    /** The amount of one category: what stays available after saving, and the desktop's suggestions one tap away. */
    void amountWindow(BudgetStore.Row row, long amount) {
        LinearLayout body = BudgetUi.column(activity, 24);
        body.addView(BudgetUi.text(activity, activity.monthLabel(activity.month) + " · " + tr("activity ", "wydatki ") + activity.cash(row.activity),
            13, BudgetUi.muted(activity), false));
        EditText input = amount(activity, "budget-input", amount);
        input.setTextSize(20);
        input.setTextColor(BudgetUi.text(activity));
        body.addView(input);
        TextView after = BudgetUi.text(activity, "", 14, BudgetUi.text(activity), false);
        after.setPadding(activity.px(4), activity.px(2), 0, activity.px(8));
        PlusUi.id(after, "budget-after");
        body.addView(after);
        ReportsActivity.Flow chips = new ReportsActivity.Flow(activity);
        body.addView(chips, new LinearLayout.LayoutParams(-1, -2));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(body);
        AlertDialog dialog = new PlusTheme.Alert(activity).setTitle(row.name).setView(scroll)
            .setPositiveButton(tr("Save", "Zapisz"), (d, w) -> activity.save(Collections.singletonList(
                new BudgetStore.Change(row, BudgetActivity.parse(input.getText().toString())))))
            .setNegativeButton(tr("Cancel", "Anuluj"), null).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
        Runnable update = () -> {
            Long left = null;
            try {
                left = row.balance - row.budgeted + BudgetActivity.parse(input.getText().toString());
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                // Half typed ("-") or too long: nothing to save yet.
            }
            after.setText(left == null ? tr("Not an amount", "To nie jest kwota")
                : tr("Available after saving: ", "Dostępne po zapisie: ") + activity.cash(left));
            after.setTextColor(left == null || left < 0 ? BudgetUi.red(activity) : BudgetUi.text(activity));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(left != null);
        };
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            public void afterTextChanged(Editable s) { update.run(); }
        });
        update.run();
        for (BudgetSuggestions.Option option : BudgetSuggestions.options(activity.store.db, activity.month, row)) {
            // An empty history suggests nothing; "Available → 0" may well mean 0.00.
            if (option.amount == 0 && !option.zeroBalance) continue;
            chip(chips, option.brief, activity.cash(option.amount), v -> {
                input.setText(plain(activity, option.amount));
                input.setSelection(input.length());
            });
        }
        chip(chips, tr("Calculator…", "Kalkulator…"), null, v -> {
            long left = row.budgeted;
            try { left = BudgetActivity.parse(input.getText().toString()); } catch (IllegalArgumentException | ArithmeticException keep) { }
            dialog.dismiss();
            calculator(row, left);
        });
    }

    private void chip(ViewGroup chips, String name, String amount, View.OnClickListener click) {
        android.text.SpannableStringBuilder text = new android.text.SpannableStringBuilder(name);
        if (amount != null) {
            int start = text.append(" · ").length();
            text.append(amount);
            text.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, text.length(), 0);
        }
        TextView chip = activity.chip("", "budget-suggestion:" + name, click);
        chip.setText(text);
        chip.setTextColor(BudgetUi.accent(activity));
        // Two in a row on a phone.
        chip.setTextSize(12);
        chip.setPadding(activity.px(9), activity.px(6), activity.px(9), activity.px(6));
        android.widget.FrameLayout place = new android.widget.FrameLayout(activity);
        place.setPadding(0, 0, activity.px(6), 0);
        place.addView(chip);
        chips.addView(place);
    }

    void activity(BudgetStore.Row row) {
        Intent intent = new Intent(activity, ReportsActivity.class);
        intent.putExtra("budget-activity-category", row.categoryGuid);
        intent.putExtra("budget-activity-month", activity.month);
        intent.putExtra("budget-activity-title", row.name + " · " + activity.monthLabel(activity.month));
        activity.startActivityForResult(intent, BudgetActivity.TRANSACTIONS);
    }

    private boolean canEdit(BudgetStore.Row row) {
        String reason = activity.store.blocked(activity.month, row);
        if (reason == null) return true;
        activity.refused(row.name, reason);
        return false;
    }

    private void message(String title, String details) {
        new PlusTheme.Alert(activity).setTitle(title).setMessage(details).setPositiveButton("OK", null).show();
    }

    private void note(BudgetStore.Row row) {
        if (!canEdit(row)) return;
        BudgetNotes.Note current = activity.store.note(row);
        EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMinLines(3);
        input.setText(current.text);
        input.setTextColor(BudgetUi.text(activity));
        PlusUi.id(input, "budget-cell-note");
        LinearLayout body = BudgetUi.column(activity, 20);
        body.addView(input);
        new PlusTheme.Alert(activity).setTitle(tr("Note for this month", "Notatka do tego miesiąca") + " · " + row.name)
            .setView(body).setNegativeButton(tr("Cancel", "Anuluj"), null)
            .setPositiveButton(tr("Save", "Zapisz"), (d, w) -> {
                String text = input.getText().toString();
                activity.save(Collections.singletonList(BudgetStore.Change.note(row, text.isEmpty() ? null : text)));
            }).show();
    }

    void overspending(BudgetStore.Row row) {
        if (!canEdit(row)) return;
        String[] labels = {tr("Take it from To be budgeted next month", "W następnym miesiącu odejmij od „Do zabudżetowania”"),
            tr("Leave the minus in this category", "Zostaw minus w tej kategorii na następny miesiąc")};
        int[] selected = {row.confined ? 1 : 0};
        new PlusTheme.Alert(activity).setTitle(row.name + " · " + tr("When money runs out", "Gdy zabraknie pieniędzy"))
            .setSingleChoiceItems(labels, selected[0], (d, which) -> selected[0] = which)
            .setNegativeButton(tr("Cancel", "Anuluj"), null)
            .setPositiveButton(tr("Save", "Zapisz"), (d, w) ->
                activity.save(Collections.singletonList(BudgetStore.Change.overspending(row, selected[0] == 1)))).show();
    }

    private void move(BudgetStore.Row source) {
        if (!canEdit(source)) return;
        if (source.balance <= 0) {
            message(source.name, tr("Choose a source category with money available.", "Wybierz kategorię źródłową z dodatnim saldem."));
            return;
        }
        pick(activity, activity.rows, source, tr("Move to category", "Przenieś do kategorii"), target -> {
            if (!canEdit(target)) return;
            LinearLayout body = BudgetUi.column(activity, 24);
            EditText input = amount(activity, "budget-move-amount", null);
            input.setHint(tr("Amount", "Kwota"));
            input.setTextSize(20);
            input.setTextColor(BudgetUi.text(activity));
            body.addView(input);
            body.addView(BudgetUi.heading(activity, tr("Available", "Dostępne")));
            LinearLayout preview = BudgetUi.column(activity, 0);
            body.addView(preview);
            // What both categories will have, while the amount is typed.
            Runnable update = () -> {
                long moved = 0;
                try { moved = BudgetActivity.parse(input.getText().toString()); } catch (IllegalArgumentException | ArithmeticException typing) { }
                if (moved < 0 || moved > source.balance) moved = 0;
                String[] before = {activity.cash(source.balance), activity.cash(target.balance)};
                String[] after = {activity.cash(source.balance - moved), activity.cash(target.balance + moved)};
                int[] widths = {Math.max(BudgetUi.width(activity, before[0]), BudgetUi.width(activity, before[1])),
                    Math.max(BudgetUi.width(activity, after[0]), BudgetUi.width(activity, after[1]))};
                preview.removeAllViews();
                preview.addView(BudgetUi.change(activity, source.name, before[0], after[0], false, widths));
                preview.addView(BudgetUi.change(activity, target.name, before[1], after[1], target.balance + moved < 0, widths));
            };
            input.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                public void onTextChanged(CharSequence s, int start, int before, int count) { }
                public void afterTextChanged(Editable s) { update.run(); }
            });
            update.run();
            AlertDialog dialog = new PlusTheme.Alert(activity).setTitle(source.name + " → " + target.name)
                .setView(body).setNegativeButton(tr("Cancel", "Anuluj"), null).setPositiveButton(tr("Move", "Przenieś"), null).show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    List<BudgetStore.Change> changes = BudgetStore.move(source, target, BudgetActivity.parse(input.getText().toString()));
                    dialog.dismiss();
                    activity.save(changes);
                } catch (IllegalArgumentException | ArithmeticException invalid) {
                    input.setError(tr("Enter a positive amount within the available balance.",
                        "Podaj dodatnią kwotę w granicach dostępnego salda."));
                }
            });
        });
    }

    private void calculator(BudgetStore.Row row, long start) {
        String[] operators = {"+", "−", "×", "÷"};
        new PlusTheme.Alert(activity).setTitle(tr("Calculator", "Kalkulator"))
            .setItems(operators, (d, operation) -> {
                EditText operand = amount(activity, "budget-calculator-operand", null);
                AlertDialog dialog = new PlusTheme.Alert(activity)
                    .setTitle(activity.cash(start) + " " + operators[operation]).setView(operand)
                    .setNegativeButton(tr("Cancel", "Anuluj"), null).setPositiveButton(tr("Calculate", "Oblicz"), null).show();
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                    try {
                        BigDecimal left = BigDecimal.valueOf(start, 2);
                        BigDecimal right = BigDecimal.valueOf(BudgetActivity.parse(operand.getText().toString()), 2);
                        BigDecimal result;
                        switch (operation) {
                            case 0: result = left.add(right); break;
                            case 1: result = left.subtract(right); break;
                            case 2: result = left.multiply(right); break;
                            default: result = left.divide(right, 2, RoundingMode.HALF_UP);
                        }
                        long amount = result.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
                        dialog.dismiss();
                        activity.edit(row, amount);
                    } catch (IllegalArgumentException | ArithmeticException invalid) {
                        operand.setError(tr("Invalid calculation", "Nie można wykonać obliczenia"));
                    }
                });
            }).setNegativeButton(tr("Cancel", "Anuluj"), null).show();
    }

    /** 1600,00 or 1600.00: no grouping, the budget's own decimal mark. */
    private static String plain(BudgetActivity activity, long amount) {
        String text = BigDecimal.valueOf(amount, 2).toPlainString();
        return java.text.DecimalFormatSymbols.getInstance(activity.amountLocale).getDecimalSeparator() == ',' ? text.replace('.', ',') : text;
    }

    static EditText amount(BudgetActivity activity, String id, Long amount) {
        EditText input = new EditText(activity);
        // The numeric keyboard, but a comma is accepted too: the amount is written as everywhere in the budget.
        input.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789,.-"));
        input.setRawInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        input.setSingleLine(true);
        if (amount != null) input.setText(plain(activity, amount));
        input.setSelectAllOnFocus(true);
        PlusUi.id(input, id);
        return input;
    }

    /** Choose a category: groups as headings, what is available at the right. */
    static void pick(BudgetActivity activity, List<BudgetStore.Row> rows, BudgetStore.Row excluded, String title, Chosen chosen) {
        LinearLayout body = BudgetUi.column(activity, 0);
        body.setFocusableInTouchMode(true);
        EditText search = new EditText(activity);
        search.setSingleLine(true);
        search.setHint(tr("Find a category", "Znajdź kategorię"));
        search.setTextColor(BudgetUi.text(activity));
        PlusUi.id(search, "budget-category-search");
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
        place.setMargins(activity.px(20), 0, activity.px(20), 0);
        body.addView(search, place);
        ListView list = new ListView(activity);
        list.setDivider(null);
        // A String is the heading of a group, a Row one category.
        List<Object> visible = new ArrayList<>();
        BaseAdapter adapter = new BaseAdapter() {
            public int getCount() { return visible.size(); }
            public Object getItem(int i) { return visible.get(i); }
            public long getItemId(int i) { return i; }
            @Override public int getViewTypeCount() { return 2; }
            @Override public int getItemViewType(int i) { return visible.get(i) instanceof String ? 0 : 1; }
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int i) { return visible.get(i) instanceof BudgetStore.Row; }
            public View getView(int i, View old, ViewGroup parent) {
                if (visible.get(i) instanceof String) {
                    TextView heading = old != null ? (TextView) old : BudgetUi.heading(activity, "");
                    heading.setPadding(activity.px(24), activity.px(12), activity.px(24), activity.px(2));
                    heading.setText((String) visible.get(i));
                    return heading;
                }
                BudgetStore.Row row = (BudgetStore.Row) visible.get(i);
                LinearLayout line = (LinearLayout) old;
                if (line == null) {
                    line = new LinearLayout(activity);
                    line.setGravity(android.view.Gravity.CENTER_VERTICAL);
                    line.setPadding(activity.px(24), activity.px(4), activity.px(24), activity.px(4));
                    line.setMinimumHeight(activity.px(48));
                    line.addView(BudgetUi.text(activity, "", 16, BudgetUi.text(activity), false), new LinearLayout.LayoutParams(0, -2, 1));
                    TextView amount = BudgetUi.text(activity, "", 14, 0, false);
                    amount.setPadding(activity.px(8), 0, 0, 0);
                    line.addView(amount);
                }
                ((TextView) line.getChildAt(0)).setText(row.name);
                TextView amount = (TextView) line.getChildAt(1);
                amount.setText(activity.shown(row.balance));
                amount.setTextColor(row.balance < 0 ? BudgetUi.red(activity) : BudgetUi.muted(activity));
                PlusUi.id(line, "budget-choose:" + row.categoryGuid);
                return line;
            }
        };
        list.setAdapter(adapter);
        int height = Math.min(activity.px(400), Math.max(activity.px(140),
            activity.getResources().getDisplayMetrics().heightPixels - activity.px(220)));
        body.addView(list, new LinearLayout.LayoutParams(-1, height));
        Runnable filter = () -> {
            visible.clear();
            SearchText.Query query = new SearchText.Query(search.getText());
            String group = null;
            for (BudgetStore.Row row : rows) {
                if (row == excluded || !query.matches(row.group + " / " + row.name)) continue;
                if (!row.group.equals(group)) visible.add(group = row.group);
                visible.add(row);
            }
            adapter.notifyDataSetChanged();
        };
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { filter.run(); }
            public void afterTextChanged(Editable s) { }
        });
        filter.run();
        AlertDialog dialog = new PlusTheme.Alert(activity).setTitle(title).setView(body)
            .setNegativeButton(tr("Cancel", "Anuluj"), null).create();
        list.setOnItemClickListener((p, v, index, id) -> {
            BudgetStore.Row row = (BudgetStore.Row) visible.get(index);
            dialog.dismiss();
            chosen.accept(row);
        });
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.show();
        body.requestFocus();
    }
}
