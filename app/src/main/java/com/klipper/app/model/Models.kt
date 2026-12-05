package com.klipper.app.model

import java.io.File

enum class Layout(val title: String) {
    FACECAM("Вебка сверху + игра снизу"),
    GAME("Только игра (по центру)")
}

/** Настройки, как в config.json десктопной версии. */
data class Settings(
    val clips: Int = 10,
    val minClipSeconds: Int = 30,   // длина клипа подбирается в этих границах
    val maxClipSeconds: Int = 60,
    val speechScoring: Boolean = false, // уточнять отбор по речи (медленно)
    val minGapSeconds: Int = 90,
    val skipStartSeconds: Int = 180,
    val skipEndSeconds: Int = 120,
    val minScore: Double = 2.0,
    val subtitles: Boolean = true,
    val language: String = "ru",          // "ru" | "en"
    val layout: Layout = Layout.FACECAM,
    val subtitleSize: Int = 64,
    val skipCasino: Boolean = true,
    val bannerEnabled: Boolean = false,      // вставлять баннер в середине клипа
    val bannerPath: String = "",             // копия файла баннера внутри приложения
    val bannerIsVideo: Boolean = false,
    val bannerPause: Boolean = true,         // пока идёт баннер, видео стоит на паузе (звук идёт)
    val bannerImageSeconds: Int = 4          // сколько показывать баннер-картинку
)

/** Баннер для вставки в клип. */
class BannerConfig(val file: File, val isVideo: Boolean, val imageSeconds: Int, val pause: Boolean)

/** Прямоугольник вебки в долях кадра (0..1), как "facecam" в config.json. */
data class CamRect(val x: Float = 0f, val y: Float = 0f, val w: Float = 0.262f, val h: Float = 0.29f)

data class Moment(
    val peakSec: Double,
    val score: Double,
    val reason: String = "",
    val words: List<Word> = emptyList(),  // слова в окне клипа, время от начала клипа
    val startSec: Double = 0.0,
    val endSec: Double = 0.0
)

data class Word(val text: String, val startSec: Double, val endSec: Double)

data class ClipInfo(
    val file: File, val startSec: Double, val endSec: Double, val score: Double, val reason: String,
    val uri: android.net.Uri? = null   // ссылка в галерее (Movies/Клиппер), для «Поделиться»
)
