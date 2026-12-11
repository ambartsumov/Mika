package com.wangzan101.mika.plus.fast

/**
 * Быстрые голосовые команды, которые телефон выполняет сам, без языковой модели: ответ за доли секунды и бесплатно.
 * [FastIntent.parse] — чистый разбор фразы (русский и английский), без Android; выполнение — в [FastCommands].
 * Не уверен в разборе — возвращает null, и фраза идёт модели как обычно.
 * Все шаблоны — через [uRegex]: иначе \b и \w в Java не считают кириллицу буквами.
 */
sealed interface FastIntent {
    data class Alarm(val hour: Int, val minute: Int) : FastIntent
    data class Timer(val seconds: Int) : FastIntent
    data class Torch(val on: Boolean) : FastIntent
    enum class VolumeStep { Up, Down, Mute, Max }
    data class Volume(val step: VolumeStep) : FastIntent
    enum class MediaKey { Play, Pause, Next, Previous }
    data class Media(val key: MediaKey) : FastIntent
    data class PlayMusic(val query: String) : FastIntent
    data class Call(val name: String) : FastIntent
    data object Time : FastIntent
    data object Battery : FastIntent
    data class OpenApp(val name: String) : FastIntent
    /** Голосовое сообщение голосом Джарвиса; [to] — кому (для подсказки), [text] — что сказать. */
    data class VoiceNote(val to: String?, val text: String) : FastIntent
    enum class SettingKind { Wifi, Bluetooth, Airplane, MobileData, Location, Nfc, DoNotDisturb, Hotspot, BrightnessUp, BrightnessDown, Camera }
    /** [on] — включить/выключить, null — просто открыть (или для яркости и камеры не важно). */
    data class Setting(val kind: SettingKind, val on: Boolean?) : FastIntent

