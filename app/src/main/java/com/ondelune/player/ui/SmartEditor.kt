package com.ondelune.player.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.store.FieldKind
import com.ondelune.player.store.Rule
import com.ondelune.player.store.RuleField
import com.ondelune.player.store.RuleOp
import com.ondelune.player.store.SmartEngine
import com.ondelune.player.store.SmartList
import com.ondelune.player.store.SmartSort
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val LIMITS = listOf(0, 25, 50, 100, 200, 500)

/** The smart-list rule editor, with a live count of matching songs. */
@Composable
fun SmartListEditor(state: AppState) {
    val ui = state.ui
    val editing = ui.smartEdit
    AnimatedVisibility(editing != null, enter = fadeIn(tween(280)), exit = fadeOut(tween(280))) {
        val skin = LocalSkin.current
        // v2.2.0 final: hold the last list through the fade-out, so Save/Delete taps then don't act on a fresh blank list.
        val held = remember { arrayOfNulls<SmartList>(1) }
        if (editing != null) held[0] = editing
        val start = remember(held[0]?.id) { held[0] ?: SmartList.blank() }
        var name by remember(start.id) { mutableStateOf(start.name) }
        var matchAll by remember(start.id) { mutableStateOf(start.matchAll) }
        val rules = remember(start.id) { start.rules.toMutableStateList() }
        // 2.14.0: the list's own limit (60 or 80 on the mood presets) joins the dial, so "Edit a copy" keeps it.
        val limits = remember(start.id) { (LIMITS + start.limit).distinct().sorted() }
        var limitIndex by remember(start.id) { mutableIntStateOf(limits.indexOf(start.limit).coerceAtLeast(0)) }
        var sort by remember(start.id) { mutableStateOf(start.sort) }
        var count by remember(start.id) { mutableStateOf<Int?>(null) } // 2.16.0: a different list starts at "Counting…"
        val exists = remember(start.id) { Store.smartLists().any { it.id == start.id } }

        fun current() = SmartList(start.id, name.trim(), matchAll, rules.toList(), limits[limitIndex], sort)

        // 2.16.0: the name never changes what matches, and the last count stays up while the new one is worked out
        // (debounced), so typing no longer blinks "Counting…".
        LaunchedEffect(matchAll, rules.toList(), limitIndex, sort, state.library) {
            delay(250)
            val lib = state.library ?: return@LaunchedEffect
            val snapshot = current()
            count = withContext(Dispatchers.Default) { SmartEngine.evaluate(snapshot, lib, Store.favourites(), Store.allStats()).size }
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xFA0A0C14), Color(0xFF040507))))
                .tap { }
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(Modifier.widthIn(max = 680.dp).fillMaxSize(), contentPadding = PaddingValues(20.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Smart list", color = skin.text, fontFamily = skin.display, fontSize = 26.sp, modifier = Modifier.weight(1f))
                        GlyphIcon(Glyph.CLOSE, skin.textDim, 18.dp) { ui.smartEdit = null }
                    }
                    FieldText(name, { name = it }, "Give it a name…", Modifier.fillMaxWidth().padding(vertical = 8.dp), fontSize = 22.sp)
                    Text(
                        when (val c = count) {
                            null -> "Counting…"
                            0 -> "No songs match yet"
                            1 -> "1 song matches"
                            else -> "$c songs match"
                        },
                        color = skin.accentBright, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmallCaps("Match", skin.textDim)
                        Chip("All rules", matchAll) { matchAll = true }
                        Chip("Any rule", !matchAll) { matchAll = false }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                itemsIndexed(rules.toList(), key = { i, r -> "$i:${r.field}" }) { i, r ->
                    RuleRow(
                        rule = r,
                        onChange = { nr -> if (i < rules.size) rules[i] = nr },
                        onRemove = { if (i < rules.size) rules.removeAt(i) },
                        pick = { title, options, selected, onPick -> ui.choice = ChoiceRequest(title, options, selected, onPick) },
                    )
                }
                item {
                    Spacer(Modifier.height(8.dp))
                    GoldButton("+ Add a rule") { rules += Rule(RuleField.GENRE, RuleOp.CONTAINS, "") }
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        RotaryDial(limits.map { if (it == 0) "No limit" else "$it" }, limitIndex) { limitIndex = it }
                        Column {
                            SmallCaps("Order", skin.textDim)
                            Chip(sort.label, true) {
                                ui.choice = ChoiceRequest("Order by", SmartSort.entries.map { it.label }, sort.ordinal) { sort = SmartSort.entries[it] }
                            }
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GoldButton("Save", filled = true) {
                            val s = current().let { if (it.name.isBlank()) it.copy(name = "Smart list") else it }
                            Store.saveSmartList(s)
                            state.toast("“${s.name}” saved")
                            ui.smartEdit = null
                        }
                        if (exists) {
                            GoldButton("Delete") {
                                Store.deleteSmartList(start.id)
                                ui.smartEdit = null
                                ui.crateStack = ui.crateStack.filterNot { it is CrateDest.SmartAt && it.list.id == start.id }
                                if ((ui.wallDest as? CrateDest.SmartAt)?.list?.id == start.id) ui.wallDest = null
                            }
                        }
                        GoldButton("Cancel") { ui.smartEdit = null }
                    }
                    Spacer(Modifier.height(40.dp))
                }
            }
        }
    }
}

