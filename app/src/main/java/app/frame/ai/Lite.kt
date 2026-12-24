package app.frame.ai

import android.content.Context
import android.os.Build
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.Closeable
import java.io.File

/** Where a network can run. */
enum class Chip(val label: String) { NPU("AI chip"), GPU("graphics chip"), CPU("processor") }

/** Runs networks with Google's LiteRT. */
class Lite(c: Context, private val chip: Chip) : Closeable {
    private val env = c.applicationInfo.nativeLibraryDir.let { dir ->
        // The AI chip loads its own half of Qualcomm's library, and looks for it here.
        if (chip == Chip.NPU) android.system.Os.setenv("ADSP_LIBRARY_PATH", dir, true)
        Environment.create(if (chip == Chip.NPU) mapOf(Environment.Option.DispatchLibraryDir to dir) else emptyMap())
    }
    private val open = ArrayList<LiteNet>()

    /** False when each network must copy its inputs, because this chip cannot read another network's memory. */
    var share = true

    fun load(f: File, on: Chip = chip): LiteNet {
        val o = when (on) {
            Chip.NPU -> CompiledModel.Options(Accelerator.NPU).apply { qualcommOptions = CompiledModel.QualcommOptions(htpPerformanceMode = CompiledModel.QualcommOptions.HtpPerformanceMode.SUSTAINED_HIGH_PERFORMANCE) }
            Chip.GPU -> CompiledModel.Options(Accelerator.GPU, Accelerator.CPU)
            Chip.CPU -> CompiledModel.Options(Accelerator.CPU).apply { cpuOptions = CompiledModel.CpuOptions(numThreads = 4) }
        }
        return LiteNet(CompiledModel.create(f.path, o, env), this).also { open += it }
    }

    override fun close() { open.asReversed().forEach { it.close() }; env.close() }
}

private class LiteBuf(val b: TensorBuffer) : Buf {
    override fun write(v: FloatArray) = b.writeFloat(v)
    override fun read(): FloatArray = b.readFloat()
    override fun close() = b.close()
}

class LiteNet(private val m: CompiledModel, private val lite: Lite) : Net {
    private val made = ArrayList<LiteBuf>()
    private val own = HashMap<String, LiteBuf>()

    /** Whether no part of the network fell back to the processor. */
    val whole get() = runCatching { m.isFullyAccelerated() }.getOrDefault(false)

    override fun input(name: String): Buf = LiteBuf(m.createInputBuffer(name)).also { made += it }
    override fun output(name: String): Buf = LiteBuf(m.createOutputBuffer(name)).also { made += it }
    override fun run(into: Map<String, Buf>, out: Map<String, Buf>) {
        fun of(b: Buf) = (b as LiteBuf).b
        val given = if (lite.share) into.mapValues { of(it.value) } else into.mapValues { (k, v) ->
            if (v in made) of(v) else own.getOrPut(k) { LiteBuf(m.createInputBuffer(k)).also { made += it } }.also { it.write(v.read()) }.b
        }
        m.run(given, out.mapValues { of(it.value) })
    }
    override fun close() { made.forEach { runCatching { it.close() } }; made.clear(); m.close() }
}

/** The phone's chip, such as SM8650. */
val soc: String get() = Regex("SM\\d{4}").find(Build.SOC_MODEL.uppercase())?.value ?: Build.SOC_MODEL
