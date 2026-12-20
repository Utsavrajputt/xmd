package com.invictus.kodex.feature.diagnostics

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.invictus.kodex.R
import com.invictus.kodex.core.git.nativegit.NativeGit
import com.invictus.kodex.core.git.nativegit.NativeGitSpike
import kotlinx.coroutines.launch

/**
 * Shown only where the bundled git binary exists (arm64 builds): a collapsible self-test for it.
 * Collapsed by default so the git logs underneath keep their space.
 */
@Composable
fun NativeGitTestCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // Not bundled (armeabi-v7a, or a build made without the git binaries): nothing to test or switch.
    if (!NativeGit.isAvailable(context)) return
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var repoPath by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf("") }
    var useNative by remember { mutableStateOf(NativeGit.enabled) }

    Column(modifier.fillMaxWidth()) {
        ListItem(
            headlineContent = { Text(stringResource(R.string.native_git_use_title)) },
            supportingContent = { Text(stringResource(R.string.native_git_use_desc)) },
            trailingContent = {
                Switch(checked = useNative, onCheckedChange = { useNative = it; NativeGit.setEnabled(it) })
            },
        )
        ListItem(
            modifier = Modifier.clickable { expanded = !expanded },
            headlineContent = { Text(stringResource(R.string.native_git_test_title)) },
            supportingContent = { Text(stringResource(R.string.native_git_test_desc)) },
        )
        if (expanded) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                OutlinedTextField(
                    value = repoPath,
                    onValueChange = { repoPath = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.native_git_test_repo_hint)) },
                )
                Button(
                    modifier = Modifier.padding(top = 8.dp),
                    enabled = !running,
                    onClick = {
                        running = true
                        output = ""
                        scope.launch {
                            try {
                                NativeGitSpike.run(context, repoPath) { line -> output += line + "\n" }
                            } catch (t: Throwable) {
                                output += "FAIL  ${t.stackTraceToString().lines().take(6).joinToString("\n")}\n"
                            } finally {
                                running = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(if (running) R.string.native_git_test_running else R.string.native_git_test_run))
                }
                if (output.isNotEmpty()) {
                    SelectionContainer {
                        Text(
                            text = output,
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .fillMaxWidth()
                                .heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState()),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
