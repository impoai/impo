package ai.impo.data

internal enum class ApkKeep { WAITING, READY, REJECTED, FAILED }

internal enum class ApkPlan { CLEAR, OFFER, HOLD, DOWNLOAD }

internal enum class UpdateRow { CHECKING, CHECK_FAILED, CURRENT, AVAILABLE, WAITING_WIFI, DOWNLOADING, READY, DOWNLOAD_FAILED }

internal object UpdatePolicy {
    const val CHECK_INTERVAL = 6 * 60 * 60 * 1_000L
    const val LATER_INTERVAL = 24 * 60 * 60 * 1_000L
    const val PERMISSION_WINDOW = 10 * 60 * 1_000L

    fun untilDue(now: Long, answeredAt: Long): Long =
        if (answeredAt <= 0 || now < answeredAt) 0L else (CHECK_INTERVAL - (now - answeredAt)).coerceAtLeast(0L)

    fun shouldPrompt(reminders: Boolean, opening: Boolean, sameVersion: Boolean, now: Long, laterAt: Long): Boolean =
        reminders && (opening || !sameVersion || laterAt <= 0 || now - laterAt !in 0L until LATER_INTERVAL)

    fun apkPlan(build: Int?, downloadable: Boolean, keptBuild: Int, kept: ApkKeep?): ApkPlan = when {
        build == null -> ApkPlan.CLEAR
        build == keptBuild && kept == ApkKeep.READY -> ApkPlan.OFFER
        !downloadable -> ApkPlan.CLEAR
        build == keptBuild && kept == ApkKeep.REJECTED -> ApkPlan.HOLD
        else -> ApkPlan.DOWNLOAD
    }

    fun notifies(foreground: Boolean, reminders: Boolean, build: Int, notifiedBuild: Int): Boolean =
        !foreground && reminders && build != notifiedBuild

    fun resumesInstall(askedAt: Long, now: Long, allowed: Boolean): Boolean =
        allowed && askedAt > 0 && now - askedAt in 0L until PERMISSION_WINDOW

    fun row(available: Int?, answered: Boolean, checking: Boolean, failed: Boolean, stageBuild: Int, stage: ApkKeep?, anyNetwork: Boolean, running: Boolean): UpdateRow {
        val sameBuild = stage != null && (available == null || available == stageBuild)
        return when {
            sameBuild && stage == ApkKeep.READY -> UpdateRow.READY
            sameBuild && running -> UpdateRow.DOWNLOADING
            checking -> UpdateRow.CHECKING
            failed -> UpdateRow.CHECK_FAILED
            available == null -> if (answered) UpdateRow.CURRENT else UpdateRow.CHECKING
            !sameBuild -> UpdateRow.AVAILABLE
            stage == ApkKeep.WAITING -> if (anyNetwork) UpdateRow.DOWNLOADING else UpdateRow.WAITING_WIFI
            stage == ApkKeep.REJECTED || stage == ApkKeep.FAILED -> UpdateRow.DOWNLOAD_FAILED
            else -> UpdateRow.AVAILABLE
        }
    }
}
