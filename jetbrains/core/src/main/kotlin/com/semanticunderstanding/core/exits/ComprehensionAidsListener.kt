package com.semanticunderstanding.core.exits

import com.intellij.util.messages.Topic

/**
 * Notified on the EDT whenever exit-point markers or "Fade Unrelated Code" mode were switched or reconfigured,
 * so UI showing their on/off state can update no matter where the change came from.
 */
fun interface ComprehensionAidsListener {

    /** Called after the settings changed and all open editors were told to refresh. */
    fun comprehensionAidsChanged()

    companion object {
        /** Application-level topic. */
        @Topic.AppLevel
        val TOPIC: Topic<ComprehensionAidsListener> =
            Topic(ComprehensionAidsListener::class.java, Topic.BroadcastDirection.NONE)
    }
}
