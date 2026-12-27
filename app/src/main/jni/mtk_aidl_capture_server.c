/*
 * Отдельный процесс для аппаратного захвата экрана на
 * MediaTek с AIDL-сервисом vendor.mediatek.hardware.capture.ICapture (платформа merak:
 * TCL C6K, C8L и другие на Android 14), где нет libthal_capture.so.
 *
 * Работает через libthal_display.so :: thal_capture_do_capture_window(). Функция снимает
 * кадр с конвейера дисплея (видео вместе с экранным меню) и сама уменьшает его аппаратным
 * DIP до нужного размера, поэтому процессор почти не нагружается: мы получаем уже готовые
 * 128x72 вместо 1920x1080.
 *
 * Если источник защищён (HDCP на входе HDMI, защищённое видео), библиотека отказывает
 * в захвате. Мы это не обходим: сообщаем приложению статусом и ждём, пока защита снимется.
 *
 * Требуется:
 *   - доступ к ICapture от root или shell
 *   - LD_LIBRARY_PATH=/vendor/lib:/system/lib
 *   - 32-битный бинарник ARM (armeabi-v7a) — все библиотеки вендора 32-битные
 *
 * Формат вывода (stdout, двоичный, все числа 4 байта LE):
 *   один раз в начале: 0x4D544B53 ("MTKS"), флаги (0)
 *   кадр:              ширина, высота, ширина * высота * 3 байта RGB
 *   статус:            0, код (1 — источник защищён)
 *
 * Запуск: mtk_aidl_capture_server [--to PORT] <width> <height> <fps>
 *
 * С --to PORT тот же поток идёт не в stdout, а в 127.0.0.1:PORT: приложение слушает этот
 * порт до запуска сервера через ADB, и кадры попадают в него напрямую, минуя adbd (как у
 * micap_capture_server). Если порт не ответил, поток идёт в stdout, как без параметра.
 */

#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#include <time.h>
#include <signal.h>
#include <poll.h>
#include <errno.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <sys/socket.h>

#define LOG_TAG "MtkAidlCapSrv"
#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) do { __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__); } while(0)
#define LOGE(...) do { __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__); fprintf(stderr, __VA_ARGS__); fprintf(stderr, "\n"); } while(0)
#else
#define LOGI(...) do { fprintf(stderr, __VA_ARGS__); fprintf(stderr, "\n"); } while(0)
#define LOGE(...) do { fprintf(stderr, __VA_ARGS__); fprintf(stderr, "\n"); } while(0)
#endif

/*
 * Сигнатура, восстановленная из libthal_display.so (thumb, 11 аргументов):
 *   int thal_capture_do_capture_window(
 *       int type,          // 2 — видео и меню, как на панели
 *       int x, int y,      // область захвата в координатах 1920x1080
 *       int w, int h,
 *       int format,        // 0 — RGBA, 4 байта на пиксель
 *       int out_w,         // размер выхода — уменьшает аппаратный DIP
 *       int out_h,
 *       void *dst,         // обычная память: библиотека копирует кадр сюда сама
 *       int dst_size,
 *       unsigned *io_size  // на входе размер dst, на выходе размер кадра
 *   );
 *   Возвращает 0 при успехе, 2 — если источник защищён.
 */
typedef int (*fn_capture_window)(int, int, int, int, int, int, int, int,
                                 void *, int, unsigned *);

#define CAPTURE_TYPE_VIDEO_AND_OSD 2
#define CAPTURE_FORMAT_RGBA 0
#define CAPTURE_RET_SECURE 2
#define CAPTURE_LOG_LEVEL_ERRORS 0x10
#define CAP_W 1920
#define CAP_H 1080

#define STATUS_MAGIC 0x4D544B53u
#define STATUS_SECURE 1u

/* Пределы размера выхода */
#define MIN_W 16
#define MIN_H 9
#define MAX_W 640
#define MAX_H 360

/* Как часто пробовать снова, пока источник защищён */
#define SECURE_RETRY_MS 500
#define SECURE_STATUS_MS 5000
/* Сколько терпеть ошибки без единого кадра (защищённое состояние не считается) */
#define ERROR_GIVE_UP_MS 5000
/* Сколько ждать порт приложения, прежде чем писать в stdout */
#define CONNECT_TIMEOUT_MS 1500
#define CONNECT_RETRY_MS 50
/* Дополнительные binder-потоки сверх основного потока пула */
#define BINDER_EXTRA_THREADS 1

static volatile sig_atomic_t g_running = 1;
/* Куда идут кадры: stdout или сокет приложения */
static int g_stream = STDOUT_FILENO;

static void signal_handler(int sig) {
    (void)sig;
    g_running = 0;
}

