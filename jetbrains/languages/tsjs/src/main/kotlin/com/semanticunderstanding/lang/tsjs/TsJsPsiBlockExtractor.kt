package com.semanticunderstanding.lang.tsjs

import com.intellij.lang.ecmascript6.psi.JSClassExpression
import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.psi.JSArrayLiteralExpression
import com.intellij.lang.javascript.psi.JSBinaryExpression
import com.intellij.lang.javascript.psi.JSBlockStatement
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSCaseClause
import com.intellij.lang.javascript.psi.JSCatchBlock
import com.intellij.lang.javascript.psi.JSConditionalExpression
import com.intellij.lang.javascript.psi.JSDoWhileStatement
import com.intellij.lang.javascript.psi.JSEmbeddedContent
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSForInStatement
import com.intellij.lang.javascript.psi.JSForStatement
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSFunctionExpression
import com.intellij.lang.javascript.psi.JSIfStatement
import com.intellij.lang.javascript.psi.JSLabeledStatement
import com.intellij.lang.javascript.psi.JSLoopStatement
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSParameterList
import com.intellij.lang.javascript.psi.JSProperty
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSStatement
import com.intellij.lang.javascript.psi.JSStaticBlock
import com.intellij.lang.javascript.psi.JSSwitchStatement
import com.intellij.lang.javascript.psi.JSTryStatement
import com.intellij.lang.javascript.psi.JSWhileStatement
import com.intellij.lang.javascript.psi.JSXmlLiteralExpression
import com.intellij.lang.javascript.psi.ecma6.ES6Decorator
import com.intellij.lang.javascript.psi.ecma6.TypeScriptEnum
import com.intellij.lang.javascript.psi.ecma6.TypeScriptImplicitModule
import com.intellij.lang.javascript.psi.ecma6.TypeScriptInterface
import com.intellij.lang.javascript.psi.ecma6.TypeScriptModule
import com.intellij.lang.javascript.psi.ecma6.TypeScriptTypeAlias
import com.intellij.lang.javascript.psi.ecma6.TypeScriptTypeParameterList
import com.intellij.lang.javascript.psi.ecmal4.JSAttributeList
import com.intellij.lang.javascript.psi.ecmal4.JSClass
import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlTokenType
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import com.semanticunderstanding.core.lang.SemanticBlockFactory.ellipsized

/**
 * Extracts foldable semantic blocks from TypeScript and JavaScript PSI: functions, classes and types, React hooks and
 * JSX conditions and lists, tests, promise chains, array pipelines, large literals, and control flow.
 *
 * Purely syntactic: nothing is resolved, so extraction works while indexing and in incomplete projects.
 */
object TsJsPsiBlockExtractor {

    /** Extracts multi-line blocks from [psiFile] using line offsets from [document]. */
    fun extract(psiFile: PsiFile, document: Document): List<SemanticBlock> {
        if (document.lineCount == 0) return emptyList()
        val collector = TsJsBlockCollector(psiFile, document)
        val visitor = BlockVisitor(collector)
        PsiTreeUtil.processElements(psiFile) { element ->
            visitor.visit(element)
            true
        }
        return collector.result()
    }
}

/** Turns the elements of one file, visited in pre-order (outer constructs first), into blocks. */
private class BlockVisitor(private val collector: TsJsBlockCollector) {

    /** Functions represented by the block of an enclosing construct, such as the callback of a hook. */
    private val absorbedFunctions = HashSet<PsiElement>()

    fun visit(element: PsiElement) {
        when (element) {
            is JSXmlLiteralExpression -> collector.enterJsx(element)
            is JSEmbeddedContent -> addJsxExpression(element)
            is JSFunctionExpression -> addFunctionExpression(element)
            is JSFunction -> addFunction(element, owner = element, bindingName = null)
            is JSStaticBlock -> collector.add(
                element,
                BlockSpec(SemanticBlockKind.IMPL, "static { ... }", bodyStart = element.body?.startOffset),
            )
            is TypeScriptImplicitModule -> Unit
            is TypeScriptModule -> addModule(element)
            is TypeScriptTypeAlias -> addType(element, "type", bodyStart = element.childOfType(JSTokenTypes.EQ))
            is TypeScriptInterface -> addType(element, "interface", bodyStart = element.body)
            is TypeScriptEnum -> addType(element, "enum", bodyStart = element.childOfType(JSTokenTypes.LBRACE))
            is JSClass -> addClass(element)
            is JSObjectLiteralExpression -> addLiteral(element, "{…}")
            is JSArrayLiteralExpression -> addLiteral(element, "[…]")
            is JSCallExpression -> addCall(element)
            is JSCaseClause -> addCase(element)
            is JSTryStatement -> addTry(element)
            is JSStatement -> addStatement(element)
        }
    }

