package org.supla.android.features.panelshared

// SPDX-License-Identifier: GPL-2.0-or-later

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.rx3.await
import kotlinx.coroutines.rx3.awaitFirstOrNull
import kotlinx.coroutines.withContext
import org.supla.android.core.networking.suplaclient.SuplaClientProvider
import org.supla.android.features.supwall.SupLanChannelPrefs
import org.supla.android.features.supwall.SupLanDiscovery
import org.supla.android.core.shared.invoke
import org.supla.android.data.source.ProfileRepository
import org.supla.android.data.source.ChannelRepository
import org.supla.android.data.source.local.entity.ProfileEntity
import org.supla.android.data.source.local.entity.complex.ChannelDataEntity
import org.supla.android.data.source.local.entity.complex.shareable
import org.supla.android.data.source.local.entity.custom.ChannelWithChildren
import org.supla.android.lib.actions.ActionId
import org.supla.android.lib.actions.ActionParameters
import org.supla.android.lib.actions.SubjectType
import org.supla.android.usecases.channel.ButtonType
import org.supla.android.usecases.channel.ChannelActionUseCase
import org.supla.android.usecases.channel.DefaultSecondValue
import org.supla.android.usecases.channel.GetChannelValueUseCase
import org.supla.android.usecases.channel.GetChannelValueStringUseCase
import org.supla.core.shared.usecase.GetCaptionUseCase
import java.security.MessageDigest
import java.util.Locale

@EntryPoint
@InstallIn(SingletonComponent::class)
interface PanelFavoritesEntryPoint {
  fun profiles(): ProfileRepository
  fun channels(): ChannelRepository
  fun caption(): GetCaptionUseCase
  fun values(): GetChannelValueUseCase
  fun valueStrings(): GetChannelValueStringUseCase
  fun actions(): ChannelActionUseCase
  fun clients(): SuplaClientProvider
}

internal data class PanelFavoriteAccount(val profileId: Long, val storageKey: String)

private fun ProfileEntity.favoriteAccount(): PanelFavoriteAccount? {
  val profileId = id ?: return null
  if (active != true || profileId <= 0) return null
  val login = if (emailAuth) email.orEmpty().trim().lowercase(Locale.ROOT) else accessId.toString()
  val identity = "$profileId|${serverForCurrentAuthMethod.trim().lowercase(Locale.ROOT)}|$emailAuth|$login"
  val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it.toInt() and 255) }
  return PanelFavoriteAccount(profileId, hash)
}

/** Remote IDs alone are not sufficient: keep the original device/function/type too. */
internal fun panelFavoriteKey(id: Int, source: Int?, function: Int, type: Int): String =
  "$id:${source ?: 0}:$function:$type"

internal fun mergePanelFavoriteSelection(
  previous: Set<String>, available: Set<String>, picked: Set<String>
): Set<String> = (previous - available) + picked

internal data class PanelFavoriteChannel(val entity: ChannelDataEntity, val name: String) {
  val row get() = PanelChannelRow(entity.remoteId, entity.channelEntity.deviceId, name,
    entity.locationCaption, entity.function.value, online = entity.status.online)
  val storageKey get() = panelFavoriteKey(entity.remoteId, entity.channelEntity.deviceId,
    entity.function.value, entity.channelEntity.type)
  val shading get() = entity.function.value in setOf(110, 910)
  val relay get() = entity.function.value in setOf(130, 140, 300, 960, 970)
  val light get() = entity.function.value in setOf(180, 185, 190, 200, 205)
  val cloudStop get() = shading && (entity.flags and 0x80L) != 0L // RS_SBS_AND_STOP_ACTIONS
  val on get() = if (light) entity.channelValueEntity.asRgbwwValue().let {
    it.brightness > 0 || it.colorBrightness > 0
  } else entity.channelValueEntity.asRelayValue().on
}

internal data class PanelFavoriteGrant(val read: Boolean = false, val control: Boolean = false,
                                       val enabled: Boolean = false, val supported: Boolean = false)
internal enum class PanelFavoriteAction { ON, OFF, OPEN, STOP, CLOSE }

