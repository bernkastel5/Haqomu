package com.bernkastel5.haqomu.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bernkastel5.haqomu.R
import com.bernkastel5.haqomu.ai.AiClient
import com.bernkastel5.haqomu.ai.AiImaging
import com.bernkastel5.haqomu.ai.AiPrompt
import com.bernkastel5.haqomu.ai.ScanCrop
import com.bernkastel5.haqomu.ai.ScanDocument
import com.bernkastel5.haqomu.ai.ScanGeometry
import com.bernkastel5.haqomu.lookup.LookupPopupActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** Что сейчас показывает экран скана. */
private sealed interface ScanState {
    data object Idle : ScanState
    data class Loading(val name: String) : ScanState
    data class Failed(val name: String, val detail: String?) : ScanState
    data class Ready(
        val doc: ScanDocument,
        val pageIndex: Int,
        val bitmap: Bitmap,
        val lum: IntArray,
        val geom: ScanGeometry.Page,
    ) : ScanState
}

/**
 * «Скан (ИИ)»: слово со скана книги или фото страницы (решение заказчика, ADR-0012).
 *
 * Как работает: пользователь выбирает PDF (сканы и страницы) или картинку, приложение
 * рисует страницу, а тап по слову вырезает строку с точкой в месте тапа, отправляет
 * её выбранному провайдеру ИИ и открывает тот же попап, что и при выделении слова
 * (со смыслом по строке и кнопкой «В Anki»).
 *
 * Приватность (TZ §8): пока в настройках не включён тумблер «Разрешить запросы к ИИ»,
 * экран ничего не отправляет и предлагает настройку. На страницу уходит только
 * вырезанная строка с точкой, без книги и ключа в теле запроса.
 */
