package dk.kasvan.afgang

/**
 * En lille JSON-læser uden afhængigheder. Den bruges både i app'en og i prøverne på byggemaskinen,
 * så tolkningen af Rejseplanens svar er den samme begge steder.
 *
 * Resultatet er Map<String, Any?>, List<Any?>, String, Double, Boolean eller null.
 */
object Json {
    fun læs(tekst: String): Any? {
        val p = Læser(tekst)
        p.mellemrum()
        val v = p.værdi()
        p.mellemrum()
        if (p.i < tekst.length) throw IllegalArgumentException("Uventet tegn efter JSON ved ${p.i}")
        return v
    }

    private class Læser(val s: String) {
        var i = 0

        fun mellemrum() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun værdi(): Any? {
            mellemrum()
            if (i >= s.length) throw IllegalArgumentException("JSON slutter for tidligt")
            return when (val c = s[i]) {
                '{' -> objekt()
                '[' -> liste()
                '"' -> streng()
                't' -> ord("true", true)
                'f' -> ord("false", false)
                'n' -> ord("null", null)
                else -> if (c == '-' || c.isDigit()) tal() else throw IllegalArgumentException("Uventet tegn '$c' ved $i")
            }
        }

        private fun ord(o: String, v: Any?): Any? {
            if (!s.startsWith(o, i)) throw IllegalArgumentException("Ventede $o ved $i")
            i += o.length
            return v
        }

        private fun objekt(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++
            mellemrum()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                mellemrum()
                val k = streng()
                mellemrum()
                if (i >= s.length || s[i] != ':') throw IllegalArgumentException("Ventede : ved $i")
                i++
                m[k] = værdi()
                mellemrum()
                if (i >= s.length) throw IllegalArgumentException("JSON slutter i et objekt")
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return m }
                    else -> throw IllegalArgumentException("Ventede , eller } ved $i")
                }
            }
        }

        private fun liste(): List<Any?> {
            val l = ArrayList<Any?>()
            i++
            mellemrum()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                l.add(værdi())
                mellemrum()
                if (i >= s.length) throw IllegalArgumentException("JSON slutter i en liste")
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return l }
                    else -> throw IllegalArgumentException("Ventede , eller ] ved $i")
                }
            }
        }

        private fun streng(): String {
            if (s[i] != '"') throw IllegalArgumentException("Ventede \" ved $i")
            i++
            val b = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        val e = s[i++]
                        when (e) {
                            '"', '\\', '/' -> b.append(e)
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000C')
                            'n' -> b.append('\n')
                            'r' -> b.append('\r')
                            't' -> b.append('\t')
                            'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> b.append(e)
                        }
                    }
                    else -> b.append(c)
                }
            }
            throw IllegalArgumentException("Streng uden slutning")
        }

        private fun tal(): Double {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            return s.substring(start, i).toDouble()
        }
    }
}

/* Små hjælpere til Rejseplanens svar, hvor et felt kan være ét objekt ELLER en liste af dem */

@Suppress("UNCHECKED_CAST")
fun Any?.obj(): Map<String, Any?>? = this as? Map<String, Any?>

fun Any?.liste(): List<Any?> = when (this) {
    null -> emptyList()
    is List<*> -> this
    else -> listOf(this)
}

fun Map<String, Any?>.tekst(k: String): String? = when (val v = this[k]) {
    null -> null
    is String -> v
    is Double -> if (v == Math.floor(v)) v.toLong().toString() else v.toString()
    else -> v.toString()
}

fun Map<String, Any?>.sandt(k: String): Boolean = when (val v = this[k]) {
    is Boolean -> v
    is String -> v == "true"
    else -> false
}
