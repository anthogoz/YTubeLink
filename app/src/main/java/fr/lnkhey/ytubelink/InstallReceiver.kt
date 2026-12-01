package fr.lnkhey.ytubelink

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/**
 * Result of an update installation (see [Updates.install]): Android first asks
 * for the user's confirmation, then reports success or failure.
 */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android's installation window ("Do you want to update this app?").
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm == null) {
                    Updates.failed(I18n.t("update_failed", "no confirmation"))
                    return
                }
                try {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    Updates.failed(I18n.t("update_failed", e.message ?: ""))
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Journal.log("YTL.Updates", "update installed")
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
                Updates.failed(
                    if (status == PackageInstaller.STATUS_FAILURE_ABORTED) I18n.t("update_cancelled") else I18n.t("update_failed", message),
                )
            }
        }
    }
}
