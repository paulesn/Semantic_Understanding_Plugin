package com.semanticunderstanding.core.freshness

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.getProjectDataPath
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileCopyEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.editor.FoldStatePersistenceService
import com.semanticunderstanding.core.git.GitText
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.split.SplitViewStateService
import org.jetbrains.annotations.TestOnly
import java.io.IOException
import java.nio.file.Path
import java.util.WeakHashMap
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Knows for each open file whether the descriptions of its blocks still match the code, and remembers which code they
 * were verified against. All editors of a file share this knowledge.
 *
 * Must be used on the UI thread. The hash file and git are accessed in the background; until they have answered, blocks
 * keep their last status or have none, and [subscribers][subscribe] are told when that changes.
 */
@Service(Service.Level.PROJECT)
class SemanticFreshnessService(private val project: Project) : Disposable {

    /** History of one version of a document. */
    private class Blame(val stamp: Long, val process: GitBlameProcess) {
        /** `null` until git has answered. */
        var timestamps: Map<Int, Long>? = null
    }

    /** Everything known about the descriptions in one document. */
    private class DocumentState {
        /** Modification stamp of the text [descriptions] were found in. */
        var stamp = -1L
        var descriptions: List<BlockDescription> = emptyList()
        var lines: List<String> = emptyList()
        var commentSyntax: CommentSyntax = CommentSyntax.C_STYLE

        /** Last judgements of [descriptions] by identity key. */
        var judgements: Map<String, Judgement> = emptyMap()
        var blame: Blame? = null

        /**
         * Verified code hashes by identity key that describe unsaved text, `null` if the stored one is to be forgotten. They
         * are not stored before the document is saved because they would be wrong if the changes were discarded.
         */
        val unsavedHashes = mutableMapOf<String, String?>()

        /** Whether [unsavedHashes] are to be stored as soon as the saved text was analyzed. */
        var isStoring = false

        /** Descriptions whose blocks were not found in [lines]. */
        var hidden: List<HiddenDescription> = emptyList()
        val subscribers = mutableListOf<() -> Unit>()
        var isNotifying = false

        /** Adapts the identity keys to the file or directory [from] being called [to] now. */
        fun rename(from: String, to: String) {
            fun newKeyOf(key: String) = BlockIdentityKey.renameFile(key, from, to)
            descriptions = descriptions.map {
                BlockDescription(it.block, newKeyOf(it.key), it.bodyHash, it.commentText, it.commentLines, it.codeLines)
            }
            judgements = judgements.mapKeys { newKeyOf(it.key) }
            val renamedHashes = unsavedHashes.mapKeys { newKeyOf(it.key) }
            unsavedHashes.clear()
            unsavedHashes += renamedHashes
            hidden = hidden.map { it.copy(siblingKey = it.siblingKey?.let(::newKeyOf)) }
        }
    }

    private val renames = FileRenames()

    /** See [FreshnessEvaluation.known], by the relative path of the file. */
    private val knownDescriptions = mutableMapOf<String, MutableMap<String, KnownDescription>>()

    /** Weak because documents that are not saved after their last editor was closed must not stay in memory. */
    private val states = WeakHashMap<Document, DocumentState>()

    private val store = project.basePath?.let { basePath ->
        SemanticHashStore(Path.of(basePath, ".idea", SemanticHashStore.FILE_NAME), thisLogger()::warn)
    }

