package app.newkeyboard

/**
 * Basic Avro-style phonetic conversion (downloadable bn-avro pack).
 * Covers common consonants, vowel signs and conjuncts; not yet the full
 * Avro rule set — grows with testing.
 */
object Avro {

    private val consonants = linkedMapOf(
        "kkh" to "ক্ষ", "kh" to "খ", "gh" to "ঘ", "chh" to "ছ", "ch" to "চ",
        "jh" to "ঝ", "th" to "থ", "dh" to "ধ", "ph" to "ফ", "bh" to "ভ",
        "sh" to "শ", "ng" to "ং", "k" to "ক", "g" to "গ", "c" to "চ",
        "j" to "জ", "t" to "ত", "d" to "দ", "n" to "ন", "p" to "প",
        "f" to "ফ", "b" to "ব", "v" to "ভ", "m" to "ম", "y" to "য়",
        "r" to "র", "l" to "ল", "s" to "স", "h" to "হ", "z" to "জ",
        "T" to "ট", "D" to "ড", "N" to "ণ", "S" to "ষ", "R" to "ড়"
    )

    private val vowels = linkedMapOf(
        "oi" to "ৈ", "ou" to "ৌ", "aa" to "া", "ee" to "ী", "oo" to "ূ",
        "a" to "া", "i" to "ি", "u" to "ু", "e" to "ে", "o" to "ো"
    )

    private val independentVowels = mapOf(
        "ৈ" to "ঐ", "ৌ" to "ঔ", "া" to "আ", "ী" to "ঈ", "ূ" to "ঊ",
        "ি" to "ই", "ু" to "উ", "ে" to "এ", "ো" to "ও"
    )

    fun convert(input: String): String {
        val out = StringBuilder()
        var i = 0
        var lastWasConsonant = false
        while (i < input.length) {
            val rest = input.substring(i)
            val consonant = consonants.entries.firstOrNull { rest.startsWith(it.key) }
            val vowel = vowels.entries.firstOrNull { rest.startsWith(it.key) }
            when {
                consonant != null && (vowel == null || consonant.key.length >= vowel.key.length) -> {
                    if (lastWasConsonant) out.append("্")
                    out.append(consonant.value)
                    i += consonant.key.length
                    lastWasConsonant = true
                }
                vowel != null -> {
                    if (lastWasConsonant) {
                        out.append(vowel.value)
                    } else {
                        out.append(independentVowels[vowel.value] ?: vowel.value)
                    }
                    i += vowel.key.length
                    lastWasConsonant = false
                }
                else -> {
                    out.append(input[i])
                    i++
                    lastWasConsonant = false
                }
            }
        }
        return out.toString()
    }
}