@Composable
fun ScanScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<ScanState>(ScanState.Idle) }
    var enabled by remember { mutableStateOf(HaqomuPrefs.scanAiEnabled(context)) }
    var busy by remember { mutableStateOf(false) }
    var pageLoading by remember { mutableStateOf(false) }
    var pageSeq by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tap by remember { mutableStateOf<Offset?>(null) }
    val strings = scanStrings()
    // Открытый документ держится отдельно от состояния экрана: пока страница
    // рисуется, состояние ещё Loading, но копию в кэше уже надо будет закрыть
    // при уходе с экрана.
    val docHolder = remember { arrayOfNulls<ScanDocument>(1) }
    val openSeq = remember { intArrayOf(0) }

    fun closeDoc() {
        docHolder[0]?.let { doc ->
            try {
                doc.close()
            } catch (_: Exception) {
            }
        }
        docHolder[0] = null
    }

    DisposableEffect(Unit) {
        onDispose { closeDoc() }
    }

    // Системная «назад»: из открытого документа возвращает к выбору файла,
    // копию в кэше удаляет; без документа уводит с экрана.
    BackHandler {
        if (state is ScanState.Idle) {
            onBack()
        } else {
            pageSeq += 1
            openSeq[0] += 1
            pageLoading = false
            busy = false
            closeDoc()
            state = ScanState.Idle
            error = null
            status = null
            tap = null
        }
    }

    // Перелистывание не сбрасывает экран в «загрузку»: старая страница остаётся
    // видимой, пока новая рисуется, иначе пропали бы кнопки листания.
    fun showPage(doc: ScanDocument, index: Int) {
        if (index !in 0 until doc.pageCount) return
        val current = state as? ScanState.Ready ?: return
        if (current.doc !== doc || pageLoading) return
        pageSeq += 1
        val seq = pageSeq
        pageLoading = true
        error = null
        status = null
        tap = null
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                try {
                    val bmp = doc.renderPage(index)
                    if (bmp == null) {
                        null
                    } else {
                        val lum = AiImaging.luminance(bmp)
                        val geom = ScanCrop.analyze(lum, bmp.width, bmp.height)
                        ScanState.Ready(doc, index, bmp, lum, geom)
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (seq != pageSeq) return@launch
            pageLoading = false
            if (state !== current) return@launch
            if (loaded != null) {
                state = loaded
            } else {
                error = strings.pageFailed
            }
        }
    }

    fun openUri(uri: Uri) {
        val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "…"
        error = null
        status = null
        tap = null
        pageLoading = false
        pageSeq += 1
        val seq = pageSeq
        openSeq[0] += 1
        val openToken = openSeq[0]
        busy = false
        closeDoc()
        state = ScanState.Loading(name)
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                var doc: ScanDocument? = null
                try {
                    doc = ScanDocument.open(context, uri)
                    val bmp = doc?.renderPage(0)
                    if (doc == null || bmp == null) {
                        doc?.close()
                        null
                    } else {
                        val lum = AiImaging.luminance(bmp)
                        val geom = ScanCrop.analyze(lum, bmp.width, bmp.height)
                        ScanState.Ready(doc, 0, bmp, lum, geom)
                    }
                } catch (_: Exception) {
                    try {
                        doc?.close()
                    } catch (_: Exception) {
                    }
                    null
                }
            }
            if (seq != pageSeq || openToken != openSeq[0]) {
                (outcome as? ScanState.Ready)?.doc?.close()
                return@launch
            }
            if (outcome != null) {
                docHolder[0] = outcome.doc
                state = outcome
            } else {
                state = ScanState.Failed(name, null)
            }
        }
    }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) openUri(uri)
    }
    val pick: () -> Unit = { picker.launch(ScanDocument.MIME_TYPES) }

    fun recognize(bx: Int, by: Int) {
        val ready = state as? ScanState.Ready ?: return
        if (busy || pageLoading) return
        enabled = HaqomuPrefs.scanAiEnabled(context)
        if (!enabled) {
            // Без согласия ничего не отправляем и объясняем, где включить.
            status = null
            error = strings.disabledTitle + ". " + strings.disabledBody
            return
        }
        val provider = HaqomuPrefs.aiProvider(context)
        val key = HaqomuPrefs.aiApiKey(context, provider)
        val model = HaqomuPrefs.aiModel(context, provider)
        if (key.trim().isEmpty() || model.trim().isEmpty()) {
            error = strings.needConfig
            return
        }
        tap = Offset(bx.toFloat(), by.toFloat())
        error = null
        status = null
        busy = true
        val doc = ready.doc
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    val crop = ScanGeometry.cropAt(ready.geom, bx, by)
                    val png = AiImaging.modelPngBase64(ready.lum, ready.bitmap.width, ready.bitmap.height, ready.geom, crop)
                    AiClient.recognize(provider, key, model, png, AiImaging.MIME)
                } catch (e: AiClient.AiException) {
                    e.message ?: e.javaClass.simpleName
                } catch (e: Exception) {
                    e.message ?: e.javaClass.simpleName
                }
            }
            busy = false
            // Пока ждали ответ, документ могли закрыть или сменить: к новому экрану
            // этот ответ не относится.
            val now = state as? ScanState.Ready
            if (now == null || now.doc !== doc || docHolder[0] !== doc) return@launch
            if (outcome is AiPrompt.Answer) {
                status = context.getString(R.string.scan_result, outcome.word)
                try {
                    context.startActivity(LookupPopupActivity.newIntent(context, outcome.word, outcome.line))
                } catch (e: Exception) {
                    error = e.message ?: e.javaClass.simpleName
                }
            } else {
                error = outcome as? String ?: strings.errorTitle
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                if (state is ScanState.Idle) {
                    onBack()
                } else {
                    pageSeq += 1
                    openSeq[0] += 1
                    pageLoading = false
                    busy = false
                    closeDoc()
                    state = ScanState.Idle
                    error = null
                    status = null
                    tap = null
                }
            }) { Text(stringResource(R.string.nav_back)) }
            Text(
                text = stringResource(R.string.scan_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 8.dp).weight(1f),
            )
            TextButton(
                onClick = onOpenSettings,
                modifier = Modifier.padding(start = 8.dp),
            ) { Text(stringResource(R.string.scan_settings)) }
        }

        when (val st = state) {
            is ScanState.Idle -> ScanEmpty(
                enabled = enabled,
                onPick = pick,
                onOpenSettings = onOpenSettings,
            )
            is ScanState.Loading -> Text(
                text = stringResource(R.string.scan_loading, st.name),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )
            is ScanState.Failed -> ScanFailed(
                name = st.name,
                onPick = pick,
            )
            is ScanState.Ready -> {
                val bw = st.bitmap.width
                val bh = st.bitmap.height
                Column(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
                    Text(
                        text = stringResource(R.string.scan_page_of, st.pageIndex + 1, st.doc.pageCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = when {
                            busy -> stringResource(R.string.scan_recognizing)
                            pageLoading -> stringResource(R.string.scan_page_loading)
                            else -> stringResource(R.string.scan_tap_hint)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    if (busy || pageLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        val boxW = constraints.maxWidth.toFloat()
                        val boxH = constraints.maxHeight.toFloat()
                        val scale = if (bw > 0 && bh > 0) min(boxW / bw, boxH / bh) else 1f
                        val dispW = bw * scale
                        val dispH = bh * scale
                        val offX = (boxW - dispW) / 2f
                        val offY = (boxH - dispH) / 2f
                        Image(
                            bitmap = st.bitmap.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(st.pageIndex, st.doc, bw, bh, boxW, boxH) {
                                    detectTapGestures { pos ->
                                        val ix = (pos.x - offX) / scale
                                        val iy = (pos.y - offY) / scale
                                        if (ix >= 0f && iy >= 0f && ix < bw && iy < bh) {
                                            recognize(ix.toInt().coerceIn(0, bw - 1), iy.toInt().coerceIn(0, bh - 1))
                                        }
                                    }
                                },
                        )
                        val tapPoint = tap
                        if (tapPoint != null) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val cx = offX + tapPoint.x * scale
                                val cy = offY + tapPoint.y * scale
                                val r = max(6.dp.toPx(), (dispH * 0.01f))
                                drawCircle(Color.White, radius = r * 1.35f, center = Offset(cx, cy))
                                drawCircle(Color.Red, radius = r, center = Offset(cx, cy))
                            }
                        }
                    }
                    status?.let { text ->
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    error?.let { text ->
                        Text(
                            text = strings.errorTitle + ": " + text,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        CopyActions(text = text)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { showPage(st.doc, st.pageIndex - 1) },
                            enabled = st.pageIndex > 0 && !busy && !pageLoading,
                        ) { Text(stringResource(R.string.scan_prev)) }
                        TextButton(
                            onClick = { pick() },
                            enabled = !busy && !pageLoading,
                        ) { Text(stringResource(R.string.scan_pick)) }
                        TextButton(
                            onClick = { showPage(st.doc, st.pageIndex + 1) },
                            enabled = st.pageIndex < st.doc.pageCount - 1 && !busy && !pageLoading,
                        ) { Text(stringResource(R.string.scan_next)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScanEmpty(
    enabled: Boolean,
    onPick: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(modifier = Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.scan_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!enabled) {
            Text(
                text = stringResource(R.string.scan_disabled_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.scan_disabled_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.scan_settings)) }
        }
        Button(onClick = onPick) { Text(stringResource(R.string.scan_pick)) }
        Text(
            text = stringResource(R.string.scan_formats),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ScanFailed(name: String, onPick: () -> Unit) {
    Column(modifier = Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.scan_failed_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.scan_failed_body, name),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onPick) { Text(stringResource(R.string.scan_pick)) }
    }
}

/** Строки, которые нужны функциям экрана вне разметки (без stringResource). */
private data class ScanStrings(
    val disabledTitle: String,
    val disabledBody: String,
    val errorTitle: String,
    val needConfig: String,
    val pageFailed: String,
)

@Composable
private fun scanStrings(): ScanStrings = ScanStrings(
    disabledTitle = stringResource(R.string.scan_disabled_title),
    disabledBody = stringResource(R.string.scan_disabled_body),
    errorTitle = stringResource(R.string.scan_error_title),
    needConfig = stringResource(R.string.scan_need_config),
    pageFailed = stringResource(R.string.scan_page_failed),
)
