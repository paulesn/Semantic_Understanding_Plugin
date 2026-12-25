package com.semanticunderstanding.lang.java

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiAnonymousClass
import com.intellij.psi.PsiBlockStatement
import com.intellij.psi.PsiCatchSection
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassInitializer
import com.intellij.psi.PsiCodeBlock
import com.intellij.psi.PsiDoWhileStatement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiForStatement
import com.intellij.psi.PsiForeachStatement
import com.intellij.psi.PsiIfStatement
import com.intellij.psi.PsiJavaDocumentedElement
import com.intellij.psi.PsiLabeledStatement
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiLoopStatement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.PsiResourceExpression
import com.intellij.psi.PsiResourceVariable
import com.intellij.psi.PsiStatement
import com.intellij.psi.PsiSwitchBlock
import com.intellij.psi.PsiSwitchExpression
import com.intellij.psi.PsiSwitchLabelStatement
import com.intellij.psi.PsiSwitchLabelStatementBase
import com.intellij.psi.PsiSwitchLabeledRuleStatement
import com.intellij.psi.PsiSynchronizedStatement
import com.intellij.psi.PsiTryStatement
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.PsiWhileStatement
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.ExtractedComments
import com.semanticunderstanding.core.lang.SemanticBlockFactory

/**
 * Extracts foldable semantic blocks from Java PSI: types and their members, initializers, control flow
 * (`if` chains, `switch` with its rules and `case` groups, loops, labeled statements), `try` with its
 * `catch`/`finally` clauses, `synchronized` blocks, lambdas, anonymous classes, and fluent call chains.
 *
 * Purely syntactic: nothing is resolved, so extraction works while indexing and in incomplete projects.
 */
object JavaPsiBlockExtractor {

    /**
     * Extracts multi-line Java PSI blocks from [psiFile] using line offsets from [document].
     */
    fun extract(psiFile: PsiFile, document: Document): List<SemanticBlock> {
        if (document.lineCount == 0) return emptyList()
        val collector = JavaBlockCollector(document)
        PsiTreeUtil.processElements(psiFile) { element ->
            collector.visit(element)
            true
        }
        return collector.result()
    }
}

/** Accumulates the blocks of one file while its PSI tree is visited in pre-order (outer constructs first). */
private class JavaBlockCollector(private val document: Document) {

    /** What a statement's card shows, independent of where the statement is located. */
    private class StatementCard(
        val kind: SemanticBlockKind,
        val summary: String,
        val details: List<String> = emptyList(),
    )

    private val lines = SemanticBlockFactory.readLines(document)
    private val blocks = mutableListOf<SemanticBlock>()

    /** Lines on which a block already starts; the outermost block of a line owns the comment above it. */
    private val occupiedStartLines = HashSet<Int>()

    /** Blocks found so far, without shared boundary lines or duplicates, in document order. */
    fun result(): List<SemanticBlock> {
        val endLineByStart = HashMap<Int, Int>()
        for (block in blocks) endLineByStart.merge(block.annotationTargetLine, block.endLine, ::maxOf)

        val result = blocks
            // `} catch (...) {` and `}, () -> {` close one block and open the next; whole lines can only
            // be folded by one of them, so the line belongs to the block it opens.
            .map { block ->
                val nextEndLine = endLineByStart[block.endLine]
                if (nextEndLine != null && nextEndLine > block.endLine) block.copy(endLine = block.endLine - 1) else block
            }
            .filter { it.endLine > it.annotationTargetLine }
            .distinctBy { it.annotationTargetLine to it.endLine }
            .sortedWith(compareBy({ it.startLine }, { -it.endLine }))
        return SemanticBlockFactory.describeFromInside(result, lines)
    }

    fun visit(element: PsiElement) {
        when (element) {
            is PsiMethod -> addMethod(element)
            is PsiClass -> addType(element)
            is PsiEnumConstant -> addEnumConstant(element)
            is PsiClassInitializer -> addInitializer(element)
            is PsiLambdaExpression -> addLambda(element)
            is PsiNewExpression -> addAnonymousClass(element)
            is PsiMethodCallExpression -> addChain(element)
            is PsiSwitchLabelStatement -> addCaseGroup(element)
            is PsiCatchSection -> addCatch(element)
            is PsiTryStatement -> {
                addStatement(element)
                addFinally(element)
            }
            is PsiStatement, is PsiSwitchExpression -> addStatement(element)
        }
    }

    private fun addMethod(method: PsiMethod) {
        val body = method.body ?: return
        val lock = when {
            !method.hasModifierProperty(PsiModifier.SYNCHRONIZED) -> null
            method.hasModifierProperty(PsiModifier.STATIC) -> method.containingClass?.name?.let { "$it.class" }
            else -> "this"
        }
        addDeclaration(
            element = method,
            body = body,
            kind = SemanticBlockKind.FUNCTION,
            fallbackSummary = "${method.name}(...)",
            symbolName = method.name,
            details = listOfNotNull(lock?.let { "Synchronized on: $it" }),
        )
    }

