package com.vasmarfas.UniversalAmbientLight.ui.camera

import android.Manifest
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.util.Log
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.CameraCatalog
import com.vasmarfas.UniversalAmbientLight.common.CameraEncoder
import com.vasmarfas.UniversalAmbientLight.common.util.CameraChoice
import com.vasmarfas.UniversalAmbientLight.common.util.Preferences
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.sqrt

private const val TAG = "CameraPreview"

/** Разрешение кадров для автоподстройки — как у захвата с камеры. */
private const val ANALYSIS_WIDTH = 640
private const val ANALYSIS_HEIGHT = 480

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraSetupScreen(onBackClick: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Preferences(context) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Камера и режим сохраняются сразу при выборе, как в настройках: превью тут же
    // переключается, а идущий захват сервис перезапускает сам
    var cameras by remember { mutableStateOf(CameraCatalog.list(context)) }
    var cameraId by remember { mutableStateOf(CameraCatalog.preferredId(prefs)) }
    var fullFrame by remember { mutableStateOf(prefs.getBoolean(R.string.pref_key_camera_full_frame)) }
    var showCameraMenu by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<CameraChoice.Entry?>(null) }
    var boundSize by remember { mutableStateOf<Size?>(null) }
    var bindError by remember { mutableStateOf<String?>(null) }

    // Состояние разрешения на камеру, меняется по ходу работы
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    // При первой отрисовке запрашиваем разрешение, если его ещё нет
    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // У Offset нет готового Saver, поэтому пишем свой — иначе углы теряются при смене конфигурации.
    val offsetSaver = remember {
        listSaver<Offset, Float>(
            save = { listOf(it.x, it.y) },
            restore = { Offset(it[0], it[1]) }
        )
    }

    // Сохранённые углы читаются в инициализаторах rememberSaveable: отдельный
    // LaunchedEffect после поворота затирал бы восстановленную ручную подгонку
    val savedCorners = remember {
        CameraEncoder.parseCornersString(prefs.getString(R.string.pref_key_camera_corners, null))
    }
    var topLeft by rememberSaveable(stateSaver = offsetSaver) {
        mutableStateOf(Offset(savedCorners[0], savedCorners[1]))
    }
    var topRight by rememberSaveable(stateSaver = offsetSaver) {
        mutableStateOf(Offset(savedCorners[2], savedCorners[3]))
    }
    var bottomRight by rememberSaveable(stateSaver = offsetSaver) {
        mutableStateOf(Offset(savedCorners[4], savedCorners[5]))
    }
    var bottomLeft by rememberSaveable(stateSaver = offsetSaver) {
        mutableStateOf(Offset(savedCorners[6], savedCorners[7]))
    }

    // Индекс перетаскиваемого угла (0-3) либо -1
    var dragCorner by remember { mutableIntStateOf(-1) }

    // Радиус захвата угла — стандартная цель касания, а не сырые пиксели: 80f на xxhdpi
    // было меньше 30dp, и углы было трудно схватить
    val cornerGrabRadiusPx = with(LocalDensity.current) { 48.dp.toPx() }

    fun applyCorners(found: FloatArray) {
        topLeft = Offset(found[0], found[1])
        topRight = Offset(found[2], found[3])
        bottomRight = Offset(found[4], found[5])
        bottomLeft = Offset(found[6], found[7])
    }

    // Автоподстройка углов (issue #39). Найденное показываем, но не сохраняем: пользователь
    // сначала смотрит, поправляет углы руками и сам нажимает «Сохранить».
    val autoDetect = rememberAutoFrameDetection { found, code ->
        if (found != null) {
            applyCorners(found)
        } else {
            Toast.makeText(context, code.messageRes(), Toast.LENGTH_LONG).show()
        }
    }

    // Пока камерой занят сервис, он сам пишет найденные углы в настройки — подхватываем их
    val cornersKey = stringResource(R.string.pref_key_camera_corners)
    DisposableEffect(cornersKey) {
        val store = Preferences.defaultSharedPreferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changed, key ->
            if (key == cornersKey) {
                applyCorners(CameraEncoder.parseCornersString(changed.getString(key, null)))
            }
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        onDispose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            if (fullFrame) R.string.pref_title_camera_preview else R.string.camera_setup_title
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = {
                            cameras = CameraCatalog.list(context)
                            showCameraMenu = true
                        }) {
                            Icon(
                                Icons.Default.Cameraswitch,
                                contentDescription = stringResource(R.string.camera_choose)
                            )
                        }
                        DropdownMenu(
                            expanded = showCameraMenu,
                            onDismissRequest = { showCameraMenu = false }
                        ) {
                            cameraOptions(context, CameraChoice.selectable(cameras), cameraId).forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label) },
                                    leadingIcon = {
                                        RadioButton(selected = option.id == cameraId, onClick = null)
                                    },
                                    onClick = {
                                        cameraId = option.id
                                        bindError = null
                                        prefs.putString(R.string.pref_key_camera_id, option.id)
                                        showCameraMenu = false
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.pref_title_camera_full_frame)) },
                                leadingIcon = { Checkbox(checked = fullFrame, onCheckedChange = null) },
                                onClick = {
                                    fullFrame = !fullFrame
                                    bindError = null
                                    prefs.putBoolean(R.string.pref_key_camera_full_frame, fullFrame)
                                    showCameraMenu = false
                                }
                            )
                        }
                    }
                    // Углов в режиме весь кадр нет: ни искать, ни сбрасывать, ни сохранять нечего
                    if (!fullFrame) IconButton(
                        enabled = !autoDetect.detecting,
                        onClick = { autoDetect.start() }
                    ) {
                        if (autoDetect.detecting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                        } else {
                            Icon(
                                Icons.Default.CenterFocusStrong,
                                contentDescription = stringResource(R.string.camera_auto_frame_button)
                            )
                        }
                    }
                    if (!fullFrame) IconButton(onClick = {
                        topLeft = Offset(0.1f, 0.1f)
                        topRight = Offset(0.9f, 0.1f)
                        bottomRight = Offset(0.9f, 0.9f)
                        bottomLeft = Offset(0.1f, 0.9f)
                    }) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.camera_setup_reset)
                        )
                    }
                    if (!fullFrame) IconButton(onClick = {
                        val cornersArray = floatArrayOf(
                            topLeft.x, topLeft.y,
                            topRight.x, topRight.y,
                            bottomRight.x, bottomRight.y,
                            bottomLeft.x, bottomLeft.y
                        )
                        prefs.putString(
                            R.string.pref_key_camera_corners,
                            CameraEncoder.cornersToString(cornersArray)
                        )
                        onBackClick()
                    }) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = stringResource(R.string.camera_setup_save)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black.copy(alpha = 0.7f),
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White
                )
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!hasCameraPermission) {
                // Экран запроса разрешения
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.camera_permission_required),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 32.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(onClick = {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }) {
                        Text(stringResource(R.string.camera_grant_permission))
                    }
                }
            } else {
                CameraPreviewView(
                    lifecycleOwner = lifecycleOwner,
                    analyzer = autoDetect.analyzer,
                    cameraId = cameraId,
                    wholeFrame = fullFrame,
                    onBound = { camera, size ->
                        boundCamera = cameras.firstOrNull { it.id == camera.id } ?: camera
                        boundSize = size
                        bindError = null
                    },
                    onBindError = { error ->
                        boundCamera = null
                        boundSize = null
                        bindError = error
                    }
                )

                // Слой с углами и перетаскиванием. Canvas объявлен здесь же, чтобы pointerInput
                // всегда читал свежие значения MutableState, а не устаревшее замыкание.
                if (!fullFrame) Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { startOffset ->
                                    val w = size.width.toFloat()
                                    val h = size.height.toFloat()

                                    val corners = listOf(
                                        Offset(topLeft.x * w, topLeft.y * h),
                                        Offset(topRight.x * w, topRight.y * h),
                                        Offset(bottomRight.x * w, bottomRight.y * h),
                                        Offset(bottomLeft.x * w, bottomLeft.y * h)
                                    )

                                    var minDist = Float.MAX_VALUE
                                    var minIdx = -1
                                    corners.forEachIndexed { idx, pos ->
                                        val dx = startOffset.x - pos.x
                                        val dy = startOffset.y - pos.y
                                        val dist = sqrt(dx * dx + dy * dy)
                                        if (dist < cornerGrabRadiusPx && dist < minDist) {
                                            minDist = dist
                                            minIdx = idx
                                        }
                                    }
                                    dragCorner = minIdx
                                },
                                onDrag = { change, _ ->
                                    if (dragCorner < 0) return@detectDragGestures
                                    val w = size.width.toFloat()
                                    val h = size.height.toFloat()
                                    val pos = change.position
                                    val nx = (pos.x / w).coerceIn(0f, 1f)
                                    val ny = (pos.y / h).coerceIn(0f, 1f)
                                    val newOffset = Offset(nx, ny)
                                    when (dragCorner) {
                                        0 -> topLeft = newOffset
                                        1 -> topRight = newOffset
                                        2 -> bottomRight = newOffset
                                        3 -> bottomLeft = newOffset
                                    }
                                },
                                onDragEnd = { dragCorner = -1 },
                                onDragCancel = { dragCorner = -1 }
                            )
                        }
                ) {
                    drawCornersOverlay(topLeft, topRight, bottomRight, bottomLeft, dragCorner)
                }

                // Подсказка внизу экрана
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp)
                        .background(
                            Color.Black.copy(alpha = 0.7f),
                            RoundedCornerShape(12.dp)
                        )
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                ) {
                    Column {
                        val error = bindError
                        if (error != null) {
                            Text(
                                text = stringResource(R.string.camera_bind_error, error),
                                color = Color(0xFFFF8A80),
                                fontSize = 14.sp
                            )
                        } else {
                            boundCamera?.let { camera ->
                                val label = cameraLabel(context, camera)
                                val size = boundSize
                                Text(
                                    text = if (size != null) {
                                        stringResource(R.string.camera_bound_info, label, size.width, size.height)
                                    } else {
                                        label
                                    },
                                    color = Color.White.copy(alpha = 0.7f),
                                    fontSize = 12.sp
                                )
                            }
                            Text(
                                text = stringResource(
                                    when {
                                        fullFrame -> R.string.camera_full_frame_instruction
                                        boundCamera?.isExternal == true -> R.string.camera_external_hint
                                        else -> R.string.camera_setup_instruction
                                    }
                                ),
                                color = Color.White,
                                fontSize = 14.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Рисует четырёхугольник по углам и маркеры на них.
 * Чистая функция отрисовки, вызывается внутри DrawScope у Canvas.
 */
private fun DrawScope.drawCornersOverlay(
    topLeft: Offset,
    topRight: Offset,
    bottomRight: Offset,
    bottomLeft: Offset,
    dragCorner: Int = -1,
) {
    val w = size.width
    val h = size.height

    val tl = Offset(topLeft.x * w, topLeft.y * h)
    val tr = Offset(topRight.x * w, topRight.y * h)
    val br = Offset(bottomRight.x * w, bottomRight.y * h)
    val bl = Offset(bottomLeft.x * w, bottomLeft.y * h)

    // Полупрозрачная заливка поверх превью
    val overlayColor = Color.Black.copy(alpha = 0.4f)
    drawRect(overlayColor)

    // Контур четырёхугольника
    val quadPath = Path().apply {
        moveTo(tl.x, tl.y)
        lineTo(tr.x, tr.y)
        lineTo(br.x, br.y)
        lineTo(bl.x, bl.y)
        close()
    }

    // Внутри четырёхугольника заливка светлее
    drawPath(quadPath, Color.White.copy(alpha = 0.3f))

    // Граница четырёхугольника. Размеры в dp/sp: сырые пиксели на xxhdpi давали маркеры
    // мельче цели касания и нечитаемые подписи
    val borderColor = Color(0xFF00E676)
    val strokeWidth = 2.dp.toPx()
    drawPath(quadPath, borderColor, style = Stroke(width = strokeWidth))

    // Маркеры углов
    val cornerRadius = 12.dp.toPx()
    val corners = listOf(tl, tr, br, bl)
    val labels = listOf("TL", "TR", "BR", "BL")
    val labelSizePx = 12.sp.toPx()

    corners.forEachIndexed { idx, pos ->
        val isActive = dragCorner == idx
        val radius = if (isActive) cornerRadius * 1.5f else cornerRadius

        drawCircle(
            color = borderColor,
            radius = radius,
            center = pos,
            style = Stroke(width = strokeWidth)
        )
        drawCircle(
            color = if (isActive) borderColor.copy(alpha = 0.8f) else borderColor.copy(alpha = 0.4f),
            radius = radius - strokeWidth,
            center = pos
        )

        drawContext.canvas.nativeCanvas.drawText(
            labels[idx],
            pos.x,
            pos.y + labelSizePx / 3f,
            android.graphics.Paint().apply {
                color = android.graphics.Color.WHITE
                textSize = labelSizePx
                isAntiAlias = true
                isFakeBoldText = true
                textAlign = android.graphics.Paint.Align.CENTER
            }
        )
    }
}

/**
 * Превью камеры во всю доступную область.
 * Привязывает только use case Preview и НЕ вызывает unbindAll(), чтобы ImageAnalysis
 * из CameraEncoder в сервисе продолжал работать. При уходе composable из композиции
 * отвязывается только наш Preview.
 *
 * @param cameraId камера из настройки, выбирается так же, как в сервисе захвата.
 * @param wholeFrame показать кадр целиком с полями: в режиме весь кадр на ленту идёт всё,
 *   и обрезка по краям превью скрыла бы часть того, что видит лента.
 * @param onBound какую камеру открыла CameraX и в каком разрешении идёт превью.
 */
@Composable
fun CameraPreviewView(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner = LocalLifecycleOwner.current,
    analyzer: ImageAnalysis.Analyzer? = null,
    cameraId: String = CameraChoice.AUTO,
    wholeFrame: Boolean = false,
    onBound: ((CameraChoice.Entry, Size?) -> Unit)? = null,
    onBindError: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    previewView.scaleType =
        if (wholeFrame) PreviewView.ScaleType.FIT_CENTER else PreviewView.ScaleType.FILL_CENTER

    // ImageAnalysis привязывается отдельным эффектом и только на время автоподстройки:
    // держать его постоянно значит впустую гонять камеру, пока пользователь просто смотрит
    // на превью. Preview при этом не перепривязывается и не моргает.
    DisposableEffect(lifecycleOwner, analyzer, cameraId) {
        val target = analyzer
        var analysisUseCase: ImageAnalysis? = null
        var boundProvider: ProcessCameraProvider? = null
        var executor: ExecutorService? = null
        // Листенер провайдера асинхронный: dispose мог случиться раньше него (быстрое
        // переключение analyzer), и без флага привязка с executor'ом остались бы жить
        var disposed = false

        if (target != null) {
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                try {
                    if (disposed) return@addListener
                    val provider = future.get()
                    boundProvider = provider
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(
                            ResolutionSelector.Builder()
                                .setResolutionStrategy(
                                    ResolutionStrategy(
                                        Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT),
                                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                    )
                                )
                                .build()
                        )
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build()
                    val analysisExecutor = Executors.newSingleThreadExecutor()
                    executor = analysisExecutor
                    analysis.setAnalyzer(analysisExecutor, target)
                    analysisUseCase = analysis
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraCatalog.selector(cameraId),
                        analysis
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Analysis bind failed", e)
                }
            }, ContextCompat.getMainExecutor(context))
        }

        onDispose {
            disposed = true
            analysisUseCase?.let { useCase ->
                useCase.clearAnalyzer()
                try {
                    boundProvider?.unbind(useCase)
                } catch (e: Exception) {
                    Log.w(TAG, "Analysis unbind failed", e)
                }
            }
            executor?.shutdown()
        }
    }

    DisposableEffect(lifecycleOwner, cameraId, wholeFrame) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        var previewUseCase: Preview? = null
        var boundProvider: ProcessCameraProvider? = null
        var disposed = false

        cameraProviderFuture.addListener({
            try {
                if (disposed) return@addListener
                val provider = cameraProviderFuture.get()
                boundProvider = provider
                val builder = Preview.Builder()
                // Захват в режиме весь кадр идёт 16:9, превью должно показать тот же кадр
                if (wholeFrame) {
                    builder.setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                            .build()
                    )
                }
                val preview = builder.build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                previewUseCase = preview

                // Привязываем только свой Preview: unbindAll() вызывать нельзя
                val camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraCatalog.selector(cameraId),
                    preview
                )
                val bound = CameraCatalog.describe(camera.cameraInfo)
                // PreviewView зеркалит фронтальную камеру, а ImageAnalysis отдаёт кадр без отражения.
                // Убираем зеркало на превью, чтобы углы и предпросмотр совпадали с тем, что идёт на ленту.
                previewView.scaleX = if (bound.isFront) -1f else 1f
                onBound?.invoke(bound, preview.resolutionInfo?.resolution)
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed", e)
                onBindError?.invoke(e.message ?: e.javaClass.simpleName)
            }
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            disposed = true
            // Отвязываем только свой use case Preview
            previewUseCase?.let { uc ->
                try {
                    boundProvider?.unbind(uc)
                } catch (_: Exception) {
                    // Экран закрывается; провайдер мог отвязать use case раньше нас.
                }
            }
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = Modifier.fillMaxSize()
    )
}

