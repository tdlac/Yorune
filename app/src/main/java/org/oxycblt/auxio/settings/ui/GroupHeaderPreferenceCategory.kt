/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * GroupHeaderPreferenceCategory.kt is part of Auxio.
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
 
package org.oxycblt.auxio.settings.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.TextView
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * The label that sits above a settings group card.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class GroupHeaderPreferenceCategory
@JvmOverloads
constructor(
    context: Context,
    attributeSet: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.preferenceCategoryStyle,
) : PreferenceCategory(context, attributeSet, defStyleAttr) {
    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)

        // Preference.onBindViewHolder repaints the title of any non-selectable preference with
        // the summary's color, which would collapse the group label into body text.
        (holder.findViewById(android.R.id.title) as? TextView)?.setTextColor(
            context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
        )
    }
}
