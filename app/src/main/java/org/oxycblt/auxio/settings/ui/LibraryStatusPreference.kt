/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LibraryStatusPreference.kt is part of Auxio.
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
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * The library snapshot card at the top of the settings index: what is currently loaded, with a
 * single shortcut to reload it.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class LibraryStatusPreference
@JvmOverloads
constructor(
    context: Context,
    attributeSet: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.preferenceStyle,
) : Preference(context, attributeSet, defStyleAttr), SelfCardedPreference {
    /** Called when the card's action is tapped. */
    var onRefresh: (() -> Unit)? = null

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)

        // Preference.onBindViewHolder repaints the title of an unselectable preference with the
        // summary's colour; this card's heading has to stay a heading.
        (holder.findViewById(android.R.id.title) as? TextView)?.setTextColor(
            context.getAttrColorCompat(android.R.attr.textColorPrimary).defaultColor
        )

        holder.findViewById(R.id.library_status_action)?.setOnClickListener { onRefresh?.invoke() }
    }
}
