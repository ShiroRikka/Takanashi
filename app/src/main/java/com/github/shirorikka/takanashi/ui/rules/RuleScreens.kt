package com.github.shirorikka.takanashi.ui.rules

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.data.rule.InstalledRule
import com.github.shirorikka.takanashi.data.rule.RuleIndexEntry
import com.github.shirorikka.takanashi.data.source.apiHost
import com.github.shirorikka.takanashi.ui.theme.TakanashiTokens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
private fun ScreenHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (onBack != null) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.rules_back)) }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

@Composable
private fun MessageBanner(text: String, isError: Boolean = false) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
fun RuleManagementScreen(
    controller: RuleManagementController,
    onBack: () -> Unit,
    onOpenRepository: () -> Unit,
    onOpenRepositorySettings: () -> Unit,
    onOpenImport: () -> Unit,
) {
    val state by controller.state.collectAsState()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            ScreenHeader(title = stringResource(R.string.rules_management_title), onBack = onBack) {
                TextButton(onClick = onOpenRepository) { Text(stringResource(R.string.rules_repository_title)) }
                TextButton(onClick = onOpenRepositorySettings) { Text(stringResource(R.string.rules_repository_settings_title)) }
            }
        }
        item {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = controller::checkAllUpdates, enabled = !state.checkingUpdates) {
                        Text(stringResource(R.string.rules_check_updates))
                    }
                    TextButton(onClick = controller::checkAllUpdates, enabled = !state.checkingUpdates) {
                        Text(stringResource(R.string.rules_update_all))
                    }
                    TextButton(onClick = onOpenImport) { Text(stringResource(R.string.rules_import)) }
                }
                if (state.checkingUpdates) {
                    Text(
                        text = stringResource(R.string.rules_checking_updates),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.updateNotice?.let { notice ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(modifier = Modifier.weight(1f)) { MessageBanner(notice, isError = false) }
                        TextButton(onClick = controller::checkAllUpdates) { Text(stringResource(R.string.rules_update_all)) }
                    }
                }
                state.message?.let { MessageBanner(it) }
                state.error?.let { MessageBanner(it, isError = true) }
            }
        }
        if (state.loaded && state.rules.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    shape = RoundedCornerShape(TakanashiTokens.CARD_CORNER.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            stringResource(R.string.rules_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.rules_empty_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onOpenRepository) { Text(stringResource(R.string.rules_go_repository)) }
                            TextButton(onClick = onOpenImport) { Text(stringResource(R.string.rules_import)) }
                        }
                    }
                }
            }
        }
        items(state.rules, key = { it.id }) { rule ->
            RuleManagementRow(
                rule = rule,
                enabled = state.isEnabled(rule.id),
                deprecated = state.deprecatedById[rule.id],
                updatable = state.isUpdatable(rule.id),
                canMoveUp = state.rules.firstOrNull()?.id != rule.id,
                canMoveDown = state.rules.lastOrNull()?.id != rule.id,
                onToggle = { controller.toggleRule(rule.id, it) },
                onMoveUp = { controller.moveRule(rule.id, -1) },
                onMoveDown = { controller.moveRule(rule.id, 1) },
                onCheckUpdate = { controller.checkUpdate(rule.id) },
                onDelete = { controller.requestDelete(rule.id) },
            )
        }
    }
    state.pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = controller::cancelDelete,
            title = { Text(stringResource(R.string.rules_delete_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.rules_delete_confirm_message,
                        target.name,
                        target.id,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = controller::confirmDelete) { Text(stringResource(R.string.rules_delete)) }
            },
            dismissButton = {
                TextButton(onClick = controller::cancelDelete) { Text(stringResource(R.string.rules_cancel)) }
            },
        )
    }
}

