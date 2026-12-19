package com.tkleisas.videotranscriber.core

import java.io.File

/** Finds the Cohere Transcribe 2 Nano GGUF and the Silero VAD GGUF on disk. */
object ModelLocator {
    const val COHERE_Q8_NAME = "cohere-nano-Q8_0.gguf"
    const val COHERE_Q4_NAME = "cohere-nano-Q4_K_M.gguf"
    const val SILERO_VAD_NAME = "silero-vad-v6.2-F32.gguf"
    const val MODELS_DIR_NAME = "models"

    private val cohereRelatives = listOf(
        "cohere-nano/$COHERE_Q8_NAME",
        COHERE_Q8_NAME,
        "cohere-transcribe-2.0-nano-Q8_0.gguf",
        "cohere-transcribe-2.0-nano/cohere-transcribe-2.0-nano-Q8_0.gguf",
        "cohere-nano/$COHERE_Q4_NAME",
        COHERE_Q4_NAME,
        "cohere-transcribe-2.0-nano-Q4_K_M.gguf",
        "cohere-nano/cohere-nano-Q6_K.gguf",
        "cohere-nano-Q6_K.gguf",
    )

    private val sileroRelatives = listOf(
        SILERO_VAD_NAME,
        "silero-vad/$SILERO_VAD_NAME",
        "silero-vad-v6.2-gguf/$SILERO_VAD_NAME",
        "silero-vad/ggml-silero-v6.2.0.bin",
        "ggml-silero-v6.2.0.bin",
    )

    /** Candidate directories searched when no explicit model path is given. */
    fun defaultModelDirs(
        extraDirs: List<File> = emptyList(),
        env: Map<String, String> = System.getenv(),
        userHome: File = File(System.getProperty("user.home").orEmpty()),
        userDir: File = File(System.getProperty("user.dir").orEmpty()),
    ): List<File> {
        val dirs = ArrayList<File>()
        fun add(dir: File?) {
            if (dir != null && !dirs.contains(dir)) dirs.add(dir)
        }

        env["VIDEOTRANSCRIBER_MODELS_DIR"]?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
        extraDirs.forEach { add(it) }

        System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let { res ->
            add(File(res, MODELS_DIR_NAME))
            add(File(res, "common/$MODELS_DIR_NAME"))
        }
        env["APP_HOME"]?.takeIf { it.isNotBlank() }?.let { home ->
            add(File(home, MODELS_DIR_NAME))
            add(File(home, "resources/common/$MODELS_DIR_NAME"))
        }

        // Repository checkout / CLI distribution layout relative to the jar or classes directory.
        val codeSource = runCatching {
            val location = ModelLocator::class.java.protectionDomain?.codeSource?.location ?: return@runCatching null
            File(location.toURI())
        }.getOrNull()
        if (codeSource != null) {
            val bases = if (codeSource.isFile) {
                listOfNotNull(codeSource.parentFile, codeSource.parentFile?.parentFile)
            } else {
                listOfNotNull(codeSource, codeSource.parentFile)
            }
            for (base in bases) {
                add(File(base, MODELS_DIR_NAME))
                add(File(base, "resources/common/$MODELS_DIR_NAME"))
                base.parentFile?.let { parent ->
                    add(File(parent, MODELS_DIR_NAME))
                    add(File(parent, "resources/common/$MODELS_DIR_NAME"))
                }
            }
        }

        add(File(userHome, ".config/VideoTranscriber/$MODELS_DIR_NAME"))
        add(File(userHome, ".local/share/videotranscriber/$MODELS_DIR_NAME"))
        env["APPDATA"]?.takeIf { it.isNotBlank() }?.let { add(File(it, "VideoTranscriber/$MODELS_DIR_NAME")) }
        env["LOCALAPPDATA"]?.takeIf { it.isNotBlank() }?.let { add(File(it, "VideoTranscriber/$MODELS_DIR_NAME")) }
        add(File(userDir, MODELS_DIR_NAME))
        add(File(userDir, "resources/common/$MODELS_DIR_NAME"))
        return dirs
    }

