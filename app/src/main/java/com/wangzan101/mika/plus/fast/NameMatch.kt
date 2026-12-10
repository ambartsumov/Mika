package com.wangzan101.mika.plus.fast

/**
 * Нечёткое сопоставление того, что сказали голосом, с именами контактов и приложений, без сети.
 * Понимает падежи («маме», «Артёму», «Саше»), уменьшительные («Дима» ↔ «Дмитрий»), латиницу («Artem» ↔ «Артём»)
 * и опечатки распознавания (расстояние Левенштейна). Чистая логика, без Android.
 */
object NameMatch {
    data class Scored<T>(val item: T, val label: String, val score: Double)

    /** Решение по списку кандидатов: один уверенный, несколько похожих (переспросить) или никто. */
    sealed interface Pick<out T> {
        data class One<T>(val hit: Scored<T>) : Pick<T>
        data class Ask<T>(val options: List<Scored<T>>) : Pick<T>
        data object None : Pick<Nothing>
    }

    const val MIN = 0.62
    private const val SURE = 0.9
    private const val GAP = 0.12

    fun <T> pick(spoken: String, items: List<T>, label: (T) -> String, maxOptions: Int = 4): Pick<T> {
        val ranked = items.map { Scored(it, label(it), score(spoken, label(it))) }
            .filter { it.score >= MIN }
            .sortedByDescending { it.score }
            .distinctBy { norm(it.label) }
        val top = ranked.firstOrNull() ?: return Pick.None
        val second = ranked.getOrNull(1)
        return when {
            second == null -> Pick.One(top)
            top.score >= SURE && top.score - second.score >= GAP -> Pick.One(top)
            top.score - second.score >= 0.25 -> Pick.One(top)
            else -> Pick.Ask(ranked.take(maxOptions).filter { top.score - it.score < 0.25 })
        }
    }

    /** 0..1: насколько [spoken] («Артёму Петрову») похоже на [label] («Артём Петров», «Petrov Artem»). */
    fun score(spoken: String, label: String): Double {
        val q = words(spoken).filter { it !in filler }.ifEmpty { words(spoken) }
        val l = words(label).flatMap { listOf(it, latin(it)) }.distinct()
        if (q.isEmpty() || l.isEmpty()) return 0.0
        // каждое сказанное слово — к лучшему слову имени; итог — среднее, с бонусом, если совпали все слова имени
        val per = q.map { w -> forms(w).maxOf { f -> l.maxOf { word(f, it) } } }
        val base = per.average()
        val coverage = words(label).count { lw -> q.any { qw -> forms(qw).any { word(it, lw) >= 0.85 || word(it, latin(lw)) >= 0.85 } } }
            .toDouble() / words(label).size
        return (base * 0.7 + coverage * 0.3).coerceIn(0.0, 1.0)
    }

    private fun word(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.length >= 3 && b.startsWith(a)) return 0.92 // «арт» → «артем»
        if (b.length >= 3 && a.startsWith(b) && a.length - b.length <= 2) return 0.9
        nick[latin(a)]?.let { if (latin(b) in it) return 0.95 }
        val d = lev(a, b)
        return 1.0 - d.toDouble() / maxOf(a.length, b.length)
    }

    /** Возможные начальные формы слова, сказанного в падеже: «маме» → мама, «артему» → артем, «саше» → саша. */
    internal fun forms(w: String): List<String> {
        val out = linkedSetOf(w)
        val endings = listOf(
            "ому" to "", "ему" to "", "ею" to "ей", "ой" to "а", "ей" to "я", "у" to "", "е" to "а", "е" to "я", "и" to "а",
            "и" to "я", "ю" to "я", "а" to "", "ом" to "", "ем" to "", "у" to "а", "ую" to "ая",
        )
        for ((end, base) in endings) if (w.length > end.length + 2 && w.endsWith(end)) out += w.dropLast(end.length) + base
        return (out + out.map(::latin)).distinct()
    }

    internal fun words(s: String): List<String> = norm(s).split(' ').filter { it.isNotBlank() }

    internal fun norm(s: String): String = s.lowercase().replace('ё', 'е')
        .replace(Regex("""(?U)[^\w\s]"""), " ").replace(Regex("""(?U)\s+"""), " ").trim()

    private val lat = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y",
        'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
        'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "sch", 'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e",
        'ю' to "yu", 'я' to "ya",
    )

    /** Кириллица → латиница (для контактов, записанных латиницей); латиница не меняется. */
    internal fun translit(w: String): String = buildString { for (c in w) append(lat[c] ?: c.toString()) }

    /** Единая латиница для сравнения: «алексей» → aleksey, «Alexey» → aleksey (x → ks, j → y). */
    internal fun latin(w: String): String = translit(w).replace("x", "ks").replace("j", "y").replace("iy", "y")

    private val nickGroups = listOf(
        "александр саша саня шура алекс", "александра саша", "дмитрий дима димас", "алексей леша леха", "сергей сережа серега",
        "андрей андрюша", "артем тема", "михаил миша", "николай коля", "владимир вова володя", "евгений женя", "евгения женя",
        "анастасия настя", "екатерина катя", "мария маша", "наталья наташа", "ольга оля", "елена лена", "татьяна таня",
        "юлия юля", "анна аня", "павел паша", "иван ваня", "максим макс", "никита ник", "константин костя", "виктор витя",
        "григорий гриша", "станислав стас слава", "вячеслав слава", "ярослав слава", "роман рома", "денис дэн", "илья илюха",
        "мама мамуля мам", "папа папуля пап", "бабушка бабуля", "дедушка деда дед", "брат братишка", "сестра сестренка",
    )
    private val nick: Map<String, Set<String>> = buildMap<String, MutableSet<String>> {
        for (g in nickGroups) {
            val ws = g.split(' ').map(::latin)
            for (w in ws) getOrPut(w) { mutableSetOf() }.addAll(ws - w)
        }
    }

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]
            d[0] = i
            for (j in 1..b.length) {
                val cur = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = d[j]
                d[j] = cur
            }
        }
        return d[b.length]
    }

    /** Ответ на «кому именно?»: «первому», «второй», «3», «Петрову», «никому». null — ответ не про выбор. */
    fun choose(reply: String, labels: List<String>): Int? {
        val t = norm(reply)
        if (Regex("""(?U)\b(отмена|отмени|никому|никакой|не надо|cancel|stop|не звони)\b""").containsMatchIn(t)) return CANCEL
        val ordinals = listOf("перв|first|один|1", "втор|second|два|2", "трет|third|три|3", "четв|fourth|четыре|4")
        ordinals.forEachIndexed { i, p ->
            if (i < labels.size && Regex("""(?U)^(\S+\s+)?($p)\w*(\s+\S+)?$""").matches(t)) return i
        }
        // хватает одного слова, которое отличает вариант: «Сидорову», «Петрову звони»
        val q = words(t).flatMap(::forms)
        val per = labels.map { l -> words(l).map(::latin).maxOf { lw -> q.maxOf { word(latin(it), lw) } } }
        val best = per.indices.maxByOrNull { per[it] } ?: return null
        val second = per.indices.filter { it != best }.maxOfOrNull { per[it] } ?: 0.0
        return if (per[best] >= 0.85 && per[best] - second >= 0.05) best else null
    }

    const val CANCEL = -1

    /** Слова, которые говорят вокруг имени: «в додо», «к маме», «to mom». */
    private val filler = setOf("в", "во", "на", "к", "ко", "для", "у", "по", "to", "the", "my", "моей", "моему", "мой", "моя")
}