@Composable
private fun RuleManagementRow(
    rule: InstalledRule,
    enabled: Boolean,
    deprecated: com.github.shirorikka.takanashi.data.rule.DeprecatedRuleEntry?,
    updatable: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggle: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onCheckUpdate: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        shape = RoundedCornerShape(TakanashiTokens.CARD_CORNER.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = rule.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${apiHost(rule.api)} · v${rule.version}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = enabled, onCheckedChange = onToggle)
            }
            if (updatable) {
                Text(
                    text = stringResource(R.string.rules_updatable),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (deprecated != null) {
                val reason = deprecated.reason?.takeIf { it.isNotBlank() }
                Text(
                    text = if (reason != null) {
                        stringResource(R.string.rules_deprecated_with_reason, deprecated.since, reason)
                    } else {
                        stringResource(R.string.rules_deprecated_since, deprecated.since)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(onClick = onMoveUp, enabled = canMoveUp) { Text(stringResource(R.string.rules_move_up)) }
                TextButton(onClick = onMoveDown, enabled = canMoveDown) { Text(stringResource(R.string.rules_move_down)) }
                TextButton(onClick = onCheckUpdate) { Text(stringResource(R.string.rules_check_updates)) }
                TextButton(onClick = onDelete) { Text(stringResource(R.string.rules_delete)) }
            }
        }
    }
}

@Composable
fun RuleRepositoryScreen(
    controller: RuleRepositoryController,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by controller.state.collectAsState()
    LaunchedEffect(Unit) { controller.load() }
    RuleRepositoryContent(
        state = state,
        controller = controller,
        onBack = onBack,
        onOpenSettings = onOpenSettings,
    )
}

@Composable
fun RuleRepositoryContent(
    state: RuleRepositoryUiState,
    controller: RuleRepositoryController,
    onBack: (() -> Unit)?,
    onOpenSettings: () -> Unit,
    footer: (@Composable () -> Unit)? = null,
    @StringRes headerTitleRes: Int = R.string.rules_repository_title,
) {
    val entries = state.visibleEntries
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            ScreenHeader(title = stringResource(headerTitleRes), onBack = onBack) {
                TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.rules_repository_settings_title)) }
            }
        }
        item {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.stale) MessageBanner(stringResource(R.string.rules_repository_stale))
                state.errorKind?.let { kind ->
                    val title = stringResource(
                        when (kind) {
                            RuleRepositoryErrorKind.DefaultUnavailable -> R.string.rules_repository_error_default
                            RuleRepositoryErrorKind.CustomUnavailable -> R.string.rules_repository_error_custom
                            RuleRepositoryErrorKind.Incompatible -> R.string.rules_repository_error_incompatible
                        },
                    )
                    MessageBanner(title, isError = true)
                }
                if (state.errorKind == RuleRepositoryErrorKind.DefaultUnavailable ||
                    state.errorKind == RuleRepositoryErrorKind.CustomUnavailable ||
                    state.errorKind == RuleRepositoryErrorKind.Incompatible
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = controller::refresh) { Text(stringResource(R.string.rules_repository_reload)) }
                    }
                }
                state.message?.let { MessageBanner(it) }
                if (state.loading) {
                    Text(stringResource(R.string.rules_repository_loading), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = state.query,
                    onValueChange = controller::setQuery,
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.rules_repository_search_placeholder)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.filter == RuleFilter.All,
                        onClick = { controller.setFilter(RuleFilter.All) },
                        label = { Text(stringResource(R.string.rules_filter_all, state.allCount)) },
                    )
                    FilterChip(
                        selected = state.filter == RuleFilter.Installed,
                        onClick = { controller.setFilter(RuleFilter.Installed) },
                        label = { Text(stringResource(R.string.rules_filter_installed, state.installedCount)) },
                    )
                    FilterChip(
                        selected = state.filter == RuleFilter.Updatable,
                        onClick = { controller.setFilter(RuleFilter.Updatable) },
                        label = { Text(stringResource(R.string.rules_filter_updatable, state.updatableCount)) },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.sort == RuleSort.Recent,
                        onClick = { controller.setSort(RuleSort.Recent) },
                        label = { Text(stringResource(R.string.rules_sort_recent)) },
                    )
                    FilterChip(
                        selected = state.sort == RuleSort.Name,
                        onClick = { controller.setSort(RuleSort.Name) },
                        label = { Text(stringResource(R.string.rules_sort_name)) },
                    )
                    TextButton(onClick = controller::refresh) { Text(stringResource(R.string.rules_refresh)) }
                    if (state.updatableCount > 0) {
                        TextButton(onClick = controller::updateAll) { Text(stringResource(R.string.rules_update_all)) }
                    }
                }
            }
        }
        if (entries.isEmpty() && !state.loading && state.errorKind == null) {
            item {
                Text(
                    text = stringResource(R.string.rules_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
        }
        items(entries, key = { it.id }) { entry ->
            RuleRepositoryRow(
                entry = entry,
                installed = state.isInstalled(entry),
                updatable = state.isUpdatable(entry),
                installing = entry.id in state.installingIds,
                onInstall = { controller.install(entry) },
            )
        }
        if (footer != null) {
            item { footer() }
        }
    }
}

@Composable
private fun RuleRepositoryRow(
    entry: RuleIndexEntry,
    installed: Boolean,
    updatable: Boolean,
    installing: Boolean,
    onInstall: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        shape = RoundedCornerShape(TakanashiTokens.CARD_CORNER.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (entry.author.isNotBlank()) {
                    Text(
                        text = entry.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(
                        R.string.rules_repository_entry_meta,
                        apiHost(entry.api),
                        entry.version,
                        entry.lastUpdate,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when {
                installing -> Button(onClick = {}, enabled = false) { Text(stringResource(R.string.rules_install_in_progress)) }
                updatable -> Button(onClick = onInstall) { Text(stringResource(R.string.rules_update)) }
                installed -> Button(onClick = {}, enabled = false) { Text(stringResource(R.string.rules_installed)) }
                else -> Button(onClick = onInstall) { Text(stringResource(R.string.rules_install)) }
            }
        }
    }
}

@Composable
fun OnboardingScreen(
    repositoryController: RuleRepositoryController,
    managementController: RuleManagementController,
    onboardingController: OnboardingController,
    onOpenSettings: () -> Unit,
) {
    val state by repositoryController.state.collectAsState()
    val onboarding by onboardingController.state.collectAsState()
    LaunchedEffect(Unit) {
        onboardingController.start()
        repositoryController.load()
    }
    RuleRepositoryContent(
        state = state,
        controller = repositoryController,
        onBack = null,
        onOpenSettings = onOpenSettings,
        headerTitleRes = R.string.rules_onboarding_title,
        footer = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.rules_onboarding_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onboardingController::requestLeave) { Text(stringResource(R.string.rules_continue)) }
                    TextButton(onClick = onboardingController::requestLeave) { Text(stringResource(R.string.rules_skip)) }
                }
            }
        },
    )
    if (onboarding.pendingSkipConfirm) {
        AlertDialog(
            onDismissRequest = onboardingController::cancelSkip,
            title = { Text(stringResource(R.string.rules_onboarding_skip_confirm_title)) },
            text = { Text(stringResource(R.string.rules_onboarding_skip_confirm_message)) },
            confirmButton = {
                TextButton(onClick = onboardingController::confirmSkip) { Text(stringResource(R.string.rules_continue)) }
            },
            dismissButton = {
                TextButton(onClick = onboardingController::cancelSkip) { Text(stringResource(R.string.rules_onboarding_back_to_add)) }
            },
        )
    }
}

