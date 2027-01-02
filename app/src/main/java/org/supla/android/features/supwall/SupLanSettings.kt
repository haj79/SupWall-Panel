package org.supla.android.features.supwall

// SPDX-License-Identifier: GPL-2.0-or-later

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.supla.android.BuildConfig
import org.supla.android.features.panelshared.PanelChannelPickerDialog
import org.supla.android.features.panelshared.PanelChannelRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
internal fun SupLanSettings() {
  val context = LocalContext.current
  LaunchedEffect(context) { SupLanDiscovery.initialize(context) }
  val state by SupLanDiscovery.state.collectAsState()
  val scope = rememberCoroutineScope()
  var checking by remember { mutableStateOf(false) }
  var serverCheck by remember { mutableStateOf<String?>(null) }
  var advanced by remember { mutableStateOf(false) }
  val registration = remember(context, state.enabled, advanced) {
    if (state.enabled && advanced) SupLanExistingRegistration.inspect(context) else null
  }
  Card(
    modifier = Modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
  ) {
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text("SupLAN", style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Switch(checked = state.enabled, onCheckedChange = { SupLanDiscovery.setEnabled(context, it) },
          modifier = Modifier.semantics { contentDescription = "SupLAN" })
      }
      if (state.enabled) {
        if (advanced) {
          val status = when (state.phase) {
            SupLanDiscoveryPhase.OFF -> "Wyłączony"
            SupLanDiscoveryPhase.STARTING -> "Uruchamianie nasłuchu…"
            SupLanDiscoveryPhase.WAITING_FOR_NETWORK -> "Oczekiwanie na Wi-Fi lub Ethernet"
            SupLanDiscoveryPhase.LISTENING -> "Nasłuch lokalny • 239.255.201.6:2016"
            SupLanDiscoveryPhase.ERROR -> "Błąd nasłuchu • ponawianie"
          }
          Text(status, style = MaterialTheme.typography.bodyMedium)
          Text("Ramki LOCATE (v1): ${state.locateFrames}", style = MaterialTheme.typography.bodyMedium)
          state.lastSource?.let { Text("Ostatni nadawca: $it", style = MaterialTheme.typography.bodySmall) }
          state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
          registration?.let { status ->
            val message = when (status.check) {
              SupLanRegistrationCheck.MISSING_IDENTITY -> "Migracja: brak danych istniejącego tabletu"
              SupLanRegistrationCheck.INVALID_IDENTITY -> "Migracja: nieprawidłowa tożsamość"
              SupLanRegistrationCheck.MISSING_CONFIRMED_SLOTS -> "Migracja: brak potwierdzonej mapy kanałów"
              SupLanRegistrationCheck.MISSING_ZIGBEE_LEDGER -> "Migracja: brak rejestru kanałów Zigbee"
              SupLanRegistrationCheck.INVALID_SLOTS -> "Migracja: nieprawidłowe dane kanałów"
              SupLanRegistrationCheck.SLOT_MISMATCH -> "Migracja: niezgodna numeracja kanałów"
              SupLanRegistrationCheck.MATCHED -> "Migracja: zgodna numeracja (${status.channelCount} kanałów)"
            }
            Text(message, style = MaterialTheme.typography.bodySmall)
          }
          OutlinedButton(enabled = !checking, onClick = {
            checking = true
            scope.launch {
              try {
                val version = SupLanServerCheck.activeProfile(context)
                serverCheck = if (version == null) "Brak aktywnego profilu SUPLA"
                else "Protokół serwera: ${version.maximum} • " +
                  if (version.supportsSupLan) "obsługuje 30" else "brak obsługi 30"
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                serverCheck = SupLanConnectionDiagnostics.describe(e, SupLanConnectionStage.TCP)
              } finally { checking = false }
            }
          }) { Text(if (checking) "Sprawdzanie…" else "Sprawdź serwer SUPLA") }
          serverCheck?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        if (BuildConfig.BUILD_TYPE == "internaltest") SupLanAccountPreparationContent(advanced)
        TextButton(onClick = { advanced = !advanced }, modifier = Modifier.fillMaxWidth()) {
          Text(if (advanced) "Ukryj diagnostykę zaawansowaną" else "Diagnostyka zaawansowana")
        }
      }
    }
  }
}