    fun findCohere(
        explicit: File? = null,
        modelDirs: List<File> = defaultModelDirs(),
        env: Map<String, String> = System.getenv(),
    ): File? = findModel(
        kind = Kind.COHERE,
        explicit = explicit,
        envValues = listOfNotNull(
            env["VIDEOTRANSCRIBER_COHERE_MODEL"],
            env["COHERE_MODEL"],
            env["VIDEOTRANSCRIBER_MODEL"],
        ),
        envModelsDir = env["VIDEOTRANSCRIBER_MODELS_DIR"],
        modelDirs = modelDirs,
    )

    fun findSileroVad(
        explicit: File? = null,
        modelDirs: List<File> = defaultModelDirs(),
        env: Map<String, String> = System.getenv(),
    ): File? = findModel(
        kind = Kind.SILERO,
        explicit = explicit,
        envValues = listOfNotNull(
            env["VIDEOTRANSCRIBER_VAD_MODEL"],
            env["SILERO_VAD_MODEL"],
            env["VIDEOTRANSCRIBER_SILERO_MODEL"],
        ),
        envModelsDir = env["VIDEOTRANSCRIBER_MODELS_DIR"],
        modelDirs = modelDirs,
    )

    private enum class Kind { COHERE, SILERO }

    private fun findModel(
        kind: Kind,
        explicit: File?,
        envValues: List<String>,
        envModelsDir: String?,
        modelDirs: List<File>,
    ): File? {
        if (explicit != null) {
            findInPath(explicit, kind)?.let { return it }
        }
        for (value in envValues) {
            if (value.isBlank()) continue
            findInPath(File(value), kind)?.let { return it }
        }
        val dirs = ArrayList<File>()
        envModelsDir?.takeIf { it.isNotBlank() }?.let { dirs += File(it) }
        dirs += modelDirs
        for (dir in dirs) {
            findInDir(dir, kind)?.let { return it }
            findInDir(File(dir, MODELS_DIR_NAME), kind)?.let { return it }
        }
        return null
    }

    private fun findInPath(path: File, kind: Kind): File? {
        if (path.isFile) return path
        if (!path.isDirectory) return null
        findInDir(path, kind)?.let { return it }
        return findInDir(File(path, MODELS_DIR_NAME), kind)
    }

    private fun findInDir(dir: File, kind: Kind): File? {
        if (!dir.isDirectory) return null
        val relatives = if (kind == Kind.COHERE) cohereRelatives else sileroRelatives
        for (relative in relatives) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
        }
        // Direct children.
        val direct = dir.listFiles { f -> f.isFile }?.sortedBy { it.name } ?: emptyList()
        direct.firstOrNull { matches(it.name, kind) }?.let { return it }
        // One level of subdirectories (e.g. models/cohere-nano/*.gguf).
        val subdirs = dir.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: emptyList()
        for (sub in subdirs) {
            val files = sub.listFiles { f -> f.isFile }?.sortedBy { it.name } ?: emptyList()
            val match = files.filter { matches(it.name, kind) }.let { list ->
                when (kind) {
                    Kind.COHERE -> list.sortedBy { if (it.name.contains("Q8_0")) 0 else if (it.name.contains("Q4_K_M")) 2 else 1 }
                    Kind.SILERO -> list
                }
            }
            match.firstOrNull()?.let { return it }
        }
        return null
    }

    private fun matches(name: String, kind: Kind): Boolean {
        val lower = name.lowercase()
        return when (kind) {
            Kind.COHERE -> lower.endsWith(".gguf") && lower.contains("cohere") && !lower.contains("vad") && !lower.contains("silero")
            Kind.SILERO -> (lower.endsWith(".gguf") || lower.endsWith(".bin")) &&
                ((lower.contains("silero") && lower.contains("vad")) || lower.startsWith("ggml-silero"))
        }
    }
}