    companion object {
        fun parse(raw: String): FastIntent? {
            val t = normalize(raw)
            if (t.isEmpty()) return null
            // текст голосового бывает длинным и нужен как сказан: с регистром и знаками — по ним строится интонация
            voiceNote(raw.replace(uRegex("""(?i)^\s*(эй[,\s]+)?(мика|mika|hey mika)[,\s!.]*"""), "").trim())?.let { return it }
            if (t.split(' ').size > 10) return null
            return alarm(t) ?: timer(t) ?: torch(t) ?: setting(t) ?: volume(t) ?: media(t) ?: open(t) ?: music(t) ?: call(t) ?: time(t) ?: battery(t)
        }

        internal fun normalize(raw: String): String = raw.lowercase()
            .replace('ё', 'е')
            .replace(uRegex("""^\s*(эй[,\s]+)?(мика|mika|hey mika)[,\s!.]*"""), "")
            .replace(uRegex("""[!?.,«»"]"""), " ")
            .replace(uRegex("""\b(пожалуйста|please|быстро|быстренько|давай|можешь|мне)\b"""), " ")
            .replace(uRegex("""\s+"""), " ")
            .trim()

        // ---- будильник ----
        private val alarmWords = uRegex("""(поставь|заведи|установи|сделай|set)?\s*(an\s+)?(будильник|alarm)\b""")
        private fun alarm(t: String): Alarm? {
            if (!alarmWords.containsMatchIn(t) && !t.startsWith("разбуди") && !t.startsWith("wake me")) return null
            val rest = t.replace(alarmWords, "").replace(uRegex("""^(разбуди меня|разбуди|wake me up|wake me)\s*"""), "")
                .replace(uRegex("""\b(на|в|at|for)\b"""), " ").trim()
            val (h0, m) = clock(rest) ?: return null
            var h = h0
            val evening = uRegex("""\b(вечера|дня|pm|вечером)\b""").containsMatchIn(rest)
            if (evening && h in 1..11) h += 12
            if (uRegex("""\b(ночи|утра|am)\b""").containsMatchIn(rest) && h == 12) h = 0
            return if (h in 0..23 && m in 0..59) Alarm(h, m) else null
        }

        /** «7:30», «7 30», «семь тридцать», «7 утра», «половину восьмого», «без пятнадцати восемь». */
        internal fun clock(s: String): Pair<Int, Int>? {
            uRegex("""(\d{1,2})[:.\s-](\d{2})\b""").find(s)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            uRegex("""половин\w*\s+(\S+)""").find(s)?.let { m -> ordinalHour(m.groupValues[1])?.let { return (it - 1).mod(24) to 30 } }
            uRegex("""без\s+(\S+(?:\s+\S+)?)\s+(\S+)$""").find(s)?.let { m ->
                val before = m.groupValues[1].replace(uRegex("""\s*минут\w*"""), "").let { genitive[it] ?: number(it) }
                val hour = number(m.groupValues[2]) ?: ordinalHour(m.groupValues[2])
                if (before != null && hour != null && before in 1..30) return (hour - 1).mod(24) to 60 - before
            }
            val words = s.split(' ').filter { it.isNotBlank() && it !in setOf("часов", "часа", "час", "минут", "минуты", "o'clock", "утра", "вечера", "дня", "ночи", "am", "pm") }
            if (words.isEmpty()) return null
            // ровно: «семь», «7»
            val n = numberPrefix(words) ?: return null
            val hour = n.first
            val minute = numberPrefix(words.drop(n.second))?.first ?: 0
            return hour to minute
        }

        // ---- таймер ----
        private fun timer(t: String): Timer? {
            if (!uRegex("""\b(таймер|timer|засеки|засечь)\b""").containsMatchIn(t)) return null
            var seconds = 0
            var found = false
            if (uRegex("""\bполчаса\b|\bhalf an hour\b""").containsMatchIn(t)) { seconds += 1800; found = true }
            if (uRegex("""\bполтора часа\b""").containsMatchIn(t)) { seconds += 5400; found = true }
            for ((unit, mul) in listOf("час" to 3600, "hour" to 3600, "мин" to 60, "minute" to 60, "сек" to 1, "second" to 1)) {
                uRegex("""(\S+(?:\s+\S+)?)\s+$unit\w*""").findAll(t).forEach { m ->
                    val words = m.groupValues[1].split(' ')
                    val n = numberSuffix(words)
                    if (n != null) { seconds += n * mul; found = true }
                    else if (words.last() in setOf("на", "for", "таймер", "timer")) { seconds += mul; found = true }
                }
            }
            if (!found && uRegex("""\b(минуту|minute)\b""").containsMatchIn(t)) { seconds = 60; found = true }
            return if (found && seconds in 1..86_400) Timer(seconds) else null
        }

        // ---- фонарик, громкость, медиа ----
        private fun torch(t: String): Torch? {
            if (!uRegex("""\b(фонарик|фонарь|flashlight|torch)\b""").containsMatchIn(t)) return null
            return when {
                uRegex("""\b(выключи|выруби|убери|off|turn off)\b""").containsMatchIn(t) -> Torch(false)
                uRegex("""\b(включи|вруби|зажги|on|turn on)\b""").containsMatchIn(t) || t.split(' ').size <= 2 -> Torch(true)
                else -> null
            }
        }

        private fun volume(t: String): Volume? = when {
            uRegex("""\b(без звука|выключи звук|mute|тишин\w*)\b""").containsMatchIn(t) -> Volume(VolumeStep.Mute)
            !uRegex("""\b(громкость|громче|тише|звук|volume|louder|quieter)\b""").containsMatchIn(t) -> null
            uRegex("""\b(на максимум|максимум|max)\b""").containsMatchIn(t) -> Volume(VolumeStep.Max)
            uRegex("""\b(громче|прибавь|увеличь|louder|up)\b""").containsMatchIn(t) -> Volume(VolumeStep.Up)
            uRegex("""\b(тише|убавь|уменьши|quieter|down)\b""").containsMatchIn(t) -> Volume(VolumeStep.Down)
            else -> null
        }

        private fun media(t: String): Media? = when {
            uRegex("""^(следующ\w*|дальше|next|skip|переключи)( трек| песн\w*| song| track)?$""").matches(t) -> Media(MediaKey.Next)
            uRegex("""^(предыдущ\w*|назад|previous|прошл\w*)( трек| песн\w*| song| track)?$""").matches(t) -> Media(MediaKey.Previous)
            uRegex("""^(пауза|стоп|останови( музыку)?|поставь на паузу|pause|stop( music)?)$""").matches(t) -> Media(MediaKey.Pause)
            uRegex("""^(продолжи|играй дальше|resume|play)$""").matches(t) -> Media(MediaKey.Play)
            else -> null
        }

        private fun music(t: String): FastIntent? {
            val m = uRegex("""^(включи|вруби|поставь|сыграй|play|put on)\s+(музыку|music|песню|трек|song)?\s*(.*)$""").find(t) ?: return null
            val what = m.groupValues[3].trim()
            val musicWord = m.groupValues[2].isNotEmpty()
            if (!musicWord && what.isEmpty()) return null
            // «включи фонарик», «включи звук» и т. п. разобраны раньше; без слова «музыка» берём только явные запросы
            if (!musicWord && uRegex("""\b(свет|вайфай|wi-?fi|блютуз|bluetooth|режим|будильник|таймер)\b""").containsMatchIn(what)) return null
            return if (what.isEmpty()) Media(MediaKey.Play) else PlayMusic(what)
        }

        private fun call(t: String): Call? {
            val m = uRegex("""^(позвони|набери|звони|call|ring)\s+(.+)$""").find(t) ?: return null
            val name = m.groupValues[2].removePrefix("to ").trim()
            return if (name.isNotEmpty() && name.split(' ').size <= 3) Call(name) else null
        }

        // ---- приложения и настройки ----
        private val settingWords = listOf(
            SettingKind.Wifi to """ва[йи][\s-]?фа[йи]|wi-?fi|wifi|интернет по вайфаю""",
            SettingKind.Bluetooth to """блю?туз\w*|bluetooth""",
            SettingKind.Airplane to """(режим )?(полета|самолета)|авиарежим\w*|airplane mode""",
            SettingKind.MobileData to """мобильн\w* (интернет|данные)|передач\w* данных|mobile data""",
            SettingKind.Location to """геолокаци\w*|местоположени\w*|gps|джипиэс|location""",
            SettingKind.Nfc to """nfc|энэфси""",
            SettingKind.DoNotDisturb to """(режим )?не беспокоить|do not disturb""",
            SettingKind.Hotspot to """точк\w* доступа|раздач\w*( интернета)?|модем|hotspot""",
        )

        private fun setting(t: String): Setting? {
            if (uRegex("""\b(сфотографируй|сделай фото|сделай снимок|камер\w*|take a photo|camera)\b""").containsMatchIn(t) &&
                !uRegex("""\b(выключи|закрой)\b""").containsMatchIn(t)) return Setting(SettingKind.Camera, null)
            if (uRegex("""\b(ярче|яркость (выше|больше|на максимум|прибавь)|прибавь яркость|brighter)\b""").containsMatchIn(t)) return Setting(SettingKind.BrightnessUp, null)
            if (uRegex("""\b(темнее|яркость (ниже|меньше|убавь)|убавь яркость|dimmer)\b""").containsMatchIn(t)) return Setting(SettingKind.BrightnessDown, null)
            val kind = settingWords.firstOrNull { (_, p) -> uRegex("""\b($p)\b""").containsMatchIn(t) }?.first ?: return null
            val on = when {
                uRegex("""\b(выключи|выруби|отключи|убери|off|turn off|disable)\b""").containsMatchIn(t) -> false
                uRegex("""\b(включи|вруби|подключи|on|turn on|enable|поставь)\b""").containsMatchIn(t) -> true
                uRegex("""\b(открой|настрой|покажи|open)\b""").containsMatchIn(t) -> null
                else -> return null
            }
            return Setting(kind, on)
        }

        private fun voiceNote(t: String): VoiceNote? {
            val m = uRegex("""(?i)^(запиши|отправь|скинь|сделай|пошли)\s+(голосовое|голосовуху|голосовушку|аудио|войс)(\s+сообщение)?[,:]?\s+(.+)$""").find(t) ?: return null
            val rest = m.groupValues[4].trim()
            val split = uRegex("""(?i)^(.*?)[,:]?\s*\b(что|скажи|со словами|с текстом)\b[,:]?\s+(.+)$""").find(rest)
            val to = split?.groupValues?.get(1)?.removePrefix("для ")?.trim(' ', ',', ':')?.takeIf { it.isNotEmpty() && it.split(' ').size <= 3 }
            val text = (split?.groupValues?.get(3) ?: rest).trim().replaceFirstChar { it.uppercase() }
            return if (text.isNotEmpty()) VoiceNote(to, text) else null
        }

        private fun open(t: String): OpenApp? {
            val m = uRegex("""^(открой|запусти|зайди в|перейди в|open|launch|start)\s+(приложение\s+|app\s+)?(.+)$""").find(t) ?: return null
            val name = m.groupValues[3].trim()
            return if (name.isNotEmpty() && name.split(' ').size <= 4) OpenApp(name) else null
        }

        private fun time(t: String): Time? =
            if (uRegex("""^(сколько (сейчас )?времени|который час|какое время|what time is it|время)$""").matches(t)) Time else null

        private fun battery(t: String): Battery? =
            if (uRegex("""^(сколько|какой)?\s*(заряд\w*)?\s*(батаре\w*|телефона|battery)?$""").matches(t) &&
                uRegex("""заряд|батаре|battery""").containsMatchIn(t)) Battery else null

        // ---- числа ----
        private val units = mapOf(
            "ноль" to 0, "один" to 1, "одна" to 1, "одну" to 1, "два" to 2, "две" to 2, "три" to 3, "четыре" to 4, "пять" to 5,
            "шесть" to 6, "семь" to 7, "восемь" to 8, "девять" to 9, "десять" to 10, "одиннадцать" to 11, "двенадцать" to 12,
            "тринадцать" to 13, "четырнадцать" to 14, "пятнадцать" to 15, "шестнадцать" to 16, "семнадцать" to 17,
            "восемнадцать" to 18, "девятнадцать" to 19,
            "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
            "ten" to 10, "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        )
        private val tens = mapOf("двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50, "шестьдесят" to 60, "девяносто" to 90, "сто" to 100)
        private val ordinals = mapOf(
            "первого" to 1, "второго" to 2, "третьего" to 3, "четвертого" to 4, "пятого" to 5, "шестого" to 6, "седьмого" to 7,
            "восьмого" to 8, "девятого" to 9, "десятого" to 10, "одиннадцатого" to 11, "двенадцатого" to 12,
        )

        /** «без пяти восемь»: сколько минут до часа, в родительном падеже. */
        private val genitive = mapOf("пяти" to 5, "десяти" to 10, "пятнадцати" to 15, "двадцати" to 20, "двадцати пяти" to 25, "одной" to 1, "двух" to 2, "трех" to 3)

        private fun ordinalHour(w: String): Int? = ordinals[w] ?: w.toIntOrNull()

        internal fun number(s: String): Int? = numberPrefix(s.trim().split(' '))?.takeIf { it.second == s.trim().split(' ').size }?.first

        /** Число в начале списка слов: «7», «двадцать пять», «сорок»; вторым — сколько слов заняло. */
        private fun numberPrefix(words: List<String>): Pair<Int, Int>? {
            if (words.isEmpty()) return null
            words[0].toIntOrNull()?.let { return it to 1 }
            tens[words[0]]?.let { t ->
                val u = words.getOrNull(1)?.let { units[it] }?.takeIf { it in 1..9 }
                return if (u != null) (t + u) to 2 else t to 1
            }
            units[words[0]]?.let { return it to 1 }
            return null
        }

        /** Число в конце списка слов: «на 5», «двадцать пять». */
        private fun numberSuffix(words: List<String>): Int? {
            if (words.size >= 2) number(words.takeLast(2).joinToString(" "))?.let { return it }
            return number(words.last())
        }
    }
}

/**
 * Шаблон, в котором \b и \w понимают кириллицу. В обычной Java для этого нужен флаг (?U), а регулярки Android (ICU)
 * и так юникодные и флаг (?U) не знают — падают с PatternSyntaxException.
 */
internal fun uRegex(pattern: String): Regex = if (onAndroid) Regex(pattern) else Regex("(?U)$pattern")

private val onAndroid = System.getProperty("java.vendor").orEmpty().contains("Android", ignoreCase = true)
