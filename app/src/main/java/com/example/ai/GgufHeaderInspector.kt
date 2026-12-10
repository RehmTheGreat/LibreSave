package com.example.ai

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

data class GgufMetadata(
    val version: Int,
    val tensorCount: Long,
    val kvCount: Long,
    val architecture: String?,
    val modelName: String?,
    val fileType: Int?,
    val contextLength: Int?
) {
    val isSupportedByEmbeddedRuntime: Boolean
        get() = GgufHeaderInspector.isArchitectureSupported(architecture)
}

/**
 * Lightweight, zero-allocation-friendly pure Kotlin GGUF v2/v3 header parser.
 * Reads `general.architecture`, `general.name`, `general.file_type`, and `<arch>.context_length`
 * directly from the binary header BEFORE attempting native llama.cpp initialization.
 */
object GgufHeaderInspector {

    private const val GGUF_MAGIC_0 = 'G'.code.toByte()
    private const val GGUF_MAGIC_1 = 'G'.code.toByte()
    private const val GGUF_MAGIC_2 = 'U'.code.toByte()
    private const val GGUF_MAGIC_3 = 'F'.code.toByte()

    private const val TYPE_UINT8 = 0
    private const val TYPE_INT8 = 1
    private const val TYPE_UINT16 = 2
    private const val TYPE_INT16 = 3
    private const val TYPE_UINT32 = 4
    private const val TYPE_INT32 = 5
    private const val TYPE_FLOAT32 = 6
    private const val TYPE_BOOL = 7
    private const val TYPE_STRING = 8
    private const val TYPE_ARRAY = 9
    private const val TYPE_UINT64 = 10
    private const val TYPE_INT64 = 11
    private const val TYPE_FLOAT64 = 12

    private const val MAX_HEADER_BYTES = 16 * 1024 * 1024 // 16 MB safety cap
    private const val MAX_KV_PAIRS_TO_SCAN = 256
    private const val MAX_STRING_BYTES = 64 * 1024

    /**
     * Exact set of `general.architecture` strings compiled into Llamatik 2.6.0 (`libllama.so`, Dec 2026 llama.cpp),
     * including native support for `lfm3` (LFM3-1.7B tri-hybrid) and `k2-horizon` / `k2_horizon` (K2 Horizon 0.9B).
     */
    val SUPPORTED_ARCHITECTURES: Set<String> = setOf(
        "lfm3", "lfm2", "lfm2moe",
        "k2-horizon", "k2_horizon",
        "llama", "llama4",
        "qwen2", "qwen2moe", "qwen3", "qwen3moe", "qwen35", "qwen35moe",
        "gemma", "gemma2", "gemma3", "gemma3n", "gemma4",
        "phi2", "phi3",
        "mistral", "mistral3",
        "deepseek", "deepseek2",
        "smollm3",
        "granite", "granitehybrid", "olmo", "olmo2",
        "internlm2", "command-r", "starcoder2", "falcon", "mpt",
        "gpt2", "gptneox", "bloom", "baichuan",
        "mamba", "mamba2", "rwkv6", "rwkv7", "bailingmoe", "hunyuan", "exaone", "exaone4",
        "cohere2", "glm4", "nemotron", "nemotron_h", "arcee", "seed_oss",
        "gpt-oss", "minicpm3", "chameleon", "plamo", "plamo2", "jamba"
    )

    fun isArchitectureSupported(architecture: String?): Boolean {
        val clean = architecture?.trim()?.lowercase(Locale.US) ?: return false
        return clean in SUPPORTED_ARCHITECTURES
    }

    fun inspectFile(file: File): Result<GgufMetadata> = runCatching {
        require(file.exists() && file.length() >= 24L) {
            "File is missing or too small to be a valid GGUF model."
        }
        BufferedInputStream(file.inputStream(), 32 * 1024).use { input ->
            inspectStream(input).getOrThrow()
        }
    }

    fun inspectBytes(bytes: ByteArray): Result<GgufMetadata> =
        inspectStream(ByteArrayInputStream(bytes))

    fun inspectStream(input: InputStream): Result<GgufMetadata> = runCatching {
        val reader = LittleEndianReader(input, MAX_HEADER_BYTES)

        val magic = reader.readBytes(4)
        require(
            magic[0] == GGUF_MAGIC_0 &&
                magic[1] == GGUF_MAGIC_1 &&
                magic[2] == GGUF_MAGIC_2 &&
                magic[3] == GGUF_MAGIC_3
        ) {
            "Invalid GGUF file header (missing GGUF magic bytes)."
        }

        val version = reader.readUInt32().toInt()
        require(version in 2..3) {
            "Unsupported GGUF version v$version (expected v2 or v3)."
        }

        val tensorCount = reader.readUInt64()
        val kvCount = reader.readUInt64()
        require(tensorCount >= 0L && kvCount >= 0L && kvCount <= 100_000L) {
            "Corrupted GGUF header metadata counts."
        }

        var architecture: String? = null
        var modelName: String? = null
        var fileType: Int? = null
        var contextLength: Int? = null

        val pairsToScan = kvCount.coerceAtMost(MAX_KV_PAIRS_TO_SCAN.toLong()).toInt()
        for (i in 0 until pairsToScan) {
            val key = reader.readString()
            val valueType = reader.readUInt32().toInt()

            when (key) {
                "general.architecture" -> {
                    architecture = reader.readValueAsString(valueType)?.trim()
                }
                "general.name" -> {
                    modelName = reader.readValueAsString(valueType)?.trim()
                }
                "general.file_type" -> {
                    fileType = reader.readValueAsInt(valueType)
                }
                else -> {
                    if (key.endsWith(".context_length")) {
                        contextLength = reader.readValueAsInt(valueType)
                    } else {
                        reader.skipValue(valueType)
                    }
                }
            }

            // Early exit once we have all key metadata fields so we never scan giant tokenizer arrays
            if (architecture != null && modelName != null && fileType != null && contextLength != null) {
                break
            }
        }

        GgufMetadata(
            version = version,
            tensorCount = tensorCount,
            kvCount = kvCount,
            architecture = architecture,
            modelName = modelName,
            fileType = fileType,
            contextLength = contextLength
        )
    }