@Composable
fun RuleRepositorySettingsScreen(
    controller: RuleRepositoryController,
    onBack: () -> Unit,
) {
    val state by controller.state.collectAsState()
    var input by remember { mutableStateOf(state.customRepositoryUrl.orEmpty()) }
    var info by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    LaunchedEffect(Unit) {
        info = Triple(
            state.effectiveRepositoryUrl.ifEmpty { controller.state.value.effectiveRepositoryUrl },
            "",
            state.activeMirror,
        )
        controller.load()
    }
    val latest = controller.state.collectAsState().value
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader(title = stringResource(R.string.rules_repository_settings_title), onBack = onBack)
        Column(
            modifier = Modifier.padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val defaultRepositoryLabel = stringResource(R.string.rules_repository_settings_default_repository)
            Text(
                text = stringResource(
                    R.string.rules_repository_settings_current_url,
                    latest.effectiveRepositoryUrl.ifEmpty { defaultRepositoryLabel },
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(
                    R.string.rules_repository_settings_default_url,
                    controller.let { com.github.shirorikka.takanashi.data.rule.RuleRepositoryClient.DEFAULT_BASE_URL },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.rules_repository_settings_mirror,
                    latest.activeMirror.ifEmpty { "gh-proxy" },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = input,
                onValueChange = {
                    input = it
                    controller.clearSettingsError()
                },
                singleLine = true,
                label = { Text(stringResource(R.string.rules_repository_settings_custom_url_label)) },
                placeholder = { Text("https://raw.githubusercontent.com/user/repo/main/") },
                modifier = Modifier.fillMaxWidth(),
            )
            latest.settingsError?.let { MessageBanner(it, isError = true) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { controller.applyRepositorySettings(input) }) {
                    Text(stringResource(R.string.rules_repository_settings_save))
                }
                TextButton(onClick = { controller.applyRepositorySettings("") }) {
                    Text(stringResource(R.string.rules_repository_settings_restore_default))
                }
            }
        }
    }
}

