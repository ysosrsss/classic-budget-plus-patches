package org.classicbudget.patch;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The payees' rename conditions of YNAB 4 desktop ("rename rules": when an imported name is X, use this payee).
 * They live in the budget and sync like everything else, but the original Android app drops them: payeeTable has no
 * place for them. Each condition is its own entity ("payeeStringCondition", own version, parentPayeeId), nested in its
 * payee in Budget.yfull and in payee items of .ydiff files, or an item of its own. The files pass through
 * BudgetNotes (import tee and rebuild); here every condition keeps its newest version. Rules written on the phone
 * go out through PayeeConditionsOut.
 */
final class BudgetPayeeRules {
    static final String TABLE = "CREATE TABLE IF NOT EXISTS payeeConditions(id TEXT PRIMARY KEY, payee TEXT NOT NULL, version TEXT NOT NULL,"
        + " knowledge TEXT NOT NULL, operator TEXT, operand TEXT, tombstone INTEGER NOT NULL)";
    static final String CONDITION = "payeeStringCondition";

    private BudgetPayeeRules() {
    }

    /** One item of a file: a payee with nested conditions, or a condition. knowledge: what the file's writer knew. */
    static void note(SQLiteDatabase db, JSONObject item, String knowledge) {
        String type = item.optString("entityType");
        if (CONDITION.equals(type)) {
            condition(db, item, knowledge, item.optString("parentPayeeId", ""));
        } else if ("payee".equals(type)) {
            JSONArray nested = item.optJSONArray("renameConditions");
            if (nested == null) return;
            String payee = item.optString("entityId", "");
            for (int i = 0; i < nested.length(); i++) {
                JSONObject c = nested.optJSONObject(i);
                if (c != null) condition(db, c, knowledge, c.optString("parentPayeeId", payee));
            }
        }
    }

    private static void condition(SQLiteDatabase db, JSONObject c, String knowledge, String payee) {
        String id = c.optString("entityId", "");
        String version = c.optString("entityVersion", "");
        if (id.isEmpty() || version.isEmpty() || payee.isEmpty()) return;
        try (Cursor old = db.rawQuery("SELECT version, knowledge FROM payeeConditions WHERE id=?", new String[]{id})) {
            if (old.moveToFirst()) {
                String oldVersion = old.getString(0);
                if (oldVersion.equals(version)) return;
                // Older than what is stored (the stored writer knew this version): keep the stored one. Otherwise
                // newer, or made at the same time on another device: the one read last wins, as files arrive in order.
                if (knows(old.getString(1), version) && !knows(knowledge, oldVersion)) return;
            }
        }
        ContentValues row = new ContentValues();
        row.put("id", id);
        row.put("payee", payee);
        row.put("version", version);
        row.put("knowledge", knowledge == null ? "" : knowledge);
        row.put("operator", c.optString("operator", ""));
        row.put("operand", c.optString("operand", ""));
        row.put("tombstone", c.optBoolean("isTombstone", false) ? 1 : 0);
        db.insertWithOnConflict("payeeConditions", null, row, SQLiteDatabase.CONFLICT_REPLACE);
    }

    /** "A-12,B-3" knows "B-3" (and "B-2"), not "B-4" or "C-1". */
    static boolean knows(String knowledge, String version) {
        int dash = version == null ? -1 : version.lastIndexOf('-');
        if (knowledge == null || dash <= 0) return false;
        String device = version.substring(0, dash);
        long counter;
        try { counter = Long.parseLong(version.substring(dash + 1)); } catch (NumberFormatException bad) { return false; }
        for (String part : knowledge.split(",")) {
            int d = part.lastIndexOf('-');
            if (d <= 0 || !part.substring(0, d).trim().equals(device)) continue;
            try { return Long.parseLong(part.substring(d + 1).trim()) >= counter; } catch (NumberFormatException bad) { return false; }
        }
        return false;
    }

    /** Operators of YNAB 4 desktop; others are left out. */
    static String operator(String ynab) {
        if ("Is".equalsIgnoreCase(ynab)) return PayeeRules.IS;
        if ("Contains".equalsIgnoreCase(ynab)) return PayeeRules.CONTAINS;
        if ("StartsWith".equalsIgnoreCase(ynab) || "Starts with".equalsIgnoreCase(ynab)) return PayeeRules.STARTS;
        if ("EndsWith".equalsIgnoreCase(ynab) || "Ends with".equalsIgnoreCase(ynab)) return PayeeRules.ENDS;
        return null;
    }

    /** Live conditions of the open budget's existing payees, as payee rules. Empty when nothing is known. */
    static List<PayeeRules.Rule> load(Context context) {
        List<PayeeRules.Rule> out = new ArrayList<>();
        try {
            File budget = ReportData.database(context);
            if (budget == null) return out;
            List<String[]> conditions = new ArrayList<>();
            try (Cursor c = BudgetNotes.db(context).rawQuery(
                "SELECT payee, operator, operand, id FROM payeeConditions WHERE tombstone=0 AND operand<>''", null)) {
                while (c.moveToNext()) conditions.add(new String[]{c.getString(0), c.getString(1), c.getString(2), c.getString(3)});
            }
            if (conditions.isEmpty()) return out;
            Map<String, String> names = new HashMap<>();
            SQLiteDatabase db = SQLiteDatabase.openDatabase(budget.getPath(), null, SQLiteDatabase.OPEN_READONLY);
            try (Cursor c = db.rawQuery("SELECT guid, name FROM payeeTable WHERE deleted=0 AND name IS NOT NULL AND name<>''", null)) {
                while (c.moveToNext()) names.put(c.getString(0), c.getString(1));
            } finally {
                db.close();
            }
            for (String[] c : conditions) {
                String name = names.get(c[0]);
                String operator = operator(c[1]);
                if (name == null || operator == null || PayeeRules.normalize(c[2]).isEmpty()) continue;
                PayeeRules.Rule rule = new PayeeRules.Rule(c[2], name, operator, true);
                rule.id = c[3];
                out.add(rule);
            }
        } catch (Exception unreadable) {
            // The budget's rules are an extra: without them the phone's own rules still apply.
            android.util.Log.w("ClassicBudgetPlus", "BudgetPayeeRules.load", unreadable);
        }
        return out;
    }
}
