package com.github.shirorikka.takanashi.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.data.update.ReleaseNotesBlock

/**
 * 应用更新弹窗：标题“发现新版本 vX.Y.Z”，正文显示当前版本 → 新版本与解析后的更新说明；
 * 动作有主按钮（下载更新 / 取消 / 安装更新 / 重试）、次按钮「跳过此版本」与关闭，
 * 不提供“前往 Release”按钮。无 APK 资产或无直连 digest 时只显示提示，不显示下载按钮。
 */
@Composable
fun AppUpdateDialog(
    state: UpdateDialogState,
    onPrimaryAction: () -> Unit,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = state.title,
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = state.versionTransition,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.notes.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    ReleaseNotesContent(state.notes)
                }
                state.availabilityHint?.let { hint ->
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (state.progressPercent != null) {
                    LinearProgressIndicator(
                        progress = { state.progressPercent / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                } else if (state.primaryAction == UpdatePrimaryAction.Cancel) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                }
                state.downloadError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onSkip) {
                    Text(stringResource(R.string.update_skip_version))
                }
                state.primaryAction?.let { action ->
                    Button(onClick = onPrimaryAction) {
                        Text(action.label)
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.update_close))
            }
        },
    )
}

/** 更新说明块渲染：标题 / 列表 / 分隔线 / 段落。 */
@Composable
private fun ReleaseNotesContent(blocks: List<ReleaseNotesBlock>) {
    val lines = remember(blocks) { updateNoteLines(blocks) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEach { line ->
            when (line) {
                is UpdateNoteLine.Heading -> {
                    Text(
                        text = line.text,
                        style = if (line.level <= 2) {
                            MaterialTheme.typography.titleMedium
                        } else {
                            MaterialTheme.typography.titleSmall
                        },
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                is UpdateNoteLine.Bullet -> {
                    Text(
                        text = "• ${line.text}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                is UpdateNoteLine.Ordered -> {
                    Text(
                        text = "${line.number}. ${line.text}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                UpdateNoteLine.Divider -> {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                }
                is UpdateNoteLine.Paragraph -> {
                    Text(
                        text = line.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