static int write_all(int fd, const void *buf, size_t len) {
    const uint8_t *p = (const uint8_t *)buf;
    while (len > 0) {
        ssize_t n = write(fd, p, len);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return -1;
        p += n;
        len -= (size_t)n;
    }
    return 0;
}

static int write_pair(uint32_t a, uint32_t b) {
    uint32_t pair[2] = { a, b };
    return write_all(g_stream, pair, sizeof(pair));
}

/*
 * libthal_display при загрузке регистрирует в нашем процессе binder-слушателей (смена
 * режима панели в dispservice, события кодеков и т.п.). Сервисы вызывают их синхронно,
 * поэтому процессу нужен пул binder-потоков, который эти вызовы примет. Без него вызов
 * при смене входа или режима панели висит, пока жив процесс, и ТВ всё это время держит
 * видео заглушённым: звук есть, экран тёмный. Пул запускаем штатно, через libbinder_ndk
 * (её уже подгрузила libthal_display). Если не вышло — не работаем вовсе: лучше без
 * подсветки, чем с зависшей картинкой.
 */
static int start_binder_thread_pool(void) {
    void *ndk = dlopen("libbinder_ndk.so", RTLD_NOW);
    if (!ndk) {
        LOGE("Cannot load libbinder_ndk.so: %s", dlerror());
        return -1;
    }
    typedef int (*fn_set_max_threads)(uint32_t);
    typedef void (*fn_start_pool)(void);
    fn_set_max_threads set_max_threads =
        (fn_set_max_threads)dlsym(ndk, "ABinderProcess_setThreadPoolMaxThreadCount");
    fn_start_pool start_pool = (fn_start_pool)dlsym(ndk, "ABinderProcess_startThreadPool");
    if (!start_pool) {
        LOGE("Symbol ABinderProcess_startThreadPool not found");
        return -1;
    }
    if (set_max_threads) set_max_threads(BINDER_EXTRA_THREADS);
    start_pool();
    return 0;
}

static int64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000L;
}

/* Спим, но просыпаемся раньше, если приложение закрыло трубу */
static int parent_gone(int timeout_ms) {
    struct pollfd pfd = { .fd = STDIN_FILENO, .events = POLLIN | POLLHUP };
    int r = poll(&pfd, 1, timeout_ms);
    return r > 0 && (pfd.revents & (POLLHUP | POLLERR | POLLNVAL));
}

/* При отказе подключения остаёмся на stdout. */
static int connect_stream(int port) {
    struct sockaddr_in address;
    memset(&address, 0, sizeof(address));
    address.sin_family = AF_INET;
    address.sin_port = htons((uint16_t)port);
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    int64_t deadline = now_ms() + CONNECT_TIMEOUT_MS;
    for (;;) {
        int fd = socket(AF_INET, SOCK_STREAM, 0);
        if (fd < 0) return -1;
        if (connect(fd, (struct sockaddr *)&address, sizeof(address)) == 0) {
            /* Заголовок кадра уходит отдельной записью: без этого хвост кадра мог бы ждать */
            int on = 1;
            setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &on, sizeof(on));
            return fd;
        }
        int error = errno;
        close(fd);
        if (error != ECONNREFUSED || now_ms() >= deadline || parent_gone(CONNECT_RETRY_MS)) {
            return -1;
        }
    }
}

