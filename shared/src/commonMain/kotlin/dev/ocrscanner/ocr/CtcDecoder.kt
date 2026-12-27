package dev.ocrscanner.ocr

data class DecodedText(val text: String, val confidence: Float)

/**
 * Reads the recognizer's output. Each time step scores every character, plus a "blank".
 * Take the best at each step, drop repeats, then drop blanks.
 *
 * The model knows about 18,700 characters. Only printable ASCII is considered here, which is
 * faster and stops an English label from being read as a look-alike character.
 */
class CtcDecoder(dictionary: List<String>) {
    private val classCount = dictionary.size + 2
    private val classes: IntArray
    private val characters: CharArray

    init {
        val ids = ArrayList<Int>()
        val chars = ArrayList<Char>()
        ids += 0 // blank
        chars += '\u0000'
        dictionary.forEachIndexed { index, entry ->
            if (entry.length == 1 && entry[0] in '!'..'~') { ids += index + 1; chars += entry[0] }
        }
        ids += classCount - 1 // PaddleOCR adds the space after the dictionary
        chars += ' '
        classes = ids.toIntArray()
        characters = chars.toCharArray()
    }

    fun decode(output: FloatTensor): DecodedText {
        val steps = output.shape[1]
        require(output.shape[2] == classCount) {
            "Model has ${output.shape[2]} classes but the dictionary needs $classCount"
        }
        val text = StringBuilder()
        var total = 0f
        var previous = 0
        for (step in 0 until steps) {
            val row = step * classCount
            var best = 0
            var bestScore = -Float.MAX_VALUE
            for (i in classes.indices) {
                val score = output.data[row + classes[i]]
                if (score > bestScore) { bestScore = score; best = i }
            }
            if (best != 0 && best != previous) {
                text.append(characters[best])
                total += bestScore
            }
            previous = best
        }
        return DecodedText(text.toString().trim(), if (text.isEmpty()) 0f else total / text.length)
    }
}
