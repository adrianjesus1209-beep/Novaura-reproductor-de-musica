/*
 * Copyright (c) 2026 Auxio Project
 * FabScrollListener.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.list

import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.home.HomeViewModel

private const val FAB_SCROLL_THRESHOLD_PX = 12

/**
 * Automatically hides the home shuffle/action FAB when scrolling down and reveals it when scrolling
 * back up or reaching the top of the list so right-side row menus stay unobstructed.
 */
fun RecyclerView.attachFabAutoHide(homeModel: HomeViewModel) {
    addOnScrollListener(
        object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (!recyclerView.canScrollVertically(-1)) {
                    homeModel.setFabScrollHidden(false)
                    return
                }
                if (dy > FAB_SCROLL_THRESHOLD_PX) {
                    homeModel.setFabScrollHidden(true)
                } else if (dy < -FAB_SCROLL_THRESHOLD_PX) {
                    homeModel.setFabScrollHidden(false)
                }
            }
        }
    )
}
