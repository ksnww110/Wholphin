package com.github.damontecres.wholphin.services

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.Player
import com.github.damontecres.wholphin.ui.nav.Destination
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

/** Pauses slideshow videos and stops theme music when leaving the activity. */
@ActivityRetainedScoped
class PlaybackLifecycleObserver
    @Inject
    constructor(
        private val navigationManager: NavigationManager,
        private val playerFactory: PlayerFactory,
        private val themeSongPlayer: ThemeSongPlayer,
    ) : DefaultLifecycleObserver {
        private var slideshowToResume: Player? = null

        override fun onResume(owner: LifecycleOwner) {
            val player = slideshowToResume
            slideshowToResume = null
            if (player != null && player === playerFactory.currentPlayer && !player.isReleased) player.play()
        }

        override fun onPause(owner: LifecycleOwner) {
            if (navigationManager.backStack.lastOrNull() is Destination.Slideshow) {
                playerFactory.currentPlayer?.takeUnless { it.isReleased }?.let { player ->
                    slideshowToResume = player.takeIf { it.playWhenReady }
                    player.pause()
                }
            }
            themeSongPlayer.stop()
        }

        override fun onStop(owner: LifecycleOwner) {
            themeSongPlayer.stop()
        }
    }
