package com.werkstattl.nativevoice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.werkstattl.nativevoice.preferences.ReadingItem
import com.werkstattl.nativevoice.preferences.ReadingLibrary
import com.werkstattl.nativevoice.viewmodel.TTSViewModel
import java.text.DateFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReadingLibrarySheet(
    viewModel: TTSViewModel,
    onDismiss: () -> Unit,
    onOpen: (Long, Boolean) -> Unit
) {
    val library by viewModel.libraryState.collectAsState()
    var favorites by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.library), modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold
            )
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.close)) }
        }
        PrimaryTabRow(
            selectedTabIndex = if (favorites) 1 else 0,
            containerColor = MaterialTheme.colorScheme.background
        ) {
            Tab(selected = !favorites, onClick = { favorites = false },
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = { Text(stringResource(R.string.history)) })
            Tab(selected = favorites, onClick = { favorites = true },
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = { Text(stringResource(R.string.favorites)) })
        }
        val state = library
        if (state == null) {
            val uiState by viewModel.uiState.collectAsState()
            if (uiState.status == R.string.library_error) {
                Text(stringResource(R.string.library_error), modifier = Modifier.padding(24.dp))
            } else {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally).padding(24.dp))
            }
            return@ModalBottomSheet
        }
        val entries = remember(state, favorites) {
            state.items.filter { if (favorites) it.favorite else it.lastRead != null }
        }
        key(favorites) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().fillMaxHeight(0.75f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!favorites) {
                    item {
                        Row(
                            Modifier.fillMaxWidth()
                                .toggleable(state.enabled, role = Role.Switch, onValueChange = viewModel::setHistoryEnabled)
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.remember_history), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    stringResource(R.string.history_info, ReadingLibrary.HISTORY_LIMIT),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = state.enabled, onCheckedChange = null)
                        }
                    }
                    if (entries.isNotEmpty()) item {
                        TextButton(onClick = { confirmClear = true }) {
                            Icon(Icons.Default.DeleteSweep, null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.history_clear))
                        }
                    }
                }
                if (entries.isEmpty()) item {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Icon(
                            if (favorites) Icons.Default.StarBorder else Icons.Default.History,
                            contentDescription = null, modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            stringResource(when {
                                favorites -> R.string.favorites_empty
                                !state.enabled -> R.string.history_off
                                else -> R.string.history_empty
                            }),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                items(entries, key = { it.id }) { item ->
                    ReadingCard(
                        item, showRemove = !favorites, onOpen = { onOpen(item.id, it) },
                        onStar = { viewModel.toggleFavorite(item.id) },
                        onRemove = { viewModel.removeFromHistory(item.id) }
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.history_clear)) },
            text = { Text(stringResource(R.string.history_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.clearHistory()
                    confirmClear = false
                }) { Text(stringResource(R.string.history_clear), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}

@Composable
private fun ReadingCard(
    item: ReadingItem,
    showRemove: Boolean,
    onOpen: (Boolean) -> Unit,
    onStar: () -> Unit,
    onRemove: () -> Unit
) {
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(locale, item.lastRead) {
        item.lastRead?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(it) }
    }
    Surface(
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        listOf(item.language.label, item.voice, "%.2f×".format(locale, item.speed)).joinToString(" · "),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary
                    )
                    if (date != null) Text(date, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconToggleButton(checked = item.favorite, onCheckedChange = { onStar() }) {
                    Icon(
                        if (item.favorite) Icons.Default.Star else Icons.Default.StarBorder,
                        stringResource(if (item.favorite) R.string.favorite_remove else R.string.favorite_add)
                    )
                }
                if (showRemove) {
                    IconButton(onClick = onRemove) {
                        Icon(Icons.Default.DeleteOutline, stringResource(R.string.history_remove))
                    }
                }
            }
            Text(
                item.preview.trim(), maxLines = 3, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().clickable(
                    onClickLabel = stringResource(R.string.open_text)
                ) { onOpen(false) }.padding(vertical = 8.dp)
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(modifier = Modifier.weight(1f), onClick = { onOpen(false) },
                    contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(stringResource(R.string.open_text))
                }
                FilledTonalButton(modifier = Modifier.weight(1.2f), onClick = { onOpen(true) },
                    contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.play_again))
                }
            }
        }
    }
}
