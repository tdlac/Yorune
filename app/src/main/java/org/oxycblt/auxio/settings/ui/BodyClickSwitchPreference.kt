/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * BodyClickSwitchPreference.kt is part of Auxio.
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
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreferenceCompat

/**
 * A [SwitchPreferenceCompat] whose row body opens a dialog instead of flipping the switch.
 *
 * Framework switch preferences dedicate the entire row to toggling, which forces a second
 * preference row whenever a setting also has a customization dialog. That split reads as two
 * unrelated options ("enable" and "style"), and the dependent row is disabled while the feature is
 * off, so the user cannot preview a look before turning it on. Here only the switch widget toggles;
 * everything else belongs to [onBodyClick].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class BodyClickSwitchPreference
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.switchPreferenceCompatStyle,
    defStyleRes: Int = 0,
) : SwitchPreferenceCompat(context, attrs, defStyleAttr, defStyleRes) {
    /** Called when the row body (anything but the switch widget) is tapped. */
    var onBodyClick: (() -> Unit)? = null

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        // The framework relies on the whole row toggling, so its own widget layout marks the switch
        // unclickable. We hand the row to onBodyClick, so the switch has to claim its own touch.
        // Clickable suffices: CompoundButton.performClick() flips itself, then the checked-change
        // listener SwitchPreferenceCompat installs persists the value. A click listener here would
        // flip a second time and cancel the first one out.
        holder.findViewById(androidx.preference.R.id.switchWidget)?.isClickable = true
        holder.itemView.setOnClickListener { onBodyClick?.invoke() }
    }

    override fun onClick() {
        // Swallowed on purpose: the row body belongs to onBodyClick, and toggling here would make
        // the dialog unreachable on phones where the click resolves to the whole row.
    }
}
