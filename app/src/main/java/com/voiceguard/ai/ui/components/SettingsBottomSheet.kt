package com.voiceguard.ai.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceguard.ai.ui.SettingsSheetState
import com.voiceguard.ai.ui.theme.DspAmber
import com.voiceguard.ai.ui.theme.ElectricCyan
import com.voiceguard.ai.ui.theme.NeuralEmerald
import com.voiceguard.ai.ui.theme.RecordCrimson
import com.voiceguard.ai.ui.theme.StudioCard
import com.voiceguard.ai.ui.theme.StudioCardBorder
import com.voiceguard.ai.ui.theme.StudioObsidian
import com.voiceguard.ai.ui.theme.StudioSurface
import com.voiceguard.ai.ui.theme.TextPrimary
import com.voiceguard.ai.ui.theme.TextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    state: SettingsSheetState,
    onDismiss: () -> Unit,
    onSaveApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    onUpdateOpenAiPrefs: (model: String, language: String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var keyDraft by remember { mutableStateOf("") }
    var selectedModel by remember(state.settings.openAiModel) {
        mutableStateOf(state.settings.openAiModel)
    }
    var languageDraft by remember(state.settings.transcriptionLanguage) {
        mutableStateOf(state.settings.transcriptionLanguage)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = StudioSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Studio Diagnostics & Cloud AI",
                color = TextPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold
            )

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = StudioCard,
                border = BorderStroke(1.dp, StudioCardBorder)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "On-Device Noise Cancellation Engine",
                        color = ElectricCyan,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                    val bundled = state.model1SizeKb > 0L && state.model2SizeKb > 0L
                    Text(
                        text = if (bundled) {
                            "DTLN ONNX weights bundled: model_1.onnx (${state.model1SizeKb} KB), model_2.onnx (${state.model2SizeKb} KB)."
                        } else {
                            "DTLN ONNX models not bundled in assets/models/. Running built-in STFT Wiener + 85 Hz Butterworth DSP engine automatically."
                        },
                        color = if (bundled) NeuralEmerald else DspAmber,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Text(
                        text = "100% offline microphone capture & denoising. Audio never leaves your device unless you tap Transcribe.",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = StudioCard,
                border = BorderStroke(1.dp, StudioCardBorder)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "OpenAI Speech-to-Text (Optional BYOK)",
                        color = ElectricCyan,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = if (state.hasApiKey) {
                            "Status: API key encrypted in Android Keystore (AES-256-GCM)."
                        } else {
                            "Status: Not configured. Paste your personal OpenAI API key to transcribe cleaned recordings."
                        },
                        color = if (state.hasApiKey) NeuralEmerald else TextSecondary,
                        fontSize = 12.sp
                    )

                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        label = { Text("OpenAI API Key (sk-...)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                if (keyDraft.isNotBlank()) {
                                    onSaveApiKey(keyDraft)
                                    keyDraft = ""
                                }
                            },
                            enabled = keyDraft.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElectricCyan,
                                contentColor = StudioObsidian
                            )
                        ) {
                            Text("Save Key")
                        }
                        if (state.hasApiKey) {
                            OutlinedButton(onClick = onClearApiKey) {
                                Text("Remove Key", color = RecordCrimson)
                            }
                        }
                    }

                    Text("Transcription Model", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("gpt-transcribe", "gpt-4o-transcribe", "whisper-1").forEach { model ->
                            FilterChip(
                                selected = selectedModel == model,
                                onClick = {
                                    selectedModel = model
                                    onUpdateOpenAiPrefs(model, languageDraft)
                                },
                                label = { Text(model, fontSize = 11.sp) }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = languageDraft,
                        onValueChange = {
                            languageDraft = it
                            onUpdateOpenAiPrefs(selectedModel, it)
                        },
                        label = { Text("Language ISO hint (optional, e.g. en, bn, es)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
