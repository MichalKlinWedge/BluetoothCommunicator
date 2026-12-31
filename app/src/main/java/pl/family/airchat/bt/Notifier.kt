package pl.family.airchat.bt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import pl.family.airchat.MainActivity
import pl.family.airchat.R
import pl.family.airchat.core.ChatMessage
import pl.family.airchat.core.GROUP

class Notifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(MESSAGES, "Wiadomości", NotificationManager.IMPORTANCE_HIGH)
        )
        manager.createNotificationChannel(
            NotificationChannel(SERVICE, "Połączenie z rodziną", NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
    }

    fun serviceNotification(online: Int): Notification {
        val stop = PendingIntent.getService(
            context, 0, Intent(context, ChatService::class.java).setAction(ChatService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(context, SERVICE)
            .setSmallIcon(R.drawable.ic_plane)
            .setContentTitle(if (online == 0) "Szukam rodziny w pobliżu" else "W zasięgu: $online")
            .setContentText("Wiadomości działają przez Bluetooth, bez internetu")
            .setContentIntent(open(null))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_plane), "Wyłącz", stop).build())
            .build()
    }

    fun updateService(online: Int) = manager.notify(SERVICE_ID, serviceNotification(online))

    fun showMessages(conv: String, unread: List<ChatMessage>, names: Map<String, String>) {
        if (unread.isEmpty()) return
        val style = if (Build.VERSION.SDK_INT >= 28) style(conv, unread, names) else styleBefore28(conv, unread, names)
        manager.notify(
            conv, MESSAGE_ID,
            Notification.Builder(context, MESSAGES)
                .setSmallIcon(R.drawable.ic_plane)
                .setStyle(style)
                .setContentIntent(open(conv))
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .build(),
        )
    }

    @RequiresApi(28)
    private fun style(conv: String, unread: List<ChatMessage>, names: Map<String, String>): Notification.MessagingStyle {
        val style = Notification.MessagingStyle(Person.Builder().setName("Ja").build())
        if (conv == GROUP) style.setConversationTitle("Rodzina").setGroupConversation(true)
        unread.forEach { m ->
            val sender = Person.Builder().setName(names[m.author] ?: "Ktoś").setKey(m.author).build()
            style.addMessage(preview(m), m.wallTs, sender)
        }
        return style
    }

    @Suppress("DEPRECATION")
    private fun styleBefore28(conv: String, unread: List<ChatMessage>, names: Map<String, String>): Notification.MessagingStyle {
        val style = Notification.MessagingStyle("Ja")
        if (conv == GROUP) style.setConversationTitle("Rodzina")
        unread.forEach { m -> style.addMessage(preview(m), m.wallTs, names[m.author] ?: "Ktoś") }
        return style
    }

    fun cancel(conv: String) = manager.cancel(conv, MESSAGE_ID)

    private fun open(conv: String?): PendingIntent = PendingIntent.getActivity(
        context, 0,
        // Osobny adres danych, bo PendingIntent nie rozróżnia samych dodatków.
        Intent(context, MainActivity::class.java).setData(Uri.parse("airchat:${conv.orEmpty()}")).putExtra(EXTRA_CONV, conv),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val SERVICE_ID = 1
        const val EXTRA_CONV = "conv"
        private const val MESSAGE_ID = 2
        private const val MESSAGES = "messages"
        private const val SERVICE = "service"

        fun preview(m: ChatMessage): String = when {
            m.body.photo == null -> m.body.text
            m.body.text.isBlank() -> "📷 Zdjęcie"
            else -> "📷 ${m.body.text}"
        }
    }
}
