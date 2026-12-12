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
    data object Today : FastIntent
    /** «сколько будет 25 на 4»: [op] — один из + - * / %. */
    data class Calc(val a: Double, val op: Char, val b: Double) : FastIntent
    /** «напомни через 10 минут …» */
    data class RemindIn(val seconds: Int, val text: String) : FastIntent
    /** «напомни в 7 вечера …» */
    data class RemindAt(val hour: Int, val minute: Int, val text: String) : FastIntent
    enum class Ringer { Silent, Vibrate, Normal }
    data class RingerMode(val mode: Ringer) : FastIntent
    data class Navigate(val to: String) : FastIntent
    data class WebSearch(val query: String) : FastIntent
    data object Screenshot : FastIntent
    data object LockScreen : FastIntent
    /** Системные кнопки: домой, недавние, шторка, быстрые настройки, меню питания. */
    enum class Nav { Home, Recents, Notifications, QuickSettings, PowerMenu }
    data class Navigation(val nav: Nav) : FastIntent
    data class Note(val text: String) : FastIntent
    data object ReadNotes : FastIntent
    data object Coin : FastIntent
    data class Dice(val count: Int) : FastIntent
    data class RandomNumber(val from: Int, val to: Int) : FastIntent
    enum class Capture { Selfie, Video }
    data class Camera(val mode: Capture) : FastIntent
    enum class ClockAction { DismissAlarm, DismissTimer, ShowAlarms, ShowTimers, Stopwatch }
    data class ClockCmd(val action: ClockAction) : FastIntent
    data class Sms(val to: String, val text: String) : FastIntent
    data class Dial(val number: String) : FastIntent
    data class OpenUrl(val url: String) : FastIntent
    data class MapSearch(val query: String) : FastIntent
    data class VolumeLevel(val percent: Int) : FastIntent
    data class BrightnessLevel(val percent: Int) : FastIntent
    data class Rotation(val on: Boolean) : FastIntent
    enum class Page { BatterySaver, Sound, Display, Storage, Apps, Battery, Accessibility, Security, Developer, About }
    data class SettingsPage(val page: Page) : FastIntent

    companion object {
        fun parse(raw: String): FastIntent? {
            val t = normalize(raw)
            if (t.isEmpty()) return null
            // текст голосового бывает длинным и нужен как сказан: с регистром и знаками — по ним строится интонация
            voiceNote(raw.replace(uRegex("""(?i)^\s*(эй[,\s]+)?(мика|mika|hey mika)[,\s!.]*"""), "").trim())?.let { return it }
            note(raw, t)?.let { return it }
            sms(t)?.let { return it }
            if (t.split(' ').size > 10) return null
            return note(raw, t) ?: remind(t) ?: clockCmd(t) ?: alarm(t) ?: timer(t) ?: torch(t) ?: screen(t) ?: nav(t) ?: chance(t) ?:
                capture(t) ?: rotation(t) ?: page(t) ?: ringer(t) ?: setting(t) ?: volume(t) ?: levels(t) ?: media(t) ?: sms(t) ?:
                navigate(t) ?: mapSearch(t) ?: search(t) ?: url(t) ?: calc(t) ?: open(t) ?: music(t) ?: dial(t) ?: call(t) ?: time(t) ?:
                today(t) ?: battery(t)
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
            return seconds(t)?.let(::Timer)
        }

        /** Длительность во фразе: «5 минут», «полчаса», «час одну минуту»; null — не нашли. */
        private fun seconds(t: String): Int? {
            var seconds = 0
            var found = false
            if (uRegex("""\bполчаса\b|\bhalf an hour\b""").containsMatchIn(t)) { seconds += 1800; found = true }
            if (uRegex("""\bполтора часа\b""").containsMatchIn(t)) { seconds += 5400; found = true }
            for ((unit, mul) in listOf("час" to 3600, "hour" to 3600, "мин" to 60, "minute" to 60, "сек" to 1, "second" to 1)) {
                uRegex("""(\S+(?:\s+\S+)?)\s+$unit\w*""").findAll(t).forEach { m ->
                    val words = m.groupValues[1].split(' ')
                    val n = numberSuffix(words)
                    if (n != null) { seconds += n * mul; found = true }
                    else if (words.last() in setOf("на", "for", "таймер", "timer", "через", "in")) { seconds += mul; found = true }
                }
            }
            if (!found && uRegex("""\b(минуту|minute)\b""").containsMatchIn(t)) { seconds = 60; found = true }
            return if (found && seconds in 1..86_400) seconds else null
        }

        // ---- напоминания ----
        private val remindHead = uRegex("""^(напомни|напомнить|remind me)( мне)?\s+""")
        private val remindTextLead = uRegex("""^(что надо|что нужно|что|о том что|о том чтобы|чтобы|про|об|о|to)\s+""")

        private fun remind(t: String): FastIntent? {
            val head = remindHead.find(t) ?: return null
            val rest = t.substring(head.range.last + 1)
            // «через 2 часа 30 минут …» — берём самую длинную длительность, но не длиннее 6 слов (иначе съели бы и текст)
            for (lazy in listOf("", "?")) {
                val m = uRegex("""^(через|in)\s+(.*$lazy\b(?:полчаса|полтора часа|час\w*|мин\w*|сек\w*|hours?|minutes?|seconds?))(?:\s+(.*))?$""").find(rest) ?: break
                if (m.groupValues[2].split(' ').size > 6) continue
                val sec = seconds("через " + m.groupValues[2]) ?: return null
                return RemindIn(sec, remindText(m.groupValues[3]))
            }
            val at = uRegex("""^(в|на|at)\s+(.+)$""").find(rest) ?: return null
            val words = at.groupValues[2].split(' ')
            // время — самый длинный префикс из чисел и слов времени («семь тридцать вечера»)
            for (k in minOf(words.size, 5) downTo 1) {
                val time = words.take(k)
                if (!time.all { it in timeWords || units.containsKey(it) || tens.containsKey(it) || ordinals.containsKey(it) || uRegex("""^\d{1,2}([:.]\d{2})?$""").matches(it) }) continue
                val phrase = time.joinToString(" ")
                var (h, m) = clock(phrase) ?: continue
                if (uRegex("""\b(вечера|дня|pm)\b""").containsMatchIn(phrase) && h in 1..11) h += 12
                if (h !in 0..23 || m !in 0..59) return null
                return RemindAt(h, m, remindText(words.drop(k).joinToString(" ")))
            }
            return null
        }

        private val timeWords = setOf("часов", "часа", "час", "минут", "минуты", "утра", "вечера", "дня", "ночи", "am", "pm", "половину", "ровно")

        private fun remindText(raw: String): String =
            raw.trim().replace(remindTextLead, "").trim().ifEmpty { "Напоминание" }.replaceFirstChar { it.uppercase() }

        // ---- экран, звонок, навигация, поиск, счёт, дата ----
        private fun screen(t: String): FastIntent? = when {
            uRegex("""^(сделай |take a )?(скриншот|скрин|снимок экрана|screenshot)( экрана)?$""").matches(t) -> Screenshot
            uRegex("""^(заблокируй|заблокировать|блокируй|lock)( the)? (экран|телефон|screen|phone)$|^(выключи|погаси) экран$|^заблокируй$""").matches(t) -> LockScreen
            else -> null
        }

        private fun ringer(t: String): RingerMode? = when {
            uRegex("""\b(беззвучн\w*|silent mode)\b""").containsMatchIn(t) && !uRegex("""\b(выключи|отключи|убери)\b""").containsMatchIn(t) -> RingerMode(Ringer.Silent)
            uRegex("""\b(вибро\w*|на вибрацию|режим вибрации|vibrate)\b""").containsMatchIn(t) && !uRegex("""\b(выключи|отключи|убери)\b""").containsMatchIn(t) -> RingerMode(Ringer.Vibrate)
            uRegex("""^(включи звук( звонка)?|верни звук|обычный режим|выключи беззвучн\w*( режим)?|выключи вибро\w*|unmute|sound on)$""").matches(t) -> RingerMode(Ringer.Normal)
            else -> null
        }

        private fun navigate(t: String): Navigate? {
            val m = uRegex("""^(проложи маршрут|построй маршрут|маршрут|как доехать|как добраться|как дойти|отвези меня|поехали|едем|навигация|navigate|directions)\s+(?:(до|в|к|на|to)\s+)?(.+)$""").find(t) ?: return null
            val to = m.groupValues[3].trim()
            return if (to.isNotEmpty() && to.split(' ').size <= 6) Navigate(to) else null
        }

        private fun search(t: String): WebSearch? {
            val m = uRegex("""^(загугли|погугли|гугли|найди в интернете|найди в гугле|поищи в интернете|поищи в гугле|поиск в интернете|google|search for|look up)\s+(.+)$""").find(t) ?: return null
            return WebSearch(m.groupValues[2].trim())
        }

        private val calcOps = listOf(
            '%' to """процент\w* от|% от|percent of""",
            '*' to """умножить на|умножь на|помножить на|times|multiplied by|x|х|\*|на""",
            '/' to """разделить на|делить на|поделить на|подели на|divided by|/""",
            '+' to """плюс|plus|\+""",
            '-' to """минус|minus|-""",
        )

        private fun calc(t: String): Calc? {
            val m = uRegex("""^(сколько будет|посчитай|вычисли|calculate|what is|what's)\s+(.+)$""").find(t) ?: return null
            val expr = m.groupValues[2].trim()
            for ((op, words) in calcOps) {
                val e = uRegex("""^(.+?)\s*(?:$words)\s*(.+)$""").find(expr) ?: continue
                val a = calcNumber(e.groupValues[1]) ?: continue
                val b = calcNumber(e.groupValues[2]) ?: continue
                return Calc(a, op, b)
            }
            return null
        }

        private fun calcNumber(s: String): Double? {
            val w = s.trim()
            w.replace(',', '.').toDoubleOrNull()?.let { return it }
            // «сто двадцать пять»: сотни + остальное
            val parts = w.split(' ')
            hundreds[parts[0]]?.let { h -> return if (parts.size == 1) h.toDouble() else number(parts.drop(1).joinToString(" "))?.let { (h + it).toDouble() } }
            return number(w)?.toDouble()
        }

        private val hundreds = mapOf("сто" to 100, "двести" to 200, "триста" to 300, "четыреста" to 400, "пятьсот" to 500,
            "шестьсот" to 600, "семьсот" to 700, "восемьсот" to 800, "девятьсот" to 900, "тысяча" to 1000)

        // ---- заметки ----
        private val noteHead = uRegex("""(?i)^\s*(эй[,\s]+)?(мика|mika)?[,\s!.]*(запиши|сохрани|добавь|создай заметку|new note|take a note|note)\s*(заметку|в заметки|в заметки что|себе|что)?[,:]?\s+""")

        private fun note(raw: String, t: String): FastIntent? {
            if (uRegex("""^(прочитай|покажи|какие|что в|read)( мои| my)? (заметки|notes)$|^мои заметки$""").matches(t)) return ReadNotes
            if (!uRegex("""^(запиши|сохрани|добавь|создай заметку|new note|take a note|note)\b""").containsMatchIn(t)) return null
            // «запиши голосовое …» — это голосовое сообщение, «запиши видео» — камера
            if (uRegex("""^запиши (голосов\w*|аудио|войс|видео)""").containsMatchIn(t)) return null
            if (!uRegex("""\b(заметк\w*|note)\b""").containsMatchIn(t) && !t.startsWith("запиши")) return null
            val m = noteHead.find(raw) ?: return null
            val text = raw.substring(m.range.last + 1).trim().trimEnd('.', '!').ifEmpty { return null }
            return Note(text.replaceFirstChar { it.uppercase() })
        }

        // ---- система ----
        private fun nav(t: String): Navigation? = when {
            uRegex("""^(домой|на главный( экран)?|главный экран|рабочий стол|go home|home screen)$""").matches(t) -> Navigation(Nav.Home)
            uRegex("""^(недавние|последние)( приложения)?$|^(recent apps|recents)$""").matches(t) -> Navigation(Nav.Recents)
            uRegex("""^(открой |покажи )?(уведомления|шторк\w*|notifications)$""").matches(t) -> Navigation(Nav.Notifications)
            uRegex("""^(открой |покажи )?(быстрые настройки|пункт управления|quick settings)$""").matches(t) -> Navigation(Nav.QuickSettings)
            uRegex("""^(выключи|перезагрузи|перезапусти) (телефон|смартфон)$|^(меню питания|power menu)$""").matches(t) -> Navigation(Nav.PowerMenu)
            else -> null
        }

        private fun chance(t: String): FastIntent? {
            if (uRegex("""\b(монетк\w*|орел или решка|орёл или решка|coin)\b""").containsMatchIn(t)) return Coin
            uRegex("""^(брось|кинь|подбрось|roll)( (\S+))? (кубик\w*|кост\w*|dice|die)$""").find(t)?.let { m ->
                val n = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { number(it) ?: diceCount[it] } ?: 1
                return Dice(n.coerceIn(1, 6))
            }
            uRegex("""^(случайное|рандомное|random)( число| number)( от| from)? (.+?) (до|to) (.+)$""").find(t)?.let { m ->
                val a = number(m.groupValues[4]) ?: return null
                val b = calcNumber(m.groupValues[6])?.toInt() ?: return null
                return if (a < b) RandomNumber(a, b) else null
            }
            if (uRegex("""^(случайное|рандомное|random)( число| number)$""").matches(t)) return RandomNumber(1, 100)
            return null
        }

        private val diceCount = mapOf("два" to 2, "две" to 2, "три" to 3, "пару" to 2)

        private fun capture(t: String): Camera? = when {
            uRegex("""^(сделай |сфоткай |открой |давай )?(селфи|selfie|фронталк\w*|фронтальн\w* камер\w*)$""").matches(t) -> Camera(Capture.Selfie)
            uRegex("""^(сними|запиши|сними на|начни снимать|record)( на камеру)? (видео|video)$|^(видео|видеокамер\w*)$""").matches(t) -> Camera(Capture.Video)
            else -> null
        }

        private fun clockCmd(t: String): ClockCmd? = when {
            uRegex("""^(выключи|отключи|отмени|убери|останови|stop|dismiss|turn off)( этот| the)? (будильник|alarm)$""").matches(t) -> ClockCmd(ClockAction.DismissAlarm)
            uRegex("""^(выключи|отключи|отмени|убери|останови|сбрось|stop|cancel)( этот| the)? (таймер|timer)$""").matches(t) -> ClockCmd(ClockAction.DismissTimer)
            uRegex("""^(покажи|какие|открой|show)( мои| my)? (будильники|alarms)$""").matches(t) -> ClockCmd(ClockAction.ShowAlarms)
            uRegex("""^(покажи|какие|открой|show)( мои| my)? (таймеры|timers)$""").matches(t) -> ClockCmd(ClockAction.ShowTimers)
            uRegex("""^(запусти|включи|открой|start)? ?(секундомер|stopwatch)$""").matches(t) -> ClockCmd(ClockAction.Stopwatch)
            else -> null
        }

        private fun percent(s: String): Int? {
            if (uRegex("""\b(максимум|на полную|max)\b""").containsMatchIn(s)) return 100
            if (uRegex("""\b(минимум|min)\b""").containsMatchIn(s)) return 0
            if (uRegex("""\b(половин\w*|half)\b""").containsMatchIn(s)) return 50
            val m = uRegex("""\bна\s+(.+?)\s*(%|процент\w*)""").find(s) ?: uRegex("""\bto\s+(\d+)\s*(%|percent)""").find(s) ?: return null
            return (calcNumber(m.groupValues[1])?.toInt())?.takeIf { it in 0..100 }
        }

        private fun levels(t: String): FastIntent? {
            if (uRegex("""\b(громкость|звук|volume)\b""").containsMatchIn(t) && !uRegex("""\b(звонка|уведомлени\w*)\b""").containsMatchIn(t)) {
                percent(t)?.let { return VolumeLevel(it) }
            }
            if (uRegex("""\b(яркость|brightness)\b""").containsMatchIn(t)) percent(t)?.let { return BrightnessLevel(it) }
            return null
        }

        private fun rotation(t: String): Rotation? {
            if (!uRegex("""\b(автоповорот\w*|поворот экрана|auto-?rotate)\b""").containsMatchIn(t)) return null
            return when {
                uRegex("""\b(выключи|отключи|убери|off|disable)\b""").containsMatchIn(t) -> Rotation(false)
                uRegex("""\b(включи|on|enable)\b""").containsMatchIn(t) -> Rotation(true)
                else -> null
            }
        }

        private val pages = listOf(
            Page.BatterySaver to """энергосбережени\w*|экономи\w* (батаре\w*|заряда|энергии)|battery saver|power saving""",
            Page.Battery to """настройки (батаре\w*|аккумулятора)|что (жрет|ест|садит) (батарею|заряд)""",
            Page.Sound to """настройки звука|звук и вибрация|sound settings""",
            Page.Display to """настройки (экрана|дисплея)|темн\w* тем\w*|ночн\w* режим|dark mode|display settings""",
            Page.Storage to """хранилище|память телефона|storage""",
            Page.Apps to """(список )?приложени(я|й) настройки|настройки приложений|все приложения""",
            Page.Accessibility to """специальные возможности|accessibility""",
            Page.Security to """безопасность|отпечат\w*|security""",
            Page.Developer to """для разработчиков|developer options""",
            Page.About to """о телефоне|какая версия андроид\w*|версия андроид\w*|about phone""",
        )

        private fun page(t: String): SettingsPage? {
            // «включи энергосбережение» тоже ведём на страницу: Android не даёт включать его приложениям.
            // Без глагола — только если вся фраза и есть название страницы: вопросы про это должны идти модели.
            val head = uRegex("""^(открой|покажи|включи|выключи|зайди в|перейди в|open|turn on|turn off|настройки)\b""").containsMatchIn(t)
            return pages.firstOrNull { (_, p) ->
                if (head) uRegex("""\b($p)\b""").containsMatchIn(t) else uRegex("""^($p)$""").matches(t)
            }?.let { SettingsPage(it.first) }
        }

        private fun sms(t: String): Sms? {
            val m = uRegex("""^(напиши|отправь|send)\s+(смс|эсэмэс|сообщение|sms|text)\s+(.+?)[,:]?\s+(что|текст|with text|saying)[,:]?\s+(.+)$""").find(t) ?: return null
            val to = m.groupValues[3].removePrefix("для ").trim()
            return if (to.split(' ').size <= 3) Sms(to, m.groupValues[5].trim().replaceFirstChar { it.uppercase() }) else null
        }

        private fun dial(t: String): Dial? {
            val m = uRegex("""^(позвони|набери|звони|call|dial)\s+(на номер\s+|номер\s+)?([+\d][\d\s-]{4,})$""").find(t) ?: return null
            return Dial(m.groupValues[3].replace(uRegex("""[\s-]"""), ""))
        }

        private val tlds = setOf("com", "ru", "org", "net", "io", "ai", "dev", "tm", "me", "tv", "app", "co", "su", "info", "kz", "ua", "by", "uz")

        /** «открой youtube com», «зайди на mail точка ru» (точки фраза уже потеряла при разборе). */
        private fun url(t: String): OpenUrl? {
            val m = uRegex("""^(открой|зайди на|перейди на|open|go to)\s+(сайт\s+)?(.+)$""").find(t) ?: return null
            val parts = m.groupValues[3].split(' ').filter { it !in setOf("точка", "dot") }
            if (parts.size !in 2..4 || parts.last() !in tlds || !parts.all { uRegex("""^[a-z0-9-]+$""").matches(it) }) return null
            return OpenUrl("https://" + parts.joinToString("."))
        }

        private fun mapSearch(t: String): MapSearch? {
            val m = uRegex("""^(найди на карте|покажи на карте|где находится|где ближайш\w*|найди ближайш\w*|show on map|find nearby|nearest)\s+(.+)$""").find(t) ?: return null
            val lead = m.groupValues[1]
            val what = m.groupValues[2].trim()
            return MapSearch(if (lead.contains("ближайш")) "$what рядом" else what)
        }

        private fun today(t: String): Today? =
            if (uRegex("""^(какое (сегодня )?число( сегодня)?|сегодня какое число|какая (сегодня )?дата( сегодня)?|какой (сегодня )?день( недели)?( сегодня)?|what'?s the date( today)?|what day is it( today)?)$""").matches(t)) Today else null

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
        private val tens = mapOf("двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50, "шестьдесят" to 60, "семьдесят" to 70, "восемьдесят" to 80, "девяносто" to 90, "сто" to 100)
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