    // region Functions and types

    private fun addFunctionExpression(function: JSFunctionExpression) {
        if (function in absorbedFunctions) return
        val binding = ValueBinding.ofFunction(function)
        if (binding == null) addClosure(function) else addFunction(function, binding.owner, binding.symbolName)
    }

    /**
     * @param owner Declaration whose lines are covered, e.g. the `const` statement an arrow function is assigned to.
     * @param bindingName Name [function] is assigned to; `"default"` if it only is the default export.
     */
    private fun addFunction(function: JSFunction, owner: PsiElement, bindingName: String?) {
        val shape = FunctionShape.of(function) ?: return
        absorbedFunctions.addAll(shape.curried)
        val ownName = function.allChildren
            .takeWhile { it !is JSParameterList && it !is TypeScriptTypeParameterList }
            .lastOrNull { it.isCode() && it !is JSAttributeList && it.node.elementType !in functionTokens }
            ?.let(::nameText)
        val name = bindingName.takeIf { it != DEFAULT_EXPORT || ownName == null } ?: ownName ?: return
        val isNamedDeclaration = function.childOfType(JSTokenTypes.FUNCTION_KEYWORD) != null && name == ownName
        val label = when {
            isNamedDeclaration -> if (function.isGenerator) "function* $name(...)" else "function $name(...)"
            function.kind == JSFunction.FunctionKind.GETTER -> "get $name()"
            function.kind == JSFunction.FunctionKind.SETTER -> "set $name(...)"
            else -> "$name(...)"
        }
        collector.add(
            owner,
            BlockSpec(
                kind = SemanticBlockKind.FUNCTION,
                label = label,
                header = headerOf(owner, shape.signatureEnd) ?: label,
                symbolName = name,
                annotations = decoratorsOf(owner, function),
                bodyStart = shape.bodyBracketOffset,
            ),
        )
    }

    private fun addClosure(function: JSFunctionExpression) {
        val shape = FunctionShape.of(function) ?: return
        absorbedFunctions.addAll(shape.curried)
        // `(r) =>\n    r.json()` is a one-liner that did not fit.
        if (!shape.hasBlockBody && !collector.spansLines(shape.body, minLines = 2)) return
        val signature = function.codeText(MAX_CLOSURE_LENGTH, until = shape.signatureEnd)
        val label = signature + (if (shape.isArrow) " =>" else "") + (if (shape.hasBlockBody) " { ... }" else " ...")
        collector.add(function, BlockSpec(SemanticBlockKind.CLOSURE, label, bodyStart = shape.bodyBracketOffset))
    }

    private fun addClass(declaration: JSClass) {
        val keyword = declaration.childOfType(JSTokenTypes.CLASS_KEYWORD) ?: return
        val brace = declaration.childOfType(JSTokenTypes.LBRACE) ?: return
        if (declaration !is JSClassExpression) {
            addType(declaration, "class", brace)
            return
        }
        val binding = ValueBinding.of(declaration)?.takeIf { it.symbolName != null }
        if (binding == null) {
            val head = declaration.codeText(MAX_CLOSURE_LENGTH, from = keyword.startOffset, until = brace.startOffset)
            val spec = BlockSpec(SemanticBlockKind.CLOSURE, "$head { ... }", bodyStart = brace.startOffset)
            collector.add(declaration, spec)
        } else {
            val ownName = declaration.childOfType(JSTokenTypes.IDENTIFIER)?.text
            val name = binding.symbolName.takeIf { it != DEFAULT_EXPORT || ownName == null } ?: ownName
            addType(declaration, "class", brace, binding.owner, name)
        }
    }

