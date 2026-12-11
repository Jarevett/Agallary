package com.agallary.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.agallary.R
import com.agallary.ui.icons.AppIcons
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.glassBackdrop
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.staggeredEntrance
import com.agallary.util.Permissions

/**
 * 权限引导页：柔和极光毛玻璃画布 + 交错缓动入场 + 离线隐私说明卡。
 */
@Composable
fun PermissionScreen(partial: Boolean, onRequest: () -> Unit) {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    val anim = !spec.reduceMotion
    Box(
        Modifier
            .fillMaxSize()
            .glassBackdrop()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 28.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth()
        ) {
            Box(
                Modifier
                    .staggeredEntrance(0, enabled = anim)
                    .size(116.dp)
                    .background(
                        Brush.radialGradient(
                            listOf(scheme.primaryContainer.copy(alpha = if (spec.dark) 0.45f else 0.65f), Color.Transparent)
                        ),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .size(80.dp)
                        .clip(CircleShape)
                        .glassCard(CircleShape)
                        .border(
                            1.dp,
                            if (spec.isGlass) spec.specularTop.copy(alpha = if (spec.dark) 0.40f else 0.90f)
                            else scheme.primary.copy(alpha = 0.25f),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        AppIcons.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(38.dp),
                        tint = scheme.primary
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            Text(
                stringResource(R.string.perm_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.staggeredEntrance(1, enabled = anim)
            )
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.perm_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.staggeredEntrance(2, enabled = anim)
            )
            Spacer(Modifier.height(22.dp))
            SurfaceHint(Modifier.staggeredEntrance(3, enabled = anim))
            Spacer(Modifier.height(28.dp))
            val btnSource = remember { MutableInteractionSource() }
            Button(
                onClick = onRequest,
                interactionSource = btnSource,
                shape = CircleShape,
                modifier = Modifier
                    .staggeredEntrance(4, enabled = anim)
                    .fillMaxWidth()
                    .height(52.dp)
                    .pressScale(btnSource, 0.95f, enabled = anim)
            ) {
                Text(
                    stringResource(if (partial) R.string.action_manage_selected_photos else R.string.action_allow_access),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.perm_android14_hint),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.staggeredEntrance(5, enabled = anim)
            )
        }
    }
}

@Composable
private fun SurfaceHint(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxWidth()
            .glassCard(GalleryTokens.CardShape)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Lock,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.perm_offline_badge),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface
            )
        }
        val sep = stringResource(R.string.perm_list_sep)
        val permPhotos = stringResource(R.string.perm_photos)
        val permVideos = stringResource(R.string.perm_videos)
        val permAudio = stringResource(R.string.perm_audio)
        val permPartial = stringResource(R.string.perm_partial_photos)
        val permLoc = stringResource(R.string.perm_media_location)
        val permDel = stringResource(R.string.perm_delete_files)
        val permStore = stringResource(R.string.perm_storage)
        val listStr = Permissions.requested().joinToString(sep) {
            when {
                it.endsWith("READ_MEDIA_IMAGES") -> permPhotos
                it.endsWith("READ_MEDIA_VIDEO") -> permVideos
                it.endsWith("READ_MEDIA_AUDIO") -> permAudio
                it.endsWith("VISUAL_USER_SELECTED") -> permPartial
                it.endsWith("ACCESS_MEDIA_LOCATION") -> permLoc
                it.endsWith("WRITE_EXTERNAL_STORAGE") -> permDel
                else -> permStore
            }
        }
        Text(
            stringResource(R.string.perm_will_request, listStr),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
