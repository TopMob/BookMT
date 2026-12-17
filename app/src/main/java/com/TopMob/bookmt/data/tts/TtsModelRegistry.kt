package com.TopMob.bookmt.data.tts

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.domain.model.ReaderSettings
import com.TopMob.bookmt.domain.model.SpeakerRole
import com.TopMob.bookmt.domain.model.VoiceAssignment
import com.TopMob.bookmt.domain.model.VoiceProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the bundled TeraTTSv2 voices and locally imported offline TTS model archives
 * (`.zip`, `.tar.bz2`, `.tbz2`, `.tar.gz`, `.tgz`, `.tar`) stored under `filesDir/tts_models/`.
 */
@Singleton
class TtsModelRegistry @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
) {
    private val bundledBackend = BundledTeraTtsBackend()
    private val modelsRootDir = File(context.filesDir, MODELS_DIR_NAME)
    private val mutex = Mutex()
    private val diskLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)

    @Volatile
    private var loadedFromDisk = false

    @Volatile
    private var importedBackendsById: Map<String, TtsModelBackend> = emptyMap()

    private val _models = MutableStateFlow(listOf(bundledBackend.descriptor))
    val models: StateFlow<List<TtsModelDescriptor>> = _models.asStateFlow()

    init {
        scope.launch { ensureLoadedFromDisk() }
    }

    private fun ensureLoadedFromDisk() {
        if (loadedFromDisk) return
        synchronized(diskLock) {
            if (!loadedFromDisk) {
                reloadFromDisk()
                loadedFromDisk = true
            }
        }
    }

    fun backendFor(modelId: String): TtsModelBackend {
        if (modelId.isBlank() || modelId == bundledBackend.descriptor.id) {
            return bundledBackend
        }
        ensureLoadedFromDisk()
        return importedBackendsById[modelId] ?: bundledBackend
    }

    fun backendForVoice(voice: VoiceProfile): TtsModelBackend {
        if (bundledBackend.descriptor.voices.any { it.id == voice.id }) {
            return bundledBackend
        }
        ensureLoadedFromDisk()
        val byVoiceId = importedBackendsById.values.firstOrNull { backend ->
            backend.descriptor.voices.any { it.id == voice.id }
        }
        if (byVoiceId != null) return byVoiceId

        val rootPath = modelsRootDir.absolutePath + File.separator
        if (voice.modelAssetPath.startsWith(rootPath)) {
            val rest = voice.modelAssetPath.removePrefix(rootPath)
            val dirName = rest.substringBefore(File.separatorChar)
            importedBackendsById[dirName]?.let { return it }
        }
        return bundledBackend
    }

    fun voicesForSettings(settings: ReaderSettings): VoiceAssignment {
        val backend = backendFor(settings.ttsModelId)
        return DefaultVoices.forVoices(backend.descriptor.voices, settings)
    }

    suspend fun deleteModel(modelId: String): Boolean = withContext(dispatchers.io) {
        if (modelId.isBlank() || modelId == bundledBackend.descriptor.id) return@withContext false
        mutex.withLock {
            val dir = File(modelsRootDir, modelId)
            val canonicalRoot = modelsRootDir.canonicalPath + File.separator
            if (!dir.exists() || !dir.canonicalPath.startsWith(canonicalRoot)) {
                return@withContext false
            }
            val deleted = dir.deleteRecursively()
            synchronized(diskLock) {
                reloadFromDisk()
                loadedFromDisk = true
            }
            deleted
        }
    }

    suspend fun importModelArchive(uri: Uri): Result<TtsModelDescriptor> = withContext(dispatchers.io) {
        val coroutineContext = currentCoroutineContext()
        runCatching {
            val rawName = queryDisplayName(uri) ?: "imported-model"
            val cleanStem = stripArchiveExtension(rawName)
            val slugBase = slugify(cleanStem).ifBlank { "model" }
            val stagingDir = File(context.cacheDir, "tts_import_${UUID.randomUUID()}")
            stagingDir.mkdirs()

            try {
                context.contentResolver.openInputStream(uri)?.use { rawInput ->
                    extractArchiveToDir(
                        input = BufferedInputStream(rawInput, IO_BUFFER_SIZE),
                        fileName = rawName,
                        destDir = stagingDir,
                        checkCancelled = { coroutineContext.ensureActive() },
                    )
                } ?: error("Cannot open selected archive")

                coroutineContext.ensureActive()
                val contentRoot = unwrapSingleDirectory(stagingDir)
                mutex.withLock {
                    modelsRootDir.mkdirs()
                    val modelId = nextAvailableId(slugBase)
                    val targetDir = File(modelsRootDir, modelId)
                    try {
                        moveDirectory(contentRoot, targetDir)
                        val spec = inspectExtractedModel(
                            modelDir = targetDir,
                            modelId = modelId,
                            defaultTitle = humanizeModelTitle(cleanStem),
                        )
                        File(targetDir, MANIFEST_FILE_NAME).writeText(spec.toJson().toString(2))
                        synchronized(diskLock) {
                            reloadFromDisk()
                            loadedFromDisk = true
                        }
                        importedBackendsById[modelId]?.descriptor
                            ?: error("Imported model failed to register")
                    } catch (e: Throwable) {
                        targetDir.deleteRecursively()
                        throw e
                    }
                }
            } finally {
                if (stagingDir.exists()) stagingDir.deleteRecursively()
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    private fun reloadFromDisk() {
        val loaded = LinkedHashMap<String, TtsModelBackend>()
        val dirs = modelsRootDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
        for (dir in dirs) {
            val manifestFile = File(dir, MANIFEST_FILE_NAME)
            if (!manifestFile.isFile) continue
            val backend = runCatching {
                val json = JSONObject(manifestFile.readText())
                StoredModelSpec.fromJson(json).toBackend(dir)
            }.getOrNull() ?: continue
            DefaultVoices.registerVoices(backend.descriptor.voices)
            loaded[backend.descriptor.id] = backend
        }
        importedBackendsById = loaded
        _models.value = listOf(bundledBackend.descriptor) + loaded.values.map { it.descriptor }
    }

    private fun nextAvailableId(base: String): String {
        if (base != bundledBackend.descriptor.id && !File(modelsRootDir, base).exists()) {
            return base
        }
        var suffix = 2
        while (File(modelsRootDir, "$base-$suffix").exists()) {
            suffix++
        }
        return "$base-$suffix"
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun extractArchiveToDir(
        input: BufferedInputStream,
        fileName: String,
        destDir: File,
        checkCancelled: () -> Unit = {},
    ) {
        val lower = fileName.lowercase(Locale.ROOT)
        input.mark(8)
        val header = ByteArray(6)
        val readCount = input.read(header)
        input.reset()

        val format = when {
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") || lower.endsWith(".tbz") -> ArchiveFormat.TAR_BZ2
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> ArchiveFormat.TAR_GZ
            lower.endsWith(".zip") -> ArchiveFormat.ZIP
            lower.endsWith(".tar") -> ArchiveFormat.TAR
            readCount >= 4 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() -> ArchiveFormat.ZIP
            readCount >= 3 && header[0] == 0x42.toByte() && header[1] == 0x5A.toByte() && header[2] == 0x68.toByte() -> ArchiveFormat.TAR_BZ2
            readCount >= 2 && header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte() -> ArchiveFormat.TAR_GZ
            else -> ArchiveFormat.TAR
        }

        openArchiveInputStream(input, format).use { archive ->
            val canonicalDest = destDir.canonicalPath + File.separator
            var entriesCount = 0
            var totalBytes = 0L
            val buffer = ByteArray(IO_BUFFER_SIZE)

            while (true) {
                checkCancelled()
                val entry: ArchiveEntry = archive.nextEntry ?: break
                if (!archive.canReadEntryData(entry)) continue
                if (entry is TarArchiveEntry && (entry.isSymbolicLink || entry.isLink || !entry.isFile && !entry.isDirectory)) {
                    continue
                }
                val cleanName = entry.name.replace('\\', '/').trimStart('/')
                if (cleanName.isBlank() || cleanName.startsWith("__MACOSX/") || cleanName.substringAfterLast('/').startsWith("._")) {
                    continue
                }
                if (cleanName.split('/').any { it == ".." }) {
                    error("Unsafe path inside archive: ${entry.name}")
                }
                entriesCount++
                if (entriesCount > MAX_ARCHIVE_ENTRIES) {
                    error("Archive contains too many files")
                }

                val outFile = File(destDir, cleanName)
                val outCanonical = outFile.canonicalPath
                if (outCanonical != destDir.canonicalPath && !outCanonical.startsWith(canonicalDest)) {
                    error("Archive entry escapes target directory: ${entry.name}")
                }

                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { out ->
                        while (true) {
                            checkCancelled()
                            val n = archive.read(buffer)
                            if (n <= 0) break
                            totalBytes += n
                            if (totalBytes > MAX_EXTRACTED_BYTES) {
                                error("Archive exceeds maximum allowed size")
                            }
                            out.write(buffer, 0, n)
                        }
                    }
                }
            }
            if (entriesCount == 0) error("Archive is empty or unsupported")
        }
    }

    private fun openArchiveInputStream(input: InputStream, format: ArchiveFormat): ArchiveInputStream<out ArchiveEntry> =
        when (format) {
            ArchiveFormat.ZIP -> ZipArchiveInputStream(input)
            ArchiveFormat.TAR_BZ2 -> TarArchiveInputStream(BZip2CompressorInputStream(input, true))
            ArchiveFormat.TAR_GZ -> TarArchiveInputStream(GzipCompressorInputStream(input, true))
            ArchiveFormat.TAR -> TarArchiveInputStream(input)
        }

    private fun inspectExtractedModel(
        modelDir: File,
        modelId: String,
        defaultTitle: String,
    ): StoredModelSpec {
        try {
            val totalSize = directorySize(modelDir)

            // 1. Supertonic check
            val supertonicDir = findDirectoryMatching(modelDir, maxDepth = 2) { dir ->
                SUPERTONIC_REQUIRED_FILES.all { File(dir, it).isFile }
            }
            if (supertonicDir != null) {
                val sampleRate = runCatching {
                    JSONObject(File(supertonicDir, "tts.json").readText())
                        .optJSONObject("ae")
                        ?.optInt("sample_rate", 44_100) ?: 44_100
                }.getOrDefault(44_100)
                val relRoot = supertonicDir.relativeTo(modelDir).path.replace('\\', '/')
                val voices = listOf(
                    StoredVoiceSpec("$modelId-f1", "$defaultTitle F1", "", "", sampleRate, 0, setOf(SpeakerRole.NARRATOR, SpeakerRole.FEMALE_CHARACTER)),
                    StoredVoiceSpec("$modelId-f2", "$defaultTitle F2", "", "", sampleRate, 1, setOf(SpeakerRole.FEMALE_CHARACTER)),
                    StoredVoiceSpec("$modelId-m1", "$defaultTitle M1", "", "", sampleRate, 2, setOf(SpeakerRole.NARRATOR, SpeakerRole.MALE_CHARACTER)),
                    StoredVoiceSpec("$modelId-m2", "$defaultTitle M2", "", "", sampleRate, 3, setOf(SpeakerRole.MALE_CHARACTER)),
                )
                return StoredModelSpec(
                    id = modelId,
                    displayName = defaultTitle,
                    kind = TtsModelKind.SUPERTONIC,
                    sizeBytes = totalSize,
                    supertonicRootRel = relRoot,
                    voices = voices,
                )
            }

            // 2. Kokoro check
            val kokoroDir = findDirectoryMatching(modelDir, maxDepth = 2) { dir ->
                File(dir, "voices.bin").isFile &&
                    File(dir, "tokens.txt").isFile &&
                    dir.listFiles()?.any { it.isFile && it.name.endsWith(".onnx", ignoreCase = true) } == true
            }
            if (kokoroDir != null) {
                val onnxFiles = kokoroDir.listFiles().orEmpty()
                    .filter { it.isFile && it.name.endsWith(".onnx", ignoreCase = true) }
                    .sortedBy { if (it.name.contains("int8", ignoreCase = true)) 0 else 1 }
                val modelFile = onnxFiles.first()
                val voicesFile = File(kokoroDir, "voices.bin")
                val tokensFile = File(kokoroDir, "tokens.txt")
                val espeakDir = findEspeakDataDir(modelDir)
                val lexicons = kokoroDir.listFiles().orEmpty()
                    .filter { it.isFile && it.name.startsWith("lexicon", ignoreCase = true) && it.name.endsWith(".txt", ignoreCase = true) }
                    .sortedBy { it.name }
                val (femaleSid, maleSid) = detectKokoroSpeakerIds(kokoroDir)
                val voices = listOf(
                    StoredVoiceSpec("$modelId-f", "$defaultTitle (F)", relPath(modelDir, modelFile), relPath(modelDir, tokensFile), 24_000, femaleSid, setOf(SpeakerRole.NARRATOR, SpeakerRole.FEMALE_CHARACTER)),
                    StoredVoiceSpec("$modelId-m", "$defaultTitle (M)", relPath(modelDir, modelFile), relPath(modelDir, tokensFile), 24_000, maleSid, setOf(SpeakerRole.NARRATOR, SpeakerRole.MALE_CHARACTER)),
                )
                return StoredModelSpec(
                    id = modelId,
                    displayName = defaultTitle,
                    kind = TtsModelKind.KOKORO,
                    sizeBytes = totalSize,
                    dataDirRel = espeakDir?.let { relPath(modelDir, it) }.orEmpty(),
                    lexiconRel = lexicons.joinToString(",") { relPath(modelDir, it) },
                    kokoroModelRel = relPath(modelDir, modelFile),
                    kokoroVoicesRel = relPath(modelDir, voicesFile),
                    kokoroTokensRel = relPath(modelDir, tokensFile),
                    voices = voices,
                )
            }

            // 3. VITS / Piper check
            val onnxFiles = collectFiles(modelDir, maxDepth = 2) { file ->
                file.name.endsWith(".onnx", ignoreCase = true) && !file.name.startsWith("._")
            }.sortedBy { it.name }
            if (onnxFiles.isEmpty()) {
                error("No supported .onnx TTS model found in archive")
            }

            val espeakDir = findEspeakDataDir(modelDir)
            val lexiconFile = collectFiles(modelDir, maxDepth = 2) {
                it.name.equals("lexicon.txt", ignoreCase = true)
            }.firstOrNull()

            val voices = ArrayList<StoredVoiceSpec>()
            for ((index, onnx) in onnxFiles.withIndex()) {
                val tokens = resolveTokensFile(onnx, modelDir)
                    ?: error("Missing tokens.txt for ${onnx.name}")
                val (sampleRate, numSpeakers) = readPiperConfigMeta(onnx)
                val voiceLabel = humanizeModelTitle(onnx.nameWithoutExtension)

                if (onnxFiles.size == 1 && numSpeakers > 1) {
                    voices += StoredVoiceSpec(
                        id = "$modelId-f",
                        displayName = "$voiceLabel (F)",
                        modelRel = relPath(modelDir, onnx),
                        tokensRel = relPath(modelDir, tokens),
                        sampleRate = sampleRate,
                        speakerId = 0,
                        roles = setOf(SpeakerRole.NARRATOR, SpeakerRole.FEMALE_CHARACTER),
                    )
                    voices += StoredVoiceSpec(
                        id = "$modelId-m",
                        displayName = "$voiceLabel (M)",
                        modelRel = relPath(modelDir, onnx),
                        tokensRel = relPath(modelDir, tokens),
                        sampleRate = sampleRate,
                        speakerId = 1,
                        roles = setOf(SpeakerRole.NARRATOR, SpeakerRole.MALE_CHARACTER),
                    )
                } else {
                    val roles = inferVoiceRoles(onnx.nameWithoutExtension, singleModel = onnxFiles.size == 1)
                    voices += StoredVoiceSpec(
                        id = if (onnxFiles.size == 1) modelId else "$modelId-${index + 1}",
                        displayName = voiceLabel,
                        modelRel = relPath(modelDir, onnx),
                        tokensRel = relPath(modelDir, tokens),
                        sampleRate = sampleRate,
                        speakerId = 0,
                        roles = roles,
                    )
                }
            }

            return StoredModelSpec(
                id = modelId,
                displayName = defaultTitle,
                kind = TtsModelKind.VITS_PIPER,
                sizeBytes = totalSize,
                dataDirRel = espeakDir?.let { relPath(modelDir, it) }.orEmpty(),
                lexiconRel = lexiconFile?.let { relPath(modelDir, it) }.orEmpty(),
                voices = voices,
            )
        } catch (t: Throwable) {
            modelDir.deleteRecursively()
            throw t
        }
    }

    private fun unwrapSingleDirectory(dir: File): File {
        var current = dir
        repeat(3) {
            val children = current.listFiles()?.filter { !it.name.startsWith("._") && it.name != "__MACOSX" }.orEmpty()
            if (children.size == 1 && children[0].isDirectory) {
                current = children[0]
            } else {
                return current
            }
        }
        return current
    }

    private fun moveDirectory(src: File, dst: File) {
        if (dst.exists()) dst.deleteRecursively()
        if (!src.renameTo(dst)) {
            src.copyRecursively(dst, overwrite = true)
            src.deleteRecursively()
        }
    }

    private fun directorySize(dir: File): Long =
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun findDirectoryMatching(root: File, maxDepth: Int, predicate: (File) -> Boolean): File? {
        if (predicate(root)) return root
        if (maxDepth <= 0) return null
        val subdirs = root.listFiles()?.filter { it.isDirectory }.orEmpty().sortedBy { it.name }
        for (sub in subdirs) {
            findDirectoryMatching(sub, maxDepth - 1, predicate)?.let { return it }
        }
        return null
    }

    private fun collectFiles(root: File, maxDepth: Int, predicate: (File) -> Boolean): List<File> {
        val result = ArrayList<File>()
        fun walk(dir: File, depth: Int) {
            for (child in dir.listFiles().orEmpty().sortedBy { it.name }) {
                if (child.isFile && predicate(child)) {
                    result += child
                } else if (child.isDirectory && depth < maxDepth) {
                    walk(child, depth + 1)
                }
            }
        }
        walk(root, 0)
        return result
    }

    private fun findEspeakDataDir(root: File): File? =
        findDirectoryMatching(root, maxDepth = 3) { dir ->
            dir.name.equals("espeak-ng-data", ignoreCase = true) && dir.isDirectory
        }

    private fun resolveTokensFile(onnx: File, modelDir: File): File? {
        val parent = onnx.parentFile ?: modelDir
        val stem = onnx.nameWithoutExtension
        val candidates = listOf(
            File(parent, "$stem-tokens.txt"),
            File(parent, "${stem.substringAfterLast('-')}-tokens.txt"),
            File(parent, "tokens.txt"),
            File(modelDir, "tokens.txt"),
        )
        return candidates.firstOrNull { it.isFile }
    }

    private fun readPiperConfigMeta(onnx: File): Pair<Int, Int> {
        val jsonCandidates = listOf(
            File("${onnx.absolutePath}.json"),
            File(onnx.parentFile, "${onnx.nameWithoutExtension}.json"),
        )
        val jsonFile = jsonCandidates.firstOrNull { it.isFile } ?: return 22_050 to 1
        return runCatching {
            val json = JSONObject(jsonFile.readText())
            val sr = json.optJSONObject("audio")?.optInt("sample_rate", 22_050) ?: 22_050
            val speakers = json.optInt("num_speakers", 1).coerceAtLeast(1)
            sr to speakers
        }.getOrDefault(22_050 to 1)
    }

    private fun detectKokoroSpeakerIds(kokoroDir: File): Pair<Int, Int> {
        val voicesJson = File(kokoroDir, "voices.json")
        if (!voicesJson.isFile) return 0 to 1
        return runCatching {
            val obj = JSONObject(voicesJson.readText())
            var femaleSid = -1
            var maleSid = -1
            for (key in obj.keys()) {
                val sid = obj.optInt(key, -1)
                if (sid < 0) continue
                when (voiceRoleHint(key)) {
                    SpeakerRole.FEMALE_CHARACTER -> if (femaleSid < 0) femaleSid = sid
                    SpeakerRole.MALE_CHARACTER -> if (maleSid < 0) maleSid = sid
                    else -> Unit
                }
            }
            val female = if (femaleSid >= 0) femaleSid else if (maleSid == 0) 1 else 0
            val male = if (maleSid >= 0) maleSid else if (female == 1) 0 else 1
            female to male
        }.getOrDefault(0 to 1)
    }

    private fun inferVoiceRoles(name: String, singleModel: Boolean): Set<SpeakerRole> {
        val hint = voiceRoleHint(name)
        return when {
            hint != null -> setOf(SpeakerRole.NARRATOR, hint)
            singleModel -> setOf(SpeakerRole.NARRATOR, SpeakerRole.FEMALE_CHARACTER, SpeakerRole.MALE_CHARACTER)
            else -> setOf(SpeakerRole.NARRATOR)
        }
    }

    private fun relPath(root: File, file: File): String =
        file.relativeTo(root).path.replace('\\', '/')

    private fun stripArchiveExtension(name: String): String {
        val lower = name.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".tar.bz2") -> name.dropLast(8)
            lower.endsWith(".tar.gz") -> name.dropLast(7)
            lower.endsWith(".tbz2") -> name.dropLast(5)
            lower.endsWith(".tbz") -> name.dropLast(4)
            lower.endsWith(".tgz") -> name.dropLast(4)
            lower.endsWith(".zip") -> name.dropLast(4)
            lower.endsWith(".tar") -> name.dropLast(4)
            else -> name
        }
    }

    private fun slugify(input: String): String =
        input.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(48)

    private fun humanizeModelTitle(raw: String): String =
        raw.replace('_', ' ').replace('-', ' ').trim().ifBlank { "Imported TTS" }

    private enum class ArchiveFormat { ZIP, TAR_BZ2, TAR_GZ, TAR }

    private data class StoredVoiceSpec(
        val id: String,
        val displayName: String,
        val modelRel: String,
        val tokensRel: String,
        val sampleRate: Int,
        val speakerId: Int,
        val roles: Set<SpeakerRole>,
    ) {
        fun toVoiceProfile(modelDir: File): VoiceProfile = VoiceProfile(
            id = id,
            displayName = displayName,
            modelAssetPath = if (modelRel.isBlank()) "" else File(modelDir, modelRel).absolutePath,
            tokensAssetPath = if (tokensRel.isBlank()) "" else File(modelDir, tokensRel).absolutePath,
            sampleRate = sampleRate,
            speakerId = speakerId,
            suitableRoles = roles,
        )

        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("displayName", displayName)
            put("modelRel", modelRel)
            put("tokensRel", tokensRel)
            put("sampleRate", sampleRate)
            put("speakerId", speakerId)
            put("roles", JSONArray(roles.map { it.name }))
        }

        companion object {
            fun fromJson(obj: JSONObject): StoredVoiceSpec {
                val roleArray = obj.optJSONArray("roles") ?: JSONArray()
                val parsedRoles = buildSet {
                    for (i in 0 until roleArray.length()) {
                        runCatching { SpeakerRole.valueOf(roleArray.getString(i)) }.getOrNull()?.let(::add)
                    }
                }
                return StoredVoiceSpec(
                    id = obj.getString("id"),
                    displayName = obj.getString("displayName"),
                    modelRel = obj.optString("modelRel", ""),
                    tokensRel = obj.optString("tokensRel", ""),
                    sampleRate = obj.optInt("sampleRate", 22_050),
                    speakerId = obj.optInt("speakerId", 0),
                    roles = parsedRoles,
                )
            }
        }
    }

    private data class StoredModelSpec(
        val id: String,
        val displayName: String,
        val kind: TtsModelKind,
        val sizeBytes: Long,
        val dataDirRel: String = "",
        val lexiconRel: String = "",
        val kokoroModelRel: String = "",
        val kokoroVoicesRel: String = "",
        val kokoroTokensRel: String = "",
        val supertonicRootRel: String = "",
        val voices: List<StoredVoiceSpec>,
    ) {
        fun toBackend(modelDir: File): TtsModelBackend {
            val profiles = voices.map { it.toVoiceProfile(modelDir) }
            val descriptor = TtsModelDescriptor(
                id = id,
                displayName = displayName,
                kind = kind,
                isBundled = false,
                licenseAssetPath = null,
                voices = profiles,
                sizeBytes = sizeBytes,
            )
            val resolvedDataDir = if (dataDirRel.isBlank()) "" else File(modelDir, dataDirRel).absolutePath
            val resolvedLexicon = if (lexiconRel.isBlank()) {
                ""
            } else {
                lexiconRel.split(',').filter { it.isNotBlank() }.joinToString(",") { File(modelDir, it).absolutePath }
            }
            return when (kind) {
                TtsModelKind.TERATTS -> BundledTeraTtsBackend()
                TtsModelKind.PIPER_PAIR, TtsModelKind.VITS_PIPER -> VitsPiperTtsBackend(
                    descriptor = descriptor,
                    dataDir = resolvedDataDir,
                    lexiconPath = resolvedLexicon,
                    useAssets = false,
                )
                TtsModelKind.KOKORO -> KokoroTtsBackend(
                    descriptor = descriptor,
                    modelPath = File(modelDir, kokoroModelRel).absolutePath,
                    voicesPath = File(modelDir, kokoroVoicesRel).absolutePath,
                    tokensPath = File(modelDir, kokoroTokensRel).absolutePath,
                    dataDir = resolvedDataDir,
                    lexiconPath = resolvedLexicon,
                    useAssets = false,
                )
                TtsModelKind.SUPERTONIC -> SupertonicTtsBackend(
                    descriptor = descriptor,
                    rootDir = if (supertonicRootRel.isBlank()) modelDir.absolutePath else File(modelDir, supertonicRootRel).absolutePath,
                    useAssets = false,
                )
            }
        }

        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("displayName", displayName)
            put("kind", kind.name)
            put("sizeBytes", sizeBytes)
            put("dataDirRel", dataDirRel)
            put("lexiconRel", lexiconRel)
            put("kokoroModelRel", kokoroModelRel)
            put("kokoroVoicesRel", kokoroVoicesRel)
            put("kokoroTokensRel", kokoroTokensRel)
            put("supertonicRootRel", supertonicRootRel)
            put("voices", JSONArray(voices.map { it.toJson() }))
        }

        companion object {
            fun fromJson(obj: JSONObject): StoredModelSpec {
                val arr = obj.getJSONArray("voices")
                val voices = (0 until arr.length()).map { StoredVoiceSpec.fromJson(arr.getJSONObject(it)) }
                return StoredModelSpec(
                    id = obj.getString("id"),
                    displayName = obj.getString("displayName"),
                    kind = TtsModelKind.valueOf(obj.getString("kind")),
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    dataDirRel = obj.optString("dataDirRel", ""),
                    lexiconRel = obj.optString("lexiconRel", ""),
                    kokoroModelRel = obj.optString("kokoroModelRel", ""),
                    kokoroVoicesRel = obj.optString("kokoroVoicesRel", ""),
                    kokoroTokensRel = obj.optString("kokoroTokensRel", ""),
                    supertonicRootRel = obj.optString("supertonicRootRel", ""),
                    voices = voices,
                )
            }
        }
    }

    private companion object {
        const val MODELS_DIR_NAME = "tts_models"
        const val MANIFEST_FILE_NAME = "bookmt_model.json"
        const val IO_BUFFER_SIZE = 32 * 1024
        const val MAX_ARCHIVE_ENTRIES = 10_000
        const val MAX_EXTRACTED_BYTES = 1_500_000_000L
        val SUPERTONIC_REQUIRED_FILES = listOf(
            "duration_predictor.int8.onnx",
            "text_encoder.int8.onnx",
            "vector_estimator.int8.onnx",
            "vocoder.int8.onnx",
            "tts.json",
            "unicode_indexer.bin",
            "voice.bin",
        )
    }
}

private val voiceNameSeparator = Regex("[^a-z0-9]+")
private val femaleLabels = setOf("irina", "female", "natasha", "ksenia", "alba", "amy", "lessac", "cori", "woman", "af", "bf")
private val maleLabels = setOf("ruslan", "dmitri", "denis", "artem", "male", "aidar", "ryan", "alan", "joe", "man", "am", "bm")
private val voiceTag = Regex("[fm][0-9]*")

internal fun voiceRoleHint(name: String): SpeakerRole? {
    val labels = name.lowercase(Locale.ROOT).split(voiceNameSeparator)
    val female = labels.any { it in femaleLabels || (it.startsWith('f') && voiceTag.matches(it)) }
    val male = labels.any { it in maleLabels || (it.startsWith('m') && voiceTag.matches(it)) }
    return when {
        female == male -> null
        female -> SpeakerRole.FEMALE_CHARACTER
        else -> SpeakerRole.MALE_CHARACTER
    }
}
