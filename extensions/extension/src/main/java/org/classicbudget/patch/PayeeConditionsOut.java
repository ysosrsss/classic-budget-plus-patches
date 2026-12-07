package org.classicbudget.patch;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.json.JSONObject;

/**
 * Rename rules written on the phone into the budget, so YNAB 4 desktop and other phones use them too.
 *
 * A rule is a "payeeStringCondition" of YNAB 4: its own entity with a version, a parentPayeeId, an operator and an
 * operand. The original Android app has no table for it, so a saved rule waits in cbPayeeConditionOut (in the
 * budget's own database: the version is allocated in the same transaction by the original counter, which also
 * moves the version vector). The original DiffExporter then sends it with everything else:
 * - append(): its item list gets our rows that are not sent yet;
 * - serialize(): Gson's output of such an item gets operator, operand, parentPayeeId and isTombstone;
 * - sent(): before the original marks items as synced (it knows only its own tables), our items are taken out of
 *   the list and marked sent here, in the same transaction as the original's after the file was written.
 */
public final class PayeeConditionsOut {
    static final String TABLE = "CREATE TABLE IF NOT EXISTS cbPayeeConditionOut(id TEXT PRIMARY KEY, payee TEXT NOT NULL,"
        + " version TEXT NOT NULL, operator TEXT NOT NULL, operand TEXT NOT NULL, tombstone INTEGER NOT NULL, sent INTEGER NOT NULL)";
    private static final String C = "com.youneedabudget.ynab.core.";
    /** YNAB 4 names of the operators, by PayeeRules constant. */
    static String ynab(String operator) {
        if (PayeeRules.IS.equals(operator)) return "Is";
        if (PayeeRules.STARTS.equals(operator)) return "StartsWith";
        if (PayeeRules.ENDS.equals(operator)) return "EndsWith";
        return "Contains";
    }

    /** Items made by append() in this export, with their extra fields: operator, operand, payee, tombstone. */
    private static final Map<Object, String[]> PENDING = Collections.synchronizedMap(new WeakHashMap<Object, String[]>());

    private PayeeConditionsOut() {
    }