    /** Accesses the hash file, one request after the other. */
    private val storeAlarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)
    private val isRefreshPending = AtomicBoolean()
    private val isFlushPending = AtomicBoolean()

    private val blameExecutor =
        AppExecutorUtil.createBoundedApplicationPoolExecutor("Semantic Understanding git blame", MAX_BLAME_PROCESSES)

    private val copies by lazy { CodeCopies(project.getProjectDataPath("semantic-understanding").resolve("verified-code")) }

    /** Accesses the [copies], one request after the other. */
    private val copyExecutor = AppExecutorUtil.createBoundedApplicationPoolExecutor("Semantic Understanding verified code", 1)

    /** Documents anything is kept in memory for. */
    @get:TestOnly
    internal val trackedDocuments: Set<Document> get() = states.keys

    init {
        val connection = ApplicationManager.getApplication().messageBus.connect(this)
        connection.subscribe(FileDocumentManagerListener.TOPIC, object : FileDocumentManagerListener {
            override fun afterDocumentSaved(document: Document) = onSaved(document)
        })
        connection.subscribe(TrustedProjectsListener.TOPIC, object : TrustedProjectsListener {
            override fun onProjectTrusted(project: Project) {
                if (project === this@SemanticFreshnessService.project) onUiThread(::reevaluateAll)
            }
        })
        val storePath = store?.path?.invariantSeparatorsPathString
        connection.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                events.forEach(::trackFile)
                if (events.any { it.path == storePath }) refreshStore()
            }
        })
        refreshStore()
    }

    private fun trackFile(event: VFileEvent) {
        if (event.fileSystem != LocalFileSystem.getInstance()) return
        when (event) {
            is VFilePropertyChangeEvent -> if (event.isRename) onRenamed(event.oldPath, event.newPath)
            is VFileMoveEvent -> onRenamed(event.oldPath, event.newPath)
            is VFileCreateEvent, is VFileCopyEvent, is VFileDeleteEvent -> forget(event.path)
        }
    }

    /** What is found at [path] from now on is another file. */
    private fun forget(path: String) {
        renames.forget(path)
        if (knownDescriptions.isEmpty()) return
        val relativePath = relativePathOf(path)
        knownDescriptions.keys.removeIf { FileRenames.isWithin(it, relativePath) }
    }

    /** Carries what is known about the file or directory [from] over to its new path [to], including how it is shown. */
    private fun onRenamed(from: String, to: String) {
        renames.rename(from, to)
        val oldPath = relativePathOf(from)
        val newPath = relativePathOf(to)
        FoldStatePersistenceService.getInstance(project).rename(oldPath, newPath)
        SplitViewStateService.getInstance(project).rename(oldPath, newPath)
        if (store != null && isInProject(from) && isInProject(to)) {
            store.rename(oldPath, newPath)
            flushLater(store)
        }
        for (path in knownDescriptions.keys.filter { FileRenames.isWithin(it, oldPath) }) {
            val known = knownDescriptions.remove(path).orEmpty()
            knownDescriptions[newPath + path.substring(oldPath.length)] =
                known.mapKeysTo(mutableMapOf()) { BlockIdentityKey.renameFile(it.key, oldPath, newPath) }
        }
        for ((document, state) in states.toList()) {
            val file = FileDocumentManager.getInstance().getFile(document) ?: continue
            if (!FileRenames.isWithin(file.path, to)) continue
            state.rename(oldPath, newPath)
            if (state.blame?.timestamps == null) {
                // Git may not even have found the directory
                state.blame?.process?.abort()
                state.blame = null
            }
            reevaluate(document, state)
        }
    }

    /**
     * Calls [onChange] on the UI thread whenever the status of descriptions in [document] changes for another reason
     * than an edit, until [parent] is disposed. What is known about the document is kept as long as it has subscribers.
     */
    fun subscribe(document: Document, parent: Disposable, onChange: () -> Unit) {
        val state = states.getOrPut(document, ::DocumentState)
        state.subscribers += onChange
        Disposer.register(parent) {
            state.subscribers -= onChange
            if (state.subscribers.isEmpty() && states[document] === state) release(document, state)
        }
    }

    /** Returns [blocks], which must be all those in the current text of [document], with their freshness. */
    fun annotate(document: Document, blocks: List<SemanticBlock>, commentSyntax: CommentSyntax): List<SemanticBlock> {
        val file = FileDocumentManager.getInstance().getFile(document) ?: return blocks
        val lines = SemanticBlockFactory.readLines(document)
        val keys = BlockContentHasher.computeIdentityKeys(relativePathOf(file.path), blocks).map { it.toStorageKey() }
        val state = states.getOrPut(document, ::DocumentState)
        val former = state.descriptions
        val formerLines = state.lines
        val formerJudgements = state.judgements
        state.stamp = document.modificationStamp
        state.lines = lines
        state.commentSyntax = commentSyntax
        val codeLinesOf = BlockContentHasher.codeLineFinder(lines, commentSyntax)
        val described = blocks.zip(keys).filter { (block, _) -> block.hasExplicitDescription }
        state.descriptions = described.map { (block, key) ->
            val commentLines = BlockContentHasher.commentLinesOf(block, lines, commentSyntax)
            val bodyHash = BlockContentHasher.computeBlockBodyHash(block, lines, commentSyntax)
            val commentText = commentLines.filter { it in lines.indices }.joinToString("\n") { lines[it].trim() }
            BlockDescription(block, key, bodyHash, commentText, commentLines, lazy { codeLinesOf(block) })
        }
        // What is about to be stored may first have to be assigned to the current descriptions
        val isStoring = state.isStoring
        if (!isStoring) settleUnsavedHashes(file, state)
        evaluate(document, file, state)
        if (isStoring) settleUnsavedHashes(file, state)
        // Nobody else may have the code that descriptions did match before
        val abandoned = CodeCopies.findAbandonedCode(formerJudgements, state.judgements)
        keepCode(file, former.filter { it.key in abandoned }.map { VerifiedCode(it.key, it.bodyHash, linesOf(it.block, formerLines)) })
        refreshStore()
        return blocks.zip(keys) { block, key ->
            val status = if (block.hasExplicitDescription) state.judgements[key]?.status else null
            block.copy(freshness = status ?: FreshnessStatus.UNKNOWN)
        }
    }

    /**
     * Remembers that the description of [block], one of those last [annotated][annotate], matches the lines of [code], by default
     * the current ones.
     */
    fun markFresh(document: Document, block: SemanticBlock, code: List<String>? = null) {
        val file = FileDocumentManager.getInstance().getFile(document) ?: return
        val state = states[document] ?: return
        val description = descriptionOf(block, state) ?: return
        val bodyHash = if (code == null) description.bodyHash else hashOf(code, state)
        remember(document, file, state, mapOf(description.key to bodyHash))
        // The file may be closed before it is changed by something else, and nobody else has the code that was shown to a model
        keepCode(file, listOf(VerifiedCode(description.key, bodyHash, code ?: linesOf(block, state.lines))))
        reevaluate(document, state)
    }

    private fun descriptionOf(block: SemanticBlock, state: DocumentState): BlockDescription? =
        state.descriptions.firstOrNull { it.block.startLine == block.startLine && it.block.endLine == block.endLine }

    private fun linesOf(block: SemanticBlock, lines: List<String>): List<String> = lines.subList(block.startLine, block.endLine + 1)

    private fun hashOf(code: List<String>, state: DocumentState): String =
        BlockContentHasher.computeBodyHash(code, code.indices, state.commentSyntax)

    /** Copies verified [code], unless [file] is outside of the project. */
    private fun keepCode(file: VirtualFile, code: List<VerifiedCode>) {
        if (code.isEmpty() || storeOf(file) == null) return
        copyExecutor.execute {
            try {
                copies.save(code)
            } catch (e: IOException) {
                thisLogger().warn("Verified code could not be copied", e)
            }
        }
    }

    /**
     * Lines of the block with the given identity [key] when its description was verified against the code hashed to [bodyHash], or
     * `null` if there is no copy of them on this computer. Must not be called on the UI thread.
     */
    fun verifiedCode(key: String, bodyHash: String, commentSyntax: CommentSyntax): List<String>? =
        // What was given to it before is written by then
        copyExecutor.submit(Callable { copies.read(key, bodyHash, commentSyntax) }).get()

    /**
     * The code that the description of [block], one of those last [annotated][annotate], did match before it became outdated.
     * `null` if it is not outdated, or if that is not known.
     */
    fun baselineOf(document: Document, block: SemanticBlock): Baseline? {
        val file = FileDocumentManager.getInstance().getFile(document) ?: return null
        val state = states[document] ?: return null
        val description = descriptionOf(block, state) ?: return null
        val key = description.key
        if (state.judgements[key]?.status != FreshnessStatus.STALE) return null
        val verified = if (key in state.unsavedHashes) {
            state.unsavedHashes[key]?.let { Baseline.Verified(it, time = null) }
        } else {
            storeOf(file)?.entry(key)?.let { Baseline.Verified(it.bodyHash, it.updatedAtEpochSec) }
        }
        val known = knownDescriptions[relativePathOf(file.path)]?.get(description.code)
        return verified ?: known?.time?.let(Baseline::Written) ?: known?.verifiedHash?.let { Baseline.Verified(it, time = null) }
    }

    /**
     * Whether the description with the given identity [key], without the path, may be outdated: it is, the current text of
     * [document] was not analyzed yet, or the block was renamed or exchanged for another one whose description is outdated.
     */
    fun mayBeOutdated(document: Document, key: String): Boolean {
        val file = FileDocumentManager.getInstance().getFile(document) ?: return false
        val state = states[document]?.takeIf { it.stamp == document.modificationStamp } ?: return true
        fun isStale(judgement: Judgement) = judgement.status == FreshnessStatus.STALE
        val judgement = state.judgements[relativePathOf(file.path) + key]
        if (judgement != null) return isStale(judgement)
        return state.judgements.any { (other, last) -> isStale(last) && BlockIdentityKey.summaryHashOf(other) == BlockIdentityKey.summaryHashOf(key) }
    }

    /**
     * Remembers that [comment], which was inserted into [document], describes the lines of [code], although its block cannot be
     * found because the code is incomplete for the moment. Recorded as soon as there is such a block.
     */
    fun expectDescription(document: Document, comment: String, code: List<String>) {
        val file = FileDocumentManager.getInstance().getFile(document) ?: return
        val state = states[document] ?: return
        val bodyHash = hashOf(code, state)
        val known = KnownDescription(comment.lines().joinToString("\n") { it.trim() }.trim(), bodyHash)
        state.hidden += HiddenDescription(known, siblingKey = null, count = Int.MAX_VALUE)
        keepCode(file, listOf(VerifiedCode(key = null, bodyHash, code)))
    }

    private fun onSaved(document: Document) {
        val state = states[document] ?: return
        val file = FileDocumentManager.getInstance().getFile(document) ?: return
        state.isStoring = true
        when {
            state.subscribers.isEmpty() -> release(document, state)
            state.stamp == document.modificationStamp -> settleUnsavedHashes(file, state)
            // Which descriptions the saved text has is only known after it was analyzed
            else -> notifySubscribers(state)
        }
    }

    private fun release(document: Document, state: DocumentState) {
        state.blame?.process?.abort()
        state.blame = null
        val file = FileDocumentManager.getInstance().getFile(document)
        if (file != null) settleUnsavedHashes(file, state)
        // The IDE may save the document long after its last editor was closed
        if (file == null || storeOf(file) == null || state.unsavedHashes.isEmpty()) states.remove(document)
    }

    /** Stores or drops what was verified about unsaved text once the document is no longer modified. */
    private fun settleUnsavedHashes(file: VirtualFile, state: DocumentState) {
        val store = storeOf(file) ?: return
        val isSaved = !FileDocumentManager.getInstance().isFileModified(file)
        // Otherwise changes were undone or discarded: the text is that of the file again
        if (isSaved && state.isStoring) {
            // Descriptions that have disappeared again, such as every intermediate state while typing one, are dropped
            val keys = state.descriptions.mapTo(mutableSetOf()) { it.key }
            record(store, state.unsavedHashes.filter { (key, hash) -> hash == null || key in keys })
        }
        if (isSaved) state.unsavedHashes.clear()
        state.isStoring = false
    }

    private fun reevaluateAll() = states.toList().forEach { (document, state) -> reevaluate(document, state) }

    /** Judges the last descriptions with what has become known since. */
    private fun reevaluate(document: Document, state: DocumentState) {
        val file = FileDocumentManager.getInstance().getFile(document) ?: return
        val isChanged = evaluate(document, file, state)
        // After an edit, the subscribers are going to analyze the document anyway
        if (isChanged && state.stamp == document.modificationStamp) notifySubscribers(state)
    }

    /** Judges the last descriptions, and returns whether that has changed anything. */
    private fun evaluate(document: Document, file: VirtualFile, state: DocumentState): Boolean {
        val store = storeOf(file)
        val path = relativePathOf(file.path)
        val known = knownDescriptions.getOrPut(path, ::mutableMapOf)
        val evaluation = SemanticFreshnessEvaluator.evaluate(
            descriptions = state.descriptions,
            lines = state.lines,
            storedHashes = store?.verifiedHashes(path).orEmpty(),
            unsavedHashes = state.unsavedHashes,
            lineTimestamps = state.blame?.takeIf { it.stamp == state.stamp }?.timestamps,
            known = known::get,
            previous = state.judgements,
            hidden = state.hidden,
        )
        // A file that is unreadable for now, e.g. because of a merge conflict, may know better
        if (store?.isUnreadable != true) {
            known += evaluation.known
            remember(document, file, state, evaluation.verified)
        }
        val isChanged = evaluation.judgements != state.judgements
        state.judgements = evaluation.judgements
        state.hidden = evaluation.hidden
        if (evaluation.needsBlame && store?.isLoaded == true && state.stamp == document.modificationStamp) {
            startBlame(document, file, state)
        }
        return isChanged
    }

    /**
     * Remembers the code hashes, by identity key, against which descriptions in the last analysis were verified, `null` for
     * those to be forgotten.
     */
    private fun remember(document: Document, file: VirtualFile, state: DocumentState, hashes: Map<String, String?>) {
        val isModified = FileDocumentManager.getInstance().isFileModified(file)
        val store = storeOf(file).takeIf { !isModified && state.stamp == document.modificationStamp }
        if (store == null) {
            state.unsavedHashes += hashes
        } else {
            state.unsavedHashes -= hashes.keys
            record(store, hashes)
        }
    }

    private fun record(store: SemanticHashStore, hashes: Map<String, String?>) {
        hashes.forEach(store::record)
        flushLater(store)
    }

    private fun flushLater(store: SemanticHashStore) {
        if (store.hasUnwrittenEntries && !isFlushPending.getAndSet(true)) {
            storeAlarm.addRequest({
                isFlushPending.set(false)
                if (store.flush()) onUiThread(::reevaluateAll)
            }, WRITE_DELAY_MS)
        }
    }

    /** Reads the hash file in the background if it was changed by someone else. */
    private fun refreshStore() {
        if (store != null && !isRefreshPending.getAndSet(true)) {
            storeAlarm.addRequest({
                isRefreshPending.set(false)
                if (store.refresh()) onUiThread(::reevaluateAll)
            }, 0)
        }
    }

    /**
     * Asks git for the age of the current lines, unless it was already asked about this version or nobody is interested
     * anymore.
     */
    private fun startBlame(document: Document, file: VirtualFile, state: DocumentState) {
        val stamp = document.modificationStamp
        if (state.blame?.stamp == stamp || state.subscribers.isEmpty()) return
        val paths = gitPathsOf(file) ?: return
        state.blame?.process?.abort()
        val blame = Blame(stamp, GitBlameProcess(paths.first(), paths.drop(1)))
        state.blame = blame
        val text = document.immutableCharSequence
        blameExecutor.execute {
            val timestamps = blame.process.run(GitText.encode(text, file)) ?: return@execute
            // What others have verified in the meantime takes precedence over the result
            val isStoreChanged = store?.refresh() == true
            onUiThread {
                blame.timestamps = timestamps
                if (isStoreChanged) reevaluateAll() else if (state.blame === blame) reevaluate(document, state)
            }
        }
    }

    /**
     * Paths under which git may know [file]: its current one, followed by those it had before it was renamed.
     *
     * `null` if git must not be asked about it. Git executes what is configured in the repository, so the user must have
     * trusted it by trusting the project, which says nothing about repositories elsewhere.
     */
    fun gitPathsOf(file: VirtualFile): List<Path>? {
        if (!TrustedProjects.isProjectTrusted(project) || storeOf(file) == null) return null
        return listOf(file.toNioPath()) + renames.formerPaths(file.path).filter(::isInProject).map(Path::of)
    }

    /** Notifies later, as subscribers may be in the middle of using the results. */
    private fun notifySubscribers(state: DocumentState) {
        if (state.isNotifying) return
        state.isNotifying = true
        onUiThread {
            state.isNotifying = false
            state.subscribers.toList().forEach { it() }
        }
    }

    private fun onUiThread(action: () -> Unit) =
        ApplicationManager.getApplication().invokeLater(action, ModalityState.nonModal(), project.disposed)

    /** Store for what is verified about [file]. Files that do not belong to the project have none. */
    private fun storeOf(file: VirtualFile): SemanticHashStore? {
        val basePath = project.basePath ?: return null
        // Files in memory may claim to be local, but have no path
        if (!file.isInLocalFileSystem || file.toNioPathOrNull() == null) return null
        val isInProject = FileUtil.isAncestor(basePath, file.path, true) ||
            ProjectFileIndex.getInstance(project).isInContent(file)
        return store.takeIf { isInProject }
    }

    /** Whether the file at [path], which may not exist anymore, belongs to the project. */
    private fun isInProject(path: String): Boolean {
        val roots = ProjectRootManager.getInstance(project).contentRoots.map { it.path }
        return (roots + listOfNotNull(project.basePath)).any { FileUtil.isAncestor(it, path, true) }
    }

    /** The file at [path] as used in identity keys: relative to the project, with forward slashes. */
    private fun relativePathOf(path: String): String {
        val basePath = project.basePath ?: return path
        return runCatching { Path.of(basePath).relativize(Path.of(path)).invariantSeparatorsPathString }.getOrDefault(path)
    }

    override fun dispose() {
        states.values.forEach { it.blame?.process?.abort() }
        states.clear()
        if (store?.hasUnwrittenEntries == true) {
            // The IDE may be about to exit, which would not wait for a background thread
            val flush = ApplicationManager.getApplication().executeOnPooledThread(store::flush)
            runCatching { flush.get(MAX_EXIT_DELAY_MS, TimeUnit.MILLISECONDS) }
                .onFailure { thisLogger().warn("Cannot write ${store.path}", it) }
        }
    }

    companion object {
        private const val WRITE_DELAY_MS = 500
        private const val MAX_EXIT_DELAY_MS = 2000L
        private const val MAX_BLAME_PROCESSES = 4

        /** Returns the service of [project]. */
        fun getInstance(project: Project): SemanticFreshnessService =
            project.getService(SemanticFreshnessService::class.java)
    }
}