    private fun addType(type: PsiClass) {
        if (type is PsiAnonymousClass || type is PsiTypeParameter) return
        val body = type.lBrace ?: return
        val name = type.name ?: return
        val keyword = when {
            type.isAnnotationType -> "@interface"
            type.isInterface -> "interface"
            type.isEnum -> "enum"
            type.isRecord -> "record"
            else -> "class"
        }
        addDeclaration(type, body, SemanticBlockKind.TYPE, "$keyword $name", name)
    }

    private fun addEnumConstant(constant: PsiEnumConstant) {
        val body = constant.initializingClass ?: return
        addDeclaration(constant, body, SemanticBlockKind.TYPE, constant.name, constant.name)
    }

    private fun <T> addDeclaration(
        element: T,
        body: PsiElement,
        kind: SemanticBlockKind,
        fallbackSummary: String,
        symbolName: String,
        details: List<String> = emptyList(),
    ) where T : PsiModifierListOwner, T : PsiJavaDocumentedElement {
        val (startLine, endLine) = SemanticBlockFactory.lineSpan(document, element.codeRange())
        if (endLine <= startLine) return

        val annotations = element.modifierList?.annotations.orEmpty()
        val docComment = element.docComment
        val ownsLineAbove = claimLineAbove(startLine)
        val javadoc = docComment?.let {
            JavaCommentScanner.javadoc(it.text, document.getLineNumber(it.textRange.startOffset))
        } ?: NO_COMMENTS
        val hasJavadocProse = javadoc.firstCommentLine != null

        add(
            startLine = startLine,
            endLine = endLine,
            kind = kind,
            summary = fallbackSummary,
            comments = when {
                hasJavadocProse -> javadoc
                ownsLineAbove -> JavaCommentScanner.above(lines, startLine)
                else -> NO_COMMENTS
            },
            // A second Javadoc would detach an existing one that only holds block tags such as `@param`.
            template = if (docComment == null || hasJavadocProse) {
                CommentTemplate.BLOCK_DOC_LINE
            } else {
                CommentTemplate.LINE_COMMENT
            },
            header = element.allChildren.takeWhile { it !== body }.codeText { it in annotations }.ifEmpty { fallbackSummary },
            symbolName = symbolName,
            annotations = annotations
                .mapNotNull { annotation ->
                    val name = annotation.nameReferenceElement?.referenceName ?: return@mapNotNull null
                    ExtractedAnnotation(compact = "@$name", full = annotation.codeText())
                }
                .distinctBy { it.full },
            details = details,
        )
    }

    private fun addInitializer(initializer: PsiClassInitializer) {
        val isStatic = initializer.hasModifierProperty(PsiModifier.STATIC)
        addExecutable(
            element = initializer,
            kind = SemanticBlockKind.IMPL,
            summary = if (isStatic) "static initializer" else "instance initializer",
            body = initializer.body,
        )
    }

    private fun addLambda(lambda: PsiLambdaExpression) {
        val body = lambda.body as? PsiCodeBlock ?: return
        addExecutable(lambda, SemanticBlockKind.CLOSURE, "${label(lambda.parameterList)} -> { ... }", body)
    }

    private fun addAnonymousClass(expression: PsiNewExpression) {
        val anonymousClass = expression.anonymousClass ?: return
        addExecutable(
            element = expression,
            kind = SemanticBlockKind.CLOSURE,
            summary = "new ${label(anonymousClass.baseClassReference)}() { ... }",
            body = anonymousClass.lBrace,
        )
    }

    private fun addChain(call: PsiMethodCallExpression) {
        if (JavaMethodChain.isInnerLink(call)) return
        val (startLine, endLine) = SemanticBlockFactory.lineSpan(document, call.codeRange())
        if (endLine - startLine + 1 < JavaMethodChain.MIN_LINES) return
        val chain = JavaMethodChain.of(call)
        if (chain.callNames.size < JavaMethodChain.MIN_CALLS) return
        addExecutable(call, chain.kind, chain.label)
    }

    private fun addStatement(statement: PsiElement) {
        val parent = statement.parent
        val body = bodyOf(statement)
        // `else if` is part of the enclosing statement's card, and so is a branch without a place for a description.
        val isElse = (parent as? PsiIfStatement)?.elseBranch === statement
        if (parent is PsiLabeledStatement || isElse && (statement is PsiIfStatement || body == null)) return
        val card = describe(statement) ?: return
        addExecutable(statement, card.kind, card.summary, body, card.details)
    }