/** Manual receiver registration for the test account only. */
@Composable
private fun SupLanAccountPreparationContent(advanced: Boolean) {
  val context = LocalContext.current
  val receiver by SupLanReceiverController.state.collectAsState()
  var preparation by remember(context) { mutableStateOf<SupLanAccountPreparation?>(null) }
  var notice by remember(context) { mutableStateOf<String?>(null) }
  var confirming by remember { mutableStateOf(false) }

  LaunchedEffect(context, receiver.phase) {
    try { preparation = SupLanAccountIdentityStore.inspectActive(context) }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { notice = "Nie udało się odczytać aktywnego konta" }
  }

  val account = preparation
  val target = account?.target
  if (account != null && target != null) {
    if (advanced || account.status != SupLanAccountIdentityStatus.READY) {
      Text("Konto: ${account.name} • ${target.host}", style = MaterialTheme.typography.bodyMedium)
      Text(when (account.status) {
        SupLanAccountIdentityStatus.READY -> "Tożsamość odbiornika zapisana"
        SupLanAccountIdentityStatus.MISSING -> "Brak kluczy odbiornika dla tego konta"
        SupLanAccountIdentityStatus.LEGACY_IDENTITY -> "Wykryto starszą tożsamość. Wymaga sprawdzenia; nie tworzymy nowej."
        SupLanAccountIdentityStatus.STORAGE_ERROR -> "Nie można odczytać tożsamości. Nie tworzymy nowych kluczy."
        SupLanAccountIdentityStatus.PROFILE_CHANGED -> "Zmieniono aktywne konto"
        SupLanAccountIdentityStatus.NO_EMAIL_ACCOUNT -> "Brak konta z logowaniem e-mail"
      }, style = MaterialTheme.typography.bodySmall)
    }
    val canConnect = account.status == SupLanAccountIdentityStatus.MISSING ||
      account.status == SupLanAccountIdentityStatus.READY
    if (advanced && receiver.running) {
      OutlinedButton(onClick = { SupLanReceiverController.stop() }) { Text("Rozłącz odbiornik testowy") }
    } else if (advanced && canConnect) {
      OutlinedButton(onClick = { confirming = true }) { Text("Połącz odbiornik testowy") }
    }

    if (confirming) {
      AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("Połączyć odbiornik SupLAN?") },
        text = {
          Text("${account.name}\n${target.email}\n${target.host}:${target.port}\n\n" +
            "Upewnij się, że wybrane jest konto testowe. Przy pierwszym połączeniu " +
            "zarejestrujemy jeden tablet bez własnych kanałów. Kolejne połączenia użyją tej samej tożsamości. " +
            "Nie zmieniamy istniejących sterowników ani ich kanałów.")
        },
        confirmButton = {
          TextButton(onClick = {
            confirming = false
            notice = null
            SupLanReceiverController.connect(context, target, userApproved = true)
          }) { Text("Połącz") }
        },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Anuluj") } }
      )
    }
  } else if (account != null) {
    Text("Wybierz aktywne konto SUPLA z logowaniem e-mail.", style = MaterialTheme.typography.bodySmall)
  }

  if ((advanced && receiver.phase != SupLanReceiverPhase.IDLE) || receiver.phase == SupLanReceiverPhase.ERROR) {
    Text(when (receiver.phase) {
      SupLanReceiverPhase.IDLE -> "Rozłączony"
      SupLanReceiverPhase.CONNECTING -> "Łączenie z serwerem…"
      SupLanReceiverPhase.REGISTERING -> "Rejestracja odbiornika (0 kanałów)…"
      SupLanReceiverPhase.SYNCING -> "Synchronizacja z serwerem…"
      SupLanReceiverPhase.ONLINE -> "Odbiornik online • 0 własnych kanałów"
      SupLanReceiverPhase.ERROR -> receiver.error ?: "Błąd połączenia"
    }, style = MaterialTheme.typography.bodyMedium,
      color = if (receiver.phase == SupLanReceiverPhase.ERROR) MaterialTheme.colorScheme.error
      else MaterialTheme.colorScheme.onSurface)
    receiver.deviceId?.let {
      Text("ID urządzenia: $it", style = MaterialTheme.typography.bodySmall)
    }
  }
  if (target != null && (account?.status == SupLanAccountIdentityStatus.READY ||
      account?.status == SupLanAccountIdentityStatus.MISSING)) {
    SupLanReadAccessContent(target, receiver, advanced, account?.status == SupLanAccountIdentityStatus.MISSING)
  }
  notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}