    private static boolean exists(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='cbPayeeConditionOut'", null)) {
            return c.moveToFirst();
        }
    }

    private static void field(Object item, String name, Object value) throws Exception {
        Field f = item.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(item, value);
    }

    /** Hook at the end of DiffExporter.e(f): the items to export, plus our unsent rules. Never fails the export. */
    public static Object append(Object items, Object adapter) {
        try {
            SQLiteDatabase db = (SQLiteDatabase) BankImportStore.no(adapter, "c");
            if (!exists(db)) return items;
            List<Object> extra = new ArrayList<>();
            Class<?> type = items.getClass().getComponentType();
            Constructor<?> make = type.getDeclaredConstructor();
            make.setAccessible(true);
            try (Cursor c = db.rawQuery("SELECT id, payee, version, operator, operand, tombstone FROM cbPayeeConditionOut WHERE sent=0", null)) {
                while (c.moveToNext()) {
                    Object item = make.newInstance();
                    field(item, "entityType", BudgetPayeeRules.CONDITION);
                    field(item, "entityId", c.getString(0));
                    field(item, "entityVersion", c.getString(2));
                    field(item, "parentPayeeId", c.getString(1));
                    field(item, "isTombstone", c.getInt(5) != 0);
                    PENDING.put(item, new String[]{c.getString(3), c.getString(4), c.getString(1), c.getInt(5) != 0 ? "1" : "0"});
                    extra.add(item);
                }
            }
            if (extra.isEmpty()) return items;
            int n = Array.getLength(items);
            Object out = Array.newInstance(type, n + extra.size());
            for (int i = 0; i < n; i++) Array.set(out, i, Array.get(items, i));
            for (int i = 0; i < extra.size(); i++) Array.set(out, n + i, extra.get(i));
            return out;
        } catch (Throwable broken) {
            DavProvider.diagnostic(broken);
            return items;
        }
    }

    /** Hook at the end of the exporter's Gson serializer (bridge method): fields the original does not know. */
    public static void serialize(Object item, Object json) {
        String[] extra = PENDING.get(item);
        if (extra == null || json == null) return;
        try {
            java.lang.reflect.Method text = json.getClass().getMethod("a", String.class, String.class);
            java.lang.reflect.Method flag = json.getClass().getMethod("a", String.class, Boolean.class);
            text.invoke(json, "operator", extra[0]);
            text.invoke(json, "operand", extra[1]);
            text.invoke(json, "parentPayeeId", extra[2]);
            flag.invoke(json, "isTombstone", "1".equals(extra[3]));
        } catch (Throwable broken) {
            DavProvider.diagnostic(broken);
        }
    }

    /**
     * Hook at the start of DiffExporter's "mark as synced" (after the file was written): our items are marked sent
     * here and left out, the original would not find a table for them. A rule changed again meanwhile has a newer
     * version and stays unsent.
     */
    public static Object sent(Object adapter, Object items) {
        try {
            int n = Array.getLength(items);
            List<Object> keep = new ArrayList<>();
            SQLiteDatabase db = null;
            for (int i = 0; i < n; i++) {
                Object item = Array.get(items, i);
                String[] extra = PENDING.remove(item);
                if (extra == null) {
                    keep.add(item);
                    continue;
                }
                if (db == null) db = (SQLiteDatabase) BankImportStore.no(adapter, "c");
                Field id = item.getClass().getDeclaredField("entityId");
                Field version = item.getClass().getDeclaredField("entityVersion");
                id.setAccessible(true);
                version.setAccessible(true);
                ContentValues done = new ContentValues();
                done.put("sent", 1);
                db.update("cbPayeeConditionOut", done, "id=? AND version=?", new String[]{(String) id.get(item), (String) version.get(item)});
            }
            if (keep.size() == n) return items;
            Object out = Array.newInstance(items.getClass().getComponentType(), keep.size());
            for (int i = 0; i < keep.size(); i++) Array.set(out, i, keep.get(i));
            return out;
        } catch (Throwable broken) {
            DavProvider.diagnostic(broken);
            return items;
        }
    }

    /** Rules not sent yet (shown in sync status). */
    static int unsent(SQLiteDatabase db) {
        if (!exists(db)) return 0;
        try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM cbPayeeConditionOut WHERE sent=0", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /**
     * Saves a rule into the open budget: pattern (operand) → existing payee. id: the condition to change or remove,
     * null for a new one. Returns the condition's id. Throws with a message for the person.
     */
    static String save(Context context, final String id, final String pattern, final String payeeName, final String operator,
                       final boolean remove) throws Exception {
        final BankImportStore store = BankImportStore.open(context);
        if (!store.writable()) {
            throw new Exception(PlusLang.tr("Saving rules into this budget is off (only TEST/COPY budgets, or allow the real budget in Plus settings).",
                "Zapis reguł do tego budżetu jest wyłączony (tylko budżety TEST/COPY albo zezwól na prawdziwy budżet w ustawieniach Plus)."));
        }
        String payee = null;
        if (!remove) {
            try (Cursor c = store.db.rawQuery("SELECT guid FROM payeeTable WHERE deleted=0 AND name=? AND guid IS NOT NULL", new String[]{payeeName})) {
                if (c.moveToFirst()) payee = c.getString(0);
            }
            if (payee == null) {
                throw new Exception(PlusLang.tr("“" + payeeName + "” is not a payee of the budget yet. Choose an existing payee, or keep the rule on this phone.",
                    "„" + payeeName + "” nie jest jeszcze płatnikiem w budżecie. Wybierz istniejącego płatnika albo zapisz regułę tylko na tym telefonie."));
            }
        } else {
            payee = existingPayee(context, id);
            if (payee == null) throw new Exception(PlusLang.tr("This rule is no longer in the budget.", "Tej reguły nie ma już w budżecie."));
        }
        final String parent = payee;
        final String[] result = new String[2];
        final Exception[] error = new Exception[1];
        Runnable operation = () -> {
            try {
                store.db.execSQL(TABLE);
                Object knowledge = BankImportStore.no(store.budget, "e");
                result[0] = id != null ? id : (String) BankImportStore.no(knowledge, "e");
                result[1] = (String) BankImportStore.no(knowledge, "f");
                ContentValues row = new ContentValues();
                row.put("id", result[0]);
                row.put("payee", parent);
                row.put("version", result[1]);
                row.put("operator", ynab(operator));
                row.put("operand", pattern == null ? "" : pattern);
                row.put("tombstone", remove ? 1 : 0);
                row.put("sent", 0);
                store.db.insertWithOnConflict("cbPayeeConditionOut", null, row, SQLiteDatabase.CONFLICT_REPLACE);
            } catch (Exception problem) {
                error[0] = problem;
                throw new RuntimeException(problem);
            }
        };
        try {
            BankImportStore.call(store.adapter, "a", new Class<?>[]{Runnable.class}, operation);
        } catch (Exception failed) {
            throw error[0] != null ? error[0] : failed;
        }
        // Known here at once, before the diff goes round (matching, lists).
        JSONObject item = new JSONObject();
        item.put("entityType", BudgetPayeeRules.CONDITION);
        item.put("entityId", result[0]);
        item.put("entityVersion", result[1]);
        item.put("parentPayeeId", parent);
        item.put("operator", ynab(operator));
        item.put("operand", pattern == null ? "" : pattern);
        item.put("isTombstone", remove);
        BudgetPayeeRules.note(BudgetNotes.db(context), item, result[1]);
        store.queueSync();
        return result[0];
    }

    private static String existingPayee(Context context, String id) {
        if (id == null) return null;
        try (Cursor c = BudgetNotes.db(context).rawQuery("SELECT payee FROM payeeConditions WHERE id=?", new String[]{id})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }
}
