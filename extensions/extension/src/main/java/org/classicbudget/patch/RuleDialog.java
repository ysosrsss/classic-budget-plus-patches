package org.classicbudget.patch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Shared UI for the local "shop/bank name → my payee" rules (PayeeRules), used by the import and the notification screen. */
final class RuleDialog {
    private static String tr(String en, String pl) { return PlusLang.tr(en, pl); }
    private RuleDialog() {
    }

    interface Picked {
        void name(String payee);
    }

    static List<PayeeRules.Rule> load(Context context) {
        return PayeeRules.decode(EnableBankingStore.prefs(context).getString("payee_rules", ""));
    }

    /** For matching a name: the phone's own rules first (they win a tie), then the budget's rename rules. */
    static List<PayeeRules.Rule> matching(Context context) {
        List<PayeeRules.Rule> all = new java.util.ArrayList<>(load(context));
        all.addAll(BudgetPayeeRules.load(context));
        return all;
    }

    static boolean save(Context context, List<PayeeRules.Rule> rules) {
        return EnableBankingStore.prefs(context).edit().putString("payee_rules", PayeeRules.encode(rules)).commit();
    }

    /** Payees of the open budget with a filter; picking an existing name avoids creating a misspelt new payee. */
    static void pickPayee(final Activity activity, final Picked done) {
        final List<String> all;
        try {
            all = BankImportStore.open(activity).payees();
        } catch (Exception closed) {
            Toast.makeText(activity, tr("Open the budget (budget screen) to choose a payee from the list. You can also type a name.", "Otwórz budżet (ekran budżetu), aby wybrać płatnika z listy. Możesz też wpisać nazwę."), Toast.LENGTH_LONG).show();
            return;
        }
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText filter = new EditText(activity);
        filter.setHint(tr("Search payees", "Szukaj płatnika"));
        filter.setSingleLine(true);
        box.addView(filter);
        final List<String> shown = new ArrayList<>(all);
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, shown);
        ListView list = new ListView(activity);
        list.setAdapter(adapter);
        box.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            (int) (360 * activity.getResources().getDisplayMetrics().density)));
        final AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(tr("Payee in the budget", "Płatnik w budżecie")).setView(box)
            .setNegativeButton(tr("Cancel", "Anuluj"), null).create();
        filter.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void afterTextChanged(Editable s) {
                String needle = PayeeRules.normalize(s.toString());
                shown.clear();
                for (String name : all) if (PayeeRules.normalize(name).contains(needle)) shown.add(name);
                adapter.notifyDataSetChanged();
            }
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            done.name(shown.get(position));
            dialog.dismiss();
        });
        dialog.show();
    }

    /** Create or change the rule for one shop/bank name; after() runs when a rule was saved. */
    static void edit(final Activity activity, final String source, String payee, final Runnable after) {
        dialog(activity, source, source, payee, tr("Payee rule", "Reguła płatnika"), after, null);
    }

    /**
     * Right after a notification rule is learned: which budget payee this name should become. The pattern is
     * suggested without company form, address and store numbers. "Skip" and Back continue with next as well.
     */
    static void offer(final Activity activity, final String source, final Runnable next) {
        dialog(activity, source, PayeeRules.suggest(source), "", tr("Payee in YNAB for this name?", "Płatnik w YNAB dla tej nazwy?"), next, next);
    }

    private static void dialog(final Activity activity, final String source, String suggested, String payee, String title,
                               final Runnable after, final Runnable skip) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        TextView info = new TextView(activity);
        info.setText(tr("Name in the notification or bank:\n", "Nazwa z powiadomienia/banku:\n") + source + tr("\n\nText the name must contain (you can shorten it, e.g. drop the store number):", "\n\nTekst, który ma zawierać nazwa (możesz skrócić, np. bez numeru sklepu):"));
        box.addView(info);
        final EditText pattern = new EditText(activity);
        pattern.setText(suggested);
        pattern.setSingleLine(true);
        box.addView(pattern);
        final EditText target = new EditText(activity);
        target.setHint(tr("My payee", "Mój płatnik"));
        target.setText(payee == null ? "" : payee);
        target.setSingleLine(true);
        box.addView(target);
        Button pick = new Button(activity);
        pick.setAllCaps(false);
        pick.setText(tr("Choose from the budget payees…", "Wybierz z płatników w budżecie…"));
        pick.setOnClickListener(v -> pickPayee(activity, target::setText));
        box.addView(pick);
        final CheckBox shared = new CheckBox(activity);
        shared.setText(tr("In the budget (YNAB 4 and all devices)", "W budżecie (YNAB 4 i wszystkie urządzenia)"));
        shared.setChecked(EnableBankingStore.prefs(activity).getBoolean("rule_in_budget", false));
        box.addView(shared);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(title).setView(box)
            .setPositiveButton(tr("Save", "Zapisz"), (d, w) -> {
                String text = pattern.getText().toString().trim();
                String name = target.getText().toString().trim();
                String problem = problem(source, text, name);
                if (problem != null) {
                    Toast.makeText(activity, problem, Toast.LENGTH_LONG).show();
                    if (skip != null) skip.run();
                    return;
                }
                EnableBankingStore.prefs(activity).edit().putBoolean("rule_in_budget", shared.isChecked()).apply();
                String where = tr("Saved: ", "Zapamiętano: ");
                if (shared.isChecked()) {
                    try {
                        toBudget(activity, text, name);
                        where = tr("Saved in the budget: ", "Zapisano w budżecie: ");
                    } catch (Exception refused) {
                        save(activity, PayeeRules.put(load(activity), text, name));
                        Toast.makeText(activity, refused.getMessage() + tr("\nSaved on this phone only.", "\nZapisano tylko na tym telefonie."), Toast.LENGTH_LONG).show();
                        if (after != null) after.run();
                        return;
                    }
                } else {
                    save(activity, PayeeRules.put(load(activity), text, name));
                }
                Toast.makeText(activity, where + text + " → " + name, Toast.LENGTH_SHORT).show();
                if (after != null) after.run();
            });
        if (skip == null) {
            builder.setNegativeButton(tr("Cancel", "Anuluj"), null).show();
            return;
        }
        builder.setNegativeButton(tr("Skip", "Pomiń"), (d, w) -> skip.run())
            .setOnCancelListener(d -> skip.run()).show();
    }

    /**
     * A "contains" rule written into the budget as a YNAB 4 rename condition. The budget's rule with the same text
     * is changed rather than doubled, and the phone's own rule with that text is dropped (the budget's now covers it).
     */
    static void toBudget(Context context, String pattern, String payee) throws Exception {
        String id = null;
        String key = PayeeRules.normalize(pattern);
        for (PayeeRules.Rule r : BudgetPayeeRules.load(context)) {
            if (PayeeRules.CONTAINS.equals(r.operator) && PayeeRules.normalize(r.pattern).equals(key)) id = r.id;
        }
        PayeeConditionsOut.save(context, id, pattern, payee, PayeeRules.CONTAINS, false);
        List<PayeeRules.Rule> local = load(context);
        List<PayeeRules.Rule> left = PayeeRules.remove(local, pattern);
        if (left.size() != local.size()) save(context, left);
    }

    /** Null when the rule may be saved; otherwise the reason shown to the person. */
    static String problem(String source, String pattern, String payee) {
        if (!PayeeRules.valid(pattern, payee)) {
            return tr("Rule not saved: the text needs at least ", "Reguła niezapisana: tekst musi mieć co najmniej ") + PayeeRules.MIN_PATTERN + tr(" characters and the payee cannot be empty.", " znaki, płatnik nie może być pusty.");
        }
        if (PayeeRules.find(source, Collections.singletonList(new PayeeRules.Rule(pattern, payee))) == null) {
            return tr("Rule not saved: “", "Reguła niezapisana: „") + pattern + tr("” is not in the name “", "” nie występuje w nazwie „") + source + tr("”.", "”.");
        }
        return null;
    }

    /** Another payee for one rule: a budget rule keeps its id and operator (a new version for all devices). */
    static void changePayee(final Activity activity, final PayeeRules.Rule r, final Runnable after) {
        pickPayee(activity, name -> {
            if (name == null || name.trim().isEmpty() || name.equals(r.payee)) return;
            if (r.budget) {
                try {
                    PayeeConditionsOut.save(activity, r.id, r.pattern, name, r.operator, false);
                } catch (Exception refused) {
                    Toast.makeText(activity, refused.getMessage(), Toast.LENGTH_LONG).show();
                    return;
                }
            } else {
                save(activity, PayeeRules.put(load(activity), r.pattern, name));
            }
            Toast.makeText(activity, tr("Saved: ", "Zapamiętano: ") + r.pattern + " → " + name, Toast.LENGTH_SHORT).show();
            if (after != null) after.run();
        });
    }

    /** All rules, the phone's and the budget's; touching one offers to change its payee or delete it. */
    static void manage(final Activity activity, final Runnable after) {
        final List<PayeeRules.Rule> rules = new ArrayList<>(load(activity));
        rules.addAll(BudgetPayeeRules.load(activity));
        if (rules.isEmpty()) {
            Toast.makeText(activity, tr("No rules.", "Brak reguł."), Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[rules.size()];
        for (int i = 0; i < rules.size(); i++) items[i] = AlertMappings.describe(rules.get(i))
            + (rules.get(i).budget ? tr("  (budget)", "  (budżet)") : "");
        new AlertDialog.Builder(activity).setTitle(tr("Payee rules (tap to change or remove)", "Reguły płatników (dotknij, aby zmienić lub usunąć)"))
            .setItems(items, (d, which) -> actions(activity, rules.get(which), after))
            .setNegativeButton(tr("Close", "Zamknij"), null).show();
    }

    /** One rule: change its payee or remove it (a budget rule for YNAB 4 and all devices). */
    static void actions(final Activity activity, final PayeeRules.Rule r, final Runnable after) {
        String message = tr("Remove the rule “", "Usunąć regułę „") + r.pattern + " → " + r.payee
            + tr("”? Saved transactions will not change.", "”? Zapisane transakcje się nie zmienią.")
            + (r.budget ? tr(" It is removed from the budget, for YNAB 4 and all devices.", " Zniknie z budżetu, w YNAB 4 i na wszystkich urządzeniach.") : "");
        new AlertDialog.Builder(activity).setMessage(message)
            .setPositiveButton(tr("Remove", "Usuń"), (x, y) -> {
                if (r.budget) {
                    try {
                        PayeeConditionsOut.save(activity, r.id, r.pattern, r.payee, r.operator, true);
                    } catch (Exception refused) {
                        Toast.makeText(activity, refused.getMessage(), Toast.LENGTH_LONG).show();
                        return;
                    }
                } else {
                    save(activity, PayeeRules.remove(load(activity), r.pattern));
                }
                if (after != null) after.run();
            }).setNeutralButton(tr("Change payee…", "Zmień płatnika…"), (x, y) -> changePayee(activity, r, after))
            .setNegativeButton(tr("Cancel", "Anuluj"), null).show();
    }
}