private suspend fun PanelFavoritesEntryPoint.isCurrent(account: PanelFavoriteAccount): Boolean =
  profiles().findActiveProfileKtx()?.favoriteAccount() == account

private suspend fun PanelFavoritesEntryPoint.sendCloud(
  account: PanelFavoriteAccount, channel: PanelFavoriteChannel, action: PanelFavoriteAction
): Unit = withContext(Dispatchers.IO) {
  check(isCurrent(account))
  val current = channels().findChannelDataEntity(channel.entity.remoteId).awaitFirstOrNull()
  check(current != null && current.profileId == account.profileId &&
    panelFavoriteKey(current.remoteId, current.channelEntity.deviceId, current.function.value,
      current.channelEntity.type) == channel.storageKey && current.status.online)
  val client = checkNotNull(clients().provide())
  check(client.registered() && isCurrent(account))
  when (action) {
    PanelFavoriteAction.ON, PanelFavoriteAction.OFF -> {
      check(channel.relay || channel.light)
      // Use the existing SUPLA action path, including relay safety checks.
      actions()(current.remoteId, if (action == PanelFavoriteAction.ON) ButtonType.RIGHT else ButtonType.LEFT).await()
    }
    else -> {
      check(channel.shading)
      val command = when (action) {
        PanelFavoriteAction.OPEN -> ActionId.REVEAL
        PanelFavoriteAction.CLOSE -> ActionId.SHUT
        PanelFavoriteAction.STOP -> {
          check((current.flags and 0x80L) != 0L)
          ActionId.STOP
        }
        else -> error("Nieobsługiwane polecenie")
      }
      check(client.executeAction(ActionParameters(command, SubjectType.CHANNEL, current.remoteId)))
    }
  }
}

private fun formatReading(value: Double, unit: String): String =
  String.format(Locale.getDefault(), "%.1f%s", value, unit)

private fun PanelFavoritesEntryPoint.cloudValue(channel: PanelFavoriteChannel): String {
  if (!channel.entity.status.online) return "Offline"
  val entity = channel.entity
  return try {
    when {
      channel.relay || channel.light -> if (channel.on) "Wł." else "Wył."
      channel.shading -> entity.channelValueEntity.asRollerShutterValue().position
        .takeIf { it in 0..100 }?.let { "$it% zamknięcia" } ?: "Pozycja nieznana"
      entity.function.value in setOf(40, 42, 45) -> {
        val wrapped = ChannelWithChildren(entity)
        val first = values().invoke<Double>(wrapped)
        val parts = mutableListOf<String>()
        if (entity.function.value == 42) {
          if (first in 0.0..100.0) parts.add(formatReading(first, "%"))
        } else if (first > -273.0 && first.isFinite()) {
          parts.add(formatReading(first, "°C"))
        }
        if (entity.function.value == 45) {
          val humidity = values().invoke<Double>(wrapped, DefaultSecondValue)
          if (humidity in 0.0..100.0) parts.add(formatReading(humidity, "%"))
        }
        parts.joinToString(" · ").ifBlank { "Brak odczytu" }
      }
      entity.function.value in setOf(250, 260, 270) -> valueStrings()(ChannelWithChildren(entity))
      else -> "Online"
    }
  } catch (_: Exception) { "Brak odczytu" }
}

/** No additional Cloud registration or credentials are created by favorites. */
@Composable
internal fun PanelFavorites(editing: Boolean, moveControls: (@Composable () -> Unit)? = null) {
  val context = LocalContext.current.applicationContext
  val entry = remember(context) { EntryPointAccessors.fromApplication(context, PanelFavoritesEntryPoint::class.java) }
  var account by remember(entry) { mutableStateOf<PanelFavoriteAccount?>(null) }
  DisposableEffect(entry) {
    val subscription = entry.profiles().findAllProfiles()
      .subscribeOn(Schedulers.io())
      .map { list -> list.filter { it.active == true }.mapNotNull { it.favoriteAccount() } }
      .distinctUntilChanged().observeOn(AndroidSchedulers.mainThread())
      .subscribe({ account = it.singleOrNull() }, { account = null })
    onDispose { subscription.dispose() }
  }
  val active = account ?: return
  key(active) { PanelFavoritesForAccount(context, entry, active, editing, moveControls) }
}

