package com.aimusicmaster.app.remix.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer

/** ONNX Runtime sessions of the remix studio (CPU). The same code runs on the phone and in the JVM tests. */
private fun options(threads: Int) = OrtSession.SessionOptions().apply {
    setIntraOpNumThreads(threads.coerceAtLeast(1))
    setInterOpNumThreads(1)
    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
    // Memory: with ONNX Runtime's arena and memory-pattern planning the separation network peaks at ~4.7 GB;
    // without them ~2.2 GB for the same speed (measured: tools/remix/bench_ort.py). Phones need the latter.
    setCPUArenaAllocator(false)
    setMemoryPatternOptimization(false)
}

class OrtDemucs(model: File, threads: Int) : SeparationNetwork {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = options(threads)
    private val session = env.createSession(model.absolutePath, opts)
    override val sources = SOURCES

    override fun run(mix: FloatBuffer, spec: FloatBuffer, outSpec: FloatBuffer, outWave: FloatBuffer) {
        val S = sources.size.toLong()
        val seg = DemucsSeparator.SEGMENT.toLong()
        val bins = DemucsSeparator.BINS.toLong(); val frames = DemucsSeparator.FRAMES.toLong()
        mix.rewind(); spec.rewind(); outSpec.rewind(); outWave.rewind()
        OnnxTensor.createTensor(env, mix, longArrayOf(1, 2, seg)).use { tMix ->
            OnnxTensor.createTensor(env, spec, longArrayOf(1, 4, bins, frames)).use { tSpec ->
                OnnxTensor.createTensor(env, outSpec, longArrayOf(1, S, 4, bins, frames)).use { oSpec ->
                    OnnxTensor.createTensor(env, outWave, longArrayOf(1, S, 2, seg)).use { oWave ->
                        // outputs written straight into our direct buffers (no copy of the 66 MB spectrogram)
                        session.run(mapOf("mix" to tMix, "spec" to tSpec), mapOf("out_spec" to oSpec, "out_wave" to oWave))
                            .close()
                    }
                }
            }
        }
    }

    override fun close() {
        session.close(); opts.close()
    }

    companion object {
        /** htdemucs_6s source order. */
        val SOURCES = listOf("drums", "bass", "other", "vocals", "guitar", "piano")
    }
}

class OrtBasicPitch(model: File, threads: Int) : NoteNetwork {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = options(threads)
    private val session = env.createSession(model.absolutePath, opts)
    private val input = session.inputNames.first()

    override fun run(window: FloatArray): NoteNetwork.Output {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(window), longArrayOf(1, window.size.toLong(), 1)).use { t ->
            session.run(mapOf(input to t)).use { r ->
                fun get(name: String): Array<FloatArray> {
                    @Suppress("UNCHECKED_CAST")
                    return (r.get(name).get().value as Array<Array<FloatArray>>)[0]
                }
                return NoteNetwork.Output(
                    note = get("StatefulPartitionedCall:1"),
                    onset = get("StatefulPartitionedCall:2"),
                    contour = get("StatefulPartitionedCall:0"),
                )
            }
        }
    }

    override fun close() {
        session.close(); opts.close()
    }
}
