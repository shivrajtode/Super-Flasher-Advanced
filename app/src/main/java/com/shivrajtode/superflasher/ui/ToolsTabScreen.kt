package com.shivrajtode.superflasher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shivrajtode.superflasher.R

private data class ToolTile(
    val title: String,
    val subtitle: String,
    val iconRes: Int,
    val id: String,
)

/** Tools tab: every local tool in one place (moved out of Home). */
@Composable
fun ToolsTabScreen(
    deps: AppDeps,
    onOpenTool: (String) -> Unit,
    onHomeAction: (String) -> Unit,
) {
    val tools = listOf(
        ToolTile(
            "Firmware Extractor", "Extract img from ROM link, no full download",
            R.drawable.ic_archive, "remote",
        ),
        ToolTile(
            "Patch boot (root)", "Magisk / APatch / FolkPatch patching",
            R.drawable.ic_tools, "patch",
        ),
        ToolTile(
            "Payload Inspector", "Look inside a ROM zip",
            R.drawable.ic_archive, "payload",
        ),
        ToolTile(
            "Rescue Doctor", "What state is the target in?",
            R.drawable.ic_phone, "rescue",
        ),
        ToolTile(
            "Connect phone on Wi-Fi", "See screen, send files, no cable",
            R.drawable.ic_usb, "wireless",
        ),
        ToolTile(
            "Backups", "Restore saved partitions",
            R.drawable.ic_folder, "backups",
        ),
        ToolTile(
            "Recovery stuck/black screen fix", "Black-screen recovery fix",
            R.drawable.ic_usb, "recoveryfix",
        ),
    )
    var openSection by remember { mutableStateOf(UiMemory.toolsOpenSection) }
    FastScrollColumn(Modifier.fillMaxSize(), stateKey = "tools") {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                .padding(top = 16.dp, bottom = 130.dp),
        ) {
            Text(
                "SUPER FLASHER",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Tools",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Tap a tool. Only that one opens, so the screen stays clean.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            tools.forEach { tool ->
                ArrowSection(tool.title, tool.subtitle,
                    expanded = openSection == tool.id, iconRes = tool.iconRes,
                    onToggle = {
                        openSection = if (openSection == tool.id) null else tool.id
                        UiMemory.toolsOpenSection = openSection
                    }) {
                    Button(
                        onClick = {
                            if (tool.id == "recoveryfix") onHomeAction(tool.id)
                            else onOpenTool(tool.id)
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) { Text("Open: " + tool.title) }
                }
            }
        }
    }
}
