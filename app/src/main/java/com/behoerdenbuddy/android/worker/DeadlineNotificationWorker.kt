package com.behoerdenbuddy.android.worker

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.behoerdenbuddy.android.MainActivity
import com.behoerdenbuddy.android.R
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * WorkManager worker that fires a reminder notification one day before a deadline.
 *
 * Scheduled by [DeadlinesViewModel.addDeadline] and cancelled by
 * [DeadlinesViewModel.markDone] / [DeadlinesViewModel.deleteDeadline].
 */
@HiltWorker
class DeadlineNotificationWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        val title = inputData.getString(KEY_DEADLINE_TITLE) ?: return Result.failure()

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra(EXTRA_NAV_DEADLINES, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            title.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Deadline tomorrow: $title")
            .setContentText("Your deadline \"$title\" is due tomorrow. Don't miss it!")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("Your deadline \"$title\" is due tomorrow. Tap to review your deadlines in BehördenBuddy.")
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(title.hashCode(), notification)

        return Result.success()
    }

    companion object {
        const val CHANNEL_ID = "deadline_reminders"
        const val CHANNEL_NAME = "Deadline Reminders"
        const val CHANNEL_DESCRIPTION = "Notifies you one day before a deadline is due"
        const val KEY_DEADLINE_TITLE = "deadline_title"
        const val EXTRA_NAV_DEADLINES = "nav_deadlines"

        /** Returns the unique WorkManager tag used to cancel this deadline's notification. */
        fun tagFor(deadlineId: String) = "deadline_notif_$deadlineId"
    }
}