@Composable
fun RuleImportScreen(
    controller: RuleManagementController,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var errors by remember { mutableStateOf<List<com.github.shirorikka.takanashi.data.rule.RuleFieldError>>(emptyList()) }
    var preview by remember { mutableStateOf<ImportPreview?>(null) }
    var doneMessage by remember { mutableStateOf<String?>(null) }
    var origin by remember { mutableStateOf("paste") }

    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val content = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            if (content != null) {
                text = content
                origin = "file"
                errors = emptyList()
                preview = null
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader(title = stringResource(R.string.rules_import_title), onBack = onBack)
        Column(
            modifier = Modifier.padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    errors = emptyList()
                    preview = null
                    doneMessage = null
                },
                minLines = 6,
                label = { Text(stringResource(R.string.rules_import_paste_label)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 140.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clip = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                    if (!clip.isNullOrBlank()) {
                        text = clip
                        origin = "paste"
                        errors = emptyList()
                        preview = null
                    }
                }) { Text(stringResource(R.string.rules_import_paste_clipboard)) }
                TextButton(onClick = { fileLauncher.launch(arrayOf("application/json", "*/*")) }) {
                    Text(stringResource(R.string.rules_import_pick_file))
                }
            }
            Button(onClick = {
                doneMessage = null
                when (val result = controller.prepareImport(text, origin)) {
                    is ImportPrepareResult.Invalid -> {
                        errors = result.errors
                        preview = null
                    }
                    is ImportPrepareResult.Preview -> {
                        errors = emptyList()
                        preview = result.preview
                    }
                }
            }) { Text(stringResource(R.string.rules_import_validate)) }
            if (errors.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        errors.forEach { error ->
                            Text(
                                text = "${error.field}: ${error.message}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }
            preview?.let { p ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(TakanashiTokens.CARD_CORNER.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(stringResource(R.string.rules_import_confirm_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.rules_import_name, p.summary.name), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.rules_import_id, p.summary.id), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.rules_import_api_host, p.summary.apiHost), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.rules_import_version, p.summary.version), style = MaterialTheme.typography.bodyMedium)
                        if (p.conflict.message.isNotBlank()) {
                            Text(
                                text = p.conflict.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (p.conflict.kind == com.github.shirorikka.takanashi.data.rule.RuleUpdatePolicy.ConflictKind.DuplicateApiDifferentId) {
                            Text(
                                text = stringResource(R.string.rules_import_duplicate_api_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                doneMessage = controller.confirmImport(p)
                                preview = null
                            }) { Text(stringResource(R.string.rules_import_confirm)) }
                            TextButton(onClick = { preview = null }) { Text(stringResource(R.string.rules_cancel)) }
                        }
                    }
                }
            }
            doneMessage?.let { MessageBanner(it) }
        }
    }
}

/** 当前时间戳（供 UI 初始化用；真实安装时间由控制器写入）。 */
internal fun nowMillis(): Long = System.currentTimeMillis()

internal fun formatDate(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))
