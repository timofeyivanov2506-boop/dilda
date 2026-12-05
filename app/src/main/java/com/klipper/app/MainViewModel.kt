package com.klipper.app

import android.app.Application
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.klipper.app.analysis.MomentFinder
import com.klipper.app.export.Exporter
import com.klipper.app.model.BannerConfig
import com.klipper.app.model.CamRect
import com.klipper.app.model.ClipInfo
import com.klipper.app.model.Layout
import com.klipper.app.model.Moment
import com.klipper.app.model.Settings
import com.klipper.app.speech.VoskManager
import com.klipper.app.twitch.TwitchSignals
import com.klipper.app.twitch.TwitchVod
import com.klipper.app.video.ClipRenderer
import com.klipper.app.video.FaceCamLocator
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

enum class Phase { IDLE, RUNNING, DONE }

data class UiState(
    val videoUri: Uri? = null,
    val videoName: String = "",
    val bannerName: String = "",
    val link: String = "",
    val settings: Settings = Settings(),
    val phase: Phase = Phase.IDLE,
    val progress: Float = 0f,
    val status: String = "",
    val clips: List<ClipInfo> = emptyList(),
    val zipUri: Uri? = null,
    val notes: List<String> = emptyList(),
    val error: String? = null
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("klipper", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(UiState(settings = loadSettings(), bannerName = prefs.getString("ban_name", "") ?: ""))
    val state: StateFlow<UiState> = _state
    private var job: Job? = null

    // ---------- настройки ----------
    private fun loadSettings(): Settings {
        val d = Settings()
        return Settings(
            clips = prefs.getInt("clips", d.clips),
            minClipSeconds = prefs.getInt("minclip", d.minClipSeconds),
            maxClipSeconds = prefs.getInt("maxclip", d.maxClipSeconds),
            speechScoring = prefs.getBoolean("speechscore", d.speechScoring),
            subtitles = prefs.getBoolean("subs", d.subtitles),
            language = prefs.getString("lang", d.language) ?: d.language,
            layout = runCatching { Layout.valueOf(prefs.getString("layout", d.layout.name)!!) }.getOrDefault(d.layout),
            bannerPath = prefs.getString("ban_path", d.bannerPath) ?: d.bannerPath,
            bannerIsVideo = prefs.getBoolean("ban_vid", d.bannerIsVideo),
            bannerEnabled = prefs.getBoolean("ban_on", d.bannerEnabled),
            bannerPause = prefs.getBoolean("ban_pause", d.bannerPause),
            bannerImageSeconds = prefs.getInt("ban_sec", d.bannerImageSeconds)
        )
    }

    fun updateSettings(f: (Settings) -> Settings) {
        _state.update { it.copy(settings = f(it.settings)) }
        val s = _state.value.settings
        prefs.edit().putInt("clips", s.clips).putInt("minclip", s.minClipSeconds).putInt("maxclip", s.maxClipSeconds).putBoolean("speechscore", s.speechScoring)
            .putBoolean("subs", s.subtitles).putString("lang", s.language).putString("layout", s.layout.name)
            .putString("ban_path", s.bannerPath).putBoolean("ban_vid", s.bannerIsVideo).putBoolean("ban_on", s.bannerEnabled)
            .putBoolean("ban_pause", s.bannerPause).putInt("ban_sec", s.bannerImageSeconds).apply()
    }

    /** Баннер: копируем выбранный файл внутрь приложения (картинка или видео), чтобы он не пропал. */
    fun setBanner(uri: Uri) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val mime = ctx.contentResolver.getType(uri) ?: ""
                    val isVideo = mime.startsWith("video/")
                    if (!isVideo && !mime.startsWith("image/")) error("нужна картинка или видео")
                    var name = "баннер"
                    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0 && c.moveToFirst()) name = c.getString(i)
                    }
                    ctx.filesDir.listFiles { f -> f.name.startsWith("banner_") }?.forEach { it.delete() }
                    val dest = File(ctx.filesDir, "banner_${System.currentTimeMillis()}." + (if (isVideo) "mp4" else "img"))
                    ctx.contentResolver.openInputStream(uri)!!.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
                    Triple(dest, isVideo, name)
                }
            }
            res.onSuccess { (f, v, n) ->
                prefs.edit().putString("ban_name", n).apply()
                updateSettings { it.copy(bannerEnabled = true, bannerPath = f.absolutePath, bannerIsVideo = v) }
                _state.update { it.copy(bannerName = n, error = null) }
            }.onFailure { e -> _state.update { it.copy(error = "Баннер: ${e.message}") } }
        }
    }

    fun setVideo(uri: Uri) {
        val ctx = getApplication<Application>()
        var name = "видео"
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) name = c.getString(i)
        }
        _state.update { it.copy(videoUri = uri, videoName = name, phase = Phase.IDLE, clips = emptyList(), zipUri = null, error = null, notes = emptyList()) }
    }

    fun setLink(text: String) { _state.update { it.copy(link = text, error = null) } }

    fun cancel() { job?.cancel() }

    // ---------- обработка ----------
    fun start() {
        val uri = _state.value.videoUri
        val link = _state.value.link.trim()
        if (uri == null && link.isEmpty()) return
        if (_state.value.phase == Phase.RUNNING) return
        _state.update { it.copy(phase = Phase.RUNNING, progress = 0f, status = "Начинаю…", clips = emptyList(), zipUri = null, error = null, notes = emptyList()) }
        val ctx = getApplication<Application>()
        ProcessingService.start(ctx)
        job = viewModelScope.launch {
            try {
                process(ctx, uri, link, _state.value.settings)
            } catch (e: CancellationException) {
                _state.update { it.copy(phase = Phase.IDLE, status = "Остановлено") }
            } catch (e: Throwable) {
                _state.update { it.copy(phase = Phase.IDLE, error = "Ошибка: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                ProcessingService.stop(ctx)
            }
        }
    }

    private fun status(text: String, p: Float? = null) =
        _state.update { it.copy(status = text, progress = p ?: it.progress) }

    private fun note(text: String) = _state.update { it.copy(notes = it.notes + text) }

    private suspend fun process(ctx: Context, localUri: Uri?, link: String, s: Settings) {
        // 0. источник: ссылка Twitch (приоритет) или файл
        val vod: TwitchVod.Resolved?
        var uri: Uri = Uri.EMPTY   // откуда читаем звук для анализа (только если не хватило сигналов Twitch)
        val dur: Double
        var cands: List<Moment> = emptyList()
        var signalMode = false
        if (link.isNotEmpty()) {
            status("Подключаюсь к Twitch…", 0.01f)
            val r = withContext(Dispatchers.IO) { TwitchVod.resolve(link) }
            vod = r
            dur = r.durationSec

            // быстрый путь: клипы зрителей и скорость чата (секунды вместо разбора всего звука)
            status("Ищу моменты, которые зрители уже нарезали…", 0.04f)
            val sig = withContext(Dispatchers.IO) { TwitchSignals.load(r.id, dur) { !isActive } }
            currentCoroutineContext().ensureActive()
            val fast = MomentFinder.fromSignals(sig, dur, s, s.clips + 2)
            if (fast.size >= min(3, s.clips)) {
                cands = fast
                signalMode = true
                note("Моменты найдены по клипам зрителей (${sig.clips.size}) и чату (${sig.chat.size} замеров). Звук всей записи не разбирался.")
            } else {
                note("Клипов зрителей и данных чата мало или Twitch их не отдал, поэтому анализирую звук записи (это дольше).")
                val audio = withContext(Dispatchers.IO) {
                    TwitchVod.downloadAudio(ctx, r, { !isActive }) { p ->
                        _state.update { it.copy(progress = 0.06f + p * 0.12f, status = "Скачиваю звук записи… ${(p * 100).toInt()}%") }
                    }
                }
                currentCoroutineContext().ensureActive()
                uri = TwitchVod.uriOf(audio)
            }
        } else {
            vod = null
            uri = localUri!!
            dur = withContext(Dispatchers.IO) {
                val m = MediaMetadataRetriever()
                try {
                    m.setDataSource(ctx, uri)
                    (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
                } finally { m.release() }
            }
        }
        require(dur > 10) { "Не удалось прочитать видео (или оно короче 10 секунд)" }

        // 1. запасной путь: ищем всплески громкости по звуку
        if (!signalMode) {
            status("Слушаю звук…", 0.2f)
            cands = withContext(Dispatchers.Default) {
                MomentFinder.candidates(ctx, uri, dur, s, if (s.speechScoring) min(s.clips + 3, 16) else s.clips + 2, { !isActive }) { p ->
                    _state.update { it.copy(progress = 0.2f + p * 0.2f, status = "Слушаю звук… ${(p * 100).toInt()}%") }
                }
            }
        }
        require(cands.isNotEmpty()) { "Не нашёл подходящих моментов" }

        // 2–3. речь (по желанию), выбор лучших, субтитры только для выбранных
        val vosk = VoskManager(ctx)
        val needModel = s.speechScoring || s.subtitles
        val model = if (!needModel) null else try {
            withContext(Dispatchers.IO) {
                if (!vosk.hasModel(s.language)) status("Скачиваю модель речи (один раз, ~45 МБ)…")
                vosk.ensureModel(s.language) { p -> _state.update { it.copy(progress = 0.4f + p * 0.05f) } }
            }
        } catch (e: Exception) {
            note("Распознавание речи недоступно (${e.message}). Клипы будут без субтитров.")
            null
        }
        var chosen: List<Moment> = emptyList()
        val pieces = HashMap<Int, TwitchVod.Piece>()
        try {
            var scored: List<Moment> = cands
            if (model != null && s.speechScoring && !signalMode) {
                scored = cands.mapIndexed { i, m ->
                    status("Слушаю речь ${i + 1}/${cands.size}…", 0.45f + 0.25f * i / cands.size)
                    val words = withContext(Dispatchers.Default) {
                        vosk.transcribe(model, uri, m.startSec, m.endSec, { p ->
                            _state.update { it.copy(status = "Слушаю речь ${i + 1}/${cands.size}… ${(p * 100).toInt()}%") }
                        }) { !isActive }
                    }
                    val (bonus, why) = VoskManager.speechBonus(words, m.endSec - m.startSec, s.skipCasino)
                    m.copy(score = m.score + bonus, reason = why.ifEmpty { m.reason }, words = words)
                }
            }

            val gap = max(if (dur >= 1800) s.minGapSeconds else s.minClipSeconds / 2, s.maxClipSeconds)
            val minScore = if (signalMode) 0.0 else s.minScore
            var pool = scored.sortedByDescending { it.score }.filter { it.score >= minScore }
            if (pool.isEmpty()) pool = scored.sortedByDescending { it.score }.take(max(1, s.clips / 2))
            val picked = ArrayList<Moment>()
            for (m in pool) {
                if (picked.size >= s.clips) break
                if (picked.none { kotlin.math.abs(it.peakSec - m.peakSec) < gap }) picked += m
            }
            picked.sortBy { it.peakSec }

            if (signalMode && vod != null) {
                // качаем только выбранные куски видео и берём субтитры прямо из них (звук всей записи не нужен)
                val sem = Semaphore(3)
                val finished = AtomicInteger(0)
                status("Скачиваю выбранные моменты 0/${picked.size}…", 0.45f)
                val res = coroutineScope {
                    picked.mapIndexed { i, m ->
                        async(Dispatchers.IO) {
                            sem.withPermit {
                                val piece = TwitchVod.downloadVideoRange(ctx, vod, m.startSec, m.endSec, "c$i") { !isActive }
                                var mm = m
                                if (model != null && s.subtitles) {
                                    val to = piece.offsetSec + (m.endSec - m.startSec)
                                    val w = withContext(Dispatchers.Default) {
                                        vosk.transcribe(model, TwitchVod.uriOf(piece.file), piece.offsetSec, to, {}) { !isActive }
                                    }
                                    mm = m.copy(words = w)
                                }
                                val n = finished.incrementAndGet()
                                _state.update { it.copy(status = "Скачиваю моменты и субтитры $n/${picked.size}…", progress = 0.45f + 0.35f * n / picked.size) }
                                Triple(i, piece, mm)
                            }
                        }
                    }.awaitAll()
                }
                res.forEach { pieces[it.first] = it.second }
                chosen = res.sortedBy { it.first }.map { it.third }
            } else
            // субтитры: только для выбранных клипов и в 3 потока
            if (model != null && s.subtitles) {
                val sem = Semaphore(3)
                val finished = AtomicInteger(0)
                status("Субтитры 0/${picked.size}…", 0.55f)
                chosen = coroutineScope {
                    picked.map { m ->
                        async(Dispatchers.Default) {
                            if (m.words.isNotEmpty()) m else sem.withPermit {
                                val w = vosk.transcribe(model, uri, m.startSec, m.endSec, {}) { !isActive }
                                val n = finished.incrementAndGet()
                                _state.update { it.copy(status = "Субтитры $n/${picked.size}…", progress = 0.55f + 0.15f * n / picked.size) }
                                m.copy(words = w)
                            }
                        }
                    }.awaitAll()
                }
            } else chosen = picked
        } finally {
            model?.close()
        }

        // 4. исходники клипов (для Twitch: качаем только нужные куски видео)
        val dir = File(ctx.filesDir, "clips").apply { deleteRecursively(); mkdirs() }
        class Job1(val m: Moment, val st: Double, val en: Double, val src: Uri, val from: Double, val to: Double, val temp: File?)
        val jobs = ArrayList<Job1>()
        for ((i, m) in chosen.withIndex()) {
            val st = m.startSec; val en = m.endSec
            if (vod != null) {
                val piece = pieces[i] ?: run {
                    status("Скачиваю фрагмент ${i + 1}/${chosen.size}…", 0.7f + 0.1f * i / chosen.size)
                    withContext(Dispatchers.IO) { TwitchVod.downloadVideoRange(ctx, vod, st, en, "c$i") { !isActive } }
                }
                jobs += Job1(m, st, en, TwitchVod.uriOf(piece.file), piece.offsetSec, piece.offsetSec + (en - st), piece.file)
            } else jobs += Job1(m, st, en, uri, st, en, null)
        }

        // 5. вебка стримера
        var cam = CamRect()
        var layout = s.layout
        if (layout == Layout.FACECAM) {
            status("Ищу вебку стримера…", 0.8f)
            val frames = ArrayList<Pair<Uri, Double>>()
            if (vod != null) jobs.take(8).forEach { j ->
                listOf(0.3, 0.7).forEach { frames += j.src to (j.from + (j.to - j.from) * it) }
            } else listOf(0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9).forEach { frames += uri to dur * it }
            val found = withContext(Dispatchers.IO) { FaceCamLocator.locate(ctx, frames) }
            if (found != null) {
                cam = found.rect
                note("Вебка стримера найдена: лицо на ${found.seen} из ${found.total} кадров.")
            } else {
                // неуверенная рамка даёт кривой кадр, поэтому лучше без вебки
                layout = Layout.GAME
                note("Вебку стримера уверенно найти не получилось, клипы собраны без неё: игра на весь экран.")
            }
        }

        // клипы, где стример показывает только вебку на весь экран (одно крупное лицо): их собираем без «двойной» вебки
        status("Проверяю, где вебка на весь экран…", 0.81f)
        val fullCam = withContext(Dispatchers.IO) {
            FaceCamLocator.fullscreenScenes(ctx, jobs.map { Triple(it.src, it.from, it.to) })
        }
        val fullCount = fullCam.count { it != null }
        if (fullCount > 0) note("В $fullCount клипах стример показывает только вебку на весь экран: они собраны одним вертикальным кадром вокруг лица.")

        // 6. монтаж
        val banner = if (s.bannerEnabled && s.bannerPath.isNotEmpty() && File(s.bannerPath).exists())
            BannerConfig(File(s.bannerPath), s.bannerIsVideo, s.bannerImageSeconds, s.bannerPause) else null
        if (s.bannerEnabled && banner == null) note("Баннер не выбран или файл пропал, клипы будут без баннера.")
        var bannerOk = 0
        val done = ArrayList<ClipInfo>()
        for ((i, j) in jobs.withIndex()) {
            status("Монтирую клип ${i + 1}/${jobs.size}…", 0.82f + 0.14f * i / jobs.size)
            val f = File(dir, "klip_%02d_%s.mp4".format(i + 1, stamp(j.m.peakSec)))
            val withBanner = ClipRenderer.render(
                ctx, j.src, j.from, j.to, layout, cam,
                if (s.subtitles) j.m.words else emptyList(), s.subtitleSize, f, banner, fullCam[i]
            )
            if (withBanner) bannerOk++
            j.temp?.delete()
            done += ClipInfo(f, j.st, j.en, j.m.score, j.m.reason)
        }
        if (banner != null) {
            note(if (bannerOk == jobs.size) "Баннер вставлен во все клипы ($bannerOk)."
                 else "Баннер вставился в $bannerOk из ${jobs.size} клипов: на остальных телефон не смог его собрать.")
        }

        // 7. сохранение: галерея + ZIP
        status("Сохраняю…", 0.96f)
        val saved = withContext(Dispatchers.IO) {
            val withUri = done.map { it.copy(uri = Exporter.saveClip(ctx, it.file)) }
            val listing = withUri.joinToString("\n") {
                "${it.file.name}: ${stamp(it.startSec)}–${stamp(it.endSec)}, оценка ${"%.1f".format(it.score)}, ${it.reason}"
            }
            withUri to Exporter.saveZip(ctx, done.map { it.file }, listing)
        }
        _state.update {
            it.copy(phase = Phase.DONE, progress = 1f, status = "Готово: ${saved.first.size} клипов",
                clips = saved.first, zipUri = saved.second)
        }
    }

    private fun stamp(sec: Double): String {
        val t = sec.toInt()
        return "%d-%02d-%02d".format(t / 3600, t % 3600 / 60, t % 60)
    }
}
