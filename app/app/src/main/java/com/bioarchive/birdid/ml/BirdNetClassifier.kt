package com.bioarchive.birdid.ml

import android.content.Context
import android.content.res.AssetManager
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Wraps the BirdNET-GLOBAL-6K V2.4 TFLite model.
 *
 * - Input  : 3 s of 48 kHz mono PCM as 144_000 float32 samples in [-1, 1].
 * - Output : 6522 sigmoid-activated class scores AND the 1024-d penultimate
 *            embedding from the GLOBAL_AVG_POOL layer.
 */
class BirdNetClassifier(
    context: Context,
    private val labels: LabelTable,
) {
    /** Backwards-compat alias for older call-sites that still use these. */
    private val labelToIndex: Map<String, Int> get() = labels.commonNameToIndex
    private val indexToLabel: Array<String> get() = labels.commonNames
    private val indexToScientific: Array<String> get() = labels.scientificNames
    private val interpreter: Interpreter

    init {
        val model = loadModelFile(context.assets, "birdnet.tflite")
        val opts = Interpreter.Options().apply {
            setNumThreads(Runtime.getRuntime().availableProcessors().coerceAtLeast(2))
        }
        interpreter = Interpreter(model, opts)
    }

    private val inputBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(4 * INPUT_SAMPLES)
        .order(ByteOrder.nativeOrder())

    private val scoresOut = Array(1) { FloatArray(NUM_CLASSES) }
    private val embeddingOut = Array(1) { FloatArray(EMBEDDING_DIM) }
    private val hasEmbeddingOutput: Boolean = interpreter.outputTensorCount >= 2

    /** Run inference on a 3 s mono float window. Returns scores AND embedding. */
    @Synchronized
    fun classify(audio144k: FloatArray): Result {
        require(audio144k.size == INPUT_SAMPLES) {
            "expected $INPUT_SAMPLES samples, got ${audio144k.size}"
        }
        inputBuffer.rewind()
        for (i in 0 until INPUT_SAMPLES) inputBuffer.putFloat(audio144k[i])
        inputBuffer.rewind()

        // Preferred path: a model tagged by analysis/prepare_android_model.py
        // that exposes both the 6522 scores AND the 1024-d GLOBAL_AVG_POOL
        // embedding. Fallback: stock BirdNET with scores only — we still
        // return a zero embedding so the fingerprint matcher doesn't blow up.
        if (hasEmbeddingOutput) {
            val outputs = HashMap<Int, Any>().apply {
                put(0, scoresOut)
                put(1, embeddingOut)
            }
            interpreter.runForMultipleInputsOutputs(arrayOf<Any>(inputBuffer), outputs)
        } else {
            interpreter.run(inputBuffer, scoresOut)
            java.util.Arrays.fill(embeddingOut[0], 0f)
        }
        // BirdNET V2.4 outputs pre-sigmoid logits; map to [0, 1] probabilities.
        val probs = FloatArray(NUM_CLASSES)
        val raw = scoresOut[0]
        for (i in 0 until NUM_CLASSES) {
            probs[i] = 1f / (1f + kotlin.math.exp(-raw[i]))
        }
        return Result(probs, embeddingOut[0].copyOf())
    }

    fun topAllowed(scores: FloatArray, allowed: Set<String>, k: Int = 5): List<Pair<String, Float>> {
        val results = ArrayList<Pair<String, Float>>(allowed.size)
        for (label in allowed) {
            val idx = labelToIndex[label] ?: continue
            results.add(label to scores[idx])
        }
        results.sortByDescending { it.second }
        return results.take(k)
    }

    /**
     * Top-k across ALL BirdNET classes (no curated allowlist). Returns
     * (scientific name, common name, score) so callers don't have to look up
     * the scientific name separately.
     */
    fun topAll(scores: FloatArray, k: Int = 1): List<Triple<String, String, Float>> {
        // Partial sort: maintain a tiny top-k heap by scanning once.
        val topIdx = IntArray(k) { -1 }
        val topVal = FloatArray(k) { Float.NEGATIVE_INFINITY }
        for (i in scores.indices) {
            val s = scores[i]
            var minPos = 0
            for (j in 1 until k) if (topVal[j] < topVal[minPos]) minPos = j
            if (s > topVal[minPos]) {
                topVal[minPos] = s
                topIdx[minPos] = i
            }
        }
        val triples = ArrayList<Triple<String, String, Float>>(k)
        for (j in 0 until k) {
            val idx = topIdx[j]
            if (idx >= 0) {
                triples.add(Triple(indexToScientific[idx], indexToLabel[idx], topVal[j]))
            }
        }
        triples.sortByDescending { it.third }
        return triples
    }

    fun close() = interpreter.close()

    data class Result(val scores: FloatArray, val embedding: FloatArray)

    data class LabelTable(
        val commonNameToIndex: Map<String, Int>,
        val commonNames: Array<String>,
        val scientificNames: Array<String>,
    )

    companion object {
        const val SAMPLE_RATE = 48_000
        const val INPUT_SAMPLES = 144_000
        const val EMBEDDING_DIM = 1024
        const val NUM_CLASSES = 6522

        fun loadLabels(context: Context, asset: String = "birdnet_labels.txt"): Array<String> {
            val list = context.assets.open(asset).bufferedReader().useLines { seq ->
                seq.filter { it.isNotBlank() }.map { it.trim() }.toList()
            }
            return list.toTypedArray()
        }

        /** Parse `Scientific_Common` BirdNET labels into a lookup table. */
        fun buildLabelIndex(labels: Array<String>): LabelTable {
            val commonNames = Array(labels.size) { i -> labels[i].substringAfter('_', labels[i]) }
            val scientificNames = Array(labels.size) { i -> labels[i].substringBefore('_', labels[i]) }
            val map = HashMap<String, Int>(labels.size)
            for (i in labels.indices) map[commonNames[i]] = i
            return LabelTable(map, commonNames, scientificNames)
        }

        private fun loadModelFile(assets: AssetManager, name: String): MappedByteBuffer {
            val fd = assets.openFd(name)
            FileInputStream(fd.fileDescriptor).use { fis ->
                return fis.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
    }
}
