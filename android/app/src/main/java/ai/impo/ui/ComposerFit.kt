package ai.impo.ui

internal data class ComposerFit(val leading: Boolean, val afterField: Boolean, val agent: Boolean) {
    companion object {
        const val FIELD_EMS = 6f
        const val CONTROL_DP = 47f
        const val FIELD_INSET_DP = 18f
        val All = ComposerFit(leading = true, afterField = true, agent = true)

        fun of(rowDp: Float, emDp: Float, leading: Boolean, afterField: Boolean, agent: Boolean, trailing: Boolean): ComposerFit {
            var fit = ComposerFit(leading, afterField, agent)
            if (!trailing) return fit
            val needed = FIELD_EMS * emDp
            val folds = listOf<(ComposerFit) -> ComposerFit>({ it.copy(leading = false) }, { it.copy(afterField = false) }, { it.copy(agent = false) })
            for (fold in folds) {
                if (fieldDp(rowDp, fit) >= needed) break
                fit = fold(fit)
            }
            return fit
        }

        fun fieldDp(rowDp: Float, fit: ComposerFit): Float =
            rowDp - FIELD_INSET_DP - CONTROL_DP * (listOf(fit.leading, fit.afterField, fit.agent).count { it } + 2)
    }
}

internal const val NOTICE_ACTION_SHARE = 0.45f

internal fun showsReplyCancel(busy: Boolean, value: String, hasAttachments: Boolean) = busy && value.isBlank() && !hasAttachments
