/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * PlaybackServiceFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.service

import android.content.Context
import android.content.Intent
import android.support.v4.media.session.MediaSessionCompat
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.oxycblt.auxio.AuxioService.Companion.INTENT_KEY_START_ID
import org.oxycblt.auxio.ForegroundListener
import org.oxycblt.auxio.ForegroundServiceNotification
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.lyrics.FloatingLyricsManager
import org.oxycblt.auxio.playback.state.DeferredPlayback
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.playback.state.Progression
import org.oxycblt.auxio.playback.state.QueueChange
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.widgets.WidgetComponent
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import timber.log.Timber as L

class PlaybackServiceFragment
private constructor(
    context: Context,
    private val foregroundListener: ForegroundListener,
    private val playbackManager: PlaybackStateManager,
    private val playbackSettings: PlaybackSettings,
    private val floatingLyricsManager: FloatingLyricsManager,
    private val sleepTimerState: org.oxycblt.auxio.playback.timer.SleepTimerState,
    private val cloud139Client: Cloud139Client,
    private val quarkClient: QuarkClient,
    exoHolderFactory: ExoPlaybackStateHolder.Factory,
    sessionHolderFactory: MediaSessionHolder.Factory,
    widgetComponentFactory: WidgetComponent.Factory,
    systemReceiverFactory: SystemPlaybackReceiver.Factory,
) : PlaybackStateManager.Listener {
    class Factory
    @Inject
    constructor(
        private val playbackManager: PlaybackStateManager,
        private val playbackSettings: PlaybackSettings,
        private val floatingLyricsManager: FloatingLyricsManager,
        private val sleepTimerState: org.oxycblt.auxio.playback.timer.SleepTimerState,
        private val cloud139Client: Cloud139Client,
        private val quarkClient: QuarkClient,
        private val exoHolderFactory: ExoPlaybackStateHolder.Factory,
        private val sessionHolderFactory: MediaSessionHolder.Factory,
        private val widgetComponentFactory: WidgetComponent.Factory,
        private val systemReceiverFactory: SystemPlaybackReceiver.Factory,
    ) {
        fun create(context: Context, foregroundListener: ForegroundListener) =
            PlaybackServiceFragment(
                context,
                foregroundListener,
                playbackManager,
                playbackSettings,
                floatingLyricsManager,
                sleepTimerState,
                cloud139Client,
                quarkClient,
                exoHolderFactory,
                sessionHolderFactory,
                widgetComponentFactory,
                systemReceiverFactory,
            )
    }

    private val waitJob = Job()
    private val scope = CoroutineScope(Dispatchers.Main + waitJob)
    private var autoStopJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var cloud139PrefetchJob: Job? = null
    private val exoHolder = exoHolderFactory.create()
    private val sessionHolder = sessionHolderFactory.create(context, foregroundListener)
    private val widgetComponent = widgetComponentFactory.create(context)
    private val systemReceiver =
        systemReceiverFactory.create(
            context,
            widgetComponent,
            onExitRequested = { playbackManager.endSession() },
        )

    private fun scheduleAutoStop() {
        autoStopJob?.cancel()
        autoStopJob =
            scope.launch {
                delay(AUTO_STOP_DELAY_MS)
                L.d(
                    "Auto-stop timer expired after ${AUTO_STOP_DELAY_MS / 60000} minutes of inactivity"
                )
                playbackManager.endSession()
            }
    }

    private fun cancelAutoStop() {
        autoStopJob?.cancel()
        autoStopJob = null
    }

    private fun scheduleSleepMinuteTimer(initialMinutes: Int) {
        sleepTimerJob?.cancel()
        sleepTimerJob =
            scope.launch {
                var remaining = sleepTimerState.remainingSeconds.value
                if (remaining <= 0) {
                    remaining = initialMinutes * 60
                    sleepTimerState.updateRemainingSeconds(remaining)
                }
                while (remaining > 0) {
                    delay(1000L)
                    // 播放态门控：仅 isPlaying 时扣减，暂停即冻结
                    if (playbackManager.progression.isPlaying) {
                        remaining--
                        sleepTimerState.updateRemainingSeconds(remaining)
                    }
                }
                L.d("Sleep timer expired after minutes: pausing playback")
                playbackManager.playing(false)
                sleepTimerState.cancel()
            }
    }

    private fun cancelSleepMinuteTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
    }

    private fun updateAutoStopTimer(isPlaying: Boolean) {
        if (isPlaying) {
            cancelAutoStop()
        } else if (exoHolder.sessionOngoing) {
            scheduleAutoStop()
        }
    }

    // --- MEDIASESSION CALLBACKS ---

    fun attach(): MediaSessionCompat.Token {
        exoHolder.attach()
        sessionHolder.attach()
        widgetComponent.attach()
        systemReceiver.attach()
        floatingLyricsManager.attach()
        playbackManager.addListener(this)
        updateAutoStopTimer(playbackManager.progression.isPlaying)
        scope.launch {
            sleepTimerState.config.collect { config ->
                if (config.enableAfterMins && config.sleepAfterMin > 0) {
                    scheduleSleepMinuteTimer(config.sleepAfterMin)
                } else {
                    cancelSleepMinuteTimer()
                }
            }
        }
        return sessionHolder.token
    }

    fun handleTaskRemoved() {
        if (!playbackManager.progression.isPlaying || playbackSettings.exitOnTaskRemoval) {
            playbackManager.endSession()
        }
    }

    fun start(intent: Intent?) {
        // At minimum we want to ensure an active playback state.
        // TODO: Possibly also force to go foreground?
        val startId = intent?.getIntExtra(INTENT_KEY_START_ID, -1)
        val action =
            when (startId) {
                IntegerTable.START_ID_ACTIVITY -> null
                IntegerTable.START_ID_TASKER ->
                    DeferredPlayback.RestoreState(
                        play = true,
                        fallback = DeferredPlayback.ShuffleAll,
                    )
                IntegerTable.START_ID_MEDIA_BUTTON -> {
                    if (!sessionHolder.tryMediaButtonIntent(intent)) {
                        // Malformed intent, need to restore state immediately
                        DeferredPlayback.RestoreState(
                            play = true,
                            fallback = DeferredPlayback.ShuffleAll,
                        )
                    } else {
                        null
                    }
                }
                else -> {
                    L.d("Handling non-native start.")
                    if (intent != null && sessionHolder.tryMediaButtonIntent(intent)) {
                        // Just a media button intent, move on.
                        return
                    }
                    // External services using Auxio better know what they are doing.
                    DeferredPlayback.RestoreState(play = false)
                }
            }
        if (action != null) {
            L.d("Initing service fragment using action $action")
            playbackManager.playDeferred(action)
        }
    }

    val notification: ForegroundServiceNotification?
        get() = if (exoHolder.sessionOngoing) sessionHolder.notification else null

    fun release() {
        autoStopJob?.cancel()
        cloud139PrefetchJob?.cancel()
        cancelSleepMinuteTimer()
        waitJob.cancel()
        playbackManager.removeListener(this)
        floatingLyricsManager.release()
        systemReceiver.release()
        widgetComponent.release()
        sessionHolder.release()
        exoHolder.release()
    }

    private fun prefetchCloud139Queue(queue: List<Song>, index: Int) {
        val urls = selectQueuePrefetchUrls(queue, index)
        if (urls.isEmpty()) return
        cloud139PrefetchJob?.cancel()
        val cloudUrls = urls.filter { Cloud139Url.isCloud139Url(it) }
        val quarkUrls = urls.filter { QuarkUrl.isQuarkUrl(it) }
        cloud139PrefetchJob =
            scope.launch(Dispatchers.IO) {
                if (cloudUrls.isNotEmpty()) cloud139Client.prefetchVirtualUrls(cloudUrls)
                if (quarkUrls.isNotEmpty()) quarkClient.prefetchVirtualUrls(quarkUrls)
            }
    }

    override fun onNewPlayback(
        parent: MusicParent?,
        queue: List<Song>,
        index: Int,
        isShuffled: Boolean,
    ) {
        cancelAutoStop()
        prefetchCloud139Queue(queue, index)
        // The timer belongs to the listener, not to the work that happened to be playing when it
        // was set. Starting another work must not cancel it; only the item countdown needs to be
        // rebased onto the new queue.
        val config = sleepTimerState.config.value
        if (config.enableAfterItems && config.sleepAfterItems > 0) {
            sleepTimerState.updateSleepTimer(config, index, queue.map { it.uid })
        }
    }

    override fun onIndexMoved(index: Int, manual: Boolean) {
        prefetchCloud139Queue(playbackManager.queue, index)
        val stopIndex = sleepTimerState.targetStopIndex.value ?: return
        if (index <= stopIndex) {
            sleepTimerState.onIndexMoved(index)
            return
        }
        if (manual) {
            // The listener deliberately skipped past the stop point. Honouring that beats
            // rewinding them, so let the timer go and keep playing.
            L.d(
                "Sleep timer cancelled: manual skip past stop point (index=$index, stop=$stopIndex)"
            )
            sleepTimerState.cancel()
            return
        }
        L.d("Sleep timer stop point passed: pausing at index=$index, stop=$stopIndex")
        playbackManager.playing(false)
        sleepTimerState.cancel()
    }

    override fun onQueueChanged(queue: List<Song>, index: Int, change: QueueChange) {
        prefetchCloud139Queue(queue, index)
        sleepTimerState.onQueueChanged(queue.map { it.uid }, index)
    }

    override fun onQueueReordered(queue: List<Song>, index: Int, isShuffled: Boolean) {
        prefetchCloud139Queue(queue, index)
        sleepTimerState.onQueueChanged(queue.map { it.uid }, index)
    }

    override fun onProgressionChanged(progression: Progression) {
        // Update timer whenever play/pause state changes
        updateAutoStopTimer(progression.isPlaying)
    }

    override fun onSessionEnded() {
        foregroundListener.updateForeground(ForegroundListener.Change.MEDIA_SESSION)
    }

    internal companion object {
        private const val AUTO_STOP_DELAY_MS = 30L * 60L * 1000L
        private const val CLOUD139_PREFETCH_AHEAD = 20
        private const val CLOUD139_PREFETCH_BEHIND = 5

        /**
         * 选出播放队列中当前位置附近的 Cloud139 虚拟 URL（优先后续曲目，再补前序曲目），
         * 供切歌前静默批量预热直链，避免播放跳转时阻塞等待 API。
         */
        internal fun selectQueuePrefetchUrls(
            queue: List<Song>,
            index: Int,
            aheadCount: Int = CLOUD139_PREFETCH_AHEAD,
            behindCount: Int = CLOUD139_PREFETCH_BEHIND,
        ): List<String> {
            if (queue.isEmpty()) return emptyList()
            val safeIndex = index.coerceIn(0, queue.lastIndex)
            val result = LinkedHashSet<String>()
            val endAhead = (safeIndex + aheadCount).coerceAtMost(queue.lastIndex)
            for (i in (safeIndex + 1)..endAhead) {
                val url = queue[i].uri.toString()
                if (Cloud139Url.isCloud139Url(url) || QuarkUrl.isQuarkUrl(url)) result.add(url)
            }
            val startBehind = (safeIndex - behindCount).coerceAtLeast(0)
            for (i in (safeIndex - 1) downTo startBehind) {
                val url = queue[i].uri.toString()
                if (Cloud139Url.isCloud139Url(url) || QuarkUrl.isQuarkUrl(url)) result.add(url)
            }
            return result.toList()
        }
    }
}