    private fun addModule(module: TypeScriptModule) {
        val brace = module.childOfType(JSTokenTypes.LBRACE) ?: return
        val parts = module.allChildren
            .takeWhile { it !== brace }
            .filter { it.isCode() && it !is JSAttributeList }
            .toList()
        val keyword = parts.firstOrNull()?.text ?: return
        val name = parts.drop(1).joinToString("") { it.text }.trim('\'', '"')
        // `namespace A.B { ... }` is wrapped in one implicit module per name segment.
        val owner = generateSequence<PsiElement>(module) { it.parent as? TypeScriptImplicitModule }.last()
        if (name.isEmpty()) {
            addType(owner, keyword, brace, symbolName = keyword, label = "declare $keyword")
        } else {
            addType(module, keyword, brace, owner, name)
        }
    }

    private fun addType(
        declaration: PsiElement,
        keyword: String,
        bodyStart: PsiElement?,
        owner: PsiElement = declaration,
        symbolName: String? = declaration.childOfType(JSTokenTypes.IDENTIFIER)?.text,
        label: String = "$keyword $symbolName",
    ) {
        if (bodyStart == null || symbolName == null) return
        collector.add(
            owner,
            BlockSpec(
                kind = SemanticBlockKind.TYPE,
                label = label,
                header = headerOf(owner, bodyStart.startOffset) ?: label,
                symbolName = symbolName,
                annotations = decoratorsOf(owner, declaration),
                bodyStart = bodyStart.startOffset,
            ),
        )
    }

    private fun headerOf(owner: PsiElement, end: Int): String? =
        // Decorators of parameters are part of the signature, unlike those of the declaration itself.
        owner.codeText(MAX_HEADER_LENGTH, until = end) {
            isDecorator(it) && PsiTreeUtil.getParentOfType(it, JSParameterList::class.java) == null
        }.ifEmpty { null }

    private fun decoratorsOf(vararg declarations: PsiElement): List<ExtractedAnnotation> =
        declarations.distinct()
            .flatMap { declaration -> declaration.allChildren.filter { it is JSAttributeList } + declaration }
            .flatMap { it.allChildren.filterIsInstance<ES6Decorator>() }
            .mapNotNull { decorator ->
                val callee = when (val expression = decorator.expression?.unwrapped()) {
                    is JSCallExpression -> expression.methodExpression
                    else -> expression
                }
                val name = (callee as? JSReferenceExpression)?.referenceName ?: return@mapNotNull null
                ExtractedAnnotation(compact = "@$name", full = decorator.codeText(MAX_DECORATOR_LENGTH))
            }
            .distinctBy { it.full }

    // endregion

    // region Calls, literals, and JSX

    private fun addCall(call: JSCallExpression) {
        if (!collector.spansLines(call, minLines = 2)) return
        val block = CallDescriber.describe(call) ?: return
        if (!collector.spansLines(call, block.minLines)) return
        block.callback?.let(absorbedFunctions::add)
        collector.add(block.element, block.spec)
    }

    /** `const routes = { ... }`, `module.exports = { ... }`, `export default [ ... ]`, ... */
    private fun addLiteral(literal: JSExpression, abbreviation: String) {
        if (!collector.spansLines(literal, CallDescriber.MIN_LITERAL_LINES)) return
        val binding = ValueBinding.of(literal) ?: return
        // Nested objects are details of the outer one, and a bare literal has no name to show.
        if (binding.prefix.isEmpty() || binding.owner is JSProperty) return
        collector.add(
            binding.owner,
            BlockSpec(SemanticBlockKind.DSL, binding.prefix + abbreviation, bodyStart = literal.startOffset),
        )
    }

    /** `{condition && <Panel/>}`, `{condition ? <A/> : <B/>}`, and `{items.map(item => <li/>)}` between JSX tags. */
    private fun addJsxExpression(container: JSEmbeddedContent) {
        if (container.parent !is JSXmlLiteralExpression || !JsxContext.isChild(container)) return
        val expression = container.allChildren.firstNotNullOfOrNull { it as? JSExpression }?.unwrapped() ?: return
        if (expression is JSConditionalExpression || isLogicalExpression(expression)) {
            val label = "{${ellipsized(renderJsx(expression), CallLabels.MAX_LABEL_LENGTH)}}"
            collector.add(container, BlockSpec(SemanticBlockKind.CONTROL_FLOW, label))
            return
        }
        val (label, callback) = CallDescriber.jsxLoop(expression) ?: return
        if (!collector.spansLines(container, minLines = 2)) return
        absorbedFunctions.add(callback)
        collector.add(
            container,
            BlockSpec(SemanticBlockKind.LOOP, "{$label}", bodyStart = FunctionShape.of(callback)?.bodyBracketOffset),
        )
    }

