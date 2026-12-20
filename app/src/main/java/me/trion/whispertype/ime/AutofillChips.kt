package me.trion.whispertype.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Size
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import androidx.core.content.ContextCompat
import me.trion.whispertype.R

/**
 * Android 11+ inline autofill: password managers (e.g. Bitwarden) offer their
 * suggestions to the keyboard, which shows them as chips in its suggestion
 * strip. The chips are surfaces rendered by the autofill service; tapping one
 * fills the field through the autofill framework, so the keyboard never sees
 * the credential.
 */
@RequiresApi(Build.VERSION_CODES.R)
object AutofillChips {
    /** Chip height, inside the 40 dp toolbar. */
    const val CHIP_HEIGHT_DP = 36
    private const val MIN_HEIGHT_DP = 32
    private const val MIN_WIDTH_DP = 48
    private const val MAX_SUGGESTIONS = 6

    /** Chip colors come from [context]'s resources, so they follow light/dark. */
    @SuppressLint("RestrictedApi")
    fun request(context: Context): InlineSuggestionsRequest {
        val metrics = context.resources.displayMetrics
        fun dp(v: Int) = (v * metrics.density).toInt()
        val text = ContextCompat.getColor(context, R.color.key_text)
        val secondary = ContextCompat.getColor(context, R.color.key_text_secondary)
        val chip = Icon.createWithResource(context, R.drawable.autofill_chip)
            .setTint(ContextCompat.getColor(context, R.color.key_bg))

        val style = InlineSuggestionUi.newStyleBuilder()
            .setSingleIconChipStyle(
                ViewStyle.Builder().setBackground(chip).setPadding(dp(10), 0, dp(10), 0).build()
            )
            .setChipStyle(
                ViewStyle.Builder().setBackground(chip).setPadding(dp(12), 0, dp(12), 0).build()
            )
            .setStartIconStyle(ImageViewStyle.Builder().setLayoutMargin(0, 0, dp(6), 0).build())
            .setEndIconStyle(ImageViewStyle.Builder().setLayoutMargin(dp(6), 0, 0, 0).build())
            .setTitleStyle(
                TextViewStyle.Builder().setLayoutMargin(dp(2), 0, dp(2), 0)
                    .setTextColor(text).setTextSize(15f).build()
            )
            .setSubtitleStyle(
                TextViewStyle.Builder().setLayoutMargin(dp(4), 0, dp(2), 0)
                    .setTextColor(secondary).setTextSize(13f).build()
            )
            .build()
        val styles = UiVersions.newStylesBuilder().addStyle(style).build()

        val spec = InlinePresentationSpec.Builder(
            Size(dp(MIN_WIDTH_DP), dp(MIN_HEIGHT_DP)),
            Size(metrics.widthPixels, dp(CHIP_HEIGHT_DP)),
        ).setStyle(styles).build()

        return InlineSuggestionsRequest.Builder(listOf(spec))
            .setMaxSuggestionCount(MAX_SUGGESTIONS)
            .build()
    }
}
