package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** The quicker place search lists the same places in the same order: the plain way is kept here and both are compared. */
class PlaceSpeedTest {
    private val d = ShuttleModel.parse(listOf("src/main/assets/bus.json", "app/src/main/assets/bus.json").map { java.io.File(it) }.first { it.exists() }.readText())

    private fun lower(s: String) = s.lowercase(Locale.ROOT)
    private fun split(s: String) = s.split(Regex("[^a-z0-9']+")).filter { it.isNotEmpty() }
    private fun words(q: String) = lower(q).replace(Regex("""\b(?:kk|kolej(?:\s+kediaman)?)[\s\-]*(\d{1,2})\b"""), "kk$1")
        .split(Regex("\\s+")).filter { it.isNotBlank() }

    private fun rank(p: ShuttleModel.Place, words: List<String>): Int {
        val q = words.joinToString(" ")
        val name = lower(p.name)
        val bare = name.replace(Regex("""^(?:lrt|mrt|monorail|brt|ktm)\s+"""), "")
        val akas = p.aka.map { lower(it) }
        return when {
            name == q || bare == q || akas.any { it == q } || lower(p.id) == q -> 0
            name.startsWith(q) || bare.startsWith(q) || akas.any { it.startsWith(q) } -> 1
            words.all { w -> split(name).any { it.startsWith(w) } } -> 2
            else -> 3
        }
    }

    private fun matches(p: ShuttleModel.Place, words: List<String>): Boolean {
        val parts = split(lower(p.name))
        val akas = p.aka.flatMap { lower(it).split(" ") }
        val line = lower(p.line).split(" ")
        if (words.all { w -> parts.any { it.startsWith(w) } || akas.any { it.startsWith(w) } || line.any { it.startsWith(w) } || lower(p.id).startsWith(w) }) return true
        if (words.size < 2 && words.none { it.length >= 6 }) return false
        val joined = words.joinToString("")
        return (listOf(p.name) + p.aka).map { lower(it) }.any { n ->
            val of = split(n)
            of.indices.any { i -> of.drop(i).joinToString("").startsWith(joined) } || (words.size == 1 && n.replace(Regex("[^a-z0-9]"), "").startsWith(joined))
        }
    }

    private val queries = listOf("", " ", "a", "k", "l", "s", "u", "1", "um", "kk", "kk1", "kk 8", "KK-8", "kolej 8", "kolej kediaman 12", "KK12", "kk13",
        "fsktm", "FCSIT", "api", "pasum", "pj", "usj", "lrt", "mrt", "brt", "ktm", "rapid", "kl1109", "R1102", "umc", "UMC",
        "Faculty of Engineering", "faculty of", "library", "perpustakaan", "perpustakaan um", "sentral", "KL Sentral", "kl gateway",
        "mid valley", "midvalley", "bangsarsouth", "bangsar south", "universiti", "LRT Universiti", "lrt ampang", "LRT Ampang Park",
        "Putrajaya Sentral", "kajang line", "masjid jamek", "pantai", "hospital", "fakulti", "akademi", "pusat", "dewan", "kompleks", "pintu",
        "enginering", "libary", "midvaley", "universty", "zzzz", "za'ba", "tun ahmad", "stesen", "jalan universiti", "the library")

    @Test fun sameMatchesInTheSameOrder() {
        for (q in queries) {
            val w = words(q)
            assertEquals(q, w, placeWords(q))
            val old = if (w.isEmpty()) emptyList() else d.places.values.filter { matches(it, w) }
                .sortedWith(compareBy<ShuttleModel.Place> { rank(it, w) }
                    .thenBy { p -> p.lat?.let { MyPlaces.metersFromUm(it, p.lng ?: 0.0) / 500 } ?: 0 }
                    .thenBy { lower(it.name) })
            assertEquals(q, old.map { it.id }, rankPlaces(d.places.values, q).map { it.id })
        }
    }
}