/**
 * Полноэкранное превью камеры с углами только для просмотра.
 * Используется фоном главного экрана, когда выбран режим камеры.
 *
 * @param isCapturing true — камеру уже занял сервис (CameraEncoder), поэтому вместо живого
 *   превью показываем тёмный фон с углами и пульсирующим индикатором. false — показываем
 *   живое превью для калибровки.
 */
@Composable
fun CameraPreviewBackground(isCapturing: Boolean = false) {
    val context = LocalContext.current
    val prefs = remember { Preferences(context) }

    // Разрешение перечитывается на каждом возврате на экран: его выдают в другой активити
    // (или в настройках системы), и одноразовый remember оставил бы чёрный фон вместо
    // превью до пересоздания композиции
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
        )
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasCameraPermission =
                    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                            PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Углы перечитываются на лету: их меняет и экран настройки, и автоподстройка — в том
    // числе из сервиса, — а результат должен быть виден здесь сразу, без захода в настройки.
    // Камера и режим весь кадр так же: превью должно смотреть туда же, куда захват.
    var corners by remember {
        mutableStateOf(
            CameraEncoder.parseCornersString(prefs.getString(R.string.pref_key_camera_corners, null))
        )
    }
    var cameraId by remember { mutableStateOf(CameraCatalog.preferredId(prefs)) }
    var fullFrame by remember { mutableStateOf(prefs.getBoolean(R.string.pref_key_camera_full_frame)) }
    val cornersKey = stringResource(R.string.pref_key_camera_corners)
    val cameraIdKey = stringResource(R.string.pref_key_camera_id)
    val fullFrameKey = stringResource(R.string.pref_key_camera_full_frame)
    DisposableEffect(cornersKey) {
        val store = Preferences.defaultSharedPreferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changed, key ->
            when (key) {
                cornersKey -> corners = CameraEncoder.parseCornersString(changed.getString(key, null))
                cameraIdKey -> cameraId = CameraCatalog.preferredId(prefs)
                fullFrameKey -> fullFrame = prefs.getBoolean(R.string.pref_key_camera_full_frame)
            }
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        onDispose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    // Поиска телевизора здесь нет намеренно: результат приходится проверять и поправлять
    // руками, а на главном экране его негде ни показать до сохранения, ни подвинуть.
    // Кнопка живёт на экране настройки углов.
    val topLeft = Offset(corners[0], corners[1])
    val topRight = Offset(corners[2], corners[3])
    val bottomRight = Offset(corners[4], corners[5])
    val bottomLeft = Offset(corners[6], corners[7])

    Box(modifier = Modifier.fillMaxSize()) {
        if (!isCapturing && hasCameraPermission) {
            // Живое превью камеры (для калибровки до запуска)
            CameraPreviewView(cameraId = cameraId, wholeFrame = fullFrame)
        } else {
            // Тёмный фон: либо камеру занял сервис, либо нет разрешения
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            )
        }

        // Углы только для просмотра, без перетаскивания
        if (!fullFrame) Canvas(modifier = Modifier.fillMaxSize()) {
            drawCornersOverlay(topLeft, topRight, bottomRight, bottomLeft)
        }

        // Индикатор идущего захвата
        if (isCapturing) {
            val infiniteTransition = rememberInfiniteTransition(label = "capturePulse")
            val alpha by infiniteTransition.animateFloat(
                initialValue = 0.4f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1000, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "pulseAlpha"
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 32.dp)
                    .background(
                        Color.Black.copy(alpha = 0.7f),
                        RoundedCornerShape(16.dp)
                    )
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Canvas(modifier = Modifier.size(12.dp)) {
                        drawCircle(Color.Red.copy(alpha = alpha))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.camera_capturing_status),
                        color = Color.White,
                        fontSize = 14.sp
                    )
                }
            }
        }
    }
}
