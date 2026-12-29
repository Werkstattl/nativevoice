// AGPL-3.0-only with the Google Play permission in app/src/main/assets/licenses/NativeVoice.txt.
package com.werkstattl.nativevoice

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import com.werkstattl.nativevoice.audio.SpeechPlaybackService
import com.werkstattl.nativevoice.audio.SpeechTempo
import com.werkstattl.nativevoice.audio.wavShareChooser
import com.werkstattl.nativevoice.billing.formatPeriod
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.foundation.Image
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.core.view.WindowCompat
import com.google.android.play.core.review.ReviewManagerFactory
import com.werkstattl.nativevoice.billing.PremiumOffers
import com.werkstattl.nativevoice.billing.PremiumPlan
import com.werkstattl.nativevoice.model.TTSLanguage
import com.werkstattl.nativevoice.ui.theme.*
import com.werkstattl.nativevoice.viewmodel.TTSUiState
import com.werkstattl.nativevoice.viewmodel.TTSViewModel
import com.werkstattl.nativevoice.viewmodel.WavExport
import com.werkstattl.nativevoice.preferences.AppPreferences
import com.werkstattl.nativevoice.preferences.ThemePreferences
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val PENDING_SHARE = "pendingSharedText"

class MainActivity : ComponentActivity() {
    private var isReviewRequestInFlight = false
    private var pendingSharedText by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android retains the launch intent across recreations, even after playback.
        pendingSharedText = if (savedInstanceState == null) {
            intent.sharedText()
        } else {
            savedInstanceState.getString(PENDING_SHARE)
        }
        setContent {
            val context = LocalContext.current
            val themePreferences = remember { ThemePreferences(context) }
            val isDarkMode by themePreferences.isDarkMode.collectAsState(initial = true)
            val appPreferences = remember { AppPreferences(context) }
            val hasAcceptedTerms by appPreferences.hasAcceptedTerms.collectAsState(initial = null)
            val shouldRequestReview by appPreferences.shouldRequestReview.collectAsState(initial = false)
            val scope = rememberCoroutineScope()

            LaunchedEffect(shouldRequestReview, hasAcceptedTerms) {
                if (shouldRequestReview && hasAcceptedTerms == true) {
                    requestInAppReview(appPreferences)
                }
            }

            NativeVoiceTheme(darkTheme = isDarkMode) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    TTSScreen(
                        isDarkMode = isDarkMode,
                        sharedText = if (hasAcceptedTerms == true) pendingSharedText else null,
                        onShareConsumed = { pendingSharedText = null },
                        onThemeToggle = {
                            scope.launch {
                                themePreferences.setDarkMode(!isDarkMode)
                            }
                        }
                    )

                    if (hasAcceptedTerms == false) {
                        NativeVoiceInfoDialog(
                            onAccept = {
                                scope.launch {
                                    appPreferences.setHasAcceptedTerms(true)
                                }
                            },
                            onDismiss = {
                                (context as? Activity)?.finish()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.sharedText()?.let { pendingSharedText = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingSharedText?.let { outState.putString(PENDING_SHARE, it) }
    }

    private fun requestInAppReview(appPreferences: AppPreferences) {
        if (isReviewRequestInFlight) return

        isReviewRequestInFlight = true
        val reviewManager = ReviewManagerFactory.create(this)
        reviewManager.requestReviewFlow().addOnCompleteListener { request ->
            if (!request.isSuccessful) {
                isReviewRequestInFlight = false
                return@addOnCompleteListener
            }

            lifecycleScope.launch {
                try {
                    appPreferences.setHasRequestedReview()
                } finally {
                    reviewManager.launchReviewFlow(this@MainActivity, request.result)
                        .addOnCompleteListener {
                            isReviewRequestInFlight = false
                        }
                }
            }
        }
    }
}

fun formatTime(samples: Int, sampleRate: Int): String {
    val seconds = samples / sampleRate
    val minutes = seconds / 60
    val remainingSeconds = seconds % 60
    return "%d:%02d".format(minutes, remainingSeconds)
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.shadow(
            elevation = 8.dp,
            shape = RoundedCornerShape(24.dp),
            ambientColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
            spotColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
        ),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
            contentColor = MaterialTheme.colorScheme.onSurface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.05f)
                        )
                    ),
                    shape = RoundedCornerShape(24.dp)
                )
                .padding(20.dp),
            content = content
        )
    }
}