    private fun renderJsx(expression: JSExpression?): String = when (val value = expression?.unwrapped()) {
        null -> "..."
        is JSXmlLiteralExpression -> "<${value.childOfType(XmlTokenType.XML_TAG_NAME)?.text.orEmpty()}>"
        is JSConditionalExpression -> {
            val condition = value.condition.label()
            "$condition ? ${renderJsx(value.thenBranch)} : ${renderJsx(value.elseBranch)}"
        }
        is JSBinaryExpression -> {
            if (isLogicalExpression(value)) {
                "${renderJsx(value.lOperand)} ${value.operationNode?.text} ${renderJsx(value.rOperand)}"
            } else {
                value.label()
            }
        }
        else -> CallDescriber.jsxLoop(value)?.first ?: value.label()
    }

    private fun isLogicalExpression(expression: JSExpression): Boolean =
        expression is JSBinaryExpression && expression.operationSign in logicalOperators

    // endregion

    // region Statements

    private fun addStatement(statement: JSStatement) {
        // Labels are part of the statement they precede.
        if (statement.parent !is JSLabeledStatement) describe(statement)?.let { collector.add(statement, it) }
    }

    private fun describe(statement: PsiElement?): BlockSpec? = when (statement) {
        is JSIfStatement ->
            // The outermost `if` covers its whole `else if` chain.
            if ((statement.parent as? JSIfStatement)?.elseBranch === statement) {
                null
            } else {
                controlFlow("if (${statement.condition.label()})", statement.thenBranch)
            }
        is JSSwitchStatement -> BlockSpec(
            SemanticBlockKind.CONTROL_FLOW,
            "switch (${statement.switchExpression.label()})",
            bodyStart = statement.childOfType(JSTokenTypes.LBRACE)?.startOffset,
        )
        is JSForInStatement -> {
            val keyword = if (statement.isForAwait) "for await" else "for"
            loop("$keyword (${loopHead(statement)})", statement)
        }
        is JSForStatement -> loop("for (${loopHead(statement)})", statement)
        is JSWhileStatement -> loop("while (${statement.condition.label()})", statement)
        is JSDoWhileStatement -> loop("do ... while (${statement.condition.label()})", statement)
        is JSLabeledStatement -> describeLabeled(statement)
        else -> null
    }

    private fun describeLabeled(labeled: JSLabeledStatement): BlockSpec? {
        val target = labeled.statement
        val spec = (if (target is JSBlockStatement) controlFlow("{ ... }", target) else describe(target)) ?: return null
        return BlockSpec(spec.kind, "${labeled.label}: ${spec.label}", bodyStart = spec.bodyStart)
    }

    private fun controlFlow(label: String, body: JSStatement?) =
        BlockSpec(SemanticBlockKind.CONTROL_FLOW, label, bodyStart = (body as? JSBlockStatement)?.startOffset)

    private fun loop(label: String, statement: JSLoopStatement) =
        BlockSpec(SemanticBlockKind.LOOP, label, bodyStart = (statement.body as? JSBlockStatement)?.startOffset)

    /** `const x of xs` for `for (const x of xs) { ... }`. */
    private fun loopHead(loop: JSLoopStatement): String {
        val start = loop.childOfType(JSTokenTypes.LPAR)?.endOffset ?: return "..."
        val end = loop.childOfType(JSTokenTypes.RPAR)?.startOffset ?: return "..."
        return loop.codeText(MAX_EXPRESSION_LENGTH, from = start, until = end)
    }

