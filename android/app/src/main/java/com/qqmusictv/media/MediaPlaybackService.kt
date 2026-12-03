package com.qqmusictv.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * 轻量前台服务：只负责挂起一个常驻通知，把进程从 "cached playing" 提升到
 * "foreground service"，从而避免被 TV 系统的低内存杀手（LMKD）杀掉。
 *
 * 播放器本体仍在 PlayerViewModel 里（Activity/ViewModel 生命周期），这个 Service
 * 不持有 player、不维护 MediaSession — 它只是 Android 要求的"播放音频期间保活"
 * 的必要外壳。
 *
 * 生命周期：
 *   play → startForeground()
 *   pause/stop → stopForeground() + stopSelf()
 *
 * 注意：Android 12+ 要求在 startForeground 之后 5s 内必须实际调用 startForeground()，
 * 否则会抛 ForegroundServiceDidNotStartInTimeException。这里 Service 启动立即调用，
 * 因为调用方（PlayerViewModel）只会在 isPlaying=true 时启动它。
 */
class MediaPlaybackService : Service() {

    private var nm: NotificationManager? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannel()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelId = CHANNEL_ID
            if (nm?.getNotificationChannel(channelId) == null) {
                val channel = NotificationChannel(
                    channelId,
                    "XTune 播放中",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "音乐播放中"
                    setShowBadge(false)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        // 允许 TV/车载等设备在锁屏上显示控制
                        setAllowBubbles(false)
                    }
                }
                nm?.createNotificationChannel(channel)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        startForeground(NOTIF_ID, buildNotification(intent))
        // 播放期间进程存活；如果系统极端低内存杀了它，重新拉起来也没声音（会重新 startCommand）
        return START_STICKY
    }

    private fun buildNotification(intent: Intent?): Notification {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "正在播放"
        val artist = intent?.getStringExtra(EXTRA_ARTIST) ?: ""
        val album = intent?.getStringExtra(EXTRA_ALBUM) ?: ""
        val contentText = if (artist.isNotEmpty()) artist else album

        // 点击通知 → 打开 app
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingContentIntent = launchIntent?.let {
            android.app.PendingIntent.getActivity(
                this, 0, it,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)        // 常驻，用户无法手动滑掉
            .setOnlyAlertOnce(true)  // 只在首次启动时提示
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)

        if (pendingContentIntent != null) builder.setContentIntent(pendingContentIntent)

        return builder.build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        nm = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "xtune_playback"
        private const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.qqmusictv.media.STOP"
        const val EXTRA_TITLE = "title"
        const val EXTRA_ARTIST = "artist"
        const val EXTRA_ALBUM = "album"

        /** 启动前台 Service（在播放时调用）。 */
        fun startPlayback(
            ctx: Context,
            title: String? = null,
            artist: String? = null,
            album: String? = null
        ) {
            val intent = Intent(ctx, MediaPlaybackService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_ARTIST, artist)
                putExtra(EXTRA_ALBUM, album)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(intent)
                } else {
                    ctx.startService(intent)
                }
            }
        }

        /** 停止前台 Service（暂停/停止播放时调用）。 */
        fun stopPlayback(ctx: Context) {
            val intent = Intent(ctx, MediaPlaybackService::class.java)
                .apply { action = ACTION_STOP }
            runCatching { ctx.startService(intent) }
        }
    }
}
