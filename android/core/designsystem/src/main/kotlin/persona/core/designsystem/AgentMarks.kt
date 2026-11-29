package persona.core.designsystem

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import persona.core.designsystem.icons.PhIcons

/**
 * Which agent runs in a session, as its mark draws it (#6390, the web's `AgentMark`, iOS `AgentKind`), with optional
 * [hostingEngine] badge metadata. Pure data, built by `core:domain` from the session.
 */
@Immutable
data class AgentMarkSpec(
    val kind: AgentMarkKind?,
    val name: String,
    val surface: AgentSurface?,
    val hostingEngine: HostingEngine? = null,
)

/** The agents whose own mark the design system draws. */
enum class AgentMarkKind(
    @DrawableRes internal val drawable: Int,
    internal val tinted: Boolean,
    internal val fit: Float,
    @DrawableRes internal val darkDrawable: Int = drawable,
) {
    Claude(R.drawable.brand_claude, tinted = false, fit = 1f),
    Codex(R.drawable.brand_openai, tinted = true, fit = 1f),
    Trae(R.drawable.brand_trae, tinted = false, fit = 0.92f, darkDrawable = R.drawable.brand_trae_dark),
    OpenCode(R.drawable.brand_opencode, tinted = true, fit = 0.88f),
    Pi(R.drawable.brand_pi, tinted = true, fit = 0.88f),
    Gemini(R.drawable.brand_gemini, tinted = false, fit = 1f),
    Cursor(R.drawable.brand_cursor, tinted = true, fit = 0.92f),
    Grok(R.drawable.brand_grok, tinted = true, fit = 1f),
    Antigravity(R.drawable.brand_agy, tinted = false, fit = 1f),
    Dsh(R.drawable.brand_dsh, tinted = false, fit = 1f),
    Kimi(R.drawable.brand_kimi, tinted = true, fit = 0.88f),
    Copilot(R.drawable.brand_copilot, tinted = true, fit = 1f),
}

/** The client an agent runs in: its desktop app, or its command line (the mark carries </>). */
enum class AgentSurface { Desktop, Cli }

/** The box an agent's mark is drawn in: beside a row's state mark, in a chat's title line. */
private val MarkBox = 14.dp
private const val BadgeShare = 0.62f
private const val EngineBadgeShare = 0.48f
private val EngineBadgeMin = Tokens.Space.Standard.s
private val EngineBadgeMax = Tokens.Space.Standard.l
private const val EngineCutoutShare = 0.65f
private const val BadgeOffsetX = 0.22f
private const val BadgeOffsetY = 0.18f
private const val CompactBadgeOffsetX = 0.16f
private const val CompactBadgeOffsetY = 0.14f
private val BadgeCorner = 3.dp
private const val TileShare = 0.92f
private const val LetterScale = 0.6f
private val Hairline = 1.dp
private const val BadgeInset = 0.14f

internal fun engineBadgeSize(markSize: Dp): Dp = (markSize * EngineBadgeShare).coerceIn(EngineBadgeMin, EngineBadgeMax)

/**
 * The mark of the agent in a session, in a square [size] box so a column of rows lines up; drawn before the state
 * mark, never in its place. Colored brands (`Claude`, `Trae`, `Gemini`, `Antigravity`, `Dsh`) render in their own
 * brand colors; monochrome brands adapt to `palette.ink2`; unknown agents draw an uppercase letter tile.
 * When [AgentMarkSpec.hostingEngine] is present and [showEngineBadge] is true, draws a cutout [JHostingEngineBadge]
 * at the bottom-end corner (taking precedence over the CLI `</>` badge so corners never collide).
 */
@Composable
fun JAgentMark(
    spec: AgentMarkSpec,
    modifier: Modifier = Modifier,
    size: Dp = MarkBox,
    showEngineBadge: Boolean = false,
) {
    val palette = PersonaTheme.palette
    val dark = PersonaTheme.darkTheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val baseSpoken = when (spec.surface) {
        AgentSurface.Cli -> stringResource(R.string.designsystem_agent_mark_cli, spec.name)
        AgentSurface.Desktop -> stringResource(R.string.designsystem_agent_mark_desktop, spec.name)
        null -> spec.name
    }
    val engine = if (showEngineBadge) spec.hostingEngine else null
    val spoken = if (engine != null) "$baseSpoken · ${engine.displayName}" else baseSpoken
    val engineBadge = engineBadgeSize(size)
    val offsetX = if (size <= Tokens.Size.iconXS) CompactBadgeOffsetX else BadgeOffsetX
    val offsetY = if (size <= Tokens.Size.iconXS) CompactBadgeOffsetY else BadgeOffsetY
    Box(modifier.size(size).clearAndSetSemantics { contentDescription = spoken }, contentAlignment = Alignment.Center) {
        Box(
            Modifier.matchParentSize().then(
                if (engine != null) {
                    Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            val badgePx = engineBadge.toPx()
                            val cutoutRadius = badgePx * EngineCutoutShare
                            val cx = if (rtl) {
                                -badgePx * offsetX + badgePx / 2f
                            } else {
                                this.size.width + badgePx * offsetX - badgePx / 2f
                            }
                            val cy = this.size.height + badgePx * offsetY - badgePx / 2f
                            drawCircle(palette.ink, cutoutRadius, Offset(cx, cy), blendMode = BlendMode.Clear)
                        }
                } else {
                    Modifier
                }
            ),
            contentAlignment = Alignment.Center,
        ) {
            val kind = spec.kind
            if (kind != null) {
                val res = if (dark) kind.darkDrawable else kind.drawable
                Image(
                    painterResource(res), null, Modifier.size(size * kind.fit), contentScale = ContentScale.Fit,
                    colorFilter = if (kind.tinted) ColorFilter.tint(palette.ink2) else null,
                )
            } else {
                val tile = size * TileShare
                // The initial is the mark artwork, so it fits its tile even at maximum text size.
                val letterSize = with(LocalDensity.current) { (tile * LetterScale).toSp() }
                Box(Modifier.size(tile).clip(RoundedCornerShape(BadgeCorner)).background(palette.surfaceStrong), contentAlignment = Alignment.Center) {
                    Text(
                        spec.name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?", color = palette.ink2, maxLines = 1,
                        style = PersonaTheme.type.label.copy(fontWeight = FontWeight.SemiBold,
                            fontSize = letterSize, lineHeight = letterSize),
                    )
                }
            }
        }
        if (engine != null) {
            JHostingEngineBadge(
                engine,
                size = engineBadge,
                modifier = Modifier.align(Alignment.BottomEnd).offset(engineBadge * offsetX, engineBadge * offsetY),
            )
        } else if (spec.surface == AgentSurface.Cli) {
            val badge = size * BadgeShare
            val shape = RoundedCornerShape(BadgeCorner)
            Box(
                Modifier.align(Alignment.BottomEnd).offset(size * BadgeOffsetX, size * BadgeOffsetY).size(badge).clip(shape)
                    .background(palette.ink).border(Hairline, palette.background, shape),
                contentAlignment = Alignment.Center,
            ) {
                JIcon(PhIcons.Code, null, size = badge, tint = palette.background, modifier = Modifier.padding(badge * BadgeInset))
            }
        }
    }
}