    private class LittleEndianReader(
        private val input: InputStream,
        private val maxBytes: Int
    ) {
        private var bytesRead = 0L
        private val scratch8 = ByteArray(8)

        fun readBytes(len: Int): ByteArray {
            require(len >= 0 && bytesRead + len <= maxBytes) {
                "GGUF header exceeded safety limit ($maxBytes bytes)."
            }
            val out = ByteArray(len)
            var off = 0
            while (off < len) {
                val r = input.read(out, off, len - off)
                if (r < 0) throw EOFException("Unexpected EOF while reading GGUF header.")
                off += r
            }
            bytesRead += len
            return out
        }

        fun skipBytesExact(len: Long) {
            require(len >= 0L && bytesRead + len <= maxBytes) {
                "GGUF value skip exceeded safety limit."
            }
            var remaining = len
            val buf = ByteArray(4096)
            while (remaining > 0L) {
                val chunk = remaining.coerceAtMost(buf.size.toLong()).toInt()
                val r = input.read(buf, 0, chunk)
                if (r < 0) throw EOFException("Unexpected EOF while skipping GGUF metadata.")
                remaining -= r
                bytesRead += r
            }
        }

        private fun readIntoScratch(len: Int) {
            require(bytesRead + len <= maxBytes) { "GGUF header exceeded safety limit." }
            var off = 0
            while (off < len) {
                val r = input.read(scratch8, off, len - off)
                if (r < 0) throw EOFException("Unexpected EOF in GGUF header.")
                off += r
            }
            bytesRead += len
        }

        fun readUInt32(): Long {
            readIntoScratch(4)
            return ByteBuffer.wrap(scratch8, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
        }

        fun readInt32(): Int {
            readIntoScratch(4)
            return ByteBuffer.wrap(scratch8, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }

        fun readUInt64(): Long {
            readIntoScratch(8)
            return ByteBuffer.wrap(scratch8, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        }

        fun readString(): String {
            val len = readUInt64()
            require(len in 0L..MAX_STRING_BYTES.toLong()) {
                "GGUF string length $len is invalid."
            }
            if (len == 0L) return ""
            return String(readBytes(len.toInt()), Charsets.UTF_8)
        }

        fun skipString() {
            val len = readUInt64()
            require(len in 0L..maxBytes.toLong()) { "GGUF string length $len is invalid." }
            if (len > 0L) skipBytesExact(len)
        }

        fun readValueAsString(type: Int): String? {
            return if (type == TYPE_STRING) {
                readString()
            } else {
                skipValue(type)
                null
            }
        }

        fun readValueAsInt(type: Int): Int? {
            return when (type) {
                TYPE_UINT8 -> readBytes(1)[0].toInt() and 0xFF
                TYPE_INT8 -> readBytes(1)[0].toInt()
                TYPE_UINT16 -> {
                    readIntoScratch(2)
                    ByteBuffer.wrap(scratch8, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                }
                TYPE_INT16 -> {
                    readIntoScratch(2)
                    ByteBuffer.wrap(scratch8, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                }
                TYPE_UINT32 -> readUInt32().toInt()
                TYPE_INT32 -> readInt32()
                TYPE_UINT64, TYPE_INT64 -> readUInt64().toInt()
                else -> {
                    skipValue(type)
                    null
                }
            }
        }

        fun skipValue(type: Int) {
            when (type) {
                TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> skipBytesExact(1L)
                TYPE_UINT16, TYPE_INT16 -> skipBytesExact(2L)
                TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> skipBytesExact(4L)
                TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> skipBytesExact(8L)
                TYPE_STRING -> skipString()
                TYPE_ARRAY -> {
                    val elemType = readUInt32().toInt()
                    val count = readUInt64()
                    require(count in 0L..2_000_000L) { "GGUF array length $count is invalid." }
                    val fixedElemSize = fixedTypeSize(elemType)
                    if (fixedElemSize > 0L) {
                        skipBytesExact(fixedElemSize * count)
                    } else {
                        for (i in 0 until count) {
                            skipValue(elemType)
                        }
                    }
                }
                else -> error("Unknown GGUF metadata value type: $type")
            }
        }

        private fun fixedTypeSize(type: Int): Long = when (type) {
            TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> 1L
            TYPE_UINT16, TYPE_INT16 -> 2L
            TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> 4L
            TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> 8L
            else -> -1L
        }
    }
}
