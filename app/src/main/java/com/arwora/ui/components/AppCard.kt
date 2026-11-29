package com.arwora.ui.components

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Unified Design System Tokens matching the Material 3 Expressive UI/UX language across
 * White, Light, and Dark themes in Arwora Hyper Toolkit.
 */
object ArworaDesignTokens {
    val CardCornerRadius: Dp = 24.dp
    val InnerTileCornerRadius: Dp = 14.dp
    val IconBadgeCornerRadius: Dp = 14.dp

    val CardShape: Shape = RoundedCornerShape(CardCornerRadius)
    val InnerTileShape: Shape = RoundedCornerShape(InnerTileCornerRadius)
    val IconBadgeShape: Shape = RoundedCornerShape(IconBadgeCornerRadius)
    val PillShape: Shape = RoundedCornerShape(50)

    val IconBadgeSize: Dp = 44.dp
    val PrimaryButtonHeight: Dp = 54.dp
    val SecondaryButtonHeight: Dp = 46.dp

    fun isLightTheme(colorScheme: ColorScheme): Boolean = colorScheme.background.red > 0.8f

    @Composable
    fun cardContainerColor(): Color {
        val isLight = isLightTheme(MaterialTheme.colorScheme)
        return if (isLight) {
            MaterialTheme.colorScheme.surface
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        }
    }

    @Composable
    fun cardBorderColor(): Color {
        val isLight = isLightTheme(MaterialTheme.colorScheme)
        return if (isLight) {
            MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
        } else {
            MaterialTheme.colorScheme.outline
        }
    }

    @Composable
    fun cardBorder(): BorderStroke = BorderStroke(1.dp, cardBorderColor())

    @Composable
    fun innerTileContainerColor(): Color {
        val isLight = isLightTheme(MaterialTheme.colorScheme)
        return if (isLight) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        }
    }

    @Composable
    fun innerTileBorder(): BorderStroke {
        val isLight = isLightTheme(MaterialTheme.colorScheme)
        return BorderStroke(
            1.dp,
            if (isLight) {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
            } else {
                MaterialTheme.colorScheme.outline
            }
        )
    }

    @Composable
    fun cardElevationDp(): Dp =
        if (isLightTheme(MaterialTheme.colorScheme)) 1.dp else 0.dp
}

/**
 * High-performance Material 3 Expressive motion tokens tuned for 60/120 FPS interactions.
 * Keeps screen transitions, tab switches, and card toggles within 200ms–250ms using
 * [FastOutSlowInEasing] so interactions feel snappy with zero spring-tail jank.
 */
object ArworaMotionTokens {
    const val MAIN_TAB_OFFSCREEN_PAGE_COUNT = 3
    const val TAB_TRANSITION_DURATION_MS = 240
    const val SCREEN_TRANSITION_DURATION_MS = 250
    const val CARD_TOGGLE_DURATION_MS = 220
    const val LIST_ENTRY_DURATION_MS = 220
    const val LIST_STAGGER_STEP_MS = 35L
    const val MAX_LIST_STAGGER_ITEMS = 12

    val StandardEasing: Easing = FastOutSlowInEasing

    fun standardExpandTransition(): EnterTransition =
        fadeIn(tween(durationMillis = CARD_TOGGLE_DURATION_MS, easing = StandardEasing)) +
            expandVertically(tween(durationMillis = CARD_TOGGLE_DURATION_MS, easing = StandardEasing))

    fun standardCollapseTransition(): ExitTransition =
        fadeOut(tween(durationMillis = CARD_TOGGLE_DURATION_MS, easing = StandardEasing)) +
            shrinkVertically(tween(durationMillis = CARD_TOGGLE_DURATION_MS, easing = StandardEasing))
}

/**
 * GPU-composited spring press scale feedback for clickable cards and interactive pills,
 * scaling smoothly to [pressedScale] on touch down and springing back to `1f` on release,
 * with optional subtle haptic tap feedback.
 */
fun Modifier.arworaSpringScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.95f,
    enableHaptic: Boolean = true
): Modifier = composed {
    val isPressed by interactionSource.collectIsPressedAsState()
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.LaunchedEffect(isPressed, enableHaptic) {
        if (isPressed && enableHaptic) {
            runCatching {
                view.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            }
        }
    }
    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "arwora_spring_press_scale"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Standardized tonal rounded icon badge matching the Wi-Fi Controller cards.
 */
@Composable
fun ArworaTonalIconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    containerColor: Color = tint.copy(alpha = 0.12f),
    borderColor: Color = tint.copy(alpha = 0.25f),
    size: Dp = ArworaDesignTokens.IconBadgeSize,
    iconSize: Dp = 22.dp,
    cornerRadius: Dp = ArworaDesignTokens.IconBadgeCornerRadius,
    contentDescription: String? = null
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(containerColor)
            .border(1.dp, borderColor, shape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * Standardized pill-shaped tonal status or category badge.
 */
@Composable
fun ArworaPillBadge(
    text: String,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    showDot: Boolean = false
) {
    Surface(
        modifier = modifier,
        shape = ArworaDesignTokens.PillShape,
        color = tint.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.28f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(tint)
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = tint,
                maxLines = 1
            )
        }
    }
}

/**
 * Standardized primary pill CTA button used across generators, network tools, and utilities.
 */
@Composable
fun ArworaPrimaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = ArworaDesignTokens.PrimaryButtonHeight,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
    leadingContent: (@Composable RowScope.() -> Unit)? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .arworaSpringScale(interactionSource, pressedScale = 0.95f),
        shape = ArworaDesignTokens.PillShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor
        ),
        contentPadding = PaddingValues(horizontal = 24.dp)
    ) {
        if (leadingContent != null) {
            leadingContent()
        }
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

/**
 * Standardized bordered card used throughout Arwora Hyper Toolkit.
 * Ensures consistent 24.dp rounded corners, opaque dark surface fill to prevent alpha overdraw,
 * identical 1.dp outline stroke across White, Light, and Dark themes, and spring press feedback.
 */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    shape: Shape = ArworaDesignTokens.CardShape,
    containerColor: Color = ArworaDesignTokens.cardContainerColor(),
    borderColor: Color = ArworaDesignTokens.cardBorderColor(),
    borderWidth: Dp = 1.dp,
    elevationDp: Dp = ArworaDesignTokens.cardElevationDp(),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val cardModifier = if (onClick != null) {
        val interactionSource = remember { MutableInteractionSource() }
        modifier
            .arworaSpringScale(interactionSource, pressedScale = 0.96f)
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true, color = MaterialTheme.colorScheme.primary),
                onClick = onClick
            )
    } else {
        modifier
    }

    Card(
        modifier = cardModifier,
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(borderWidth, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = elevationDp),
        content = content
    )
}
