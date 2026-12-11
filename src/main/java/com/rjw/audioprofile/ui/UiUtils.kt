package com.rjw.audioprofile.ui

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.google.android.material.color.MaterialColors

/** The app's icons are white vectors; this tints one for use where nothing else tints it (dialogs). */
fun Context.themedIcon(@DrawableRes res: Int, @AttrRes colorAttr: Int = com.google.android.material.R.attr.colorSecondary): Drawable {
    val drawable = DrawableCompat.wrap(ContextCompat.getDrawable(this, res)!!.mutate())
    DrawableCompat.setTint(drawable, MaterialColors.getColor(this, colorAttr, 0))
    return drawable
}

/** Converts density-independent pixels to whole pixels for this device's screen. */
fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

/**
 * Edge-to-edge support: pads a scrolling view so its content clears the navigation bar and
 * display cutouts, keeping the padding it was given in XML.
 */
fun View.padForSystemBars() {
    val start = paddingStart
    val end = paddingEnd
    val bottom = paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        v.updatePadding(left = start + bars.left, right = end + bars.right, bottom = bottom + bars.bottom)
        insets
    }
}

/** Edge-to-edge support for a floating button: keeps its margins clear of the system bars. */
fun View.marginForSystemBars() {
    val lp = layoutParams as ViewGroup.MarginLayoutParams
    val end = lp.marginEnd
    val bottom = lp.bottomMargin
    ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        v.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            marginEnd = end + bars.right
            bottomMargin = bottom + bars.bottom
        }
        insets
    }
}
