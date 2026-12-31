package com.bernkastel5.haqomu.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bernkastel5.haqomu.R
import com.bernkastel5.haqomu.ai.AiClient
import com.bernkastel5.haqomu.ai.AiModel
import com.bernkastel5.haqomu.ai.AiModels
import com.bernkastel5.haqomu.ai.AiProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Настройки ИИ для скана: провайдер, ключ API, модель (решение заказчика, ADR-0012).
 *
 * Проверочного запроса к модели здесь нет намеренно: пользователь сам проверяет
 * модель первым тапом. Единственный сетевой вызов — «Обновить список моделей» по
 * кнопке: он запрашивает у провайдера список моделей и оставляет те, что принимают
 * изображения. Ключ хранится в приватных настройках приложения и никуда, кроме
 * выбранного провайдера, не передаётся.
 */
@Composable
fun AiSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var provider by remember { mutableStateOf(HaqomuPrefs.aiProvider(context)) }
    var enabled by remember { mutableStateOf(HaqomuPrefs.scanAiEnabled(context)) }
    var key by remember { mutableStateOf(HaqomuPrefs.aiApiKey(context, provider)) }
    var model by remember { mutableStateOf(HaqomuPrefs.aiModel(context, provider)) }
    var catalog by remember { mutableStateOf(AiModels.decodeCatalog(HaqomuPrefs.aiModels(context, provider))) }
    var filter by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun loadProvider(next: AiProvider) {
        provider = next
        HaqomuPrefs.setAiProvider(context, next)
        key = HaqomuPrefs.aiApiKey(context, next)
        model = HaqomuPrefs.aiModel(context, next)
        catalog = AiModels.decodeCatalog(HaqomuPrefs.aiModels(context, next))
        filter = ""
        message = null
        error = null
    }

    fun fetchModels() {
        if (busy) return
        val address = key.trim()
        // Провайдер запоминается в локальной переменной: если пользователь переключит
        // его, пока идёт запрос, ответ ляжет в тот список, для которого был задан вопрос.
        val target = provider
        if (address.isEmpty() && target != AiProvider.OpenRouter) {
            error = context.getString(R.string.scan_ai_need_key)
            return
        }
        busy = true
        message = null
        error = null
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    val models = AiClient.fetchModels(target, address)
                    val encoded = AiModels.encodeCatalog(AiModels.fingerprint(address), models)
                    HaqomuPrefs.setAiModels(context, target, encoded)
                    HaqomuPrefs.setAiModelsFetchedAt(context, target, System.currentTimeMillis())
                    models
                } catch (e: AiClient.AiException) {
                    e.message ?: e.javaClass.simpleName
                } catch (e: Exception) {
                    e.message ?: e.javaClass.simpleName
                }
            }
            busy = false
            if (outcome is List<*>) {
                @Suppress("UNCHECKED_CAST")
                val models = outcome as List<AiModel>
                if (provider == target) {
                    catalog = AiModels.decodeCatalog(HaqomuPrefs.aiModels(context, target))
                }
                message = if (models.isEmpty()) {
                    context.getString(R.string.scan_ai_models_empty)
                } else {
                    context.getString(R.string.scan_ai_models_count, models.size)
                }
            } else {
                error = outcome as? String ?: context.getString(R.string.scan_ai_models_failed)
            }
        }
    }

    fun chooseModel(id: String) {
        model = id
        HaqomuPrefs.setAiModel(context, provider, id)
        message = null
        error = null
    }

    ScreenScaffold(title = stringResource(R.string.scan_ai_title), onBack = onBack) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
            Text(
                text = stringResource(R.string.scan_ai_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Согласие на сеть (TZ §8): без него экран скана ничего не отправляет.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.scan_ai_enable_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = stringResource(R.string.scan_ai_enable_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { value ->
                        enabled = value
                        HaqomuPrefs.setScanAiEnabled(context, value)
                    },
                )
            }

            Text(
                text = stringResource(R.string.scan_ai_provider_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                for (p in AiProvider.entries) {
                    if (p == provider) {
                        Button(
                            onClick = { loadProvider(p) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(providerLabel(p)) }
                    } else {
                        OutlinedButton(
                            onClick = { loadProvider(p) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(providerLabel(p)) }
                    }
                }
            }

            OutlinedTextField(
                value = key,
                onValueChange = { value ->
                    key = value
                    HaqomuPrefs.setAiApiKey(context, provider, value)
                    error = null
                },
                label = { Text(stringResource(R.string.scan_ai_key_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            )
            Text(
                text = stringResource(R.string.scan_ai_key_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Button(onClick = { fetchModels() }, enabled = !busy) {
                    Text(stringResource(R.string.scan_ai_fetch_models))
                }
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(start = 12.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }
            message?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            error?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
                CopyActions(text = text)
            }

            val loaded = catalog
            val fresh = loaded != null && loaded.fingerprint == AiModels.fingerprint(key.trim())
            if (loaded != null && loaded.models.isNotEmpty()) {
                if (!fresh) {
                    Text(
                        text = stringResource(R.string.scan_ai_models_stale),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
                Text(
                    text = stringResource(R.string.scan_ai_models_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 16.dp, bottom = 6.dp),
                )
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    label = { Text(stringResource(R.string.scan_ai_filter_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val shown = AiModels.filter(loaded.models, filter)
                if (shown.isEmpty()) {
                    Text(
                        text = stringResource(R.string.scan_ai_filter_none),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                } else {
                    ColoredModelList(
                        models = shown.take(MAX_SHOWN_MODELS),
                        selected = model,
                        onPick = { chooseModel(it) },
                    )
                    if (shown.size > MAX_SHOWN_MODELS) {
                        Text(
                            text = stringResource(R.string.scan_ai_more_models, shown.size - MAX_SHOWN_MODELS),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.scan_ai_manual_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 20.dp),
            )
            Text(
                text = stringResource(R.string.scan_ai_manual_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
            )
            OutlinedTextField(
                value = model,
                onValueChange = { value ->
                    model = value
                    HaqomuPrefs.setAiModel(context, provider, value)
                    error = null
                },
                label = { Text(stringResource(R.string.scan_ai_model_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 24.dp),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.scan_ai_privacy_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.scan_ai_privacy_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

private const val MAX_SHOWN_MODELS = 40

@Composable
private fun providerLabel(provider: AiProvider): String = stringResource(
    when (provider) {
        AiProvider.Gemini -> R.string.scan_ai_provider_gemini
        AiProvider.OpenRouter -> R.string.scan_ai_provider_openrouter
        AiProvider.Nvidia -> R.string.scan_ai_provider_nvidia
    }
)

@Composable
private fun ColoredModelList(
    models: List<AiModel>,
    selected: String,
    onPick: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        for (m in models) {
            val isSelected = m.id == selected
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPick(m.id) }
                    .padding(vertical = 8.dp),
            ) {
                Text(
                    text = m.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                )
                if (m.title != m.id) {
                    Text(
                        text = m.id,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