@Composable
private fun RuleRow(
    rule: Rule,
    onChange: (Rule) -> Unit,
    onRemove: () -> Unit,
    pick: (String, List<String>, Int, (Int) -> Unit) -> Unit,
) {
    val skin = LocalSkin.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.03f))
            .border(1.dp, skin.accent.copy(alpha = 0.18f), RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // v2.2.0 final2: long labels ("Date added" + "not in the last (days)") pushed the remove X off a phone; the chips scroll, the X stays.
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip(rule.field.label, true) {
                val fields = RuleField.entries
                pick("Field", fields.map { it.label }, rule.field.ordinal) { idx ->
                    val f = fields[idx]
                    val op = f.operators.first()
                    val v = when (f.kind) {
                        FieldKind.CHOICE -> f.choices.first()
                        FieldKind.DAYS -> "30"
                        FieldKind.NUMBER -> when (f) {
                            RuleField.BIT_DEPTH -> "24"
                            RuleField.SAMPLE_RATE -> "96"
                            RuleField.YEAR -> "2000"
                            RuleField.DECADE -> "1970"
                            else -> "1"
                        }
                        else -> ""
                    }
                    onChange(Rule(f, op, v))
                }
            }
            Chip(rule.op.label, false) {
                val ops = rule.field.operators
                pick("Condition", ops.map { it.label }, ops.indexOf(rule.op).coerceAtLeast(0)) { idx -> onChange(rule.copy(op = ops[idx])) }
            }
            }
            GlyphIcon(Glyph.CLOSE, skin.textDim, 14.dp) { onRemove() }
        }
        when (rule.field.kind) {
            FieldKind.BOOL -> Unit
            FieldKind.CHOICE -> {
                Spacer(Modifier.height(8.dp))
                Chip(rule.value.ifBlank { "Choose…" }, true) {
                    val ch = rule.field.choices
                    pick(rule.field.label, ch, ch.indexOf(rule.value).coerceAtLeast(0)) { idx -> onChange(rule.copy(value = ch[idx])) }
                }
            }
            else -> {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val numeric = rule.field.kind == FieldKind.DAYS || rule.field.kind == FieldKind.NUMBER
                    FieldText(
                        rule.value,
                        { v -> onChange(rule.copy(value = if (numeric) v.filter { it.isDigit() } else v)) },
                        when (rule.field.kind) {
                            FieldKind.DAYS -> "Days"
                            FieldKind.NUMBER -> "A number"
                            else -> "Words"
                        },
                        Modifier.width(220.dp),
                        fontSize = 17.sp,
                        keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                    )
                }
            }
        }
    }
}

