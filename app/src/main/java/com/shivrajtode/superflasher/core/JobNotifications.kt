package com.shivrajtode.superflasher.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import com.shivrajtode.superflasher.MainActivity
import com.shivrajtode.superflasher.R
import com.shivrajtode.superflasher.ui.BubbleActivity
import kotlin.math.PI
import kotlin.math.sin

/**
 * Which jobs get the wavy progress notification (the user's rule):
 * ONLY sideload and pushing/installing an APK. Every other option gets
 * a plain ongoing notification with no progress bar, and completion is
 * always a simple "Done" notification with no wave/bar.
 */
/**
 * Device-state chip above the job popup (vc27): ONLY for jobs
 * that talk to the target device. Local jobs (payload extract, zip
 * tools, storage copy/compress) must not show "No device detected".
 * Blur behind the popup stays for every job.
 */
object JobChipPolicy {
    fun showsDeviceChip(title: String): Boolean {
        val t = title.trim().lowercase()
        // Local-only first (ambiguous verbs: storage/zip variants).
        if (t.startsWith("extract ") && !t.startsWith("extract apk ")) return false
        if (t == "extract" || t.startsWith("compress") || t.startsWith("add to ") ||
            t == "rename in zip" || t == "delete from zip" ||
            t == "copy files" || t == "move files") return false
        return listOf(
            "sideload", "flash ", "gsi flash", "erase ", "install ",
            "reboot", "recovery fix", "fix connection", "push ",
            "console:", "doctor", "wireless adb", "disable ", "enable ",
            "clear data", "clear cache", "extract apk ", "uninstall ",
            "target screenshot", "backup ", "restore ", "permissions ",
            "rename ", "move ", "delete ",
        ).any { t.startsWith(it) } || t.contains(" to this device")
    }
}

object JobNotificationPolicy {
    fun isWavyTitle(title: String): Boolean {
        val t = title.trim().lowercase()
        return t.startsWith("sideload") || t.startsWith("install ") ||
            t.startsWith("push ")
    }
}

/**
 * Job notification: wavy progress for sideload / push / install APK only.
 *  - API 36+: NotificationCompat.ProgressStyle + promoted ongoing
 *    (Live Update chip / top of shade) where the system allows it.
 *    Promotion forbids custom views, so no RemoteViews on this path.
 *  - Below API 36: custom RemoteViews with a Canvas-drawn wavy bar.
 *  - Bubble metadata (Telegram-style floating bubble) on API 30+;
 *    where bubbles are unsupported/disabled the system falls back to
 *    the normal ongoing notification.
 */
