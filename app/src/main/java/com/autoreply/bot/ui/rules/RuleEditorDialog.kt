package com.autoreply.bot.ui.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import com.autoreply.bot.domain.model.GroupCategory
import com.autoreply.bot.domain.model.KnownGroup
import com.autoreply.bot.domain.model.MatchType
import com.autoreply.bot.domain.model.ReplyFrequency
import com.autoreply.bot.domain.model.ReplyScope
import com.autoreply.bot.domain.model.Rule

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RuleEditorDialog(
    initial: Rule?,
    knownGroups: List<KnownGroup>,
    groupsEnabled: Boolean = true,
    onEnableGroups: () -> Unit = {},
    onDismiss: () -> Unit,
    onSave: (Rule) -> Unit
) {
    var keyword by remember { mutableStateOf(initial?.keyword ?: "") }
    var response by remember { mutableStateOf(initial?.response ?: "") }
    var title by remember { mutableStateOf(initial?.title ?: "") }
    var matchType by remember { mutableStateOf(initial?.matchType ?: MatchType.CONTAINS) }
    var scope by remember { mutableStateOf(initial?.scope ?: ReplyScope.ALL) }
    var frequency by remember { mutableStateOf(initial?.frequency ?: ReplyFrequency.DEFAULT) }
    var everyHours by remember { mutableStateOf((initial?.everyHours ?: 24).toString()) }
    var selectedGroupIds by remember { mutableStateOf(initial?.allowedGroupIds ?: emptySet()) }
    var selectedCategories by remember { mutableStateOf(initial?.allowedCategories ?: emptySet()) }

    val hoursValid = frequency != ReplyFrequency.EVERY_HOURS ||
        (everyHours.toIntOrNull()?.let { it in 1..720 } == true)
    val isValid = response.isNotBlank() &&
        (matchType == MatchType.ANY || keyword.isNotBlank()) &&
        hoursValid

    // Determine if groups come from multiple apps (to show packageName hint)
    val multipleApps = remember(knownGroups) {
        knownGroups.map { it.packageName }.distinct().size > 1
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Nueva regla" else "Editar regla") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Nombre de la regla (opcional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Tipo de coincidencia")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MatchType.entries.forEach { type ->
                        FilterChip(
                            selected = matchType == type,
                            onClick = { matchType = type },
                            label = { Text(type.label) }
                        )
                    }
                }

                if (matchType != MatchType.ANY) {
                    OutlinedTextField(
                        value = keyword,
                        onValueChange = { keyword = it },
                        label = { Text("Palabra clave") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = response,
                    onValueChange = { response = it },
                    label = { Text("Respuesta") },
                    modifier = Modifier.fillMaxWidth()
                )

                // --- Alcance: a que conversaciones aplica ---
                Text("Aplicar a")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReplyScope.entries.forEach { sc ->
                        FilterChip(
                            selected = scope == sc,
                            onClick = {
                                scope = sc
                                // Clear group selection when switching to INDIVIDUAL_ONLY
                                if (sc == ReplyScope.INDIVIDUAL_ONLY) {
                                    selectedGroupIds = emptySet()
                                    selectedCategories = emptySet()
                                }
                            },
                            label = { Text(sc.label) }
                        )
                    }
                }

                // --- Group selection section (visible for ALL or GROUPS_ONLY) ---
                if (scope == ReplyScope.ALL || scope == ReplyScope.GROUPS_ONLY) {
                    if (!groupsEnabled) {
                        Text(
                            text = "Ojo: las respuestas en grupos estan apagadas. " +
                                "Mientras sigan apagadas, esta regla no respondera en ningun grupo.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        TextButton(onClick = onEnableGroups) {
                            Text("Activar respuestas en grupos")
                        }
                    }
                    Text(
                        text = "¿En qué grupos responde?",
                        style = MaterialTheme.typography.titleSmall
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // "Todos": sin categorias ni grupos sueltos = todos los grupos.
                        FilterChip(
                            selected = selectedCategories.isEmpty() && selectedGroupIds.isEmpty(),
                            onClick = {
                                selectedCategories = emptySet()
                                selectedGroupIds = emptySet()
                            },
                            label = { Text("Todos") }
                        )
                        GroupCategory.forRules.forEach { cat ->
                            FilterChip(
                                selected = cat in selectedCategories,
                                onClick = {
                                    selectedCategories = if (cat in selectedCategories) {
                                        selectedCategories - cat
                                    } else {
                                        selectedCategories + cat
                                    }
                                },
                                label = { Text(cat.label) }
                            )
                        }
                    }
                    Text(
                        text = "Los grupos se clasifican en la pestaña Grupos. " +
                            "A los grupos \"No enviar\" nunca se les responde.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // Resumen: en cuantos de los grupos detectados respondera.
                    val sendable = knownGroups.filter { it.category != GroupCategory.DO_NOT_SEND }
                    val covered = if (selectedCategories.isEmpty() && selectedGroupIds.isEmpty()) {
                        sendable.size
                    } else {
                        sendable.count { it.category in selectedCategories || it.id in selectedGroupIds }
                    }
                    if (knownGroups.isNotEmpty()) {
                        Text(
                            text = if (selectedCategories.isEmpty() && selectedGroupIds.isEmpty()) {
                                "Respondera en todos los grupos ($covered)."
                            } else {
                                "Respondera en $covered de ${sendable.size} grupos."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Text(
                        text = "Grupos",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "Los de la categoria elegida se marcan solos. " +
                            "Puedes marcar ademas otros grupos sueltos.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (knownGroups.isEmpty()) {
                        Text(
                            text = "Aun no se han detectado grupos. Un grupo aparece aqui cuando " +
                                "llega un mensaje suyo con la notificacion visible (si el grupo esta " +
                                "silenciado en WhatsApp, no llega notificacion y no se puede detectar).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 200.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            knownGroups.forEach { group ->
                                // Marcado por su categoria: se muestra con chulito y no se
                                // puede quitar uno por uno (se quita desmarcando la categoria).
                                val byCategory = group.category in selectedCategories
                                val blocked = group.category == GroupCategory.DO_NOT_SEND
                                val isChecked = !blocked && (byCategory || selectedGroupIds.contains(group.id))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        enabled = !byCategory && !blocked,
                                        onCheckedChange = { checked ->
                                            selectedGroupIds = if (checked) {
                                                selectedGroupIds + group.id
                                            } else {
                                                selectedGroupIds - group.id
                                            }
                                        }
                                    )
                                    Column(modifier = Modifier.padding(start = 4.dp)) {
                                        Text(
                                            text = group.groupName,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        if (group.category != GroupCategory.NONE) {
                                            Text(
                                                text = when {
                                                    blocked -> "No enviar: nunca se le responde"
                                                    byCategory -> "${group.category.label} (incluido por la categoria)"
                                                    else -> group.category.label
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        if (group.communityParent != null) {
                                            Text(
                                                text = "Comunidad: ${group.communityParent}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (multipleApps) {
                                            Text(
                                                text = group.packageName,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // --- Frecuencia: cuantas veces responder por conversacion ---
                Text("Frecuencia de respuesta")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReplyFrequency.entries.forEach { f ->
                        FilterChip(
                            selected = frequency == f,
                            onClick = { frequency = f },
                            label = { Text(f.label) }
                        )
                    }
                }

                if (frequency == ReplyFrequency.EVERY_HOURS) {
                    OutlinedTextField(
                        value = everyHours,
                        onValueChange = { everyHours = it.filter { c -> c.isDigit() }.take(3) },
                        label = { Text("Cada cuantas horas (1-720)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (frequency == ReplyFrequency.ONCE) {
                    Text(
                        "Respondera una sola vez a cada chat/grupo, aunque sigan " +
                            "llegando mensajes. Para que vuelva a enviar, apaga y " +
                            "prende la regla.",
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    Text(
                        "Respondera como mucho una vez cada esas horas en cada " +
                            "chat/grupo (nunca a cada mensaje).",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    "Al prender la regla, tambien contesta una vez los mensajes que " +
                        "llegaron mientras estaba apagada, si siguen en tus notificaciones " +
                        "(si ya abriste el chat o borraste la notificacion, WhatsApp no deja).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = isValid,
                onClick = {
                    val rule = (initial ?: Rule(keyword = "", response = "")).copy(
                        title = title.trim(),
                        keyword = if (matchType == MatchType.ANY) "" else keyword.trim(),
                        response = response.trim(),
                        matchType = matchType,
                        scope = scope,
                        frequency = frequency,
                        everyHours = everyHours.toIntOrNull()?.coerceIn(1, 720) ?: 24,
                        allowedGroupIds = if (scope == ReplyScope.INDIVIDUAL_ONLY) emptySet() else selectedGroupIds,
                        allowedCategories = if (scope == ReplyScope.INDIVIDUAL_ONLY) emptySet() else selectedCategories
                    )
                    onSave(rule)
                }
            ) { Text("Guardar") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}
