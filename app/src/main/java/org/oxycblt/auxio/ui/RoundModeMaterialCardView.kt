/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * RoundModeMaterialCardView.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.auxio.ui

import android.content.Context
import android.util.AttributeSet
import com.google.android.material.R as MR
import com.google.android.material.card.MaterialCardView
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * A [MaterialCardView] that mirrors the "Rounded corners" setting for cover cards.
 *
 * The XML-declared corner radius is kept when round mode is on. When it is off, the radius is
 * forced back to zero so the outer card no longer re-rounds a cover that the CoverView has already
 * rendered with square corners. This is the card equivalent of RoundModeMaskableFrameLayout.
 */
@AndroidEntryPoint
class RoundModeMaterialCardView
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = MR.attr.materialCardViewStyle,
) : MaterialCardView(context, attrs, defStyleAttr) {
    @Inject lateinit var uiSettings: UISettings

    init {
        val scale = uiSettings.cornerScale
        if (scale != CornerScale.DEFAULT) {
            radius = scale.scaleRadius(radius)
        }
    }
}