@Composable
private fun PanelFavoritesForAccount(
  context: Context, entry: PanelFavoritesEntryPoint, account: PanelFavoriteAccount, editing: Boolean,
  moveControls: (@Composable () -> Unit)?
) {
  val prefs = remember(context) { context.getSharedPreferences("panel_favorites_v1", Context.MODE_PRIVATE) }
  var selected by remember(account) { mutableStateOf(prefs.getStringSet(account.storageKey, emptySet()).orEmpty().toSet()) }
  var channels by remember(account) { mutableStateOf(emptyList<PanelFavoriteChannel>()) }
  var loaded by remember(account) { mutableStateOf(false) }
  DisposableEffect(entry, account) {
    val subscription = entry.channels().findObservableList(account.profileId)
      .subscribeOn(Schedulers.io())
      .map { list -> list.filter { it.profileId == account.profileId && it.remoteId > 0 }
        .distinctBy { it.remoteId }.map { channel ->
          val name = runCatching { entry.caption().invoke(channel.shareable)(context) }.getOrDefault(channel.caption)
          PanelFavoriteChannel(channel, name.ifBlank { "Kanał #${channel.remoteId}" })
        } }
      .distinctUntilChanged().observeOn(AndroidSchedulers.mainThread())
      .subscribe({ channels = it; loaded = true }, { channels = emptyList(); loaded = true })
    onDispose { subscription.dispose() }
  }
  var cloudOnline by remember { mutableStateOf(false) }
  LaunchedEffect(entry, account) {
    while (isActive) {
      cloudOnline = try {
        withContext(Dispatchers.IO) { entry.isCurrent(account) && entry.clients().provide()?.registered() == true }
      } catch (e: CancellationException) { throw e }
      catch (_: Exception) { false }
      delay(1500)
    }
  }
  var picker by remember { mutableStateOf(false) }
  var query by remember(account) { mutableStateOf("") }
  var searchOpen by remember(account) { mutableStateOf(false) }
  var category by remember { mutableStateOf<PanelChannelCategory?>(null) }
  val favorites = channels.filter { it.storageKey in selected }
  val scanRows = (if (picker) channels else favorites).map { it.row }
  // Refresh only favorites while the picker is closed. Work is off the UI thread.
  val lanDiscovery by SupLanDiscovery.state.collectAsState()
  val channelPrefsRevision by SupLanChannelPrefs.revision.collectAsState()
  var grants by remember(account, lanDiscovery.enabled, channelPrefsRevision) { mutableStateOf(emptyMap<Int, PanelFavoriteGrant>()) }
  LaunchedEffect(account, scanRows, lanDiscovery.enabled, channelPrefsRevision) {
    while (isActive) {
      grants = panelFavoriteLanGrants(context, account.profileId, scanRows)
      delay(5000)
    }
  }
  val grantedIds = grants.filterValues { it.read || it.control }.keys
  val supportedSources = scanRows.filter { grants[it.id]?.supported == true }
    .mapNotNull { it.sourceId }.filter { it > 0 }.toSet()
  val localReadKeys = favorites.filter { it.shading && grants[it.entity.remoteId]?.read == true }
    .map { it.storageKey }
  var localValues by remember(account, lanDiscovery.enabled, channelPrefsRevision) { mutableStateOf(emptyMap<String, String>()) }
  var results by remember(account, lanDiscovery.enabled, channelPrefsRevision) { mutableStateOf(emptyMap<String, String>()) }
  var busyKey by remember(account) { mutableStateOf<String?>(null) }
  var monitorJob by remember(account) { mutableStateOf<Job?>(null) }
  var operationJob by remember(account) { mutableStateOf<Job?>(null) }
  var sequence by remember(account) { mutableStateOf(0) }
  val scope = rememberCoroutineScope()
  // The local reader has one authenticated socket at a time. Poll finite
  // READs sequentially; a user command cancels polling before acquiring it.
  LaunchedEffect(account, localReadKeys, busyKey, editing, picker) {
    if (busyKey != null || editing || picker || localReadKeys.isEmpty()) return@LaunchedEffect
    val job = currentCoroutineContext()[Job]
    monitorJob = job
    try {
      while (isActive) {
        for (channelKey in localReadKeys) {
          val channel = favorites.firstOrNull { it.storageKey == channelKey } ?: continue
          if (!entry.isCurrent(account)) return@LaunchedEffect
          val value = panelFavoriteLanRead(context, account.profileId, channel)
          localValues = localValues + (channelKey to value)
          delay(800)
        }
        delay(3000)
      }
    } finally { if (monitorJob === job) monitorJob = null }
  }

  fun perform(channel: PanelFavoriteChannel, action: PanelFavoriteAction, local: Boolean) {
    if (editing || (busyKey != null && !(busyKey == channel.storageKey && action == PanelFavoriteAction.STOP))) return
    val previousRead = monitorJob
    val previousAction = operationJob
    previousRead?.cancel()
    if (action == PanelFavoriteAction.STOP) previousAction?.cancel()
    val token = ++sequence
    busyKey = channel.storageKey
    results = results - channel.storageKey
    operationJob = scope.launch {
      try {
        previousRead?.join()
        if (action == PanelFavoriteAction.STOP) previousAction?.join()
        check(entry.isCurrent(account))
        // Routing is selected at the tap boundary. Never retry a local
        // motion through Cloud if the result or permission is uncertain.
        if (local) {
          val result = panelFavoriteLanControl(context, account.profileId, channel, action)
          if (token == sequence) results = results + (channel.storageKey to result)
        } else {
          entry.sendCloud(account, channel, action)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Throwable) {
        if (token == sequence) results = results + (channel.storageKey to "Nie udało się wykonać polecenia. Sprawdź stan.")
      } finally {
        if (token == sequence) busyKey = null
      }
    }
  }

  val favoriteRows = favorites.map { it.row }
  val categories = PanelChannelCategory.entries.filter { option -> favoriteRows.any { it.category == option } }
  val filteredCategory = category?.takeIf { it in categories }
  val visible = remember(favoriteRows, query, filteredCategory) { panelFilterChannels(favoriteRows, query, filteredCategory) }
  Card(Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Ulubione", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (favorites.isNotEmpty()) {
          IconButton(onClick = {
            searchOpen = !searchOpen
            if (!searchOpen) query = ""
          }) {
            Icon(if (searchOpen) Icons.Filled.Close else Icons.Filled.Search,
              contentDescription = if (searchOpen) "Zamknij wyszukiwanie" else "Szukaj w ulubionych")
          }
        }
        TextButton(enabled = loaded && channels.isNotEmpty(), onClick = { picker = true }) { Text("Wybierz kanały") }
      }
      if (editing) moveControls?.invoke()
      if (!loaded) Text("Ładowanie kanałów…", style = MaterialTheme.typography.bodyMedium)
      else if (favorites.isEmpty()) Text(if (selected.isEmpty()) "Dodaj najczęściej używane kanały."
        else "Wybrane kanały nie są teraz dostępne.", style = MaterialTheme.typography.bodyMedium)
      if (favorites.isNotEmpty()) {
        if (searchOpen) {
          val focusRequester = remember { FocusRequester() }
          OutlinedTextField(query, { query = it }, singleLine = true,
            label = { Text("Szukaj w ulubionych") },
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester))
          LaunchedEffect(Unit) { focusRequester.requestFocus() }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          categories.forEach { option ->
            FilterChip(selected = filteredCategory == option,
              onClick = { category = if (filteredCategory == option) null else option },
              label = { Text(option.label) })
          }
        }
        if (visible.isEmpty()) Text("Nie znaleziono kanałów")
        // The category strip is the only category label; do not repeat it above each list.
        visible.groupBy { it.category }.values.forEach { rows ->
          rows.forEach rowLoop@{ row ->
            val channel = favorites.firstOrNull { it.entity.remoteId == row.id } ?: return@rowLoop
            key(channel.storageKey) {
              val grant = grants[row.id]
              val local = channel.shading && grant?.control == true
              val localRead = channel.shading && grant?.read == true
              val ownBusy = busyKey == channel.storageKey
              val canSend = grant != null && !editing && (local || (cloudOnline && channel.entity.status.online))
              val canStart = canSend && busyKey == null
              val canStop = canSend && (busyKey == null || ownBusy)
              val status = when {
                localRead -> localValues[channel.storageKey] ?: "Odczyt SupLAN…"
                !cloudOnline -> "Cloud offline"
                else -> entry.cloudValue(channel)
              }
              val online = if (localRead) {
                if (status.contains("% zamknięcia")) true else null
              } else cloudOnline && channel.entity.status.online
              PanelFavoriteRow(channel, status, online, grant, row.sourceId?.let { it in supportedSources } == true,
                local, canStart, canStop, ownBusy, results[channel.storageKey],
                onAction = { perform(channel, it, local) })
              HorizontalDivider()
            }
          }
        }
      }
    }
  }
  if (picker) {
    // Preserve unavailable favorites while changing the currently visible channels.
    val availableKeys = channels.map { it.storageKey }.toSet()
    val ids = channels.filter { it.storageKey in selected }.map { it.entity.remoteId }.toSet()
    PanelChannelPickerDialog("Wybierz ulubione kanały",
      channels.map { it.row.copy(online = cloudOnline && it.entity.status.online) }, grantedIds,
      onDismiss = { picker = false }, onSelect = {}, selectedIds = ids,
      hiddenLanIds = grants.filterValues { !it.enabled }.keys,
      onSave = { picked ->
        val next = channels.filter { it.entity.remoteId in picked }.map { it.storageKey }.toSet()
        selected = mergePanelFavoriteSelection(selected, availableKeys, next)
        prefs.edit().putStringSet(account.storageKey, selected.toSet()).apply()
        picker = false
      })
  }
}

