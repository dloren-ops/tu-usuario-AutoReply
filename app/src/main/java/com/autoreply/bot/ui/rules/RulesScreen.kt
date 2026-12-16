package com.autoreply.bot.ui.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autoreply.bot.domain.model.KnownGroup
import com.autoreply.bot.domain.model.ReplyFrequency
import com.autoreply.bot.domain.model.ReplyScope
import com.autoreply.bot.domain.model.Rule

/** Texto corto que resume alcance y frecuencia de una regla. */
private fun ruleScopeFrequencyLabel(rule: Rule): String {
    val scope = when (rule.scope) {
        ReplyScope.ALL -> "Todos"
        ReplyScope.GROUPS_ONLY -> "Solo grupos"
        ReplyScope.INDIVIDUAL_ONLY -> "Solo individuales"
    }
    val freq = when (rule.frequency) {
        ReplyFrequency.ONCE -> "una vez (hasta reactivar)"
        ReplyFrequency.EVERY_HOURS -> "cada ${rule.everyHours}h"
    }
    val cats = if (rule.allowedCategories.isEmpty()) "" else
        " - " + rule.allowedCategories.sortedBy { it.ordinal }.joinToString(", ") { it.label.lowercase() }
    return "$scope - $freq$cats"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesScreen(
    viewModel: RulesViewModel,
    modifier: Modifier = Modifier
) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val knownGroups by viewModel.knownGroups.collectAsStateWithLifecycle()
    val replyToGroups by viewModel.replyToGroups.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Rule?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        floatingActionButton = {
            FloatingActionButton(onClick = {
                editing = null
                showEditor = true
            }) {
                Icon(Icons.Default.Add, contentDescription = "Agregar regla")
            }
        }
    ) { padding ->
        if (rules.isEmpty()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "No hay reglas todavia.\nPulsa + para crear tu primera respuesta automatica.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(rules, key = { it.id }) { rule ->
                    RuleItem(
                        rule = rule,
                        onClick = {
                            editing = rule
                            showEditor = true
                        },
                        onToggle = { viewModel.toggleEnabled(rule, it) },
                        onDelete = { viewModel.delete(rule) }
                    )
                }
            }
        }
    }

    if (showEditor) {
        RuleEditorDialog(
            initial = editing,
            knownGroups = knownGroups,
            groupsEnabled = replyToGroups,
            onEnableGroups = viewModel::enableGroups,
            onDismiss = { showEditor = false },
            onSave = {
                viewModel.save(it)
                showEditor = false
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleItem(
    rule: Rule,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit
) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                if (rule.title.isNotBlank()) {
                    Text(
                        text = rule.title,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Palabra: ${rule.keyword.ifBlank { "(cualquier mensaje)" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = rule.keyword.ifBlank { "(cualquier mensaje)" },
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Text(
                    text = "${rule.matchType.label}  ->  ${rule.response}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
                Text(
                    text = ruleScopeFrequencyLabel(rule),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Switch(checked = rule.enabled, onCheckedChange = onToggle)
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Eliminar")
            }
        }
    }
}
