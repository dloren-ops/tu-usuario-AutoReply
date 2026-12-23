package com.autoreply.bot.ui.groups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autoreply.bot.domain.model.GroupCategory
import com.autoreply.bot.domain.model.KnownGroup
import com.autoreply.bot.ui.util.TimeFormat

/**
 * Pestaña "Grupos": organiza cada grupo detectado en Clientes finales,
 * Mayoristas o No enviar. Las reglas pueden aplicarse por categoria, y los
 * grupos "No enviar" nunca reciben respuestas.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupsScreen(
    viewModel: GroupsViewModel,
    modifier: Modifier = Modifier
) {
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val replyToGroups by viewModel.replyToGroups.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf<GroupCategory?>(null) }
    var search by rememberSaveable { mutableStateOf("") }

    val counts = remember(groups) { groups.groupingBy { it.category }.eachCount() }
    val visible = remember(groups, filter, search) {
        groups
            .filter { filter == null || it.category == filter }
            .filter { search.isBlank() || it.groupName.contains(search.trim(), ignoreCase = true) }
            .sortedBy { it.groupName.lowercase() }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Grupos", style = MaterialTheme.typography.titleLarge)
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Responder en grupos", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (replyToGroups) "Encendido: las reglas pueden responder en grupos."
                                else "Apagado: no se responde en ningun grupo.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = replyToGroups, onCheckedChange = viewModel::setReplyToGroups)
                    }
                }
                Text(
                    "Marca cada grupo como Clientes finales, Mayoristas o No enviar. " +
                        "En cada regla eliges a que categorias responde. A los grupos " +
                        "\"No enviar\" nunca se les manda nada. Debajo de cada grupo " +
                        "aparece si se respondio su ultimo mensaje o por que no.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = filter == null,
                        onClick = { filter = null },
                        label = { Text("Todos (${groups.size})") }
                    )
                    GroupCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = filter == cat,
                            onClick = { filter = if (filter == cat) null else cat },
                            label = { Text("${cat.label} (${counts[cat] ?: 0})") }
                        )
                    }
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Buscar grupo") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (visible.isEmpty()) {
            item {
                Text(
                    if (groups.isEmpty()) {
                        "Aun no se han detectado grupos. Un grupo aparece aqui cuando llega " +
                            "un mensaje suyo con la notificacion visible (los grupos silenciados " +
                            "en WhatsApp no muestran notificacion)."
                    } else {
                        "No hay grupos con este filtro."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        items(visible, key = { it.id }) { group ->
            GroupItem(group = group, onCategory = { viewModel.setCategory(group, it) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupItem(group: KnownGroup, onCategory: (GroupCategory) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = categoryColor(group.category))
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(group.groupName, style = MaterialTheme.typography.titleSmall)
            Text(
                "Ultimo mensaje: ${TimeFormat.formatTimestamp(group.lastSeenAt)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // Que paso con el ultimo mensaje: respondido o por que no.
            group.lastStatus?.let { status ->
                val replied = status.startsWith("Respondido")
                Text(
                    "${TimeFormat.formatTimestamp(group.lastStatusAt)}: $status",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (replied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(GroupCategory.FINAL_CLIENT, GroupCategory.WHOLESALE, GroupCategory.DO_NOT_SEND)
                    .forEach { cat ->
                        val selected = group.category == cat
                        FilterChip(
                            selected = selected,
                            // Tocar la categoria ya elegida la quita (vuelve a "Sin clasificar").
                            onClick = { onCategory(if (selected) GroupCategory.NONE else cat) },
                            label = { Text(cat.label) },
                            colors = if (cat == GroupCategory.DO_NOT_SEND) {
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.errorContainer
                                )
                            } else {
                                FilterChipDefaults.filterChipColors()
                            }
                        )
                    }
            }
        }
    }
}

@Composable
private fun categoryColor(category: GroupCategory): Color = when (category) {
    GroupCategory.DO_NOT_SEND -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
    GroupCategory.NONE -> MaterialTheme.colorScheme.surfaceVariant
    else -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
}
