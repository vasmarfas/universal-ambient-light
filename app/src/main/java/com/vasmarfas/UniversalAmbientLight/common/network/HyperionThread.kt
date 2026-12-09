package com.vasmarfas.UniversalAmbientLight.common.network

import android.content.Context
import android.util.Log
import com.vasmarfas.UniversalAmbientLight.common.ScreenGrabberService
import com.vasmarfas.UniversalAmbientLight.common.util.AnalyticsHelper
import com.vasmarfas.UniversalAmbientLight.common.util.Preferences
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class HyperionThread(
    private val mCallback: ScreenGrabberService.HyperionThreadBroadcaster,
    private val mContext: Context,
    config: ConnectionConfig,
    /** Настройки этого контроллера: клиент читает из них раскладку прямо на ходу. */
    private val mPrefs: Preferences,
) : Thread(TAG) {

    // Home Assistant настроек много — клиент собирается прямо из конфига
    private val mConfig: ConnectionConfig = config
    private val mHost: String = config.host
    private val mPort: Int = config.port
    private val mPriority: Int = config.priority
    private val mBaudRate: Int = config.baudRate
    private val mWledProtocol: String = config.wledProtocol
    private val mWledRgbw: Boolean = config.wledRgbw
    private val mWledBrightness: Int = config.wledBrightness
    private val mAdalightProtocol: String = config.adalightProtocol
    private val mSmoothingEnabled: Boolean = config.smoothingEnabled
    private val mSmoothingPreset: String = config.smoothingPreset
    private val mSettlingTime: Int = config.settlingTime
    private val mUpdateFrequency: Int = config.updateFrequency

    // Задержку двигают на ходу, глядя на ленту: пересоздание клиента на каждый шаг ползунка
    // гасило бы её и переподключало
    @Volatile
    private var mOutputDelayMs: Long = config.outputDelayMs

    // Автоподбор задержки меряет сам конвейер: на время замера ни сглаживания, ни задержки
    @Volatile
    private var mCalibrating = false

    private val effectiveDelayMs: Long
        get() = if (mCalibrating) 0L else mOutputDelayMs

    private val effectiveSmoothing: Boolean
        get() = mSmoothingEnabled && !mCalibrating

    private val mReconnectDelayMs: Long = (config.reconnectDelaySeconds * 1000).toLong()
    private val mConnectionType: String = config.connectionType
    private val mWledColorOrder: String = config.wledColorOrder
    private val mReconnectEnabled = AtomicBoolean(config.reconnect)
    private val mConnected = AtomicBoolean(false)
    private val mConnectionLossNotified = AtomicBoolean(false)
    @Volatile private var mLayoutTestEnabled = false
    private val mStandbyPaused = AtomicBoolean(false)
    private val mClient = AtomicReference<HyperionClient?>()
    private val mExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "$TAG-send") }

    @Volatile
    private var mPendingTask: Future<*>? = null

    @Volatile
    private var mPendingFrame: FrameData? = null

    @Volatile
    private var mLastSentFrame: FrameData? = null

    // Сохраняем редкий снимок уже выведенного кадра. Он нужен для восстановления
    // статичной картинки после теста, в том числе при включённой задержке вывода.
    private var mRestoreFrame: FrameData? = null
    private var mRestoreFrameTimeMs = 0L
    private val mSendLock = Any()
    private val mKeepAliveExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "$TAG-keepalive") }
    private val mDelayExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "$TAG-delay") }
    private val mDelayLine = FrameDelayLine()

    private val mRecovering = AtomicBoolean(false)

    @Volatile
    private var mLastRecoveryAttemptMs = 0L

    private class FrameData(val data: ByteArray, val width: Int, val height: Int)

    // Кольцо из трёх буферов под входящие кадры: энкодеры переиспользуют свой массив и
    // перезапишут его следующим кадром раньше, чем executor дослал текущий, — без копии
    // клиенту достаётся рваный кадр. Три слота, потому что в полёте может быть кадр в
    // отправке плюс отложенный, и писать надо в третий.
    private val mFrameRing = arrayOfNulls<ByteArray>(3)
    private var mFrameRingIndex = 0

    // Слот кольца переживает и три кадра, если отправка застряла на mSendLock (keepalive
    // висит в записи в сокет) — перед отправкой кадр перекладывается в собственный буфер,
    // который поток захвата не трогает
    private var mSendBuffer: ByteArray? = null

    // Кадр под повторы keepalive. mSendBuffer для этого не годится: его перезаписывают до
    // входа в замок. Буфер переиспользуется — свежая копия на каждом кадре при 1080p это
    // 6 МБ мусора за кадр, и ТВ-боксы со 128 МБ кучи не переживали такой темп (OOM 1.4.3).
    private var mKeepAliveBuffer: ByteArray? = null

    private val mListener = object : HyperionThreadListener {
        override fun sendFrame(data: ByteArray, width: Int, height: Int) {
            if (mStandbyPaused.get() || mLayoutTestEnabled) return
            val client = mClient.get()
            if (client == null || !client.isConnected()) {
                if (client != null) reportConnectionLost("Primary output disconnected")
                // Клиент умирает молча: у Adalight после standby ТВ хост переоткрывает USB,
                // ошибка записи гасит isConnected без исключения наружу, и без этой ветки
                // лента не оживала бы до ручного перезапуска (issue #41). Приходящие кадры
                // и есть сигнал, что захват жив и соединение пора поднимать заново.
                scheduleClientRecovery()
                return
            }
            if (mExecutor.isShutdown) return

            if (effectiveDelayMs > 0 && (client as? StreamingClient)?.delaysOutput != true) {
                delayFrame(data, width, height)
                return
            }

            // sendFrame зовёт единственный поток захвата активного энкодера, поэтому
            // кольцо не нуждается в блокировке
            mFrameRingIndex = (mFrameRingIndex + 1) % mFrameRing.size
            var slot = mFrameRing[mFrameRingIndex]
            if (slot == null || slot.size != data.size) {
                slot = ByteArray(data.size)
                mFrameRing[mFrameRingIndex] = slot
            }
            System.arraycopy(data, 0, slot, 0, data.size)

            mPendingFrame = FrameData(slot, width, height)
            val pending = mPendingTask
            if (pending != null && !pending.isDone) {
                pending.cancel(false)
            }
            try {
                mPendingTask = mExecutor.submit { sendPendingFrame() }
            } catch (_: RejectedExecutionException) {
                // Executor успели остановить между проверкой isShutdown и submit (гонка при отключении).
            }
        }

        private fun sendPendingFrame() {
            if (mStandbyPaused.get()) return
            val frame = mPendingFrame
            val client = mClient.get()

            if (frame == null || client == null || !client.isConnected()) return

            // Снимок до входа в замок: пока эта задача ждёт mSendLock, поток захвата может
            // обернуть кольцо и переписать слот кадра
            var buffer = mSendBuffer
            if (buffer == null || buffer.size != frame.data.size) {
                buffer = ByteArray(frame.data.size)
                mSendBuffer = buffer
            }
            System.arraycopy(frame.data, 0, buffer, 0, frame.data.size)

            try {
                deliver(client, buffer, frame.width, frame.height)
            } catch (e: IOException) {
                handleError(e)
            }
        }

        override fun clear() {
            if (mLayoutTestEnabled) return
            // Отложенные кадры иначе дошли бы после чёрного и зажгли ленту снова
            mDelayLine.clear()
            val client = mClient.get()
            if (client != null && client.isConnected()) {
                try {
                    // Под тем же замком, что и setImage: у Hyperion это один TCP-поток, и
                    // clear() из потока гашения вперемешку с кадром из executor'а дал бы
                    // битый length-prefixed поток и разрыв соединения
                    synchronized(mSendLock) {
                        client.clear(mPriority)
                        // Иначе keepalive через секунду заново зажёг бы ленту последним
                        // кадром — и она горела бы стоп-кадром весь простой
                        mLastSentFrame = null
                    }
                } catch (e: IOException) {
                    reportConnectionLost(e.message)
                }
            }
        }

        override fun disconnect() {
            val pending = mPendingTask
            if (pending != null) {
                pending.cancel(true)
                mPendingTask = null
            }
            mPendingFrame = null
            mLastSentFrame = null
            // Снимок восстанавливаемого кадра пишется также из потока отправки.
            synchronized(mSendLock) {
                mRestoreFrame = null
                mRestoreFrameTimeMs = 0L
            }

            if (!mKeepAliveExecutor.isShutdown) {
                mKeepAliveExecutor.shutdownNow()
            }
            mDelayExecutor.shutdownNow()
            mDelayLine.clear()

            if (!mExecutor.isShutdown) {
                mExecutor.shutdownNow()
                try {
                    mExecutor.awaitTermination(SHUTDOWN_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    currentThread().interrupt()
                }
            }

            val client = mClient.getAndSet(null)
            if (client != null) {
                try {
                    client.disconnect()
                } catch (ignored: IOException) {
                }
            }

            mConnected.set(false)
        }

        override fun sendStatus(isGrabbing: Boolean) {
            mCallback.onReceiveStatus(isGrabbing)
        }
    }

    fun isOutputConnected(): Boolean = mClient.get()?.isConnected() == true

    /** Кадры не доходят до WLED: после EPERM отправка ждёт, пока откроется сеть. */
    fun isSendBlocked(): Boolean = (mClient.get() as? WLEDClient)?.isSendBlocked() == true

    val receiver: HyperionThreadListener
        get() = mListener

    /** Кадр уходит клиенту; вызывается с потока отправки или с потока задержки. */
    @Throws(IOException::class)
    private fun deliver(client: HyperionClient, buffer: ByteArray, width: Int, height: Int) {
        synchronized(mSendLock) {
            if (mLayoutTestEnabled) return
            val now = System.currentTimeMillis()
            if (mRestoreFrame == null || now - mRestoreFrameTimeMs >= 1000L) {
                val snapshot = mRestoreFrame
                val copy = if (snapshot != null && snapshot.data.size == buffer.size &&
                    snapshot.width == width && snapshot.height == height) {
                    snapshot.data
                } else {
                    ByteArray(buffer.size)
                }
                buffer.copyInto(copy)
                mRestoreFrame = FrameData(copy, width, height)
                mRestoreFrameTimeMs = now
            }
            client.setImage(buffer, width, height, mPriority, FRAME_DURATION)

            if (client is HyperionFlatBuffers) {
                // Стабильная копия для повторов keepalive. Нужна только Hyperion:
                // у WLED, Adalight и Home Assistant свой keepalive, кадр им не нужен
                var keepAlive = mKeepAliveBuffer
                if (keepAlive == null || keepAlive.size != buffer.size) {
                    keepAlive = ByteArray(buffer.size)
                    mKeepAliveBuffer = keepAlive
                }
                System.arraycopy(buffer, 0, keepAlive, 0, buffer.size)
                mLastSentFrame = FrameData(keepAlive, width, height)

                // Под тем же замком, что и keepalive: два читателя одного сокета
                // поделили бы заголовок ответа и рассинхронизировали поток
                client.cleanReplies()
            }
        }
    }

    /**
     * Каждый кадр ставит себе будильник на своё время: так очередь разбирается ровно в срок
     * и без отдельного таймера, а кадры, опоздавшие из-за занятого сокета, пропускаются.
     */
    private fun delayFrame(data: ByteArray, width: Int, height: Int) {
        val delay = effectiveDelayMs
        mDelayLine.push(data, width, height, System.currentTimeMillis() + delay)
        try {
            mDelayExecutor.schedule({ sendDueFrame() }, delay, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            // Вывод уже остановлен - кадр никому не нужен.
        }
    }

    private fun sendDueFrame() {
        val frame = mDelayLine.takeDue(System.currentTimeMillis()) ?: return
        try {
            val client = mClient.get()
            if (!mStandbyPaused.get() && !mLayoutTestEnabled && client != null && client.isConnected()) {
                deliver(client, frame.data, frame.width, frame.height)
            }
        } catch (e: IOException) {
            handleError(e)
        } finally {
            mDelayLine.recycle(frame)
        }
    }

    /**
     * Переключаем режим в очереди отправки, чтобы USB и сетевые клиенты не получили
     * запоздалый видеокадр поверх тестового. После теста восстанавливаем последний кадр
     * даже на статичном экране, где энкодер не выдал ничего нового.
     */
    fun setLayoutTestEnabled(enabled: Boolean) {
        if (enabled && !OutputType.of(mConnectionType).supportsLedLayoutTest) return
        mLayoutTestEnabled = enabled
        if (enabled) {
            mDelayLine.clear()
            mPendingTask?.cancel(false)
        }
        try {
            mExecutor.execute {
                val client = mClient.get() as? AddressableLedClient ?: return@execute
                client.setLayoutTestEnabled(enabled)
                if (!enabled) {
                    val output = mClient.get() ?: return@execute
                    if (output !== client || !output.isConnected()) return@execute
                    try {
                        synchronized(mSendLock) {
                            val frame = mRestoreFrame ?: mPendingFrame ?: return@synchronized
                            deliver(output, frame.data.copyOf(), frame.width, frame.height)
                        }
                    } catch (e: IOException) {
                        handleError(e)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // Отключение вывода могло завершить очередь одновременно с закрытием экрана.
        }
    }

    fun setOutputDelay(ms: Long) {
        mOutputDelayMs = ms.coerceIn(0L, 1000L)
        applyTiming()
    }

    fun setCalibrating(calibrating: Boolean) {
        mCalibrating = calibrating
        applyTiming()
    }

    private fun applyTiming() {
        val client = mClient.get() as? StreamingClient ?: return
        client.setSmoothingEnabled(effectiveSmoothing)
        client.setOutputDelay(effectiveDelayMs)
    }

    /**
     * Сбрасывает блокировку отправки данных для WLED клиента.
     * Вызывается при включении экрана, чтобы возобновить отправку после ошибки EPERM.
     */
    fun resetBlockedIfWLED() {
        val client = mClient.get()
        if (client is WLEDClient) {
            client.resetBlocked()
        }
    }

    /**
     * Полностью останавливает отправку данных на время сна ТВ (экран выключен).
     * Соединение с устройством сохраняется, чтобы возобновление было мгновенным.
     */
    fun pauseSending() {
        mStandbyPaused.set(true)
        (mClient.get() as? StreamingClient)?.pauseSending()
    }

    /**
     * Возобновляет отправку данных после включения экрана.
     */
    fun resumeSending() {
        mStandbyPaused.set(false)
        (mClient.get() as? StreamingClient)?.resumeSending()
    }

    override fun run() {
        try {
            startKeepAlive()
        } catch (_: RejectedExecutionException) {
            // disconnect() успел раньше старта потока: вывод уже остановлен, подключаться
            // незачем, а исключение роняло приложение (Vitals 2.2.0 и 2.3.0, TCL и Airtel)
            return
        }
        connect()
    }

    private fun startKeepAlive() {
        mKeepAliveExecutor.scheduleWithFixedDelay({
            if (mStandbyPaused.get()) return@scheduleWithFixedDelay
            val client = mClient.get() ?: return@scheduleWithFixedDelay
            if (!client.isConnected()) {
                reportConnectionLost("Primary output disconnected")
                scheduleClientRecovery()
                return@scheduleWithFixedDelay
            }
            // У WLED и Adalight своя логика keepalive.
            if (client !is HyperionFlatBuffers) return@scheduleWithFixedDelay

            val last = mLastSentFrame ?: return@scheduleWithFixedDelay
            try {
                synchronized(mSendLock) {
                    client.setImage(last.data, last.width, last.height, mPriority, FRAME_DURATION)
                }
                client.cleanReplies()
            } catch (e: IOException) {
                handleError(e)
            }
        }, KEEPALIVE_PERIOD_MS, KEEPALIVE_PERIOD_MS, TimeUnit.MILLISECONDS)
    }

    private fun connect() {
        while (!isInterrupted) {
            try {
                val client = createClient()
                if (client != null && client.isConnected()) {
                    if (client is AddressableLedClient) client.setLayoutTestEnabled(mLayoutTestEnabled)
                    mClient.set(client)
                    mConnected.set(true)
                    AnalyticsHelper.logProtocolStarted(mContext, mConnectionType)
                    reportConnectionRestored()
                    Log.i(TAG, "Connected to $mConnectionType at $mHost:$mPort")
                    return
                }
            } catch (e: IOException) {
                Log.e(TAG, "Connection failed: " + e.message)
                mCallback.onConnectionError(e.hashCode(), e.message)
            }
            if (!mReconnectEnabled.get()) return
            sleepSafe(mReconnectDelayMs)
        }
    }

    @Throws(IOException::class)
    private fun createClient(): HyperionClient? {
        // Порт должен попадать в диапазон 1-65535
        if (mPort < 1 || mPort > 65535) {
            throw IOException("Port out of range: $mPort (must be between 1 and 65535)")
        }

        val host = mHost
        return when (OutputType.of(mConnectionType)) {
            OutputType.WLED -> WLEDClient(
                mPrefs,
                host,
                mPort,
                mPriority,
                mWledColorOrder,
                mWledProtocol,
                effectiveSmoothing,
                mSmoothingPreset,
                mSettlingTime,
                effectiveDelayMs,
                mUpdateFrequency,
                mWledRgbw,
                mWledBrightness
            )

            // DDP понимают не только WLED: xLights, FPP, ESPixelStick - клиент тот же
            OutputType.DDP -> WLEDClient(
                mPrefs,
                host,
                mPort,
                mPriority,
                mWledColorOrder,
                "ddp",
                effectiveSmoothing,
                mSmoothingPreset,
                mSettlingTime,
                effectiveDelayMs,
                mUpdateFrequency
            )

            OutputType.ADALIGHT -> AdalightClient(
                mContext, mPrefs, mPriority, mBaudRate, mAdalightProtocol,
                effectiveSmoothing, mSmoothingPreset, mSettlingTime, effectiveDelayMs, mUpdateFrequency
            )

            OutputType.HOME_ASSISTANT -> HomeAssistantClient(
                host,
                mPort,
                mConfig.haToken,
                mConfig.haLamps,
                mConfig.haUpdateIntervalMs,
                mConfig.haChangeThreshold,
                mConfig.haTransitionMs,
                mConfig.haBrightnessMode,
                mConfig.haBrightnessMax,
                mConfig.haDarkOffEnabled,
                mConfig.haDarkThreshold,
                mConfig.haTurnOffLights
            )

            OutputType.E131 -> E131Client(
                mPrefs, host, mPort, mConfig.dmxUniverse, mConfig.dmxLedsPerUniverse,
                mWledColorOrder, streamSmoothing()
            )

            OutputType.ARTNET -> ArtNetClient(
                mPrefs, host, mPort, mConfig.dmxUniverse, mConfig.dmxLedsPerUniverse,
                mWledColorOrder, streamSmoothing()
            )

            OutputType.TPM2NET -> Tpm2NetClient(
                mPrefs, host, mPort, mConfig.dmxLedsPerUniverse, mWledColorOrder, streamSmoothing()
            )

            OutputType.UDP_RAW -> UdpRawClient(mPrefs, host, mPort, mWledColorOrder, streamSmoothing())
            OutputType.OPC -> OpcClient(
                mPrefs, host, mPort, mConfig.opcChannel, mWledColorOrder, streamSmoothing()
            )

            OutputType.HUE -> if (mConfig.hueArea.isNotBlank()) {
                HueEntertainmentClient(
                    host, mConfig.hueUsername, mConfig.hueClientKey, mConfig.hueArea, mConfig.haTurnOffLights,
                    streamSmoothing()
                )
            } else {
                HueClient(host, mConfig.hueUsername, mConfig.lamps, lampSettings())
            }

            OutputType.WIZ -> WizClient(mConfig.lamps, lampSettings())
            OutputType.YEELIGHT -> YeelightClient(mConfig.lamps, lampSettings())
            OutputType.LIFX -> LifxClient(mConfig.lamps, lampSettings())
            OutputType.GOVEE -> GoveeClient(mConfig.lamps, lampSettings())
            OutputType.ZIGBEE2MQTT -> Zigbee2MqttClient(
                host, mPort, mConfig.mqttUsername, mConfig.mqttPassword, mConfig.z2mBaseTopic,
                mConfig.lamps, lampSettings()
            )

            OutputType.NANOLEAF -> NanoleafClient(host, mPort, mConfig.nanoleafToken)
            OutputType.HYPERION -> HyperionFlatBuffers(host, mPort, mPriority)
        }
    }

    private fun streamSmoothing() = LedStreamClient.SmoothingSettings(
        effectiveSmoothing, mSmoothingPreset, mSettlingTime, effectiveDelayMs, mUpdateFrequency
    )

    private fun lampSettings() = ZoneLampClient.LampSettings(
        mConfig.haUpdateIntervalMs,
        mConfig.haChangeThreshold,
        mConfig.haTransitionMs,
        mConfig.haBrightnessMode,
        mConfig.haBrightnessMax,
        mConfig.haDarkOffEnabled,
        mConfig.haDarkThreshold,
        mConfig.haTurnOffLights
    )

    private fun reportConnectionLost(reason: String?) {
        if (mConnected.get() && mConnectionLossNotified.compareAndSet(false, true)) {
            mCallback.onConnectionError(0, reason)
        }
    }

    private fun reportConnectionRestored() {
        if (!mExecutor.isShutdown) {
            mConnectionLossNotified.set(false)
            mCallback.onConnected()
        }
    }

    private fun handleError(e: IOException) {
        reportConnectionLost(e.message)

        // Не пересоздавать клиент во сне: для Adalight новое открытие порта сбрасывает Arduino.
        if (mReconnectEnabled.get() && mConnected.get() && !mStandbyPaused.get()) {
            sleepSafe(mReconnectDelayMs)
            // Сон прерван — это shutdownNow при остановке, пересоздавать клиент уже нельзя
            if (!mReconnectEnabled.get()) return
            try {
                val newClient = createClient()

                if (newClient != null && newClient.isConnected()) {
                    installRecoveredClient(newClient)
                    if (mClient.get() === newClient && !mExecutor.isShutdown) {
                        reportConnectionRestored()
                    }
                }
            } catch (ignored: IOException) {
            }
        }
    }

    /**
     * Ставит пересозданный клиент на место умершего. Если за время подключения сервис
     * успели остановить (disconnect() гасит executor), свежий клиент не подключается,
     * а закрывается — иначе он пережил бы остановку и держал порт или сокет до конца
     * процесса.
     */
    private fun installRecoveredClient(newClient: HyperionClient) {
        if (mExecutor.isShutdown) {
            try {
                newClient.disconnect()
            } catch (ignored: IOException) {
            }
            return
        }
        if (newClient is AddressableLedClient) newClient.setLayoutTestEnabled(mLayoutTestEnabled)
        val old = mClient.getAndSet(newClient)
        if (old != null && old !== newClient) {
            // Сокет прежнего клиента иначе остаётся открытым до конца процесса
            try {
                old.disconnect()
            } catch (ignored: IOException) {
            }
        }
        if (mExecutor.isShutdown) {
            // Остановка пришла между проверкой и установкой — забираем клиент обратно
            val stale = mClient.getAndSet(null)
            if (stale != null) {
                try {
                    stale.disconnect()
                } catch (ignored: IOException) {
                }
            }
        }
    }

    /**
     * Пересоздаёт клиент после молчаливой смерти соединения. Попытки идут не чаще
     * mReconnectDelayMs и только после первого успешного подключения — гонку с начальным
     * циклом connect() отсекает mConnected. Отдельный поток, потому что открытие порта
     * или сокета блокирует, а зовут нас из потока захвата.
     */
    private fun scheduleClientRecovery() {
        if (!mReconnectEnabled.get() || !mConnected.get() || mStandbyPaused.get()) return
        if (mExecutor.isShutdown) return
        if (System.currentTimeMillis() - mLastRecoveryAttemptMs < mReconnectDelayMs) return
        if (!mRecovering.compareAndSet(false, true)) return
        Thread({
            try {
                mLastRecoveryAttemptMs = System.currentTimeMillis()
                val stale = mClient.get()
                if (stale != null && stale.isConnected()) return@Thread
                if (stale != null) {
                    // Мёртвый Adalight-клиент держит USB-устройство занятым — освобождаем
                    // до открытия нового
                    try {
                        stale.disconnect()
                    } catch (ignored: IOException) {
                    }
                }
                try {
                    val newClient = createClient()
                    if (newClient != null && newClient.isConnected()) {
                        installRecoveredClient(newClient)
                        if (mClient.get() === newClient) {
                            Log.i(TAG, "Recovered $mConnectionType connection")
                            reportConnectionRestored()
                        }
                    }
                } catch (e: IOException) {
                    reportConnectionLost(e.message)
                }
            } finally {
                mRecovering.set(false)
            }
        }, "$TAG-recovery").apply { isDaemon = true }.start()
    }

    private fun sleepSafe(ms: Long) {
        try {
            sleep(ms)
        } catch (e: InterruptedException) {
            mReconnectEnabled.set(false)
            mConnected.set(false)
            currentThread().interrupt()
        }
    }

    interface HyperionThreadListener {
        fun sendFrame(data: ByteArray, width: Int, height: Int)
        fun clear()
        fun disconnect()
        fun sendStatus(isGrabbing: Boolean)
    }

    companion object {
        private const val TAG = "HyperionThread"
        private const val FRAME_DURATION = -1
        private const val SHUTDOWN_TIMEOUT_MS = 100
        private const val KEEPALIVE_PERIOD_MS = 1000L
    }
}

