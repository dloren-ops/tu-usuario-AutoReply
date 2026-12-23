package com.autoreply.bot.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autoreply.bot.domain.model.ReplyFrequency
import com.autoreply.bot.ui.util.TimeFormat
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onOpenAppSelection: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // --- Apps a responder ---
        Card(
            onClick = onOpenAppSelection,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Apps,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        "Apps a responder",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        if (settings.restrictToApps) {
                            "Solo ${settings.allowedPackages.size} app(s) seleccionada(s)"
                        } else {
                            "Respondiendo a todas las apps"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // --- Grupos ---
        SettingCard(title = "Chats de grupo") {
            ToggleRow(
                label = "Responder en grupos",
                checked = settings.replyToGroups,
                onCheckedChange = viewModel::setReplyToGroups
            )
            Text(
                "Si esta apagado, no se responde en ningun grupo. Los grupos se " +
                    "clasifican en la pestana Grupos.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "Los grupos silenciados en WhatsApp no muestran notificacion, " +
                    "asi que la app no los puede ver ni responder.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // --- Mensaje de ausencia ---
        SettingCard(title = "Mensaje de ausencia") {
            ToggleRow(
                label = "Responder cuando ninguna regla coincide",
                checked = settings.awayMessageEnabled,
                onCheckedChange = viewModel::setAwayEnabled
            )
            OutlinedTextField(
                value = settings.awayMessage,
                onValueChange = viewModel::setAwayMessage,
                label = { Text("Texto del mensaje") },
                modifier = Modifier.fillMaxWidth()
            )
            Text("Frecuencia en cada chat/grupo")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReplyFrequency.entries.forEach { f ->
                    FilterChip(
                        selected = settings.awayFrequency == f,
                        onClick = { viewModel.setAwayFrequency(f) },
                        label = { Text(f.label) }
                    )
                }
            }
            if (settings.awayFrequency == ReplyFrequency.EVERY_HOURS) {
                Text("Como mucho una vez cada ${settings.awayEveryHours} h por chat/grupo")
                Slider(
                    value = settings.awayEveryHours.coerceIn(1, 72).toFloat(),
                    onValueChange = { viewModel.setAwayEveryHours(it.roundToInt()) },
                    valueRange = 1f..72f,
                    steps = 70
                )
            } else {
                Text(
                    "Se envia una sola vez a cada chat/grupo. Para volver a enviarlo, " +
                        "apaga y prende el mensaje de ausencia.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // --- Varias reglas para el mismo chat ---
        SettingCard(title = "Varias reglas activas") {
            ToggleRow(
                label = "Enviar todas las reglas activas",
                checked = settings.sendAllMatching,
                onCheckedChange = viewModel::setSendAllMatching
            )
            Text(
                if (settings.sendAllMatching) {
                    "Con un solo mensaje que llegue, salen todas las reglas que ya " +
                        "toquen en ese chat, una por una y con la pausa de Anti-spam " +
                        "(abajo, minimo 10 s). Cada regla lleva su propia cuenta de horas."
                } else {
                    "Por cada mensaje que llega sale una sola regla; las demas esperan " +
                        "su turno en el siguiente mensaje de ese chat."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "WhatsApp puede bloquear un numero que manda muchos mensajes " +
                    "automaticos. Usalo solo en chats que esperan esos mensajes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // --- Anti-spam ---
        SettingCard(title = "Anti-spam") {
            Text("Tiempo minimo entre respuestas al mismo contacto: ${settings.cooldownSeconds} s")
            Slider(
                value = settings.cooldownSeconds.toFloat(),
                onValueChange = { viewModel.setCooldownSeconds(it.roundToInt()) },
                valueRange = 0f..600f,
                steps = 0
            )
        }

        // --- Horario ---
        ScheduleCard(
            enabled = settings.scheduleEnabled,
            startMinutes = settings.startMinutes,
            endMinutes = settings.endMinutes,
            activeDays = settings.activeDays,
            onEnabledChange = viewModel::setScheduleEnabled,
            onScheduleChange = viewModel::setSchedule,
            onToggleDay = viewModel::toggleDay
        )
    }
}

@Composable
private fun SettingCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ScheduleCard(
    enabled: Boolean,
    startMinutes: Int,
    endMinutes: Int,
    activeDays: Set<Int>,
    onEnabledChange: (Boolean) -> Unit,
    onScheduleChange: (Int, Int) -> Unit,
    onToggleDay: (Int) -> Unit
) {
    var pickerFor by remember { mutableStateOf<String?>(null) } // "start" | "end" | null

    SettingCard(title = "Horario de actividad") {
        ToggleRow(
            label = "Responder solo en un horario",
            checked = enabled,
            onCheckedChange = onEnabledChange
        )

        if (!enabled) {
            Text(
                "Apagado: responde a cualquier hora. Enciendelo para elegir la hora " +
                    "de inicio, la hora de fin y los dias.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextButton(onClick = { pickerFor = "start" }) {
                    Text("Inicio: ${TimeFormat.minutesToHHmm(startMinutes)}")
                }
                TextButton(onClick = { pickerFor = "end" }) {
                    Text("Fin: ${TimeFormat.minutesToHHmm(endMinutes)}")
                }
            }

            Text("Dias activos", style = MaterialTheme.typography.bodyMedium)
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TimeFormat.dayLabels.forEachIndexed { index, label ->
                    val day = index + 1 // 1=Lun .. 7=Dom
                    FilterChip(
                        selected = day in activeDays,
                        onClick = { onToggleDay(day) },
                        label = { Text(label) }
                    )
                }
            }
        }
    }

    if (pickerFor != null) {
        val initialMinutes = if (pickerFor == "start") startMinutes else endMinutes
        val state = rememberTimePickerState(
            initialHour = initialMinutes / 60,
            initialMinute = initialMinutes % 60,
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { pickerFor = null },
            confirmButton = {
                TextButton(onClick = {
                    val minutes = state.hour * 60 + state.minute
                    if (pickerFor == "start") {
                        onScheduleChange(minutes, endMinutes)
                    } else {
                        onScheduleChange(startMinutes, minutes)
                    }
                    pickerFor = null
                }) { Text("Aceptar") }
            },
            dismissButton = {
                TextButton(onClick = { pickerFor = null }) { Text("Cancelar") }
            },
            text = { TimePicker(state = state) }
        )
    }
}