    /**
     * The braces behind the head of [statement], which hold its description if it does not start its line. In a `switch`,
     * a comment there describes the first case.
     */
    private fun bodyOf(statement: PsiElement): PsiElement? = when (statement) {
        is PsiIfStatement -> statement.thenBranch as? PsiBlockStatement
        is PsiLoopStatement -> statement.body as? PsiBlockStatement
        is PsiSwitchLabeledRuleStatement -> statement.body as? PsiBlockStatement
        is PsiSynchronizedStatement -> statement.body
        is PsiTryStatement -> statement.tryBlock
        is PsiLabeledStatement -> statement.statement?.let { it as? PsiBlockStatement ?: bodyOf(it) }
        else -> null
    }

    private fun describe(statement: PsiElement): StatementCard? = when (statement) {
        is PsiIfStatement -> StatementCard(SemanticBlockKind.CONTROL_FLOW, "if (${label(statement.condition)})")
        is PsiSwitchLabeledRuleStatement ->
            StatementCard(SemanticBlockKind.CONTROL_FLOW, "${caseLabel(listOf(statement))} -> ...")
        is PsiSwitchBlock -> StatementCard(SemanticBlockKind.CONTROL_FLOW, "switch (${label(statement.expression)})")
        is PsiTryStatement -> describeTry(statement)
        is PsiForStatement ->
            StatementCard(SemanticBlockKind.LOOP, "for (${label(statement.condition, fallback = ";;")})")
        is PsiForeachStatement -> StatementCard(
            SemanticBlockKind.LOOP,
            "for (${statement.iterationParameter.name} : ${label(statement.iteratedValue)})",
        )
        is PsiWhileStatement -> StatementCard(SemanticBlockKind.LOOP, "while (${label(statement.condition)})")
        is PsiDoWhileStatement -> StatementCard(SemanticBlockKind.LOOP, "do ... while (${label(statement.condition)})")
        is PsiSynchronizedStatement ->
            StatementCard(SemanticBlockKind.RESOURCE, "synchronized (${label(statement.lockExpression)})")
        is PsiLabeledStatement -> describeLabeled(statement)
        else -> null
    }

    private fun describeLabeled(labeled: PsiLabeledStatement): StatementCard? {
        val target = labeled.statement ?: return null
        val card = if (target is PsiBlockStatement) {
            StatementCard(SemanticBlockKind.CONTROL_FLOW, "{ ... }")
        } else {
            describe(target) ?: return null
        }
        return StatementCard(card.kind, "${labeled.name}: ${card.summary}", card.details)
    }

