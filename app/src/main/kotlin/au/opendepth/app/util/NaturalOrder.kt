package au.opendepth.app.util

/**
 * Compares names the way people read them: "WPT 2" before "WPT 10", in any case. Runs of digits
 * compare by their value (leading zeros ignored, however long), the rest letter by letter without
 * case; names equal that way fall back to the plain comparison, so the order is always the same.
 * Pure, unit-tested.
 */
object NaturalOrder : Comparator<String> {

    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isAsciiDigit() && cb.isAsciiDigit()) {
                val endA = digitsEnd(a, i)
                val endB = digitsEnd(b, j)
                val numberA = a.substring(i, endA).trimStart('0')
                val numberB = b.substring(j, endB).trimStart('0')
                if (numberA.length != numberB.length) return numberA.length - numberB.length
                val byValue = numberA.compareTo(numberB)
                if (byValue != 0) return byValue
                i = endA
                j = endB
            } else {
                val byLetter = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (byLetter != 0) return byLetter
                i++
                j++
            }
        }
        val byLength = (a.length - i) - (b.length - j)
        return if (byLength != 0) byLength else a.compareTo(b)
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'

    private fun digitsEnd(text: String, start: Int): Int {
        var end = start
        while (end < text.length && text[end].isAsciiDigit()) end++
        return end
    }
}