@Composable
private fun SupLanReadAccessContent(
  target: SupLanAccountTarget, receiver: SupLanReceiverState, advanced: Boolean, needsIdentity: Boolean
) {
  val channels = rememberSupWallChannels(active = true, profileId = target.profileId).filter {
    it.entity.profileId == target.profileId && it.entity.remoteId > 0 && (it.entity.channelEntity.deviceId ?: 0) > 0
  }
  var selectedId by remember(target.accountKey, target.profileId) { mutableStateOf<Int?>(null) }
  var expanded by remember(target.accountKey, target.profileId) { mutableStateOf(false) }
  val selected = channels.firstOrNull { it.entity.remoteId == selectedId } ?: channels.singleOrNull()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var reading by remember(target.accountKey, target.profileId) { mutableStateOf(false) }
  var operationJob by remember(target.accountKey, target.profileId) { mutableStateOf<Job?>(null) }
  var monitorJob by remember(target.accountKey, target.profileId) { mutableStateOf<Job?>(null) }
  var operationId by remember(target.accountKey, target.profileId) { mutableStateOf(0) }
  val id = selected?.entity?.remoteId
  val sourceId = selected?.entity?.channelEntity?.deviceId
  val shading = selected?.entity?.function?.value?.let { SupLanLocalReader.supportsShading(it) } == true
  var localResult by remember(target.accountKey, target.profileId, id) { mutableStateOf<String?>(null) }
  var permissions by remember(target.accountKey, target.profileId, id, sourceId) { mutableStateOf(0) }
  var observation by remember(target.accountKey, target.profileId, id, sourceId) { mutableStateOf<SupLanLocalObservation?>(null) }
  var watchMessage by remember(target.accountKey, target.profileId, id, sourceId) { mutableStateOf<String?>(null) }
  // The actual position is separate from the user's uncommitted target.
  // Programmatic READ updates move the slider but never send CONTROL.
  var draftPosition by remember(target.accountKey, target.profileId, id, sourceId) { mutableStateOf<Float?>(null) }
  val serverOnline = target.matchesActive(receiver.target) && receiver.phase == SupLanReceiverPhase.ONLINE
  val channelPrefsRevision by SupLanChannelPrefs.revision.collectAsState()
  val channelEnabled = remember(target, id, sourceId, channelPrefsRevision) {
    id != null && sourceId != null && SupLanChannelPrefs.enabled(context, target, sourceId, id)
  }
  val rawRead = SupLanAccessWire.permits(permissions, SupLanAccessWire.READ)
  val rawControl = SupLanAccessWire.permits(permissions, SupLanAccessWire.CONTROL)
  val canRead = channelEnabled && rawRead
  val canControl = channelEnabled && rawControl
  val actual = observation?.closingPercent
  val prefs = remember(context) { context.getSharedPreferences("supwall_suplan_comfort_v1", android.content.Context.MODE_PRIVATE) }
  val comfortKey = "${target.accountKey}:${sourceId ?: 0}:${id ?: 0}"
  var comfort by remember(comfortKey) {
    mutableStateOf(prefs.getString(comfortKey, null)?.split(',')?.mapNotNull { it.toIntOrNull() }
      ?.takeIf { it.size == 3 && it.all { value -> value in 0..100 } } ?: listOf(25, 50, 75))
  }
  var configureComfort by remember(comfortKey) { mutableStateOf(false) }
  var comfortDraft by remember(comfortKey) { mutableStateOf(comfort) }

  LaunchedEffect(target.accountKey, target.profileId, id, sourceId, receiver.phase,
    receiver.controlChannels, receiver.provisionedChannels, receiver.accessMessage) {
    permissions = if (id != null && sourceId != null && sourceId > 0) {
      SupLanLocalReader.permissions(context.applicationContext, target, sourceId, id)
    } else 0
  }

  // Open a READ-only monitoring session only while the selected settings are visible.
  // Pause for explicit CONTROL; reopen when movement starts, and never send a
  // movement merely because the state or the slider was updated.
  LaunchedEffect(target.accountKey, target.profileId, id, sourceId, canRead, reading) {
    val channel = selected
    val source = sourceId
    if (!canRead || reading || channel == null || source == null || source <= 0) {
      if (!canRead) observation = null
      return@LaunchedEffect
    }
    val job = currentCoroutineContext()[Job]
    monitorJob = job
    try {
      while (isActive) {
        val result = SupLanLocalReader.observe(context.applicationContext, target, source,
          channel.entity.remoteId, channel.entity.function.value, channel.entity.channelEntity.type) { value ->
          withContext(Dispatchers.Main.immediate) {
            observation = value
            watchMessage = null
          }
        }
        observation = null
        watchMessage = result
        delay(3000)
      }
    } finally { if (monitorJob === job) monitorJob = null }
  }

  fun startLocal(action: SupLanLocalWire.ShadingAction? = null, closing: Int = -1) {
    val channel = selected ?: return
    val source = channel.entity.channelEntity.deviceId ?: return
    if (!channelEnabled || (reading && action != SupLanLocalWire.ShadingAction.STOP)) return
    if (action != null && (!shading || !canControl)) return
    val oldOperation = operationJob
    val oldMonitor = monitorJob
    if (action == SupLanLocalWire.ShadingAction.STOP) oldOperation?.cancel()
    oldMonitor?.cancel()
    operationId++
    val token = operationId
    reading = true
    localResult = null
    if (action != null) draftPosition = null
    operationJob = scope.launch {
      try {
        oldMonitor?.join()
        if (action == SupLanLocalWire.ShadingAction.STOP) oldOperation?.join()
        val result = if (action == null)
          SupLanLocalReader.read(context.applicationContext, target, source, channel.entity.remoteId,
            channel.entity.function.value, channel.entity.channelEntity.type)
        else SupLanLocalReader.control(context.applicationContext, target, source, channel.entity.remoteId,
          channel.entity.function.value, channel.entity.channelEntity.type, action, closing)
        if (token == operationId) localResult = result
      } finally { if (token == operationId) reading = false }
    }
  }

  if (channels.isEmpty()) {
    Text("Brak kanałów aktywnego konta.", style = MaterialTheme.typography.bodyMedium)
    return
  }
  Column {
    OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !receiver.accessWaiting && !reading,
      onClick = { expanded = true }) {
      Text(selected?.name ?: "Wybierz kanały SupLAN", fontWeight = FontWeight.SemiBold)
    }
    if (expanded) {
      val rows = remember(channels) { channels.map { channel ->
        PanelChannelRow(channel.entity.remoteId, channel.entity.channelEntity.deviceId,
          channel.name, channel.location, channel.entity.function.value, online = channel.entity.status.online)
      } }
      var grantedById by remember(target.accountKey, target.profileId, receiver.provisionedChannels, receiver.controlChannels) {
        mutableStateOf<Map<Int, Int>?>(null)
      }
      LaunchedEffect(target.accountKey, target.profileId, rows, receiver.provisionedChannels,
        receiver.controlChannels, receiver.accessMessage) {
        grantedById = null
        grantedById = SupLanLocalReader.permissionSnapshot(context.applicationContext, target,
          rows.mapNotNull { row -> row.sourceId?.takeIf { it > 0 }?.let { it to row.id } })
      }
      val grants = grantedById.orEmpty().filterValues { it != 0 }.keys
      val switches = remember(rows, grantedById, channelPrefsRevision) {
        grantedById?.let { known ->
          rows.associate { row ->
            val source = row.sourceId
            val bits = known[row.id] ?: 0
            row.id to (bits != 0 && source != null &&
              SupLanChannelPrefs.enabled(context, target, source, row.id))
          }
        }.orEmpty()
      }
      PanelChannelPickerDialog("Kanały SupLAN", rows, grants,
        onDismiss = { expanded = false }, onSelect = { selectedId = it; expanded = false },
        lanSwitches = switches, onLanSwitch = { channelId, enabled ->
          rows.firstOrNull { it.id == channelId }?.let { row ->
            val source = row.sourceId
            if (source != null && source > 0) {
              SupLanChannelPrefs.setEnabled(context, target, source, channelId, enabled)
              if (enabled && channelId !in grants) {
                // No existing permission: select the channel for the explicit
                // Cloud approval flow below, without registering on a switch tap.
                selectedId = channelId
                expanded = false
              }
            }
          }
        })
    }
  }

  // The same visible button requests or reconciles permission. Connecting a
  // previously registered receiver is explicitly initiated by this button;
  // creating a new receiver still requires the separate confirmation dialog.
  var pendingAccess by remember(target.accountKey, target.profileId, id) { mutableStateOf<Int?>(null) }
  var confirmConnect by remember(target.accountKey, target.profileId, id) { mutableStateOf(false) }
  val needed = if (shading) SupLanAccessWire.CONTROL else SupLanAccessWire.READ
  val hasAccess = if (shading) rawControl else rawRead

  LaunchedEffect(pendingAccess, serverOnline, receiver.phase, receiver.accessWaiting, id) {
    val permission = pendingAccess ?: return@LaunchedEffect
    val current = SupLanReceiverController.state.value
    if (current.phase == SupLanReceiverPhase.ERROR || current.phase == SupLanReceiverPhase.IDLE) {
      pendingAccess = null
    } else if (current.phase == SupLanReceiverPhase.ONLINE && target.matchesActive(current.target) &&
      !current.accessWaiting && id != null) {
      pendingAccess = null
      SupLanReceiverController.requestAccess(target, id, permission, allowApproval = true)
    }
  }
  if (id != null && sourceId != null && (rawRead || rawControl)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween) {
      Text(if (channelEnabled) "SupLAN włączony" else "Cloud", style = MaterialTheme.typography.bodyMedium)
      Switch(checked = channelEnabled, enabled = !reading && !receiver.accessWaiting,
        onCheckedChange = { enabled ->
          SupLanChannelPrefs.setEnabled(context, target, sourceId, id, enabled)
          if (!enabled) {
            observation = null
            watchMessage = null
            localResult = null
          }
        }, modifier = Modifier.semantics { contentDescription = "SupLAN dla wybranego kanału" })
    }
  }
  if (!hasAccess && id != null && channelEnabled) {
    Button(modifier = Modifier.fillMaxWidth(),
      enabled = !reading && !receiver.accessWaiting && pendingAccess == null &&
        (!receiver.running || target.matchesActive(receiver.target)),
      onClick = {
        if (serverOnline) {
          val reconcile = receiver.accessChannelId == id &&
            (receiver.accessMessage?.contains("Oczekuje na zatwierdzenie") == true ||
              receiver.accessMessage?.contains("Cloud przyznał") == true)
          SupLanReceiverController.requestAccess(target, id, needed, allowApproval = !reconcile)
        } else if (receiver.running && target.matchesActive(receiver.target)) {
          pendingAccess = needed
        } else if (!needsIdentity && SupLanReceiverIdentityStore.hasIdentity(context, target)) {
          pendingAccess = needed
          SupLanReceiverController.connect(context, target, userApproved = true)
        } else confirmConnect = true
      }) {
      Text(when {
        pendingAccess != null || receiver.accessWaiting -> "Łączenie i sprawdzanie dostępu…"
        receiver.accessChannelId == id && receiver.accessMessage?.contains("zatwierdzenie") == true -> "Sprawdź dostęp po zatwierdzeniu"
        shading -> "Uzyskaj dostęp do sterowania"
        else -> "Uzyskaj dostęp do odczytu"
      })
    }
    if (receiver.accessChannelId == id) receiver.accessMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
  }

  if (confirmConnect) {
    AlertDialog(
      onDismissRequest = { confirmConnect = false },
      title = { Text("Połączyć odbiornik SupLAN?") },
      text = { Text("Konto: ${target.email}\n${target.host}\nOdbiornik zostanie zarejestrowany bez własnych kanałów. Istniejące sterowniki nie zostaną zmienione.") },
      confirmButton = { TextButton(onClick = {
        confirmConnect = false
        pendingAccess = needed
        SupLanReceiverController.connect(context, target, userApproved = true)
      }) { Text("Połącz") } },
      dismissButton = { TextButton(onClick = { confirmConnect = false }) { Text("Anuluj") } }
    )
  }

  if (canRead) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically) {
      Text(when {
        reading -> "Operacja lokalna…"
        observation?.available == true -> "● Połączenie lokalne"
        watchMessage != null -> "Brak odczytu lokalnego"
        else -> "Odczyt lokalny…"
      }, color = if (!reading && observation?.available == true) MaterialTheme.colorScheme.primary
      else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
      actual?.let { Text("$it% zamknięcia", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
    }
    if (actual == null) observation?.let { Text(it.message, style = MaterialTheme.typography.bodyMedium) }
    watchMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
  }

  if (shading && canControl) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      Button(modifier = Modifier.weight(1f), enabled = !reading, onClick = {
        startLocal(SupLanLocalWire.ShadingAction.OPEN)
      }) { Text("Otwórz") }
      Button(modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        onClick = { startLocal(SupLanLocalWire.ShadingAction.STOP) }) { Text("STOP") }
      Button(modifier = Modifier.weight(1f), enabled = !reading, onClick = {
        startLocal(SupLanLocalWire.ShadingAction.CLOSE)
      }) { Text("Zamknij") }
    }
    val slider = draftPosition ?: actual?.toFloat() ?: 0f
    if (draftPosition != null) Text("Pozycja zadana: ${slider.roundToInt()}% zamknięcia",
      style = MaterialTheme.typography.bodyMedium)
    Slider(value = slider, onValueChange = { draftPosition = it }, valueRange = 0f..100f,
      enabled = actual != null && !reading, modifier = Modifier.fillMaxWidth())
    if (draftPosition != null) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(modifier = Modifier.weight(1f), enabled = actual != null && !reading, onClick = {
          startLocal(SupLanLocalWire.ShadingAction.POSITION, slider.roundToInt())
        }) { Text("Ustaw pozycję") }
        TextButton(onClick = { draftPosition = null }) { Text("Anuluj") }
      }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
      Text("Pozycje komfortowe", fontWeight = FontWeight.Bold)
      TextButton(enabled = !reading, onClick = { comfortDraft = comfort; configureComfort = true }) { Text("Konfiguruj") }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      comfort.forEach { percent ->
        FilledTonalButton(modifier = Modifier.weight(1f), enabled = actual != null && !reading, onClick = {
          startLocal(SupLanLocalWire.ShadingAction.POSITION, percent)
        }) { Text("$percent%", fontWeight = FontWeight.SemiBold) }
      }
    }
  }
  if (configureComfort) {
    AlertDialog(onDismissRequest = { configureComfort = false },
      title = { Text("Pozycje komfortowe") },
      text = {
        Column {
          comfortDraft.forEachIndexed { index, value ->
            Text("Pozycja ${index + 1}: $value% zamknięcia")
            Slider(value = value.toFloat(), onValueChange = { next ->
              comfortDraft = comfortDraft.toMutableList().apply { set(index, next.roundToInt()) }
            }, valueRange = 0f..100f, modifier = Modifier.fillMaxWidth())
          }
        }
      },
      confirmButton = { TextButton(onClick = {
        comfort = comfortDraft.toList()
        prefs.edit().putString(comfortKey, comfort.joinToString(",")).apply()
        configureComfort = false
      }) { Text("Zapisz") } },
      dismissButton = { TextButton(onClick = { configureComfort = false }) { Text("Anuluj") } }
    )
  }

  localResult?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
  if (advanced) {
    if (id != null) Text("ID kanału: $id • ID źródła: ${sourceId ?: "—"}", style = MaterialTheme.typography.bodySmall)
    if (canRead) Text(if (canControl) "Klucz i uprawnienia CONTROL + READ zapisane" else
      "Klucz i uprawnienia READ zapisane", color = MaterialTheme.colorScheme.primary,
      style = MaterialTheme.typography.bodyMedium)
    val mayRequest = serverOnline && id != null && !receiver.accessWaiting && !reading
    OutlinedButton(enabled = mayRequest, onClick = {
      id?.let { SupLanReceiverController.requestRead(target, it, allowApproval = true) }
    }) { Text("Poproś o dostęp READ") }
    OutlinedButton(enabled = mayRequest, onClick = {
      id?.let { SupLanReceiverController.requestRead(target, it, allowApproval = false) }
    }) { Text("Sprawdź READ po zatwierdzeniu") }
    if (shading) {
      OutlinedButton(enabled = mayRequest, onClick = {
        id?.let { SupLanReceiverController.requestAccess(target, it, SupLanAccessWire.CONTROL, allowApproval = true) }
      }) { Text("Poproś o dostęp CONTROL") }
      OutlinedButton(enabled = mayRequest, onClick = {
        id?.let { SupLanReceiverController.requestAccess(target, it, SupLanAccessWire.CONTROL, allowApproval = false) }
      }) { Text("Sprawdź CONTROL po zatwierdzeniu") }
    }
    OutlinedButton(enabled = id != null && sourceId != null && sourceId > 0 && !reading,
      onClick = { startLocal() }) { Text("Odczytaj teraz (READ)") }
    if (serverOnline && id != null && receiver.accessChannelId == id && hasAccess)
      receiver.accessMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (!serverOnline) Text("Operacje korzystają z zapisanych uprawnień, bez Cloud.",
      style = MaterialTheme.typography.bodySmall)
  }
}