object JobNotifications {
    const val CHANNEL_ID = "jobs"
    const val NOTIF_ID = 1001
    const val DONE_NOTIF_ID = 1002
    /**
     * Wave colour = the in-app wavy progress colour (Material primary:
     * wallpaper/dynamic accent when monet is on, else the key colour).
     * Never a hardcoded orange.
     */
    fun waveColor(context: Context): Int {
        val settings = SettingsStore(context).settings.value
        if (settings.monet && Build.VERSION.SDK_INT >= 31) {
            val night = (context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val res = if (night) android.R.color.system_accent1_200
                else android.R.color.system_accent1_600
            try {
                return context.getColor(res)
            } catch (e: Exception) { /* fall through to key colour */ }
        }
        return settings.keyColor
    }

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Flashing jobs", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Sideload, flash and install progress" },
            )
        }
    }

    /** True when the system will actually show our bubble. */
    fun bubblesAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return try {
            nm.areBubblesAllowed()
        } catch (e: Exception) {
            false
        }
    }

    fun build(context: Context, state: JobState): Notification {
        createChannel(context)
        val title = state.title.ifBlank { "Working…" }
        val pct = if (state.progressTotal > 0) (state.fraction * 100).toInt().coerceIn(0, 100) else -1
        val text = if (pct >= 0) "$title — $pct%" else title
        val openIntent = PendingIntent.getActivity(
            context, 11,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            context, 7,
            Intent(context, JobService::class.java).setAction(JobService.ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val largeIcon = try {
            BitmapFactory.decodeResource(context.resources, R.drawable.ic_launcher_foreground)
        } catch (e: Exception) { null }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("Super Flasher Advanced")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_logo)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
        if (largeIcon != null) builder.setLargeIcon(largeIcon)

        if (!state.wavyNotification) {
            // Plain ongoing notification: no wave, no progress bar, no bubble.
            builder.setProgress(0, 0, false)
            return builder.build()
        }
        val wave = waveColor(context)
        if (Build.VERSION.SDK_INT >= 36) {
            // Android 16 Live Update: promoted ongoing + ProgressStyle.
            val style = NotificationCompat.ProgressStyle()
            if (pct >= 0) {
                style.setProgress(pct)
                    .setProgressSegments(
                        listOf(NotificationCompat.ProgressStyle.Segment(100).setColor(wave)),
                    )
                builder.setShortCriticalText("$pct%")
            } else {
                style.setProgressIndeterminate(true)
            }
            builder.setStyle(style)
            builder.setRequestPromotedOngoing(true)
        } else {
            // Wavy bar via RemoteViews bitmap (throttled by % change upstream).
            val views = RemoteViews(context.packageName, R.layout.notif_wavy).apply {
                setTextViewText(R.id.notif_title, "Super Flasher Advanced")
                setTextViewText(R.id.notif_pct, if (pct >= 0) "$pct%" else "…")
                setTextViewText(
                    R.id.notif_text,
                    state.progressLabel.ifBlank { title },
                )
                setImageViewBitmap(R.id.notif_wavy, wavyBitmap(if (pct >= 0) pct else 0, pct < 0, wave))
            }
            builder.setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomContentView(views)
                .setCustomBigContentView(views)
        }

        if (Build.VERSION.SDK_INT >= 30) {
            val bubbleIntent = PendingIntent.getActivity(
                context, 13,
                Intent(context, BubbleActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                // Bubble intents must be mutable per Bubbles API docs.
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            val icon = IconCompat.createWithResource(context, R.mipmap.ic_launcher)
            builder.setBubbleMetadata(
                NotificationCompat.BubbleMetadata.Builder(bubbleIntent, icon)
                    .setDesiredHeight(640)
                    .setAutoExpandBubble(false)
                    .setSuppressNotification(false)
                    .build(),
            )
        }
        return builder.build()
    }

    /** Completion notification (job finished while user was away). */
    fun buildDone(context: Context, state: JobState): Notification {
        createChannel(context)
        val ok = state.status == JobStatus.SUCCESS
        val openIntent = PendingIntent.getActivity(
            context, 12,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // Completion shows ONLY completed: simple notification,
        // no wave, no progress bar, no %.
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(if (ok) "Done: ${state.title}" else "Failed: ${state.title}")
            .setContentText(state.resultMessage.take(160))
            .setSmallIcon(R.drawable.ic_stat_logo)
            .setAutoCancel(true)
            .setProgress(0, 0, false)
            .setContentIntent(openIntent)
            .build()
    }

    /** Remove progress + completion notifications (dismiss/quit/relaunch). */
    fun cancelAll(context: Context) {
        try {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.cancel(NOTIF_ID)
            nm?.cancel(DONE_NOTIF_ID)
        } catch (e: Exception) { /* ignore */ }
    }

    fun postDone(context: Context, state: JobState) {
        try {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.notify(DONE_NOTIF_ID, buildDone(context, state))
        } catch (e: Exception) { /* notification must never crash a job */ }
    }

    /** Sine-wave progress bitmap in the in-app wave [color], grey track after. */
    fun wavyBitmap(pct: Int, indeterminate: Boolean, waveColor: Int): Bitmap {
        val width = 720
        val height = 48
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val midY = height / 2f
        val amplitude = 11f
        val wavelength = 72f
        fun wavePath(fromX: Float, toX: Float): Path {
            val path = Path()
            var x = fromX
            path.moveTo(x, midY + amplitude * sin(2 * PI * x / wavelength).toFloat())
            while (x < toX) {
                x = minOf(toX, x + 4f)
                path.lineTo(x, midY + amplitude * sin(2 * PI * x / wavelength).toFloat())
            }
            return path
        }
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 9f
            strokeCap = Paint.Cap.ROUND
            color = 0xFF8A8A8A.toInt()
            alpha = 110
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 11f
            strokeCap = Paint.Cap.ROUND
            color = waveColor
        }
        canvas.drawPath(wavePath(6f, width - 6f), track)
        val fillEnd = if (indeterminate) width * 0.35f
            else 6f + (width - 12f) * pct.coerceIn(0, 100) / 100f
        if (fillEnd > 8f) canvas.drawPath(wavePath(6f, fillEnd), fill)
        // Head dot.
        val headY = midY + amplitude * sin(2 * PI * fillEnd / wavelength).toFloat()
        canvas.drawCircle(fillEnd, headY, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = waveColor })
        return bmp
    }
}