    /** Adds one block per `case A: case B: statements` group, starting at its first label. */
    private fun addCase(clause: JSCaseClause) {
        val previous = PsiTreeUtil.getPrevSiblingOfType(clause, JSCaseClause::class.java)
        if (previous != null && previous.statementListItems.isEmpty()) return
        val group = mutableListOf(clause)
        while (group.last().statementListItems.isEmpty()) {
            group += PsiTreeUtil.getNextSiblingOfType(group.last(), JSCaseClause::class.java) ?: return
        }
        val values = group.map { if (it.isDefault) "default" else it.caseExpression.label() }
        val label = ellipsized(values.joinToString(), MAX_EXPRESSION_LENGTH)
        val statement = group.last().statementListItems.first()
        collector.add(
            first = clause,
            spec = BlockSpec(
                SemanticBlockKind.CONTROL_FLOW,
                if (values.first() == "default") "$label: ..." else "case $label: ...",
                bodyStart = (statement as? JSBlockStatement)?.startOffset,
            ),
            last = group.last(),
        )
    }

    private fun addTry(statement: JSTryStatement) {
        val catchBlock = statement.allCatchBlocks.firstOrNull()
        val finallyKeyword = statement.childOfType(JSTokenTypes.FINALLY_KEYWORD)
        val clauses = listOfNotNull(
            "try",
            "catch".takeIf { catchBlock != null },
            "finally".takeIf { finallyKeyword != null },
        )
        val details = catchBlock?.let(::caughtTypes).orEmpty()
        collector.add(
            statement,
            BlockSpec(
                SemanticBlockKind.ERROR,
                clauses.joinToString(" / "),
                details = details,
                bodyStart = statement.statement?.startOffset,
            ),
        )
        if (catchBlock != null) {
            val parameter = catchBlock.childOfType(JSTokenTypes.LPAR)?.let { open ->
                val close = catchBlock.childOfType(JSTokenTypes.RPAR)?.startOffset ?: return@let null
                " (${catchBlock.codeText(MAX_EXPRESSION_LENGTH, from = open.endOffset, until = close)})"
            }
            val spec = BlockSpec(
                SemanticBlockKind.ERROR,
                "catch${parameter.orEmpty()}",
                details = details,
                bodyStart = catchBlock.statement?.startOffset,
            )
            collector.add(catchBlock, spec)
        }
        val finallyBlock = statement.finallyStatement
        if (finallyKeyword != null && finallyBlock != null) {
            val spec = BlockSpec(SemanticBlockKind.ERROR, "finally", bodyStart = finallyBlock.startOffset)
            collector.add(finallyKeyword, spec, last = finallyBlock)
        }
    }

    /** JavaScript catches everything; what a clause handles shows in its `error instanceof X` checks. */
    private fun caughtTypes(catchBlock: JSCatchBlock): List<String> {
        // `JSCatchBlock.parameter` is null in TypeScript files, where the child is a TypeScriptParameter
        val variable = catchBlock.allChildren.firstNotNullOfOrNull { it as? JSParameter }?.name ?: return emptyList()
        val types = SyntaxTraverser.psiTraverser(catchBlock.statement)
            .expand { it !is JSCatchBlock }
            .filter(JSBinaryExpression::class.java)
            .filter { it.operationSign == JSTokenTypes.INSTANCEOF_KEYWORD }
            .filter { it.lOperand?.textMatches(variable) == true }
            .mapNotNull { it.rOperand.label() }
            .distinct()
        return if (types.isEmpty()) emptyList() else listOf("Catches: ${types.joinToString(" | ")}")
    }

    // endregion

    private fun JSExpression?.label(): String = this?.codeText(MAX_EXPRESSION_LENGTH)?.ifEmpty { null } ?: "..."

    private companion object {
        const val DEFAULT_EXPORT = "default"
        const val MAX_EXPRESSION_LENGTH = 40
        const val MAX_CLOSURE_LENGTH = 40
        const val MAX_DECORATOR_LENGTH = 200
        const val MAX_HEADER_LENGTH = 300

        val functionTokens = setOf(JSTokenTypes.FUNCTION_KEYWORD, JSTokenTypes.MULT)
        val logicalOperators = setOf(JSTokenTypes.ANDAND, JSTokenTypes.OROR, JSTokenTypes.QUEST_QUEST)
    }
}

/** Whether [element] is a decorator such as `@Injectable()`. */
internal fun isDecorator(element: PsiElement): Boolean = element is ES6Decorator
