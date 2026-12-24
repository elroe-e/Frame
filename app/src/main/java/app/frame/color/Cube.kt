package app.frame.color

import java.io.InputStream

/** A 3D LUT in Adobe/Resolve .cube form. Red changes fastest, which is also the order OpenGL wants. */
class Cube(val size: Int, val min: FloatArray, val max: FloatArray, val rgb: FloatArray) {
    /** The file as other apps read it. */
    fun write(title: String): String = StringBuilder("TITLE \"${title.replace('"', ' ')}\"\nLUT_3D_SIZE $size\nDOMAIN_MIN ${min.joinToString(" ")}\nDOMAIN_MAX ${max.joinToString(" ")}\n").apply {
        for (i in rgb.indices step 3) append("%.6f %.6f %.6f\n".format(java.util.Locale.ROOT, rgb[i], rgb[i + 1], rgb[i + 2])) }.toString()

    companion object {
        fun parse(input: InputStream): Cube {
            var size = 0
            var n = 0
            val min = floatArrayOf(0f, 0f, 0f)
            val max = floatArrayOf(1f, 1f, 1f)
            var data = FloatArray(0)
            input.bufferedReader().forEachLine { raw ->
                val line = raw.trim().removePrefix("\uFEFF")
                if (line.isEmpty() || line[0] == '#') return@forEachLine
                val f = line.split(' ', '\t').filter { it.isNotEmpty() }
                when {
                    f[0] == "TITLE" -> {}
                    f[0] == "LUT_1D_SIZE" -> throw IllegalArgumentException("This is a 1D LUT. Frame needs a 3D .cube LUT.")
                    f[0] == "LUT_3D_SIZE" -> {
                        size = f[1].toInt()
                        require(size in 2..129) { "LUT size $size is not supported." }
                        data = FloatArray(size * size * size * 3)
                    }
                    f[0] == "DOMAIN_MIN" -> repeat(3) { min[it] = f[it + 1].toFloat() }
                    f[0] == "DOMAIN_MAX" -> repeat(3) { max[it] = f[it + 1].toFloat() }
                    f[0] == "LUT_3D_INPUT_RANGE" -> { min.fill(f[1].toFloat()); max.fill(f[2].toFloat()) }
                    f[0][0].isLetter() -> {}
                    else -> {
                        require(f.size >= 3 && n + 3 <= data.size) { "The LUT has more values than its size says." }
                        repeat(3) { data[n++] = f[it].toFloat() }
                    }
                }
            }
            require(size > 0) { "This is not a 3D .cube LUT." }
            require(n == data.size) { "The LUT is cut short: ${n / 3} of ${data.size / 3} colours." }
            return Cube(size, min, max, data)
        }
    }
}
