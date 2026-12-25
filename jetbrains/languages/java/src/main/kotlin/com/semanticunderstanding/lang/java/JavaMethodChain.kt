package com.semanticunderstanding.lang.java

import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.PsiReferenceExpression
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.SemanticBlockFactory

/**
 * Fluent method-call chain such as `orders.stream().filter(...).toList()`, reduced to its names.
 *
 * @property receiverNames Names of plain references in the chain (`orders`, `CompletableFuture`, field accesses).
 * @property callNames Names of the chained methods in call order.
 * @property label Source-like rendering with all arguments elided.
 */
internal data class JavaMethodChain(
    val receiverNames: List<String>,
    val callNames: List<String>,
    val label: String,
) {
    /** Card category, decided by well-known method names only so no type resolution is needed. */
    val kind: SemanticBlockKind
        get() = when {
            receiverNames.any { it in ASYNC_TYPES } || callNames.any { it in ASYNC_CALLS } -> SemanticBlockKind.ASYNC
            callNames.any { it in BUILDER_CALLS } -> SemanticBlockKind.DSL
            else -> SemanticBlockKind.TRANSFORM
        }

    companion object {
        /** A single call is not a chain; shorter spans are readable without a card. */
        const val MIN_CALLS = 2
        const val MIN_LINES = 3

        private const val MAX_RECEIVER_LENGTH = 40
        private const val MAX_LABEL_LENGTH = 80

        private val ASYNC_TYPES = setOf(
            "CompletableFuture", "Mono", "Flux", "Observable", "Flowable", "Single", "Maybe", "Completable", "Uni", "Multi",
        )

        private val ASYNC_CALLS = setOf(
            "supplyAsync", "runAsync", "sendAsync",
            "thenApply", "thenApplyAsync", "thenAccept", "thenAcceptAsync", "thenRun", "thenRunAsync",
            "thenCompose", "thenComposeAsync", "thenCombine", "thenCombineAsync", "thenAcceptBoth", "thenAcceptBothAsync",
            "runAfterBoth", "runAfterEither", "acceptEither", "applyToEither",
            "handleAsync", "whenComplete", "whenCompleteAsync",
            "exceptionally", "exceptionallyAsync", "exceptionallyCompose", "orTimeout", "completeOnTimeout",
            "subscribe", "subscribeOn", "publishOn", "observeOn",
            "doOnNext", "doOnError", "doOnSuccess", "doOnComplete", "doOnSubscribe", "doFinally",
            "onErrorResume", "onErrorReturn", "onErrorMap", "switchIfEmpty", "bodyToMono", "bodyToFlux",
        )

        private val BUILDER_CALLS = setOf("builder", "newBuilder", "toBuilder", "build")

        /** Whether [call] is the receiver of a further call and therefore covered by the enclosing chain. */
        fun isInnerLink(call: PsiMethodCallExpression): Boolean {
            var parent = call.parent
            while (parent is PsiReferenceExpression) parent = parent.parent
            return parent is PsiMethodCallExpression
        }

        /** Unrolls the chain ending in [lastCall]. */
        fun of(lastCall: PsiMethodCallExpression): JavaMethodChain {
            val receivers = ArrayDeque<String>()
            val calls = ArrayDeque<String>()
            val segments = ArrayDeque<String>()
            var current: PsiExpression? = lastCall
            while (current != null) {
                when (current) {
                    is PsiMethodCallExpression -> {
                        val name = current.methodExpression.referenceName ?: "?"
                        calls.addFirst(name)
                        segments.addFirst("$name()")
                        current = current.methodExpression.qualifierExpression
                    }
                    is PsiReferenceExpression -> {
                        val name = current.referenceName ?: "?"
                        receivers.addFirst(name)
                        segments.addFirst(name)
                        current = current.qualifierExpression
                    }
                    else -> {
                        val createdType = (current as? PsiNewExpression)
                            ?.takeUnless { it.isArrayCreation }
                            ?.classOrAnonymousClassReference
                            ?.referenceName
                        segments.addFirst(
                            createdType?.let { "new $it()" }
                                ?: SemanticBlockFactory.compactLabel(current.codeText(), MAX_RECEIVER_LENGTH)
                        )
                        current = null
                    }
                }
            }
            return JavaMethodChain(
                receiverNames = receivers,
                callNames = calls,
                label = SemanticBlockFactory.compactLabel(segments.joinToString("."), MAX_LABEL_LENGTH),
            )
        }
    }
}
