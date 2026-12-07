package app.classicbudget.patches.plus

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode

private const val CORE = "Lcom/youneedabudget/ynab/core"
private const val OUT = "Lorg/classicbudget/patch/PayeeConditionsOut;"
private const val ITEM = "$CORE/backend/h\$e;"

/**
 * Rename rules saved on the phone go out with the original diff export (see PayeeConditionsOut):
 * the item list gets them, the Gson serializer adds their fields, and the "mark as synced" step leaves them out.
 */
internal val exportPayeeConditions = bytecodePatch {
    extendWith("extensions/extension.mpe")
    execute {
        val exporter = mutableClassDefBy("$CORE/backend/e;")
        // e(f): ArrayList of all unsynced items -> array; append ours before it is returned.
        // No label targets this return (straight-line method), so code inserted before it always runs.
        val items = exporter.methods.single {
            it.name == "e" && it.parameterTypes.toList() == listOf("$CORE/c/f;") && it.returnType == "[$ITEM"
        }
        val itemsEnd = items.implementation!!.instructions.indexOfLast { it.opcode == Opcode.RETURN_OBJECT }
        items.addInstructions(itemsEnd, """
            invoke-static {v0, p1}, $OUT->append(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
            move-result-object v0
            check-cast v0, [$ITEM
        """)
        // a(f, items): marks every item synced=1 by its entityType's table; ours have none (NPE). First instruction.
        val synced = exporter.methods.single {
            it.name == "a" && it.parameterTypes.toList() == listOf("$CORE/c/f;", "[$ITEM") && it.returnType == "V"
        }
        synced.addInstructions(0, """
            invoke-static {p1, p2}, $OUT->sent(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
            move-result-object p2
            check-cast p2, [$ITEM
        """)
        // Gson serializer: the bridge method has no labels; the typed one jumps to its return from many branches.
        val bridge = mutableClassDefBy("$CORE/backend/e\$a;").methods.single {
            it.name == "a" && it.parameterTypes.firstOrNull() == "Ljava/lang/Object;" && it.returnType == "Lcom/d/a/l;"
        }
        val bridgeEnd = bridge.implementation!!.instructions.indexOfLast { it.opcode == Opcode.RETURN_OBJECT }
        bridge.addInstructions(bridgeEnd, """
            invoke-static {p1, v0}, $OUT->serialize(Ljava/lang/Object;Ljava/lang/Object;)V
        """)
    }
}
