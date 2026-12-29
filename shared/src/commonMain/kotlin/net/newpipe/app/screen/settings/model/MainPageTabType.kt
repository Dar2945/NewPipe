/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.screen.settings.model

import net.newpipe.app.model.MainPageTab

/**
 * The kinds of tab the add tab dialog offers, in the legacy order
 */
enum class MainPageTabType {
    BLANK,
    DEFAULT_KIOSK,
    SUBSCRIPTIONS,
    FEED,
    BOOKMARKS,
    SAVED_FULL_PLAYLISTS,
    HISTORY,
    KIOSK,
    CHANNEL,
    PLAYLIST,
    FEED_GROUP;

    /**
     * Returns the corresponding [MainPageTab] if this [MainPageTabType] is a simple tab
     * and `null` otherwise.
     */
    val simpleTab: MainPageTab?
        get() = when (this) {
            BLANK -> MainPageTab.Blank
            DEFAULT_KIOSK -> MainPageTab.DefaultKiosk
            SUBSCRIPTIONS -> MainPageTab.Subscriptions
            FEED -> MainPageTab.Feed
            BOOKMARKS -> MainPageTab.Bookmarks
            SAVED_FULL_PLAYLISTS -> MainPageTab.SavedFullPlaylists
            HISTORY -> MainPageTab.History
            KIOSK, CHANNEL, PLAYLIST, FEED_GROUP -> null
        }

    companion object {
        fun available(current: List<MainPageTab>): List<MainPageTabType> = entries.filter { type ->
            type.simpleTab.let { tab -> tab == null || tab !in current }
        }
    }
}
