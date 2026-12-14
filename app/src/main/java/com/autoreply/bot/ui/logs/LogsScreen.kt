package com.autoreply.bot.ui.logs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autoreply.bot.domain.model.ReplyLog
import com.autoreply.bot.service.NotificationDiagnostics
import com.autoreply.bot.ui.util.TimeFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(
    viewModel: LogsViewModel,
    modifier: Modifier = Modifier
) {
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val received by NotificationDiagnostics.entries.collectAsStateWithLifecycle()
    // 0 = respuestas enviadas, 1 = notificaciones recibidas (diagnostico).
    var tab by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Registro") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimary
                ),
                actions = {
                    IconButton(onClick = {
                        if (tab == 0) viewModel.clear() else NotificationDiagnostics.clear()
                    }) {
                        Icon(Icons.Default.Delete, contentDescription = "Borrar registro")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Respuestas") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Notificaciones") })
            }
            if (tab == 0) {
                if (logs.isEmpty()) {
                    EmptyText("Aun no se han enviado respuestas.")
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(logs, key = { it.id }) { log -> LogItem(log) }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Text(
                            "Las ultimas notificaciones que recibio la app (de cualquier app) y que " +
                                "hizo con cada una. Si llega un mensaje a un grupo y aqui no aparece, " +
                                "la notificacion no le llego a la app. Se borra al cerrar la app.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (received.isEmpty()) {
                        item { Text("Aun no ha llegado ninguna notificacion.", style = MaterialTheme.typography.bodyMedium) }
                    }
                    items(received, key = { it.id }) { entry -> ReceivedItem(entry) }
                }
            }
        }
    }
}

@Composable
private fun EmptyText(text: String) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ReceivedItem(entry: NotificationDiagnostics.Entry) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (entry.isSummary) {
                // El "resumen" que WhatsApp pone encima de sus notificaciones
                // (titulo "WA Business" / "WhatsApp"): no es un chat ni un grupo.
                Text(
                    "Resumen de WhatsApp (no es un chat)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "${TimeFormat.formatTimestamp(entry.time)} - Es el aviso general que agrupa los " +
                        "chats; cada mensaje llega aparte con el nombre de su grupo.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                ReceivedDetails(entry)
            }
        }
    }
}

@Composable
private fun ReceivedDetails(entry: NotificationDiagnostics.Entry) {
    Text(entry.title.ifBlank { "(sin titulo)" }, style = MaterialTheme.typography.titleSmall)
    Text(
        "${TimeFormat.formatTimestamp(entry.time)} - ${entry.packageName}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val flag = when (entry.groupFlag) {
        true -> "si"
        false -> "no"
        null -> "no la manda"
    }
    Text(
        "Grupo: ${if (entry.isGroup) "SI" else "no"} (marca de la app: $flag)" +
            (entry.conversationTitle?.let { " - Conversacion: $it" } ?: ""),
        style = MaterialTheme.typography.bodySmall
    )
    Text(
        "Opcion Responder: ${if (entry.hasReplyAction) "si" else "NO"} - Id: ${entry.ids}",
        style = MaterialTheme.typography.bodySmall
    )
    Text(
        entry.result,
        style = MaterialTheme.typography.bodySmall,
        color = if (entry.result.startsWith("Respondido")) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.error
        }
    )
}

@Composable
private fun LogItem(log: ReplyLog) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                "${log.sender.ifBlank { "Desconocido" }} - ${log.appLabel}",
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                "Recibido: ${log.incomingMessage}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "Respuesta: ${log.replyText}",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                TimeFormat.formatTimestamp(log.timestamp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
