package com.shivrajtode.superflasher.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.shivrajtode.superflasher.MainActivity
import com.shivrajtode.superflasher.R
import com.shivrajtode.superflasher.core.JobContext
import com.shivrajtode.superflasher.core.JobManager
import com.shivrajtode.superflasher.engine.FlashEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * vc50 Shizuku-style pairing: a notification with a code input stays
 * in the shade while the user opens Wireless debugging > Pair device
 * with pairing code on the other phone. They type the 6-digit code
 * IN the notification — no leaving Settings, no QR scan. Pairing
 * port is found by itself (NSD), then pair + connect automatically.
 * Pairing is remembered forever (adb keys persist).
 */
object WirelessPairNotification {
    const val ACTION_PAIR_CODE =
        "com.shivrajtode.superflasher.action.PAIR_CODE"
    const val KEY_CODE = "pair_code"
    const val EXTRA_HOST = "host"
    private const val CHANNEL = "wireless_pairing"
    private const val NOTIF_ID = 5050

    fun show(context: Context, host: String?) {
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Wi-Fi pairing",
                    NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Enter the 6-digit pairing code"
                })
        }
        val remoteInput = RemoteInput.Builder(KEY_CODE)
            .setLabel("6-digit code")
            .build()
        val intent = Intent(context, WirelessPairReceiver::class.java).apply {
            action = ACTION_PAIR_CODE
            putExtra(EXTRA_HOST, host ?: "")
        }
        val pending = PendingIntent.getBroadcast(
            context, NOTIF_ID, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        val action = NotificationCompat.Action.Builder(
            R.mipmap.ic_launcher, "Enter pairing code", pending)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()
        val openApp = PendingIntent.getActivity(
            context, NOTIF_ID + 1,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Pair phone on Wi-Fi")
            .setContentText(
                "On the other phone open Wireless debugging > Pair " +
                    "device with pairing code, then enter the 6-digit " +
                    "code here. No QR scan.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Steps:\n" +
                    "1. Other phone: Developer options > Wireless " +
                    "debugging ON.\n" +
                    "2. Tap \"Pair device with pairing code\".\n" +
                    "3. Pull down this notification and enter the " +
                    "6-digit code shown there.\n" +
                    "Pairing happens by itself. After this once, the " +
                    "phone connects by itself — no code again."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(action)
            .build()
        runCatching { manager.notify(NOTIF_ID, notification) }
    }

    fun showResult(context: Context, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return
        val openApp = PendingIntent.getActivity(
            context, NOTIF_ID + 1,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        runCatching { manager.notify(NOTIF_ID, notification) }
    }
}

class WirelessPairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != WirelessPairNotification.ACTION_PAIR_CODE) return
        val code = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(WirelessPairNotification.KEY_CODE)
            ?.toString()?.filter { it.isDigit() }?.take(6).orEmpty()
        val hostHint = intent.getStringExtra(
            WirelessPairNotification.EXTRA_HOST).orEmpty()
        val appContext = context.applicationContext
        if (code.length != 6) {
            WirelessPairNotification.showResult(appContext,
                "Pairing code not complete",
                "Type the full 6-digit code from the other phone, " +
                    "then try again from the app.")
            return
        }
        WirelessPairNotification.showResult(appContext,
            "Pairing…", "Finding the phone and pairing. Wait a few seconds.")
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val engine = FlashEngine(appContext)
                // Pairing service appears only while the pairing-code
                // screen is open on the other phone: watch for it.
                var endpoint: Pair<String, Int>? = null
                val deadline = System.currentTimeMillis() + 90_000
                while (endpoint == null &&
                    System.currentTimeMillis() < deadline) {
                    endpoint = runCatching {
                        engine.discoverPairingEndpoint(hostHint)
                    }.getOrNull()
                    if (endpoint == null &&
                        hostHint.isNotBlank()) {
                        // Also accept any pairing phone on this Wi-Fi.
                        endpoint = runCatching {
                            engine.discoverPairingEndpoint("")
                        }.getOrNull()
                    }
                }
                if (endpoint == null) {
                    WirelessPairNotification.showResult(appContext,
                        "Phone not found",
                        "Keep \"Pair device with pairing code\" open on " +
                            "the other phone, both on same Wi-Fi, then " +
                            "enter the fresh code again from the app.")
                    return@launch
                }
                val jobs = JobManager.get(appContext)
                val result = engine.wirelessPairWithCode(
                    JobContext(jobs), endpoint.first, endpoint.second, code)
                WirelessPairNotification.showResult(appContext,
                    if (engine.wirelessConnected) "Phone connected ✓"
                    else "Paired ✓",
                    result)
            } catch (e: Throwable) {
                WirelessPairNotification.showResult(appContext,
                    "Pairing did not work",
                    (e.message ?: "Get a fresh 6-digit code and try again.") +
                        " No QR scan needed.")
            } finally {
                runCatching { pending.finish() }
            }
        }
    }
}
