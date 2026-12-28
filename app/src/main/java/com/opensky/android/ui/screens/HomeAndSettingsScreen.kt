package com.opensky.android.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opensky.android.ai.AiProviders
import com.opensky.android.ai.KeyRecognition
import com.opensky.android.core.AskPolicy
import com.opensky.android.storage.PreferencesStore
import com.opensky.android.ui.theme.OpenskyColors

data class PermissionStatus(
    val micGranted: Boolean,
    val overlayGranted: Boolean,
    val accessibilityEnabled: Boolean,
) {
    val allReady: Boolean get() = micGranted && overlayGranted && accessibilityEnabled
}

@Composable
fun HomeAndSettingsScreen(
    prefs: PreferencesStore,
    permissions: PermissionStatus,
    onRequestMic: () -> Unit,
    onRequestOverlay: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onStartBar: () -> Unit,
    onStopBar: () -> Unit,
) {
    var selectedProviderId by remember { mutableStateOf(prefs.providerId) }
    var selectedModelId by remember { mutableStateOf(prefs.modelId) }
    var apiKeyInput by remember { mutableStateOf(prefs.getApiKey(selectedProviderId)) }
    var customUrlInput by remember { mutableStateOf(prefs.customBaseUrl) }
    var liveMode by remember { mutableStateOf(prefs.liveMode) }
    var askPolicy by remember { mutableStateOf(prefs.askPolicy) }
    var savedBanner by remember { mutableStateOf("") }

    val provider = AiProviders.byId(selectedProviderId)
    val recognition = AiProviders.recognizeKey(apiKeyInput)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(OpenskyColors.SurfaceTop, OpenskyColors.SurfaceBottom)
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(OpenskyColors.Sky, OpenskyColors.Indigo))),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("▲", color = OpenskyColors.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Opensky for Android",
                        color = OpenskyColors.Text,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Your phone, by voice. Open source.",
                        color = OpenskyColors.Text2,
                        fontSize = 14.sp,
                    )
                }
            }

            // Primary Launch Card
            OpenskyCard {
                Text(
                    text = if (permissions.allReady) "Ready to start" else "Turn on access first",
                    color = OpenskyColors.Text,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Launch the floating bar to speak or type commands across any app. Local commands like “scroll down” and “open settings” work with no API key.",
                    color = OpenskyColors.Text2,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onStartBar,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = OpenskyColors.Primary,
                            contentColor = OpenskyColors.OnLight,
                        ),
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text("Start floating bar", fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(onClick = onStopBar) {
                        Text("Stop", color = OpenskyColors.Text2)
                    }
                }
            }

            // Permissions Card (PERM-3: auto-refreshes when returning from Settings)
            OpenskyCard {
                Text("Permissions", color = OpenskyColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                PermissionRow(
                    title = "Let Opensky hear you",
                    detail = "Microphone for voice commands",
                    granted = permissions.micGranted,
                    onClick = onRequestMic,
                )
                Spacer(Modifier.height(8.dp))
                PermissionRow(
                    title = "Show the floating bar",
                    detail = "Display over other apps",
                    granted = permissions.overlayGranted,
                    onClick = onRequestOverlay,
                )
                Spacer(Modifier.height(8.dp))
                PermissionRow(
                    title = "See, tap and type",
                    detail = "Accessibility service",
                    granted = permissions.accessibilityEnabled,
                    onClick = onOpenAccessibility,
                )
            }

            // Your AI Card (AI-1..AI-8)
            OpenskyCard {
                Text("Your AI", color = OpenskyColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Keys stay encrypted on this phone and are only sent to the company they belong to.",
                    color = OpenskyColors.Text2,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(12.dp))

                // Provider chips
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AiProviders.providers.chunked(3).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            rowItems.forEach { p ->
                                val selected = p.id == selectedProviderId
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (selected) OpenskyColors.Accent else OpenskyColors.Fill)
                                        .clickable {
                                            selectedProviderId = p.id
                                            selectedModelId = p.models.first().id
                                            apiKeyInput = prefs.getApiKey(p.id)
                                            savedBanner = ""
                                        }
                                        .padding(vertical = 8.dp, horizontal = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = p.name,
                                        color = OpenskyColors.Text,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (selectedProviderId == "custom") {
                    OutlinedTextField(
                        value = customUrlInput,
                        onValueChange = { customUrlInput = it },
                        label = { Text("Server base URL") },
                        placeholder = { Text("http://127.0.0.1:11434/v1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = selectedModelId,
                        onValueChange = { selectedModelId = it },
                        label = { Text("Model name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors(),
                    )
                    Spacer(Modifier.height(8.dp))
                }

                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = {
                        apiKeyInput = it
                        savedBanner = ""
                    },
                    label = { Text("${provider.name} API key") },
                    placeholder = { Text(provider.keyHint) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = fieldColors(),
                )

                when (recognition) {
                    is KeyRecognition.Recognized -> Text(
                        text = "Recognized: ${recognition.provider.name}",
                        color = OpenskyColors.Ok,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    is KeyRecognition.Ambiguous -> Text(
                        text = "Could be ${recognition.candidates.joinToString(" or ")}.",
                        color = OpenskyColors.Warn,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    else -> Unit
                }

                if (selectedProviderId == "google") {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Live conversation", color = OpenskyColors.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text("Streams voice and screen to Gemini Live.", color = OpenskyColors.Text2, fontSize = 13.sp)
                        }
                        Switch(
                            checked = liveMode,
                            onCheckedChange = {
                                liveMode = it
                                prefs.liveMode = it
                            },
                            colors = SwitchDefaults.colors(checkedTrackColor = OpenskyColors.Accent),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            prefs.providerId = selectedProviderId
                            prefs.modelId = selectedModelId.ifBlank { provider.models.first().id }
                            prefs.customBaseUrl = customUrlInput.trim()
                            prefs.setApiKey(selectedProviderId, apiKeyInput)
                            prefs.liveMode = liveMode && selectedProviderId == "google"
                            savedBanner = "Saved for ${provider.name}."
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = OpenskyColors.Primary,
                            contentColor = OpenskyColors.OnLight,
                        ),
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text("Save AI settings", fontWeight = FontWeight.SemiBold)
                    }
                    if (savedBanner.isNotBlank()) {
                        Text(savedBanner, color = OpenskyColors.Ok, fontSize = 13.sp)
                    }
                }
            }

            // Ask Before Card
            OpenskyCard {
                Text("Ask before", color = OpenskyColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                AskPolicy.entries.forEach { policy ->
                    val selected = askPolicy == policy
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) OpenskyColors.Accent.copy(alpha = 0.28f) else OpenskyColors.Fill)
                            .clickable {
                                askPolicy = policy
                                prefs.askPolicy = policy
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(if (selected) OpenskyColors.Ice else OpenskyColors.Off)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(policy.label, color = OpenskyColors.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(policy.detail, color = OpenskyColors.Text2, fontSize = 13.sp)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }

            // Built-in local commands reference
            OpenskyCard {
                Text("Works locally (no API needed)", color = OpenskyColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                listOf(
                    "scroll down · scroll up" to "Scroll the active screen",
                    "open settings · open chrome" to "Launch an app",
                    "show numbers · click 2" to "Label buttons and tap by number",
                    "point to Search" to "Highlight a button on screen",
                    "label Hello" to "Show an overlay label",
                    "back · home · recents" to "System navigation",
                ).forEach { (cmd, desc) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(cmd, color = OpenskyColors.Ice, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(desc, color = OpenskyColors.Text2, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun OpenskyCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = OpenskyColors.SurfaceSolid.copy(alpha = 0.92f)),
        border = BorderStroke(1.dp, OpenskyColors.Line),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            content()
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    detail: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(OpenskyColors.Fill)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = OpenskyColors.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = OpenskyColors.Text2, fontSize = 13.sp)
        }
        Text(
            text = if (granted) "On" else "Turn on",
            color = if (granted) OpenskyColors.Ok else OpenskyColors.Warn,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = OpenskyColors.Ice,
    unfocusedBorderColor = OpenskyColors.Line,
    focusedTextColor = OpenskyColors.Text,
    unfocusedTextColor = OpenskyColors.Text,
    focusedContainerColor = OpenskyColors.Well,
    unfocusedContainerColor = OpenskyColors.Well,
    focusedLabelColor = OpenskyColors.Ice,
    unfocusedLabelColor = OpenskyColors.Text2,
    focusedPlaceholderColor = OpenskyColors.Text3,
    unfocusedPlaceholderColor = OpenskyColors.Text3,
)