    private fun describeTry(statement: PsiTryStatement): StatementCard {
        val resources = statement.resourceList?.mapNotNull { resource ->
            when (resource) {
                is PsiResourceVariable -> resource.name
                is PsiResourceExpression -> label(resource.expression)
                else -> null
            }
        }.orEmpty()
        val caughtTypes = statement.catchSections
            .flatMap { it.parameter?.typeElement?.codeText().orEmpty().split('|') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val clauses = listOfNotNull(
            "try",
            "catch".takeIf { statement.catchSections.isNotEmpty() },
            "finally".takeIf { statement.finallyBlock != null },
        )
        return StatementCard(
            kind = if (resources.isEmpty()) SemanticBlockKind.ERROR else SemanticBlockKind.RESOURCE,
            summary = if (resources.isEmpty()) clauses.joinToString(" / ") else "try-with-resources",
            details = listOfNotNull(
                resources.takeIf { it.isNotEmpty() }?.let { "Manages: ${it.joinToString()}" },
                caughtTypes.takeIf { it.isNotEmpty() }?.let { "Catches: ${it.joinToString(" | ")}" },
            ),
        )
    }

    private fun addCatch(section: PsiCatchSection) {
        addExecutable(section, SemanticBlockKind.ERROR, "catch (${label(section.parameter)})", section.catchBlock)
    }

    private fun addFinally(statement: PsiTryStatement) {
        val finallyBlock = statement.finallyBlock ?: return
        val keyword = statement.finallyKeyword ?: return
        val startLine = document.getLineNumber(keyword.textRange.startOffset)
        val endLine = SemanticBlockFactory.lineSpan(document, finallyBlock.codeRange()).second
        addExecutable(startLine, endLine, SemanticBlockKind.ERROR, "finally", finallyBlock)
    }

    /** Adds one card per old-style `case A: case B: statements` group, anchored at its first label. */
    private fun addCaseGroup(label: PsiSwitchLabelStatement) {
        if (PsiTreeUtil.getPrevSiblingOfType(label, PsiStatement::class.java) is PsiSwitchLabelStatement) return
        val following = generateSequence<PsiStatement>(label) {
            PsiTreeUtil.getNextSiblingOfType(it, PsiStatement::class.java)
        }
        val labels = following.takeWhile { it is PsiSwitchLabelStatement }.filterIsInstance<PsiSwitchLabelStatement>().toList()
        val last = following.drop(labels.size).takeWhile { it !is PsiSwitchLabelStatement }.lastOrNull() ?: return

        val startLine = SemanticBlockFactory.lineSpan(document, label.codeRange()).first
        val endLine = SemanticBlockFactory.lineSpan(document, last.codeRange()).second
        if (endLine <= startLine) return
        val comments = if (claimLineAbove(startLine)) JavaCommentScanner.above(lines, startLine) else NO_COMMENTS
        add(
            startLine = startLine,
            endLine = endLine,
            kind = SemanticBlockKind.CONTROL_FLOW,
            summary = "${caseLabel(labels)}: ...",
            comments = if (JavaCommentScanner.isFallThroughRemark(comments)) NO_COMMENTS else comments,
        )
    }

    private fun caseLabel(labels: List<PsiSwitchLabelStatementBase>): String {
        val values = labels.map { label ->
            val value = if (label.isDefaultCase) "default" else label.caseLabelElementList?.codeText().orEmpty()
            listOfNotNull(value, label.guardExpression?.let { "when ${it.codeText()}" }).joinToString(" ")
        }
        val joined = SemanticBlockFactory.compactLabel(values.joinToString(), MAX_EXPRESSION_LENGTH)
        return if (values.first() == "default") joined else "case $joined"
    }

    /**
     * Adds a block for non-declaration code. Its description is the comment above it or, when that place belongs
     * to other code (`} catch (...) {`, a lambda inside an already described call), the first comment in [body], see
     * [SemanticBlockFactory.describeFromInside].
     */
    private fun addExecutable(
        element: PsiElement,
        kind: SemanticBlockKind,
        summary: String,
        body: PsiElement? = null,
        details: List<String> = emptyList(),
    ) {
        val (startLine, endLine) = SemanticBlockFactory.lineSpan(document, element.codeRange())
        addExecutable(startLine, endLine, kind, summary, body, details)
    }

    private fun addExecutable(
        startLine: Int,
        endLine: Int,
        kind: SemanticBlockKind,
        summary: String,
        body: PsiElement?,
        details: List<String> = emptyList(),
    ) {
        if (endLine <= startLine) return
        if (claimLineAbove(startLine)) {
            add(startLine, endLine, kind, summary, JavaCommentScanner.above(lines, startLine), details = details)
            return
        }
        val firstBodyLine = body?.let { document.getLineNumber(it.textRange.startOffset) + 1 }
        if (firstBodyLine == null || firstBodyLine > endLine) {
            add(startLine, endLine, kind, summary, NO_COMMENTS, details = details)
            return
        }
        val block = add(startLine, endLine, kind, summary, NO_COMMENTS, details = details) ?: return
        blocks[blocks.lastIndex] = block.copy(
            insertionLine = firstBodyLine,
            insertionIndent = SemanticBlockFactory.bodyIndent(lines, startLine, firstBodyLine, endLine),
        )
    }

    private fun add(
        startLine: Int,
        endLine: Int,
        kind: SemanticBlockKind,
        summary: String,
        comments: ExtractedComments,
        template: CommentTemplate = CommentTemplate.LINE_COMMENT,
        header: String? = null,
        symbolName: String? = null,
        annotations: List<ExtractedAnnotation> = emptyList(),
        details: List<String> = emptyList(),
    ): SemanticBlock? = SemanticBlockFactory.create(
        lines = lines,
        elementStartLine = startLine,
        endLine = endLine,
        kind = kind,
        fallbackSummary = summary,
        template = template,
        header = header,
        symbolName = symbolName,
        annotations = annotations,
        details = details,
        comments = { _, _, _ -> comments },
    )?.also(blocks::add)

    /**
     * Reserves the comment above [startLine] for the block starting there. Fails when an enclosing block starts on
     * the same line or when the line first closes other code, whose last line the comment would be.
     */
    private fun claimLineAbove(startLine: Int): Boolean =
        occupiedStartLines.add(startLine) && CLOSING_BRACKETS.none { lines[startLine].trimStart().startsWith(it) }

    private fun label(element: PsiElement?, fallback: String = "..."): String =
        SemanticBlockFactory.compactLabel(element?.codeText(), MAX_EXPRESSION_LENGTH, fallback)

    private companion object {
        const val MAX_EXPRESSION_LENGTH = 40
        const val CLOSING_BRACKETS = "})]"
        val NO_COMMENTS = ExtractedComments(emptyList(), null)
    }
}
