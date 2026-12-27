package com.tgplusdrive.app.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.tgplusdrive.app.DriveRuntime
import com.tgplusdrive.app.MainActivity
import com.tgplusdrive.app.R
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cola de trabajo en segundo plano (WorkManager + notificación en primer
 * plano): continúa subidas y respaldo automático aunque la app quede atrás.
 */
object BackgroundWork {
    const val TAG = "TGPlusDrive"
    const val CHANNEL_ID = "gd-background"
    const val NOTIFICATION_ID = 4201
    const val WORK_NAME = "gd-background-work"
    const val PERIODIC_BACKUP = "gd-periodic-backup"
    private val active = AtomicBoolean(false)

    fun markActive() {
        active.set(true)
    }

    fun markIdle() {
        active.set(false)
    }

    fun schedule(context: Context, urgent: Boolean = true) {
        // El worker en curso ya recorre toda la cola; no lo cancelamos ni
        // encadenamos otro trabajo detrás (APPEND_OR_REPLACE dejaba una cadena
        // interminable y, tras un force-stop, un trabajo RUNNING atascado
        // bloqueaba todas las reanudaciones). REPLACE limpia ese estado.
        if (active.get()) return
        val ctx = context.applicationContext
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val builder = OneTimeWorkRequestBuilder<BackgroundWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag("gd-background")
        if (urgent) {
            val data: Data = workDataOf("urgent" to true)
            builder.setInputData(data)
        }
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            builder.build()
        )
    }

    /** Programa el escaneo periódico del respaldo SAF (mínimo de WorkManager: 15 min). */
    fun schedulePeriodicBackup(context: Context, enabled: Boolean) {
        val ctx = context.applicationContext
        val wm = WorkManager.getInstance(ctx)
        if (!enabled) {
            wm.cancelUniqueWork(PERIODIC_BACKUP)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<BackgroundWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .addTag("gd-backup-periodic")
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC_BACKUP, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}

class BackgroundWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val runtime = DriveRuntime.get(ctx)
        BackgroundWork.markActive()
        try {
            if (!runtime.ensureConnected(60_000)) {
                Log.i(BackgroundWork.TAG, "Segundo plano: sin sesión lista; se pospone")
                return Result.success()
            }
            runtime.ensureDriveLoaded()
            val td = runtime.tdDrive
            val hasUploads = td.hasPendingUploads()
            val backupEnabled = td.isAndroidBackupEnabled()
            if (hasUploads || backupEnabled) {
                val text = when {
                    hasUploads -> "Subiendo archivos a Telegram…"
                    else -> "Comprobando respaldo automático…"
                }
                runCatching { setForeground(createForegroundInfo(text)) }
                    .onFailure { Log.w(BackgroundWork.TAG, "No se pudo mostrar la notificación: ${it.message}") }
            }
            td.processUploadQueue()
            if (backupEnabled) {
                td.runAndroidBackupIfEnabled()
            }
            td.flushIndex()
            return Result.success()
        } catch (e: Throwable) {
            Log.w(BackgroundWork.TAG, "Trabajo en segundo plano falló: ${e.message}", e)
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        } finally {
            BackgroundWork.markIdle()
        }
    }

    private fun createForegroundInfo(text: String): ForegroundInfo {
        val ctx = applicationContext
        ensureChannel(ctx)
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            ctx,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(ctx, BackgroundWork.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_gd_notify)
            .setContentTitle("TGPlusDrive")
            .setContentText(text)
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(BackgroundWork.NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(BackgroundWork.NOTIFICATION_ID, notification)
        }
    }

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(BackgroundWork.CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            BackgroundWork.CHANNEL_ID,
            "Subidas y respaldo en segundo plano",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Muestra el progreso de subidas y del respaldo automático cuando la app está en segundo plano."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
