package app.luna.player

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Likes the song that plays, or takes the like back. */
internal val LIKE = SessionCommand("app.luna.player.LIKE", Bundle.EMPTY)

/**
 * The heart on the lock screen and in the notification, for the song with the ID in [current]. It only shows what [Library] says, so a
 * like from anywhere changes it. In the overflow, because any other place would push previous or next aside.
 */
@OptIn(UnstableApi::class)
internal fun likeButton(current: Flow<String?>): Flow<List<CommandButton>> = combine(current, Library.liked) { id, liked ->
    if (id == null) return@combine emptyList()
    val on = liked.any { it.id == id }
    listOf(
        CommandButton.Builder(if (on) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
            .setDisplayName(if (on) "Remove from liked songs" else "Like").setSessionCommand(LIKE).setSlots(CommandButton.SLOT_OVERFLOW).build(),
    )
}.distinctUntilChanged()
