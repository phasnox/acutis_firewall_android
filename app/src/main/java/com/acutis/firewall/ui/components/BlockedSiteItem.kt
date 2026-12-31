package com.acutis.firewall.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.acutis.firewall.R
import com.acutis.firewall.data.db.entities.BlockCategory
import com.acutis.firewall.data.db.entities.BlockedSite
import com.acutis.firewall.ui.theme.FirewallColors

@Composable
fun BlockedSiteItem(
    site: BlockedSite,
    onToggle: (BlockedSite) -> Unit,
    onDelete: ((BlockedSite) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = site.domain,
                    style = MaterialTheme.typography.bodyLarge
                )
                CategoryChip(category = site.category)
            }
            if (site.isCustom && onDelete != null) {
                IconButton(onClick = { onDelete(site) }) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = stringResource(R.string.delete),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
            Switch(
                checked = site.isEnabled,
                onCheckedChange = { onToggle(site) }
            )
        }
    }
}

@Composable
fun CategoryChip(
    category: BlockCategory,
    modifier: Modifier = Modifier
) {
    val text = stringResource(
        when (category) {
            BlockCategory.ADULT -> R.string.category_adult
            BlockCategory.MALWARE -> R.string.category_malware
            BlockCategory.GAMBLING -> R.string.category_gambling
            BlockCategory.SOCIAL_MEDIA -> R.string.category_social
            BlockCategory.CUSTOM -> R.string.category_custom
        }
    )
    val color = when (category) {
        BlockCategory.ADULT -> FirewallColors.adult
        BlockCategory.MALWARE -> FirewallColors.malware
        BlockCategory.GAMBLING -> FirewallColors.gambling
        BlockCategory.SOCIAL_MEDIA -> FirewallColors.socialMedia
        BlockCategory.CUSTOM -> FirewallColors.custom
    }

    Surface(
        modifier = modifier.padding(top = 4.dp),
        shape = MaterialTheme.shapes.small,
        color = color.copy(alpha = 0.15f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

@Composable
fun CategoryToggleCard(
    title: String,
    description: String,
    count: Int,
    isEnabled: Boolean,
    color: Color,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    isDownloading: Boolean = false
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isEnabled) color.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = if (isDownloading) {
                        stringResource(R.string.blocklist_downloading)
                    } else {
                        pluralStringResource(R.plurals.blocklist_sites_count, count, count)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = color
                )
            }
            if (isDownloading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = color
                )
                Spacer(modifier = Modifier.width(12.dp))
            }
            Switch(
                checked = isEnabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = color,
                    checkedTrackColor = color.copy(alpha = 0.5f)
                )
            )
        }
    }
}

@Composable
fun AddDomainDialog(
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit
) {
    var domain by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(R.string.add_site))
        },
        text = {
            OutlinedTextField(
                value = domain,
                onValueChange = { domain = it },
                label = { Text(stringResource(R.string.domain_label)) },
                placeholder = { Text("example.com") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(domain) },
                enabled = domain.isNotBlank()
            ) {
                Text(stringResource(R.string.add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}