int main(int argc, char *argv[]) {
    int port = 0;
    if (argc > 2 && strcmp(argv[1], "--to") == 0) {
        port = atoi(argv[2]);
        if (port <= 0 || port > 65535) {
            LOGE("Invalid port: %s", argv[2]);
            return 1;
        }
        /* Дальше параметры стоят на обычных местах */
        argv[2] = argv[0];
        argv += 2;
        argc -= 2;
    }
    if (argc < 4) {
        LOGE("Usage: %s [--to PORT] <width> <height> <fps>", argv[0]);
        return 1;
    }

    int out_w = atoi(argv[1]);
    int out_h = atoi(argv[2]);
    int fps = atoi(argv[3]);

    if (out_w < MIN_W || out_h < MIN_H || out_w > MAX_W || out_h > MAX_H ||
        (out_w & 1) || (out_h & 1) || fps <= 0 || fps > 120) {
        LOGE("Invalid args: %dx%d @ %d fps (even sizes %dx%d..%dx%d, fps 1..120)",
             out_w, out_h, fps, MIN_W, MIN_H, MAX_W, MAX_H);
        return 1;
    }

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = signal_handler;
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);
    /* Запись в закрытую трубу вернёт EPIPE, и мы выйдем из цикла сами */
    signal(SIGPIPE, SIG_IGN);

    void *lib = dlopen("libthal_display.so", RTLD_NOW);
    if (!lib) lib = dlopen("/vendor/lib/libthal_display.so", RTLD_NOW);
    if (!lib) {
        LOGE("Cannot load libthal_display.so: %s", dlerror());
        return 2;
    }

    fn_capture_window capture =
        (fn_capture_window)dlsym(lib, "thal_capture_do_capture_window");
    if (!capture) {
        LOGE("Symbol thal_capture_do_capture_window not found");
        dlclose(lib);
        return 3;
    }

    if (start_binder_thread_pool() < 0) {
        dlclose(lib);
        return 4;
    }

    /*
     * Библиотека по умолчанию (уровень 0x20) пишет в logcat около 25 строк на каждый
     * захват — на 30 кадрах это сотни строк в секунду и лишняя работа logd. Уровень 0x10
     * оставляет только ошибки (в том числе отказ из-за защищённого источника). Переменная
     * экспортирована библиотекой как настройка и меняется только в нашем процессе.
     */
    int *capture_log_level = (int *)dlsym(lib, "CAPTURE_LOG_LEVEL");
    if (capture_log_level) *capture_log_level = CAPTURE_LOG_LEVEL_ERRORS;

    const int rgba_size = out_w * out_h * 4;
    const int rgb_size = out_w * out_h * 3;
    uint8_t *rgba = (uint8_t *)malloc(rgba_size);
    uint8_t *rgb = (uint8_t *)malloc(rgb_size);
    if (!rgba || !rgb) {
        LOGE("malloc failed");
        free(rgba); free(rgb); dlclose(lib);
        return 6;
    }

    if (port > 0) {
        int direct = connect_stream(port);
        if (direct >= 0) {
            g_stream = direct;
            LOGI("Frames go to port %d", port);
        } else {
            LOGI("Port %d did not answer, frames go to stdout", port);
        }
    }

    if (write_pair(STATUS_MAGIC, 0) < 0) {
        LOGE("Failed to write status header");
        free(rgba); free(rgb); dlclose(lib);
        return 7;
    }

    LOGI("Capture started: output %dx%d @ %d fps", out_w, out_h, fps);

    const long frame_interval_ms = 1000L / fps;
    int64_t secure_since = -1;
    int64_t error_since = -1;
    int exit_code = 0;

    while (g_running) {
        int64_t start = now_ms();

        unsigned io_size = (unsigned)rgba_size;
        int ret = capture(CAPTURE_TYPE_VIDEO_AND_OSD, 0, 0, CAP_W, CAP_H,
                          CAPTURE_FORMAT_RGBA, out_w, out_h, rgba, rgba_size, &io_size);

        if (ret == CAPTURE_RET_SECURE) {
            if (secure_since < 0) LOGI("Source is secure, waiting");
            /* При передаче по ADB молчание дольше таймаута чтения закроет поток. */
            if (secure_since < 0 || start - secure_since >= SECURE_STATUS_MS) {
                secure_since = start;
                if (write_pair(0, STATUS_SECURE) < 0) break;
            }
            /* Защищённое состояние — не ошибка: серию ошибок сбрасываем */
            error_since = -1;
            if (parent_gone(SECURE_RETRY_MS)) break;
            continue;
        }

        if (ret != 0 || io_size != (unsigned)rgba_size) {
            int64_t now = now_ms();
            if (error_since < 0) {
                error_since = now;
                LOGI("Capture failed (ret=%d, size=%u), retrying", ret, io_size);
            } else if (now - error_since > ERROR_GIVE_UP_MS) {
                LOGE("No frames for %d ms (last ret=%d, size=%u, expected %d), giving up",
                     ERROR_GIVE_UP_MS, ret, io_size, rgba_size);
                exit_code = 8;
                break;
            }
            if (parent_gone((int)frame_interval_ms)) break;
            continue;
        }

        if (secure_since >= 0) LOGI("Source is no longer secure, resuming");
        if (error_since >= 0) LOGI("Capture recovered");
        secure_since = -1;
        error_since = -1;

        /* RGBA → RGB: отбрасываем альфу */
        for (int i = 0, j = 0; i < rgba_size; i += 4, j += 3) {
            rgb[j] = rgba[i];
            rgb[j + 1] = rgba[i + 1];
            rgb[j + 2] = rgba[i + 2];
        }

        if (write_pair((uint32_t)out_w, (uint32_t)out_h) < 0) break;
        if (write_all(g_stream, rgb, rgb_size) < 0) break;

        /* Выдерживаем заданную частоту кадров */
        int64_t sleep_ms = frame_interval_ms - (now_ms() - start);
        if (parent_gone(sleep_ms > 0 ? (int)sleep_ms : 0)) break;
    }

    free(rgba);
    free(rgb);
    dlclose(lib);
    LOGI("Exiting");
    return exit_code;
}
