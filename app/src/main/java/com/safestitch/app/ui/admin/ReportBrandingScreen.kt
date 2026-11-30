package com.safestitch.app.ui.admin

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.safestitch.app.AppContainer
import com.safestitch.app.data.ReportBranding
import com.safestitch.app.ui.components.BackButton
import kotlinx.coroutines.launch

/**
 * Admin screen: the company name, logo and footer line printed on every PDF report.
 * Reports generated from now on use them; open a report and tap "Regenerate" to update an older PDF.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportBrandingScreen(container: AppContainer, onBack: () -> Unit) {
    val store = container.branding
    val saved = remember { store.current() }
    var companyName by rememberSaveable { mutableStateOf(if (saved.companyName == ReportBranding.DEFAULT_NAME) "" else saved.companyName) }
    var footer by rememberSaveable { mutableStateOf(saved.footerText) }
    var logoVersion by remember { mutableIntStateOf(0) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val logoFile = remember(logoVersion) { store.current().logoFile }
    val logoBitmap = remember(logoVersion) { logoFile?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() } }

    val pickLogo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val error = store.setLogo(uri)
                logoVersion++
                snackbar.showSnackbar(error ?: "Logo saved. New reports will show it.")
            }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Report branding") }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                "These appear on every PDF report: the logo and company name in the title bar, the footer line at the bottom of each page.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (logoBitmap != null) {
                        Image(logoBitmap.asImageBitmap(), contentDescription = "Company logo", modifier = Modifier.size(72.dp).testTag("branding-logo"))
                    } else {
                        Text("No logo", style = MaterialTheme.typography.bodySmall, modifier = Modifier.size(72.dp).padding(top = 26.dp))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { pickLogo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            modifier = Modifier.testTag("branding-pick-logo"),
                        ) { Text(if (logoBitmap == null) "Choose logo" else "Change logo") }
                        if (logoBitmap != null) {
                            OutlinedButton(onClick = { store.clearLogo(); logoVersion++ }, modifier = Modifier.testTag("branding-remove-logo")) { Text("Remove logo") }
                        }
                    }
                }
            }
            OutlinedTextField(
                value = companyName,
                onValueChange = { companyName = it.take(ReportBranding.MAX_NAME) },
                label = { Text("Company name") },
                placeholder = { Text(ReportBranding.DEFAULT_NAME) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("branding-name"),
            )
            OutlinedTextField(
                value = footer,
                onValueChange = { footer = it.take(ReportBranding.MAX_FOOTER) },
                label = { Text("Footer line (e.g. address, phone, licence no.)") },
                supportingText = { Text("${footer.length}/${ReportBranding.MAX_FOOTER}") },
                modifier = Modifier.fillMaxWidth().testTag("branding-footer"),
            )
            Button(
                onClick = {
                    store.save(companyName, footer)
                    scope.launch { snackbar.showSnackbar("Saved. New reports use it; tap Regenerate on an older report to update it.") }
                },
                modifier = Modifier.fillMaxWidth().testTag("branding-save"),
            ) { Text("Save") }
        }
    }
}
