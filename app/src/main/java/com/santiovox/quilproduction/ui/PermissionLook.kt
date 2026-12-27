package com.santiovox.quilproduction.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.permissions.Risk

/** O desenho de cada permissão, igual em todo lugar em que ela aparece. */
internal val QuilPermission.icon: ImageVector
    get() = when (this) {
        QuilPermission.STORAGE_FILES -> QIcons.Folder; QuilPermission.STORAGE_ALL -> QIcons.HardDrive
        QuilPermission.NETWORK_INTERNET -> QIcons.Globe; QuilPermission.NETWORK_LOCAL -> QIcons.Network; QuilPermission.NETWORK_LOOPBACK -> QIcons.Repeat; QuilPermission.NETWORK_SERVER -> QIcons.Server
        QuilPermission.LINUX, QuilPermission.TERMUX, QuilPermission.SHELL -> QIcons.Terminal; QuilPermission.ACCELERATOR -> QIcons.Cpu
        QuilPermission.BLUETOOTH -> QIcons.Bluetooth; QuilPermission.USB -> QIcons.Usb; QuilPermission.NFC -> QIcons.Nfc; QuilPermission.MIDI -> QIcons.Piano
        QuilPermission.CAMERA -> QIcons.Camera; QuilPermission.MICROPHONE -> QIcons.Mic; QuilPermission.LOCATION -> QIcons.MapPin
        QuilPermission.CONTACTS_READ -> QIcons.ContactRound; QuilPermission.CONTACTS_WRITE -> QIcons.UserPlus; QuilPermission.CALENDAR_READ -> QIcons.Calendar; QuilPermission.CALENDAR_WRITE -> QIcons.CalendarPlus
        QuilPermission.SENSORS -> QIcons.Compass; QuilPermission.SENSORS_BODY -> QIcons.HeartPulse; QuilPermission.SENSORS_ACTIVITY -> QIcons.Footprints
        QuilPermission.HEALTH_READ, QuilPermission.HEALTH_WRITE -> QIcons.Stethoscope; QuilPermission.SCREEN_RECORD -> QIcons.CircleDot; QuilPermission.VPN -> QIcons.Shield
        QuilPermission.WIDGETS, QuilPermission.WIDGETS_HOST -> QIcons.LayoutTemplate; QuilPermission.CLIPBOARD -> QIcons.ClipboardList; QuilPermission.NOTIFICATIONS -> QIcons.Bell; QuilPermission.NOTIFICATIONS_READ -> QIcons.Inbox
        QuilPermission.SCHEDULE -> QIcons.AlarmClock; QuilPermission.IPC -> QIcons.Link; QuilPermission.NEXUS -> QIcons.Blocks; QuilPermission.BACKGROUND -> QIcons.Timer
        QuilPermission.OVERLAY -> QIcons.PictureInPicture2; QuilPermission.OVERLAY_ELEMENTS -> QIcons.Layers; QuilPermission.TOUCH_OUTSIDE -> QIcons.Pointer; QuilPermission.INTERFACE -> QIcons.Palette
        QuilPermission.LAUNCHER -> QIcons.House; QuilPermission.WALLPAPER -> QIcons.Image; QuilPermission.LOCKSCREEN, QuilPermission.SCREEN_LOCK -> QIcons.Lock
        QuilPermission.TILES, QuilPermission.CONTROL_CENTER -> QIcons.SlidersHorizontal; QuilPermission.APPS_USAGE -> QIcons.ChartColumn
    }

internal val Risk.label: String get() = when (this) { Risk.LOW -> "Risco baixo"; Risk.MEDIUM -> "Risco médio"; Risk.HIGH -> "Risco alto" }

@Composable
internal fun Risk.color(): Color = LocalStatusColors.current.let { when (this) { Risk.LOW -> it.good; Risk.MEDIUM -> it.warn; Risk.HIGH -> it.bad } }

@Composable
internal fun RiskTag(risk: Risk) = StatusTag(risk.label, risk.color())

/** O ícone da permissão num círculo com a cor do risco por trás. */
@Composable
internal fun PermissionBadge(p: QuilPermission, size: Dp = 44.dp) =
    Box(Modifier.size(size).clip(CircleShape).background(p.risk.color().copy(alpha = 0.16f)), contentAlignment = Alignment.Center) { Icon(p.icon, null, Modifier.size(size / 2), tint = MaterialTheme.colorScheme.onSurface) }
