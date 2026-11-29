package persona.core.designsystem

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import persona.core.contracts.Session

/** Known hosting engines that own a coding Agent session, aligned with Web and Apple (`CodingAgentAvatar`). */
enum class KnownHostingEngine(
    val id: String,
    val displayName: String,
    @DrawableRes internal val lightDrawable: Int,
    @DrawableRes internal val darkDrawable: Int,
) {
    Orca("orca", "Orca", R.drawable.engine_orca, R.drawable.engine_orca_dark),
    Herdr("herdr", "herdr", R.drawable.engine_herdr, R.drawable.engine_herdr_dark),
    HerdrCore("herdr-core", "Herdr App", R.drawable.engine_herdr_core, R.drawable.engine_herdr_core_dark),
    Paseo("paseo", "Paseo", R.drawable.engine_paseo, R.drawable.engine_paseo_dark),
    T3Code("t3code", "T3 Code", R.drawable.engine_t3code, R.drawable.engine_t3code_dark),
    Cindy("cindy", "Cindy", R.drawable.engine_cindy, R.drawable.engine_cindy_dark),
    Tern("tern", "Tern", R.drawable.engine_tern, R.drawable.engine_tern_dark),
    Rex("rex", "Rex", R.drawable.engine_rex, R.drawable.engine_rex_dark),
    Botmux("botmux", "botmux", R.drawable.engine_botmux, R.drawable.engine_botmux_dark),
}

/**
 * Hosting software / engine that owns a coding Agent session (`orca`, `herdr`, `herdr-core`, `paseo`,
 * `t3code`, `cindy`, `tern`, `rex`, `botmux`, or a custom host identifier).
 */
@Immutable
sealed interface HostingEngine {
    val id: String
    val displayName: String
    val letter: String

    @Immutable
    data class Known(val known: KnownHostingEngine) : HostingEngine {
        override val id: String get() = known.id
        override val displayName: String get() = known.displayName
        override val letter: String get() = firstLetter(known.displayName)
    }

    @Immutable
    data class Custom(override val id: String, override val displayName: String = id) : HostingEngine {
        override val letter: String get() = firstLetter(displayName)
    }

    companion object {
        private val BY_ID = KnownHostingEngine.entries.associateBy { it.id }
        private val PANE_HOST_KINDS = setOf("orca", "herdr-core", "botmux", "tern", "rex")

        fun fromId(raw: String?): HostingEngine? {
            val id = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val known = BY_ID[id]
            return if (known != null) Known(known) else Custom(id)
        }

        /** Resolves the hosting engine from [Session.host], known [Session.spaceKind], [Session.paneId], or runtime [Session.sourceInstanceId]. */
        fun of(session: Session): HostingEngine? {
            fromId(session.host)?.let { return it }
            session.spaceKind?.trim()?.lowercase()?.takeIf { it in BY_ID }?.let { return Known(BY_ID.getValue(it)) }
            paneHost(session.paneId)?.let { return fromId(it) }
            if (session.sourceKind == "runtime") {
                session.sourceInstanceId?.trim()?.lowercase()?.takeIf { it in BY_ID }?.let { return Known(BY_ID.getValue(it)) }
            }
            return null
        }

        private fun paneHost(paneId: String?): String? {
            val pane = paneId?.takeIf { it.isNotEmpty() } ?: return null
            val kind = pane.substringBefore(':', "")
            return if (kind in PANE_HOST_KINDS) kind else "herdr"
        }

        private fun firstLetter(text: String): String =
            text.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"
    }
}

private const val CustomLetterScale = 0.85f

/**
 * Compact bold full-bleed hosting-engine mark with no circular background disc, matching Web and Apple Option 1.
 * Callers clear a small cutout behind this badge via `BlendMode.Clear` so it stays legible over the Agent mark.
 */
@Composable
fun JHostingEngineBadge(engine: HostingEngine, size: Dp, modifier: Modifier = Modifier) {
    val palette = PersonaTheme.palette
    val dark = PersonaTheme.darkTheme
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        when (engine) {
            is HostingEngine.Known -> {
                val res = if (dark) engine.known.darkDrawable else engine.known.lightDrawable
                Image(painterResource(res), null, Modifier.size(size), contentScale = ContentScale.Fit)
            }
            is HostingEngine.Custom -> {
                val letterSize = with(LocalDensity.current) { (size * CustomLetterScale).toSp() }
                Text(
                    engine.letter,
                    color = palette.ink2,
                    maxLines = 1,
                    style = PersonaTheme.type.label.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = letterSize,
                        lineHeight = letterSize,
                    ),
                )
            }
        }
    }
}
