package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.configureAppCheck
import com.example.service.AssistantServiceState
import com.example.service.ScreenAssistantService
import com.example.ui.AboutDeveloperScreen
import com.example.ui.theme.Amber400
import com.example.ui.theme.Crimson600
import com.example.ui.theme.Emerald600
import com.example.ui.theme.ScreenVisionTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    // Configure Firebase App Check with launch intent before UI or any Firebase calls
    configureAppCheck(this, intent)

    window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
    enableEdgeToEdge()

    setContent {
      CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        ScreenVisionTheme {
          var showAboutDeveloper by remember { mutableStateOf(false) }
          if (showAboutDeveloper) {
            AboutDeveloperScreen(onBack = { showAboutDeveloper = false })
          } else {
            ScreenVisionHome(
              onMinimizeToBackground = { moveTaskToBack(true) },
              onOpenAboutDeveloper = { showAboutDeveloper = true },
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ScreenVisionHome(
  onMinimizeToBackground: () -> Unit,
  onOpenAboutDeveloper: () -> Unit,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()
  val snackbarHostState = remember { SnackbarHostState() }

  val serviceState by AssistantServiceState.state.collectAsStateWithLifecycle()

  var hasOverlayPermission by remember {
    mutableStateOf(Settings.canDrawOverlays(context))
  }
  var hasNotificationPermission by remember {
    mutableStateOf(checkNotificationPermission(context))
  }
  var pendingStartAfterNotification by remember { mutableStateOf(false) }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        hasOverlayPermission = Settings.canDrawOverlays(context)
        hasNotificationPermission = checkNotificationPermission(context)
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  val projectionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val data = result.data
      if (result.resultCode == Activity.RESULT_OK && data != null) {
        val serviceIntent =
          Intent(context, ScreenAssistantService::class.java).apply {
            putExtra(ScreenAssistantService.EXTRA_RESULT_CODE, result.resultCode)
            putExtra(ScreenAssistantService.EXTRA_RESULT_DATA, data)
          }
        ContextCompat.startForegroundService(context, serviceIntent)
        onMinimizeToBackground()
      } else {
        scope.launch {
          snackbarHostState.showSnackbar(context.getString(R.string.msg_projection_cancelled))
        }
      }
    }

  val launchScreenCapture = {
    val manager = context.getSystemService(MediaProjectionManager::class.java)
    if (manager != null) {
      projectionLauncher.launch(manager.createScreenCaptureIntent())
    }
  }

  val notificationLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      hasNotificationPermission = granted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
      if (granted && pendingStartAfterNotification) {
        pendingStartAfterNotification = false
        if (Settings.canDrawOverlays(context)) {
          launchScreenCapture()
        }
      } else {
        pendingStartAfterNotification = false
        if (!granted) {
          scope.launch {
            snackbarHostState.showSnackbar(
              context.getString(R.string.msg_notifications_required_first)
            )
          }
        }
      }
    }

  val openOverlaySettings = {
    val intent =
      Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
      )
    context.startActivity(intent)
  }

  val requestNotifications = {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  val handleStartClicked = {
    hasOverlayPermission = Settings.canDrawOverlays(context)
    hasNotificationPermission = checkNotificationPermission(context)

    when {
      !hasOverlayPermission -> {
        scope.launch {
          snackbarHostState.showSnackbar(context.getString(R.string.msg_overlay_required_first))
        }
        openOverlaySettings()
      }
      !hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
        pendingStartAfterNotification = true
        requestNotifications()
      }
      else -> {
        launchScreenCapture()
      }
    }
  }

  val handleStopClicked = {
    val stopIntent =
      Intent(context, ScreenAssistantService::class.java).apply {
        action = ScreenAssistantService.ACTION_STOP
      }
    context.startService(stopIntent)
  }

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
    contentWindowInsets = WindowInsets.safeDrawing,
    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
  ) { innerPadding ->
    Box(
      modifier = Modifier.fillMaxSize().padding(innerPadding),
      contentAlignment = Alignment.TopCenter,
    ) {
      Column(
        modifier =
          Modifier.fillMaxWidth()
            .widthIn(max = 560.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
      ) {
        // Header Card
        HeaderSection(isRunning = serviceState.isRunning)

        // Status Banner when running or showing diagnostic error
        StatusSection(
          isRunning = serviceState.isRunning,
          lastTargetsCount = serviceState.lastTargetsCount,
          lastErrorMessage = serviceState.lastErrorMessage,
        )

        // 3-item Permissions Checklist
        Text(
          text = stringResource(R.string.permissions_section_title),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onBackground,
        )

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          PermissionCheckCard(
            title = stringResource(R.string.perm_overlay_title),
            description = stringResource(R.string.perm_overlay_desc),
            icon = Icons.Filled.Layers,
            isGranted = hasOverlayPermission,
            statusLabel =
              if (hasOverlayPermission) {
                stringResource(R.string.status_granted)
              } else {
                stringResource(R.string.status_required)
              },
            testTag = "permission_overlay_card",
            onClick = { if (!hasOverlayPermission) openOverlaySettings() },
          )

          PermissionCheckCard(
            title = stringResource(R.string.perm_notifications_title),
            description = stringResource(R.string.perm_notifications_desc),
            icon = Icons.Filled.Notifications,
            isGranted = hasNotificationPermission,
            statusLabel =
              if (hasNotificationPermission) {
                stringResource(R.string.status_granted)
              } else {
                stringResource(R.string.status_required)
              },
            testTag = "permission_notifications_card",
            onClick = { if (!hasNotificationPermission) requestNotifications() },
          )

          PermissionCheckCard(
            title = stringResource(R.string.perm_projection_title),
            description = stringResource(R.string.perm_projection_desc),
            icon = Icons.Filled.ScreenShare,
            isGranted = serviceState.isRunning,
            isPendingAuto = !serviceState.isRunning,
            statusLabel =
              if (serviceState.isRunning) {
                stringResource(R.string.status_active)
              } else {
                stringResource(R.string.status_auto_request)
              },
            testTag = "permission_projection_card",
            onClick = null,
          )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Primary Start / Stop Action Button
        val buttonColor by
          animateColorAsState(
            targetValue = if (serviceState.isRunning) Crimson600 else Emerald600,
            label = "primary_action_color",
          )

        Button(
          onClick = {
            if (serviceState.isRunning) {
              handleStopClicked()
            } else {
              handleStartClicked()
            }
          },
          modifier =
            Modifier.fillMaxWidth()
              .height(60.dp)
              .testTag(if (serviceState.isRunning) "stop_recording_button" else "start_recording_button"),
          shape = RoundedCornerShape(16.dp),
          colors =
            ButtonDefaults.buttonColors(
              containerColor = buttonColor,
              contentColor = Color.White,
            ),
        ) {
          Icon(
            imageVector = if (serviceState.isRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
            contentDescription = null,
            modifier = Modifier.size(26.dp),
          )
          Spacer(modifier = Modifier.width(10.dp))
          Text(
            text =
              stringResource(
                if (serviceState.isRunning) {
                  R.string.action_stop_recording
                } else {
                  R.string.action_start_recording
                }
              ),
            style = MaterialTheme.typography.labelLarge,
          )
        }

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
          TextButton(
            onClick = onOpenAboutDeveloper,
            modifier = Modifier.height(48.dp).testTag("about_developer_button"),
          ) {
            Text(
              text = stringResource(R.string.about_developer_link),
              style = MaterialTheme.typography.bodyLarge,
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun HeaderSection(isRunning: Boolean) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Box(
      modifier =
        Modifier.size(54.dp)
          .clip(RoundedCornerShape(16.dp))
          .background(MaterialTheme.colorScheme.primaryContainer),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = Icons.Filled.Visibility,
        contentDescription = stringResource(R.string.app_name),
        tint = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.size(30.dp),
      )
    }

    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = stringResource(R.string.app_name),
        style = MaterialTheme.typography.headlineMedium,
        color = MaterialTheme.colorScheme.onBackground,
      )
      Text(
        text = stringResource(R.string.app_subtitle),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }

    Box(
      modifier =
        Modifier.size(12.dp)
          .clip(CircleShape)
          .background(if (isRunning) Emerald600 else MaterialTheme.colorScheme.outline)
    )
  }
}

@Composable
private fun StatusSection(
  isRunning: Boolean,
  lastTargetsCount: Int,
  lastErrorMessage: String?,
) {
  val containerColor =
    when {
      lastErrorMessage != null -> MaterialTheme.colorScheme.errorContainer
      isRunning -> MaterialTheme.colorScheme.primaryContainer
      else -> MaterialTheme.colorScheme.surfaceVariant
    }
  val contentColor =
    when {
      lastErrorMessage != null -> MaterialTheme.colorScheme.onErrorContainer
      isRunning -> MaterialTheme.colorScheme.onPrimaryContainer
      else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

  Surface(
    modifier = Modifier.fillMaxWidth().testTag("service_status_banner"),
    shape = RoundedCornerShape(16.dp),
    color = containerColor,
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Text(
        text =
          when {
            !isRunning -> stringResource(R.string.service_state_idle)
            lastTargetsCount > 0 -> stringResource(R.string.service_targets_found, lastTargetsCount)
            else -> stringResource(R.string.service_state_analyzing)
          },
        style = MaterialTheme.typography.titleMedium,
        color = contentColor,
      )
      if (isRunning) {
        Text(
          text = stringResource(R.string.service_state_running),
          style = MaterialTheme.typography.bodyMedium,
          color = contentColor.copy(alpha = 0.85f),
        )
      }
      if (!lastErrorMessage.isNullOrBlank()) {
        Text(
          text = lastErrorMessage,
          style = MaterialTheme.typography.bodyMedium,
          color = contentColor,
        )
      }
    }
  }
}

@Composable
private fun PermissionCheckCard(
  title: String,
  description: String,
  icon: ImageVector,
  isGranted: Boolean,
  statusLabel: String,
  testTag: String,
  isPendingAuto: Boolean = false,
  onClick: (() -> Unit)?,
) {
  val cardModifier =
    if (onClick != null) {
      Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(16.dp))
        .clickable(role = Role.Button, onClick = onClick)
        .testTag(testTag)
    } else {
      Modifier.fillMaxWidth().testTag(testTag)
    }

  Card(
    modifier = cardModifier,
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Box(
        modifier =
          Modifier.size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(22.dp),
        )
      }

      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = description,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        val statusIcon =
          if (isGranted) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked
        val statusTint =
          when {
            isGranted -> Emerald600
            isPendingAuto -> Amber400
            else -> MaterialTheme.colorScheme.outline
          }

        Icon(
          imageVector = statusIcon,
          contentDescription = statusLabel,
          tint = statusTint,
          modifier = Modifier.size(24.dp),
        )

        Text(
          text =
            if (!isGranted && onClick != null) {
              stringResource(R.string.action_enable)
            } else {
              statusLabel
            },
          style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
          color =
            when {
              isGranted -> Emerald600
              onClick != null -> MaterialTheme.colorScheme.primary
              else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
      }
    }
  }
}

private fun checkNotificationPermission(context: android.content.Context): Boolean {
  return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
      PackageManager.PERMISSION_GRANTED
  } else {
    true
  }
}
