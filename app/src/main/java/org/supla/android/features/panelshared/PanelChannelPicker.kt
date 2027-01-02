package org.supla.android.features.panelshared

// SPDX-License-Identifier: GPL-2.0-or-later

import java.text.Normalizer
import java.util.Locale
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal enum class PanelChannelCategory(val label: String) {
  SHADING("Rolety i markizy"), LIGHTS("Oświetlenie"), RELAYS("Przekaźniki i gniazdka"),
  HEATING("Ogrzewanie"), SENSORS("Czujniki"), GATES("Bramy i furtki"), OTHER("Inne");

  companion object {
    fun from(function: Int): PanelChannelCategory = when (function) {
      110, 115, 900, 910, 920, 930, 940 -> SHADING
      140, 180, 185, 190, 200, 205, 300 -> LIGHTS
      130, 500, 510, 960 -> RELAYS
      410, 420, 422, 426, 430, 970 -> HEATING
      10, 20, 30, 90, 950 -> GATES
      40, 42, 45, 50, 60, 70, 80, 100, 120, 125, 210, 220, 230, 235, 236,
      240, 250, 260, 270, 280, 290, 310, 315, 320, 330, 340, 520, 530,
      980, 981, 982, 990, 1000, 1010, 1020, 1030, 1040, 1050 -> SENSORS
      else -> OTHER
    }
  }
}

internal data class PanelChannelRow(
  val id: Int,
  val sourceId: Int?,
  val name: String,
  val location: String,
  val function: Int,
  val online: Boolean? = null
) {
  val category get() = PanelChannelCategory.from(function)
  val label get() = if (location.isBlank()) name else "$name ($location)"
}

internal fun panelSearchKey(value: String): String =
  Normalizer.normalize(value.lowercase(Locale.ROOT).replace('ł', 'l'), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "")

internal fun panelFilterChannels(
  channels: List<PanelChannelRow>, query: String, category: PanelChannelCategory?
): List<PanelChannelRow> {
  val words = panelSearchKey(query).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
  return channels.filter { channel ->
    (category == null || channel.category == category) &&
      words.all { it in panelSearchKey(channel.label) }
  }.sortedWith(compareBy<PanelChannelRow>({ it.category.ordinal }, { panelSearchKey(it.name) },
    { panelSearchKey(it.location) }, { it.id }))
}

@Composable
internal fun PanelOnlineStatus(online: Boolean?) {
  if (online == null) return
  val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
  Text(if (online) "Online" else "Offline", maxLines = 1,
    style = MaterialTheme.typography.labelSmall,
    color = if (online) (if (dark) Color(0xFF81E6A1) else Color(0xFF176B36))
    else MaterialTheme.colorScheme.error)
}

/**
 * The same account-scoped picker for both apps. Selecting a row never sends a
 * Cloud request or a device command. A grant label reflects persisted evidence.
 * Multiple selection is used by favorites; single selection by SupLAN settings.
 */
@Composable
internal fun PanelChannelPickerDialog(
  title: String,
  channels: List<PanelChannelRow>,
  grantedIds: Set<Int>,
  onDismiss: () -> Unit,
  onSelect: (Int) -> Unit,
  selectedIds: Set<Int>? = null,
  onSave: ((Set<Int>) -> Unit)? = null,
  lanSwitches: Map<Int, Boolean>? = null,
  onLanSwitch: ((Int, Boolean) -> Unit)? = null,
  hiddenLanIds: Set<Int> = emptySet()
) {
  var query by remember { mutableStateOf("") }
  var category by remember { mutableStateOf<PanelChannelCategory?>(null) }
  var draft by remember(selectedIds) { mutableStateOf(selectedIds.orEmpty()) }
  val multi = selectedIds != null && onSave != null
  val options = remember(channels) { PanelChannelCategory.entries.filter { value -> channels.any { it.category == value } } }
  val visible = remember(channels, query, category) { panelFilterChannels(channels, query, category) }
  val supportedSources = remember(channels, grantedIds) {
    channels.filter { it.id in grantedIds }.mapNotNull { it.sourceId }.filter { it > 0 }.toSet()
  }
  val config = LocalConfiguration.current
  val width = if (config.screenWidthDp > config.screenHeightDp) 0.5f else 0.8f
  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(modifier = Modifier.fillMaxWidth(width).fillMaxHeight(0.82f),
      shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
      Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
          label = { Text("Szukaj kanału lub lokalizacji") }, modifier = Modifier.fillMaxWidth())
        if (options.isNotEmpty()) {
          Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { option ->
              FilterChip(selected = category == option,
                onClick = { category = if (category == option) null else option },
                label = { Text(option.label) })
            }
          }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
          if (visible.isEmpty()) item {
            Text("Nie znaleziono kanałów", modifier = Modifier.padding(vertical = 12.dp),
              style = MaterialTheme.typography.bodyMedium)
          }
          items(visible, key = { it.id }) { channel ->
            val toggle = {
              if (multi) draft = if (channel.id in draft) draft - channel.id else draft + channel.id
              else onSelect(channel.id)
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = toggle)
              .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              if (multi) Checkbox(checked = channel.id in draft, onCheckedChange = { toggle() })
              Text(channel.label, modifier = Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
              PanelOnlineStatus(channel.online)
              val granted = channel.id in grantedIds
              if (lanSwitches != null && onLanSwitch != null) {
                val checked = lanSwitches[channel.id] == true
                Switch(checked = checked,
                  enabled = lanSwitches.containsKey(channel.id) && (channel.sourceId ?: 0) > 0,
                  onCheckedChange = { onLanSwitch(channel.id, it) },
                  modifier = Modifier.semantics { contentDescription = "SupLAN: ${channel.label}" })
              } else if (channel.id !in hiddenLanIds && (granted || channel.sourceId?.let { it in supportedSources } == true)) {
                Box(Modifier.width(64.dp), contentAlignment = Alignment.CenterEnd) {
                  Text("SupLAN", maxLines = 1, style = MaterialTheme.typography.labelMedium,
                    color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
              }
            }
            HorizontalDivider()
          }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
          TextButton(onClick = onDismiss) { Text(if (multi) "Anuluj" else "Zamknij") }
          if (multi) TextButton(onClick = { onSave?.invoke(draft) }) { Text("Zapisz") }
        }
      }
    }
  }
}