@Composable
fun GradientButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    gradient: Brush = Brush.horizontalGradient(listOf(GradientPurpleStart, GradientPurpleEnd)),
    content: @Composable RowScope.() -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 56.dp),
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        contentPadding = PaddingValues(0.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .background(
                    brush = if (enabled) gradient else Brush.horizontalGradient(
                        listOf(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
                    ),
                    shape = RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                content = content
            )
        }
    }
}

@Composable
fun SectionHeader(icon: ImageVector, title: String, iconTint: Color = MaterialTheme.colorScheme.primary) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 16.dp)) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(color = iconTint.copy(alpha = 0.15f), shape = CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label, modifier = Modifier.padding(end = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value, style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary
        )
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TTSScreen(
    modifier: Modifier = Modifier,
    viewModel: TTSViewModel = viewModel(),
    isDarkMode: Boolean = true,
    sharedText: String? = null,
    onShareConsumed: () -> Unit = {},
    onThemeToggle: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val activity = LocalActivity.current
    // Explicitly finishing the task ends its session. Home, screen lock and system
    // recreation leave the media service in charge of the same recording.
    DisposableEffect(activity, viewModel) {
        onDispose {
            if (activity?.isFinishing == true && viewModel.uiState.value.mediaActive) {
                viewModel.stopAudio()
            }
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val favorite by viewModel.favorite.collectAsState()
    val showTransport = uiState.mediaActive && !uiState.isGenerating &&
        uiState.generatedAudio != null && !uiState.editedSinceReading
    var showLibrary by rememberSaveable { mutableStateOf(false) }
    var showLinkHelp by rememberSaveable { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var showPremiumDialog by remember { mutableStateOf(false) }
    var isOptionsExpanded by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val focusManager = LocalFocusManager.current
    // A browser share often opens a new task. Back should return to the source app
    // while speech continues, even when Android would otherwise finish this activity.
    BackHandler(enabled = activity != null && uiState.mediaActive &&
        !showInfo && !showPremiumDialog && !showLinkHelp && !showLibrary) {
        activity?.moveTaskToBack(true)
    }
    LaunchedEffect(sharedText, uiState.isInitialized) {
        if (sharedText != null && uiState.isInitialized) {
            onShareConsumed()
            focusManager.clearFocus()
            showInfo = false
            showPremiumDialog = false
            isOptionsExpanded = false
            showLibrary = false
            showLinkHelp = sharedText.isWebAddress()
            if (!showLinkHelp) {
                viewModel.generateSpeech(sharedText)
                scrollState.scrollTo(0)
            }
        }
    }

    if (showLinkHelp) {
        AlertDialog(
            onDismissRequest = { showLinkHelp = false },
            icon = { Icon(Icons.Default.Link, null) },
            title = { Text(stringResource(R.string.only_link)) },
            text = { Text(stringResource(R.string.link_help)) },
            confirmButton = {
                TextButton(onClick = { showLinkHelp = false }) { Text(stringResource(R.string.close)) }
            }
        )
    }

    if (showLibrary) {
        ReadingLibrarySheet(
            viewModel = viewModel,
            onDismiss = { showLibrary = false },
            onOpen = { id, playNow ->
                showLibrary = false
                isOptionsExpanded = false
                viewModel.openReading(id, playNow)
            }
        )
    }

    val readClipboardText: () -> String? = {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.text
            ?.toString()
            ?.takeIf { it.isNotBlank() }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars)
            .imePadding()
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.05f)
                    )
                )
            )
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp)
                .padding(vertical = 12.dp)
        ) {
            // Compact app header keeps the primary input above the fold.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.logo),
                    contentDescription = null,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.app_name),
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 22.sp),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(
                                    if (uiState.isInitialized) AccentGreen else AccentOrange,
                                    CircleShape
                                )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            when {
                                !uiState.isInitialized -> stringResource(R.string.initializing)
                                uiState.isPlaying -> stringResource(R.string.playing)
                                uiState.playWhenReady -> stringResource(R.string.preparing)
                                uiState.mediaActive -> stringResource(R.string.paused)
                                else -> stringResource(R.string.ready)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f)
                        )
                    }
                }
                IconButton(onClick = {
                    focusManager.clearFocus()
                    showLibrary = true
                }, enabled = uiState.isInitialized) {
                    Icon(Icons.Default.History, stringResource(R.string.library), tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = onThemeToggle) {
                    Icon(
                        imageVector = if (isDarkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                        contentDescription = if (isDarkMode) stringResource(R.string.light_theme) else stringResource(R.string.dark_theme),
                        tint = if (isDarkMode) Color(0xFFFFC107) else MaterialTheme.colorScheme.primary
                    )
                }
            }


            // Text Input Card
            GlassCard(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        stringResource(R.string.your_text),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f).padding(bottom = 8.dp)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(bottom = 8.dp)
                    ) {
                        IconToggleButton(
                            checked = favorite,
                            onCheckedChange = { viewModel.toggleFavorite() },
                            enabled = uiState.isInitialized && uiState.inputText.isNotBlank()
                        ) {
                            Icon(
                                if (favorite) Icons.Default.Star else Icons.Default.StarBorder,
                                stringResource(if (favorite) R.string.favorite_remove else R.string.favorite_add),
                                tint = if (favorite) MaterialTheme.colorScheme.primary else LocalContentColor.current
                            )
                        }
                        IconButton(
                            onClick = { readClipboardText()?.let { viewModel.updateText(it) } },
                            enabled = uiState.isInitialized && !uiState.isGenerating
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = stringResource(R.string.paste))
                        }
                        FilledTonalIconButton(
                            onClick = {
                                readClipboardText()?.let {
                                    if (it.isWebAddress()) showLinkHelp = true else viewModel.generateSpeech(it)
                                }
                            },
                            enabled = uiState.isInitialized && !uiState.isGenerating,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                Icons.Default.ContentPasteGo,
                                contentDescription = stringResource(R.string.paste_play),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = uiState.inputText,
                    onValueChange = { viewModel.updateText(it) },
                    placeholder = { Text(stringResource(R.string.input_hint), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    maxLines = 5,
                    enabled = uiState.isInitialized,
                    readOnly = uiState.isGenerating,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                    )
                )
            }

            // Secondary controls stay available without separating the main action from the input.
            GlassCard(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                var voiceMenuExpanded by remember { mutableStateOf(false) }
                var languageMenuExpanded by remember { mutableStateOf(false) }
                val selectedLanguage = uiState.selectedLanguage

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { isOptionsExpanded = !isOptionsExpanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.15f),
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.options),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            val mode = if (uiState.autoDetectLanguage) stringResource(R.string.automatic) + " · " else ""
                            Text(
                                text = "$mode${selectedLanguage.label} · ${uiState.selectedVoice} · ${"%.2f".format(locale, uiState.controlSpeed)}×",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Icon(
                        imageVector = if (isOptionsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (isOptionsExpanded) stringResource(R.string.collapse_options) else stringResource(R.string.expand_options),
                        tint = MaterialTheme.colorScheme.tertiary
                    )
                }

                if (uiState.usingFallbackLanguage) {
                    Text(
                        stringResource(R.string.language_fallback),
                        modifier = Modifier.padding(top = 12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                } else if (uiState.detectionUncertain) {
                    Text(
                        stringResource(R.string.language_unclear, selectedLanguage.label),
                        modifier = Modifier.padding(top = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                AnimatedVisibility(
                    visible = isOptionsExpanded,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(20.dp))

                        val canChange = uiState.isInitialized && !uiState.isGenerating
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            itemVerticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                stringResource(R.string.language),
                                modifier = Modifier.padding(end = 8.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .toggleable(
                                        value = uiState.autoDetectLanguage,
                                        enabled = canChange,
                                        role = Role.Switch,
                                        onValueChange = viewModel::setAutoDetectLanguage
                                    ),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    stringResource(R.string.auto_detect),
                                    modifier = Modifier.weight(1f, fill = false),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.width(10.dp))
                                Switch(
                                    checked = uiState.autoDetectLanguage,
                                    onCheckedChange = null,
                                    enabled = canChange
                                )
                            }
                        }
                        ExposedDropdownMenuBox(
                            expanded = languageMenuExpanded,
                            onExpandedChange = {
                                languageMenuExpanded = !languageMenuExpanded && canChange
                            }
                        ) {
                            OutlinedTextField(
                                value = selectedLanguage.label,
                                onValueChange = {},
                                readOnly = true,
                                trailingIcon = {
                                    Icon(
                                        if (languageMenuExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                        contentDescription = null
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                                enabled = canChange,
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp)
                            )
                            ExposedDropdownMenu(
                                expanded = languageMenuExpanded,
                                onDismissRequest = { languageMenuExpanded = false }
                            ) {
                                TTSLanguage.entries.forEach { language ->
                                    DropdownMenuItem(
                                        text = { Text(language.label) },
                                        onClick = {
                                            viewModel.updateLanguage(language)
                                            languageMenuExpanded = false
                                        },
                                        leadingIcon = {
                                            if (language == selectedLanguage) {
                                                Icon(Icons.Default.Check, contentDescription = null)
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        if (uiState.autoDetectLanguage) {
                            Text(
                                stringResource(R.string.auto_hint),
                                modifier = Modifier.padding(top = 6.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            stringResource(R.string.voice),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        ExposedDropdownMenuBox(
                            expanded = voiceMenuExpanded,
                            onExpandedChange = {
                                voiceMenuExpanded = !voiceMenuExpanded && !uiState.isGenerating
                            }
                        ) {
                            OutlinedTextField(
                                value = uiState.selectedVoice,
                                onValueChange = {},
                                readOnly = true,
                                trailingIcon = {
                                    Icon(
                                        if (voiceMenuExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Person, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                                enabled = uiState.isInitialized && !uiState.isGenerating,
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp)
                            )
                            ExposedDropdownMenu(
                                expanded = voiceMenuExpanded,
                                onDismissRequest = { voiceMenuExpanded = false }
                            ) {
                                selectedLanguage.voices.forEach { style ->
                                    DropdownMenuItem(
                                        text = { Text(style) },
                                        onClick = {
                                            viewModel.selectVoice(selectedLanguage, style)
                                            voiceMenuExpanded = false
                                        },
                                        leadingIcon = {
                                            if (style == uiState.selectedVoice) {
                                                Icon(Icons.Default.Check, contentDescription = null)
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 20.dp))

                        // Preview while dragging; restart the stream only once, on release.
                        var speedPreview by remember(uiState.controlSpeed) { mutableStateOf<Float?>(null) }
                        val speed = speedPreview ?: uiState.controlSpeed
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.PlayArrow,
                                    null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    stringResource(R.string.speed),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                            ) {
                                Text(
                                    "${"%.2f".format(locale, speed)}×",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                )
                            }
                        }
                        Slider(
                            value = speed,
                            onValueChange = { speedPreview = it },
                            onValueChangeFinished = {
                                speedPreview?.let(viewModel::updateSpeed)
                                speedPreview = null
                            },
                            valueRange = SpeechTempo.RANGE,
                            steps = SpeechTempo.STEPS,
                            enabled = uiState.isInitialized,
                            modifier = Modifier.fillMaxWidth(),
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                inactiveTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                            )
                        )

                        SystemTtsSetup()
                    }
                }
            }


            // Audio Player Card
            if (uiState.generatedAudio != null) {
                GlassCard(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                    SectionHeader(Icons.Default.GraphicEq, stringResource(R.string.player_title), MaterialTheme.colorScheme.primary)
                    var scrubPosition by remember(uiState.generatedAudio, uiState.tempo) { mutableStateOf<Int?>(null) }
                    val position = scrubPosition ?: uiState.playbackPosition
                    val progress = position.toFloat() / uiState.playbackDuration.coerceAtLeast(1)

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(60.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(progress)
                                .background(brush = Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.3f), MaterialTheme.colorScheme.secondary.copy(alpha = 0.3f))))
                        )
                        Row(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(formatTime(position, uiState.sampleRate), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            val duration = formatTime(uiState.playbackDuration, uiState.sampleRate)
                            Text(if (uiState.isGenerating) stringResource(R.string.duration_ready, duration) else duration, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }

                    Slider(
                        value = progress,
                        onValueChange = { scrubPosition = (it * uiState.playbackDuration).toInt() },
                        onValueChangeFinished = {
                            scrubPosition?.let(viewModel::seekTo)
                            scrubPosition = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary, inactiveTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
                    )

                    if (!showTransport) PlaybackControls(uiState, viewModel, showTime = false)

                    if (uiState.generationInfo == null) return@GlassCard
                    Spacer(modifier = Modifier.height(20.dp))

                    WavActions(
                        hasPremium = uiState.hasPremium,
                        active = uiState.wavExport,
                        onUnlock = { showPremiumDialog = true },
                        onSave = viewModel::saveAudio,
                        onShare = { (activity as? ComponentActivity)?.shareWav(viewModel) }
                    )

                    if (showPremiumDialog) {
                        PremiumPlanDialog(
                            offers = uiState.premiumOffers,
                            onSelectPlan = { plan ->
                                viewModel.launchPremiumPurchase(activity, plan)
                                showPremiumDialog = false
                            },
                            onDismiss = { showPremiumDialog = false }
                        )
                    }
                }
            }

            // Generation Info Card
            uiState.generationInfo?.let { info ->
                GlassCard(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                    SectionHeader(Icons.Default.Info, stringResource(R.string.details), InfoBlue)

                    DetailRow(stringResource(R.string.language), info.language.label)
                    DetailRow(stringResource(R.string.voice), info.voice)
                    val speedDetail = info.wordsPerMinute?.let { wpm ->
                        stringResource(R.string.speed_with_wpm, info.speed, wpm)
                    } ?: "%.2f×".format(locale, info.speed)
                    DetailRow(stringResource(R.string.speed), speedDetail)
                    DetailRow(stringResource(R.string.duration), "%.1f s".format(locale, info.audioDuration))
                    DetailRow(stringResource(R.string.gen_time), "%.1f s".format(locale, info.generationTime))
                    DetailRow(stringResource(R.string.sample_rate), "${info.sampleRate / 1000} kHz")
                }
            }

            // Status Card
            Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        if (uiState.status == R.string.saved_wav) stringResource(uiState.status, uiState.savedFileName)
                        else stringResource(uiState.status),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    if (uiState.status == R.string.ready) {
                        Text(
                            stringResource(R.string.generation_count, uiState.generationCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            TextButton(
                onClick = { showInfo = true },
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) {
                Text(stringResource(R.string.about, BuildConfig.VERSION_NAME))
            }
            if (showInfo) {
                NativeVoiceInfoDialog(onDismiss = { showInfo = false })
            }
        }

        // Keep the primary action reachable while typing and while reviewing options/results.
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.background.copy(alpha = 0.96f),
            tonalElevation = 4.dp
        ) {
            if (uiState.isGenerating) {
                GenerationControls(uiState, viewModel::playPauseAudio, viewModel::cancelGeneration)
            } else if (showTransport) {
                PlaybackControls(uiState, viewModel, showTime = true)
            } else {
                GradientButton(
                    onClick = {
                        focusManager.clearFocus()
                        viewModel.generateSpeech()
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    enabled = uiState.isInitialized,
                    gradient = Brush.horizontalGradient(listOf(Color(0xFF7135E6), Color(0xFF385BCC), Color(0xFF007FA5)))
                ) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(24.dp), tint = Color.White)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.generate),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                }
            }
        }
    }
}

@Composable
internal fun SystemTtsSetup() {
    val context = LocalContext.current
    fun showManualSetup() {
        Toast.makeText(context, R.string.system_tts_manual, Toast.LENGTH_LONG).show()
    }

    TextButton(
        onClick = {
            try {
                context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            } catch (_: ActivityNotFoundException) {
                showManualSetup()
            } catch (_: SecurityException) {
                showManualSetup()
            }
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(R.string.system_tts_settings), textAlign = TextAlign.Center)
    }
    Text(
        stringResource(R.string.system_tts_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun PlaybackControls(state: TTSUiState, viewModel: TTSViewModel, showTime: Boolean) {
    val controls = if (showTime) Modifier.padding(horizontal = 16.dp, vertical = 12.dp) else Modifier
    Row(
        modifier = controls.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showTime) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    formatTime(state.playbackPosition, state.sampleRate),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    formatTime(state.playbackDuration, state.sampleRate),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        IconButton(onClick = { viewModel.skip(-SpeechPlaybackService.SKIP_SECONDS) }) {
            Icon(painterResource(R.drawable.ic_back_15), stringResource(R.string.skip_back),
                Modifier.size(30.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
        FilledIconButton(onClick = viewModel::playPauseAudio, modifier = Modifier.size(56.dp)) {
            Icon(
                if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                stringResource(if (state.isPlaying) R.string.pause else R.string.play),
                Modifier.size(32.dp)
            )
        }
        IconButton(onClick = { viewModel.skip(SpeechPlaybackService.SKIP_SECONDS) }) {
            Icon(painterResource(R.drawable.ic_forward_15), stringResource(R.string.skip_forward),
                Modifier.size(30.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
        FilledTonalIconButton(onClick = viewModel::stopAudio) {
            Icon(Icons.Default.Stop, stringResource(R.string.stop))
        }
    }
}

// Only this foreground tap can launch the chooser. Never replay it after rotation or Home.
private fun ComponentActivity.shareWav(viewModel: TTSViewModel) {
    if (isFinishing || lifecycle.currentState != Lifecycle.State.RESUMED) return
    lifecycleScope.launch {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) cancel()
        }
        lifecycle.addObserver(observer)
        try {
            viewModel.shareAudio { file -> startActivity(wavShareChooser(this@shareWav, file)) }
        } finally {
            lifecycle.removeObserver(observer)
        }
    }
}

@Composable
internal fun WavActions(
    hasPremium: Boolean,
    active: WavExport?,
    onUnlock: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (hasPremium) {
            WavButton(R.string.save_wav, Icons.Default.Save, active, WavExport.SAVE, onSave)
            WavButton(R.string.share_wav, Icons.Default.Share, active, WavExport.SHARE, onShare)
        } else {
            WavButton(R.string.save_wav_premium, Icons.Default.Lock, active, null, onUnlock)
        }
    }
}

@Composable
private fun RowScope.WavButton(
    label: Int, icon: ImageVector, active: WavExport?, action: WavExport?, onClick: () -> Unit
) {
    GradientButton(
        onClick = onClick,
        modifier = Modifier.weight(1f),
        enabled = active == null,
        gradient = Brush.horizontalGradient(listOf(Color(0xFFC24700), Color(0xFFC02060)))
    ) {
        val color = if (active == null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
        val content: @Composable () -> Unit = {
            if (active != null && active == action) {
                CircularProgressIndicator(Modifier.size(20.dp), color = color, strokeWidth = 2.dp)
            } else {
                Icon(icon, null, Modifier.size(20.dp), tint = color)
            }
            Text(
                stringResource(label), style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, color = color, textAlign = TextAlign.Center
            )
        }
        BoxWithConstraints {
            // Make room for longer translations without splitting a word across lines.
            if (maxWidth < 26.dp + 90.dp * LocalDensity.current.fontScale) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) { content() }
            }
        }
    }
}

@Composable
private fun GenerationControls(state: TTSUiState, onPlayPause: () -> Unit, onCancel: () -> Unit) = BoxWithConstraints {
    val compact = LocalDensity.current.fontScale > 1.15f || maxWidth < 360.dp
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (state.generatedAudio != null) {
            FilledIconButton(onClick = onPlayPause, modifier = Modifier.size(48.dp)) {
                if (state.isPlaying) Icon(Icons.Default.Pause, stringResource(R.string.pause_speech))
                else Icon(Icons.Default.PlayArrow, stringResource(R.string.resume_speech))
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val label = when {
                state.totalSections == 0 -> stringResource(R.string.preparing_speech)
                state.isPlaying && state.playbackPosition >= state.playbackDuration -> stringResource(R.string.buffering)
                else -> stringResource(R.string.sections_ready, state.sectionsReady, state.totalSections)
            }
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground)
            LinearProgressIndicator(
                progress = { state.sectionsReady.toFloat() / state.totalSections.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (compact) {
            OutlinedIconButton(onClick = onCancel) {
                Icon(Icons.Default.Close, stringResource(R.string.cancel), tint = MaterialTheme.colorScheme.onSurface)
            }
        } else {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 14.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Default.Close, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.cancel))
            }
        }
    }
}

@Composable
fun PremiumPlanDialog(
    offers: PremiumOffers,
    onSelectPlan: (PremiumPlan) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.unlock)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(stringResource(R.string.premium_description))

                if (offers.purchaseCheckFailed) {
                    Text(stringResource(R.string.verification_failed))
                }

                if (!offers.isSubscriptionAvailable && !offers.isLifetimeAvailable) {
                    Text(
                        if (offers.isLoading) stringResource(R.string.loading_offers)
                        else stringResource(R.string.no_offers),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (offers.isSubscriptionAvailable) {
                    val locale = LocalConfiguration.current.locales[0]
                    val period = formatPeriod(offers.subscriptionPeriod ?: "P1M", locale)
                    PremiumPlanOption(
                        title = stringResource(R.string.monthly),
                        price = listOfNotNull(offers.subscriptionPrice, period).joinToString(" / "),
                        description = formatPeriod(offers.subscriptionTrial, locale)
                            ?.let { stringResource(R.string.trial, it) }
                            ?: stringResource(R.string.cancel_anytime),
                        icon = Icons.Default.Autorenew,
                        accent = MaterialTheme.colorScheme.secondary,
                        onClick = { onSelectPlan(PremiumPlan.SUBSCRIPTION) }
                    )
                }

                if (offers.isLifetimeAvailable) {
                    PremiumPlanOption(
                        title = stringResource(R.string.lifetime),
                        price = stringResource(R.string.once, offers.lifetimePrice.orEmpty()),
                        description = stringResource(R.string.lifetime_description),
                        icon = Icons.Default.AllInclusive,
                        accent = MaterialTheme.colorScheme.primary,
                        badge = stringResource(R.string.best_value),
                        onClick = { onSelectPlan(PremiumPlan.LIFETIME) }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.not_now))
            }
        }
    )
}

@Composable
private fun PremiumPlanOption(
    title: String,
    price: String,
    description: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    badge: String? = null
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = accent.copy(alpha = 0.08f),
        border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(24.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (badge != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(shape = RoundedCornerShape(8.dp), color = accent.copy(alpha = 0.2f)) {
                            Text(
                                badge,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    price,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = accent
                )
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun NativeVoiceInfoDialog(
    onDismiss: () -> Unit,
    onAccept: (() -> Unit)? = null
) {
    val firstStart = onAccept != null
    val linkStyles = TextLinkStyles(
        style = SpanStyle(
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
            fontWeight = FontWeight.SemiBold
        )
    )
    val terms = stringResource(R.string.terms)
    val privacy = stringResource(R.string.privacy)
    val modelCard = stringResource(R.string.model_card)
    val links = buildAnnotatedString {
        withLink(LinkAnnotation.Url("https://werkstattl.com/legal/nativevoice-terms-of-use/", linkStyles)) {
            append(terms)
        }
        append("  ·  ")
        withLink(LinkAnnotation.Url("https://werkstattl.com/legal/nativevoice-privacy/", linkStyles)) {
            append(privacy)
        }
        append("\n")
        withLink(LinkAnnotation.Url("https://huggingface.co/KittenML/kitten-tts-2-pico", linkStyles)) {
            append(modelCard)
        }
    }

    AlertDialog(
        onDismissRequest = { if (!firstStart) onDismiss() },
        title = {
            Text(
                if (firstStart) stringResource(R.string.terms_title)
                else "${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME}"
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(stringResource(R.string.disclosure))
                Text(stringResource(R.string.usage_rules))
                Text(stringResource(R.string.advice_rules))
                Text(stringResource(R.string.licenses))
                Text(stringResource(R.string.library_disclosure))
                Text(links, style = MaterialTheme.typography.bodyMedium)
                if (firstStart) {
                    Text(stringResource(R.string.acceptance))
                }
            }
        },
        confirmButton = {
            if (onAccept != null) {
                Button(onClick = onAccept) {
                    Icon(Icons.Default.Check, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.accept))
                }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
            }
        },
        dismissButton = {
            if (firstStart) {
                OutlinedButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.decline))
                }
            }
        },
        properties = DialogProperties(
            dismissOnBackPress = !firstStart,
            dismissOnClickOutside = !firstStart
        )
    )
}
