package melox.ui.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.unit.IntOffset
import melox.settings.MeloXSettingsRuntime
import kotlin.math.exp

/** Android's Sonify content transition (763bf513, MeloXMotion); not the system window or player animation. */
internal object SonifyPageMotion {
    const val duration = 350
    const val veilDuration = 60
    private const val end = 9f
    private val norm = 1f / (1f - (1f + end) * exp(-end))
    val easing = Easing { f ->
        when {
            !f.isFinite() || f >= 1f -> 1f
            f <= 0f -> 0f
            else -> { val x = end * f; (1f - (1f + x) * exp(-x)) * norm }
        }
    }
    fun incomingX(forward: Boolean, width: Int) = if (forward) width else -width / 4
    fun outgoingX(forward: Boolean, width: Int) = if (forward) -width / 4 else width
}

@Composable
internal fun <T> DesktopSonifyPageDeck(
    target: T, modifier: Modifier, label: String, forward: (T, T) -> Boolean,
    content: @Composable AnimatedContentScope.(T) -> Unit,
) {
    val reduced = MeloXSettingsRuntime.reduceMotion
    val background = MaterialTheme.colorScheme.background
    AnimatedContent(targetState = target, modifier = modifier.clipToBounds(), transitionSpec = {
        val push = forward(initialState, targetState)
        if (reduced) (EnterTransition.None togetherWith ExitTransition.None).using(null)
        else {
            val sliding = tween<IntOffset>(SonifyPageMotion.duration, easing = SonifyPageMotion.easing)
            val incoming = slideInHorizontally(sliding) { SonifyPageMotion.incomingX(push, it) }
            val movingOut = slideOutHorizontally(sliding) { SonifyPageMotion.outgoingX(push, it) }
            val outgoing = if (push) movingOut + fadeOut(tween(SonifyPageMotion.duration, easing = SonifyPageMotion.easing)) else movingOut
            (incoming togetherWith outgoing).using(null)
        }
    }, label = label) { page ->
        val scope = this
        // Old Compose Desktop lacks unveilIn. Animate only this incoming page's opaque theme
        // colour for the first 60 ms. The layer behind the page is not sampled or exposed.
        val veil = transition.animateFloat(transitionSpec = { tween(if (reduced) 0 else SonifyPageMotion.veilDuration, easing = LinearEasing) },
            label = "sonify-incoming-veil") { phase -> if (!reduced && phase == EnterExitState.PreEnter) 1f else 0f }
        Box(Modifier.fillMaxSize().background(background).drawWithContent {
            drawContent()
            val opacity = veil.value
            if (opacity > 0f) drawRect(background, alpha = opacity)
        }) { content.invoke(scope, page) }
    }
}
