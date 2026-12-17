package com.baipon.radio

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.nativead.MediaView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView
import com.google.android.material.button.MaterialButton
import kotlin.math.roundToInt

@Composable
internal fun NativeAdCard(ad: NativeAd) {
    val colors = MaterialTheme.colorScheme
    val style = AdCardStyle(colors.surfaceContainerHigh.toArgb(), colors.onSurface.toArgb(),
        colors.outlineVariant.toArgb(), colors.primary.toArgb(), colors.onPrimary.toArgb())
    key(ad, style) {
        AndroidView(
            factory = { context -> createNativeAdView(context, ad, style) },
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            update = {},
            onRelease = NativeAdView::destroy
        )
    }
}

private data class AdCardStyle(
    val surface: Int, val text: Int, val outline: Int, val accent: Int, val onAccent: Int
)

private fun createNativeAdView(context: Context, ad: NativeAd, style: AdCardStyle): NativeAdView {
    fun dp(size: Int) = (size * context.resources.displayMetrics.density).roundToInt()
    val card = NativeAdView(context)
    val contents = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = GradientDrawable().apply {
            setColor(style.surface)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), style.outline)
        }
    }
    card.addView(contents, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val badge = TextView(context).apply {
        setText(R.string.radio_ad_label)
        setTextColor(style.text)
        textSize = 12f
        gravity = Gravity.CENTER
        minWidth = dp(32)
        minHeight = dp(20)
        setPadding(dp(6), 0, dp(6), 0)
        background = GradientDrawable().apply {
            setColor(style.surface)
            cornerRadius = dp(4).toFloat()
            setStroke(dp(1), style.outline)
        }
    }
    contents.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val header = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        orientation = LinearLayout.HORIZONTAL
    }
    contents.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(12) })
    ad.icon?.drawable?.let { icon ->
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(icon)
        }
        header.addView(image, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(10) })
        card.iconView = image
    }
    // Wrap the full headline so it can retain at least the required number of characters.
    val headline = TextView(context).apply {
        text = ad.headline
        setTextColor(style.text)
        textSize = 16f
        setTypeface(null, Typeface.BOLD)
    }
    header.addView(headline, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    card.headlineView = headline

    val media = ad.mediaContent
    if (media != null && media.hasVideoContent()) {
        val player = MediaView(context).apply {
            setImageScaleType(ImageView.ScaleType.FIT_CENTER)
            mediaContent = media
        }
        contents.addView(player, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(128))
            .apply { topMargin = dp(8) })
        card.mediaView = player
    }

    val action = MaterialButton(context).apply {
        text = ad.callToAction
        setTextColor(style.onAccent)
        backgroundTintList = ColorStateList.valueOf(style.accent)
        isAllCaps = false
    }
    contents.addView(action, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { gravity = Gravity.END })
    card.callToActionView = action
    card.setNativeAd(ad)
    return card
}
