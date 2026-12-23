package com.autoreply.bot.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autoreply.bot.domain.model.LicenseStatus
import com.autoreply.bot.service.ListenerStatus
import com.autoreply.bot.ui.license.LicenseSection
import com.autoreply.bot.ui.license.LicenseViewModel
import com.autoreply.bot.ui.update.UpdateSection
import com.autoreply.bot.ui.update.UpdateViewModel
import com.autoreply.bot.ui.util.TimeFormat

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    updateViewModel: UpdateViewModel,
    licenseViewModel: LicenseViewModel,
    permissionGranted: Boolean,
    onOpenPermissionSettings: () -> Unit,
    onReconnect: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val listenerConnected by ListenerStatus.connected.collectAsStateWithLifecycle()
    val lastReceivedAt by ListenerStatus.lastReceivedAt.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val licenseState by licenseViewModel.uiState.collectAsStateWithLifecycle()
    val licenseActive = licenseState.status is LicenseStatus.Active

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Cabecera con degradado de marca.
        HeaderBanner(
            enabled = state.settings.masterEnabled && licenseActive,
            totalReplies = state.totalReplies
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LicenseSection(viewModel = licenseViewModel)

            PermissionCard(
                granted = permissionGranted,
                connected = listenerConnected,
                lastReceivedAt = lastReceivedAt,
                onOpenSettings = onOpenPermissionSettings,
                onReconnect = onReconnect
            )

            BatteryCard()

            // Tarjeta principal: interruptor maestro.
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (state.settings.masterEnabled && licenseActive) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Respuestas automaticas",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            when {
                                !licenseActive -> "Requiere licencia activa"
                                state.settings.masterEnabled -> "Activadas"
                                else -> "Desactivadas"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.settings.masterEnabled && licenseActive,
                        onCheckedChange = { viewModel.setMasterEnabled(it) },
                        enabled = permissionGranted && licenseActive,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                            checkedTrackColor = MaterialTheme.colorScheme.primary
                        )
                    )
                }
            }

            if (!permissionGranted) {
                Text(
                    "Concede el permiso de acceso a notificaciones para empezar a responder.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // El telefono del dueno tiene el codigo de 10 anos; los alquileres duran
            // como mucho 12 meses. Solo el dueno ve "Recibir versiones de prueba".
            val isOwnerDevice = (licenseState.status as? LicenseStatus.Active)
                ?.let { it.daysLeft > 400 } == true
            UpdateSection(viewModel = updateViewModel, isOwnerDevice = isOwnerDevice)

            Spacer(Modifier.size(8.dp))
        }
    }
}

@Composable
private fun HeaderBanner(
    enabled: Boolean,
    totalReplies: Long
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.primary,
                        MaterialTheme.colorScheme.secondary
                    )
                )
            )
            .padding(20.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Forum,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    "AutoReply",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp
                )
            }
            Text(
                if (enabled) "Respondiendo automaticamente" else "En pausa",
                color = Color.White.copy(alpha = 0.9f),
                style = MaterialTheme.typography.bodyMedium
            )

            Spacer(Modifier.size(12.dp))

            // Mini-tarjeta de estadistica dentro del banner.
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.18f))
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "$totalReplies",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 28.sp
                    )
                    Spacer(Modifier.size(10.dp))
                    Text(
                        "respuestas\nenviadas",
                        color = Color.White.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionCard(
    granted: Boolean,
    connected: Boolean,
    lastReceivedAt: Long,
    onOpenSettings: () -> Unit,
    onReconnect: () -> Unit
) {
    // Permiso concedido pero el telefono dejo desconectado el lector: la app no
    // ve ningun mensaje aunque diga "Permiso concedido".
    if (granted && !connected) {
        DisconnectedCard(onReconnect = onReconnect, onOpenSettings = onOpenSettings)
        return
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (granted) {
                MaterialTheme.colorScheme.surface
            } else {
                MaterialTheme.colorScheme.tertiaryContainer
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.size(32.dp)
            )
            Column(Modifier.weight(1f)) {
                Text(
                    if (granted) "Permiso concedido" else "Permiso requerido",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    if (granted) {
                        "Conectado: la app lee y responde notificaciones." +
                            if (lastReceivedAt > 0L) {
                                " Ultima notificacion recibida: ${TimeFormat.formatTimestamp(lastReceivedAt)}."
                            } else {
                                ""
                            }
                    } else {
                        "Necesita acceso a las notificaciones."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!granted) {
                Button(
                    onClick = onOpenSettings,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.tertiary
                    )
                ) { Text("Activar") }
            }
        }
    }
}

@Composable
private fun DisconnectedCard(onReconnect: () -> Unit, onOpenSettings: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(32.dp)
                )
                Text(
                    "La app no esta recibiendo mensajes",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                "El permiso esta concedido, pero el telefono desconecto el lector de " +
                    "notificaciones. Toca \"Reconectar\". Si en unos segundos sigue este aviso, " +
                    "toca \"Abrir ajustes\", apaga AutoReply y vuelve a prenderlo.",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onReconnect,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Reconectar") }
                Button(onClick = onOpenSettings) { Text("Abrir ajustes") }
            }
        }
    }
}
