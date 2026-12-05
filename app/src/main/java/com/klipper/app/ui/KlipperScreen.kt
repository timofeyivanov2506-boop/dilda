package com.klipper.app.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.klipper.app.Phase
import com.klipper.app.UiState
import com.klipper.app.model.Layout
import com.klipper.app.model.Settings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KlipperScreen(
    state: UiState,
    onPick: () -> Unit,
    onPickBanner: () -> Unit,
    onLink: (String) -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onSettings: ((Settings) -> Settings) -> Unit,
    onShare: (Uri, String) -> Unit
) {
    val s = state.settings
    val running = state.phase == Phase.RUNNING
    val ctx = LocalContext.current
    val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        LazyColumn(
            Modifier.statusBarsPadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text("Клиппер", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 16.dp))
                if (version.isNotEmpty()) Text("версия $version", style = MaterialTheme.typography.labelSmall)
                Text(
                    "Нарезка стрима в вертикальные клипы прямо на телефоне. Ничего не отправляется на серверы.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            item {
                Block {
                    Text("1. Запись стрима", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = state.link, onValueChange = onLink, enabled = !running, singleLine = true,
                        label = { Text("Ссылка на запись Twitch") },
                        placeholder = { Text("twitch.tv/videos/123456789") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "Работает с публичными записями. Только для подписчиков или удалённые не скачаются. " +
                            "Нарезай чужие стримы с разрешения автора.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = onPick, enabled = !running) {
                        Text(if (state.videoUri == null) "Или выбрать видеофайл" else "Файл: ${state.videoName}")
                    }
                    if (state.link.isNotBlank() && state.videoUri != null) {
                        Text("Если заполнена ссылка, файл не используется.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            item {
                Block {
                    Text("2. Настройки", style = MaterialTheme.typography.titleMedium)
                    LabeledSlider("Клипов: ${s.clips}", s.clips.toFloat(), 3f..20f, !running) { v ->
                        onSettings { it.copy(clips = v.toInt()) }
                    }
                    Text("Длина клипа: ${s.minClipSeconds}–${s.maxClipSeconds} с", style = MaterialTheme.typography.bodyMedium)
                    RangeSlider(
                        value = s.minClipSeconds.toFloat()..s.maxClipSeconds.toFloat(),
                        onValueChange = { r ->
                            val lo = r.start.toInt(); val hi = maxOf(r.endInclusive.toInt(), lo + 5)
                            onSettings { it.copy(minClipSeconds = lo, maxClipSeconds = hi) }
                        },
                        valueRange = 15f..90f, enabled = !running
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()) {
                        Text("Умный отбор по речи (медленно)")
                        Switch(checked = s.speechScoring, onCheckedChange = { c -> onSettings { it.copy(speechScoring = c) } }, enabled = !running)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()) {
                        Text("Субтитры")
                        Switch(checked = s.subtitles, onCheckedChange = { c -> onSettings { it.copy(subtitles = c) } }, enabled = !running)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = s.language == "ru", onClick = { onSettings { it.copy(language = "ru") } },
                            label = { Text("Речь: русский") }, enabled = !running)
                        FilterChip(selected = s.language == "en", onClick = { onSettings { it.copy(language = "en") } },
                            label = { Text("English") }, enabled = !running)
                    }
                    Layout.values().forEach { l ->
                        FilterChip(selected = s.layout == l, onClick = { onSettings { it.copy(layout = l) } },
                            label = { Text(l.title) }, enabled = !running)
                    }
                }
            }

            item {
                Block {
                    Text("Баннер в середине клипа", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Картинка или видео встанет посередине клипа на всю ширину. Пока идёт баннер, клип стоит на паузе (и картинка, и звук), а баннер идёт с обычной скоростью и своим звуком.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = onPickBanner, enabled = !running) {
                        Text(if (s.bannerPath.isEmpty()) "Выбрать баннер (картинка или видео)" else "Баннер: ${state.bannerName}")
                    }
                    if (s.bannerPath.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()) {
                            Text("Вставлять баннер")
                            Switch(checked = s.bannerEnabled, onCheckedChange = { c -> onSettings { it.copy(bannerEnabled = c) } }, enabled = !running)
                        }
                        if (!s.bannerIsVideo) {
                            LabeledSlider("Сколько показывать картинку: ${s.bannerImageSeconds} с", s.bannerImageSeconds.toFloat(), 2f..10f, !running) { v ->
                                onSettings { it.copy(bannerImageSeconds = v.toInt()) }
                            }
                        }
                    }
                }
            }

            item {
                if (running) {
                    Block {
                        LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                        Text(state.status)
                        OutlinedButton(onClick = onCancel) { Text("Остановить") }
                    }
                } else {
                    Button(onClick = onStart, enabled = state.videoUri != null || state.link.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                        Text("Сделать клипы")
                    }
                }
            }

            state.error?.let { e -> item { Text(e, color = MaterialTheme.colorScheme.error) } }
            items(state.notes) { n -> Text(n, style = MaterialTheme.typography.bodySmall) }

            if (state.phase == Phase.DONE) {
                item {
                    Block {
                        Text(state.status, style = MaterialTheme.typography.titleMedium)
                        Text("Клипы лежат в Видео/Клиппер, архив — в Загрузки/Клиппер.", style = MaterialTheme.typography.bodySmall)
                        state.zipUri?.let { z ->
                            Button(onClick = { onShare(z, "application/zip") }) { Text("Поделиться ZIP") }
                        }
                    }
                }
                items(state.clips) { c ->
                    Block {
                        Text(c.file.name, style = MaterialTheme.typography.titleSmall)
                        Text("Оценка ${"%.1f".format(c.score)} · ${c.reason}", style = MaterialTheme.typography.bodySmall)
                        c.uri?.let { u -> OutlinedButton(onClick = { onShare(u, "video/mp4") }) { Text("Поделиться клипом") } }
                    }
                }
            }
            item { Text("", modifier = Modifier.padding(24.dp)) }
        }
    }
}

@Composable
private fun Block(content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean, onChange: (Float) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Slider(value = value, onValueChange = onChange, valueRange = range, enabled = enabled)
    }
}
