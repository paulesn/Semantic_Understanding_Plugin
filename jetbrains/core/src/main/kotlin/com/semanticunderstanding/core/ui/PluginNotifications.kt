package com.semanticunderstanding.core.ui

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil

/** Balloon notifications of the plugin. */
object PluginNotifications {

    private const val GROUP_ID = "SemanticUnderstanding.Notifications"
    private const val MAX_MESSAGE_LENGTH = 200

    /**
     * Shows [message] as a warning in [project], offering [actions]. It is displayed literally, because it may quote the
     * response of a model server while notifications render HTML.
     */
    fun warn(project: Project, message: String, vararg actions: AnAction) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(GROUP_ID)
            .createNotification("Semantic Understanding", toHtml(message), NotificationType.WARNING)
            .addActions(actions.toList())
            .notify(project)
    }

    /** Escaped after clipping, which could otherwise cut an entity in half. */
    internal fun toHtml(message: String): String = StringUtil.escapeXmlEntities(message.take(MAX_MESSAGE_LENGTH))
}