@Composable
private fun PanelFavoriteRow(
  channel: PanelFavoriteChannel, status: String, online: Boolean?, grant: PanelFavoriteGrant?, sourceSupported: Boolean,
  local: Boolean, canStart: Boolean, canStop: Boolean, busy: Boolean, result: String?,
  onAction: (PanelFavoriteAction) -> Unit
) {
  val row = channel.row
  val localRead = channel.shading && grant?.read == true
  val granted = local || localRead
  val details: @Composable () -> Unit = {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      PanelFavoriteIcon(channel, status, localRead)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(row.label, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (busy) Text("Wysyłanie…", style = MaterialTheme.typography.bodySmall)
          else if (status !in setOf("Online", "Offline", "Cloud offline"))
            Text(status, modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall)
          PanelOnlineStatus(online)
          if (grant != null && grant.enabled && (granted || grant.supported || sourceSupported)) Text("SupLAN", style = MaterialTheme.typography.labelMedium,
            color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
          if (((channel.shading || channel.relay || channel.light) && !local) ||
            (grant?.supported == true && !localRead && !local)) {
            Text("Cloud", style = MaterialTheme.typography.labelSmall)
          }
        }
      }
    }
  }
  val controls: @Composable () -> Unit = {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
      if (channel.shading) {
        TextButton(enabled = canStart, onClick = { onAction(PanelFavoriteAction.OPEN) }) { Text("Otwórz") }
        if (local || channel.cloudStop) {
          TextButton(enabled = canStop, onClick = { onAction(PanelFavoriteAction.STOP) }) { Text("STOP") }
        }
        TextButton(enabled = canStart, onClick = { onAction(PanelFavoriteAction.CLOSE) }) { Text("Zamknij") }
      } else if (channel.relay || channel.light) {
        OutlinedButton(enabled = canStart, onClick = {
          onAction(if (channel.on) PanelFavoriteAction.OFF else PanelFavoriteAction.ON)
        }) { Text(if (channel.on) "Wyłącz" else "Włącz") }
      }
    }
  }
  Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      if (maxWidth >= 500.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) { details() }
          controls()
        }
      } else {
        Column { details(); controls() }
      }
    }
    result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
  }
}
