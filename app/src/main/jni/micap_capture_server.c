/*
 * micap_capture_server — standalone root capture server for MediaTek TVs whose hardware
 * screen capture goes through the MI_CAP module (/dev/mik!cap, /vendor/lib/libmi3.so).
 *
 * The stock root `screencap` on these TVs captures the final display output, including
 * HDMI and tuner video that MediaProjection shows as black. The hwcomposer does it with
 * a one-frame MI_CAP capture; this server repeats the same calls in its own process and
 * streams the frames to the app. No vendor headers or libraries are shipped: the
 * MI_SYS_* / MI_CAP_* / MI_DISP_* / MI_OS_* symbols are looked up in libmi3.so at start.
 *
 * Stream protocol (all integers are 4 bytes little-endian):
 *   header, once:   0x4D544B53 ("MTKS"), flags (0)
 *   frame:          width, height, width * height * 3 bytes RGB
 *   status:         0, code — code 1: no frame could be captured for a while
 *
 * The capture engine is asked for its whole display output (no crop is given) at the
 * size of the Android frame (SRC_W x SRC_H), and the engine scales it to that size.
 * A crop must not be given in Android screen coordinates: the engine works in panel
 * pixels, so a crop of 1920 x 1080 on a TV with a 3840 x 2160 panel covers only the
 * top-left quarter of the screen. A frame larger than OUT_W x OUT_H is reduced to
 * that size here, by averaging a few samples of every block of source pixels.
 *
 * Usage:
 *   micap_capture_server [--to PORT] SRC_W SRC_H OUT_W OUT_H FPS [MAX_SECONDS [FLAG [ORDER]]]
 *   micap_capture_server --once FILE.ppm SRC_W SRC_H OUT_W OUT_H [FLAG [ORDER]]
 *
 * SRC_W x SRC_H is the size of the frame the engine delivers: the whole display
 * output reduced to that size. The Android screen size (1920x1080) is the safe
 * choice; a smaller frame such as 480x270 captures in about half the time and
 * gives the same reduced picture. SRC_W x SRC_H can also be the output size
 * itself, so that nothing is reduced here (128x72 delivered frames on the
 * m7332 TV): that is what the app asks for, so the hardware does all the
 * scaling. FLAG is the byte the stock screenshot path passes to the capture
 * (1), ORDER selects the byte order of the captured pixels (0: B,G,R,A;
 * 1: R,G,B,A).
 *
 * The stream goes to stdout. With --to PORT the server connects to 127.0.0.1:PORT
 * first and writes the same stream there: the app listens on that port before it
 * starts the server through ADB, so the frames go straight into the app instead of
 * being relayed by adbd for every frame. When the port does not answer in time, the
 * stream goes to stdout as without the option.
 *
 * The stream server exits on its own when a byte arrives on stdin, when stdin closes, on
 * SIGTERM/SIGINT/SIGHUP, or after MAX_SECONDS (0 = no limit). It must be allowed to
 * exit by itself: only its exit releases the capture slot it holds in the TV driver.
 */
#include <android/log.h>
#include <arpa/inet.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

typedef uint8_t u8;
typedef uint32_t u32;
typedef uint64_t u64;

typedef int (*micap_init_fn)(const void *);
typedef int (*micap_open_fn)(const void *, u32 *);
typedef int (*micap_close_fn)(u32);
typedef int (*micap_capture_one_fn)(u32, void *, void *);
typedef int (*micap_process_buf_done_fn)(u32, u32);
typedef int (*micap_connect_input_fn)(u32, u32, void *);
typedef int (*micap_disconnect_input_fn)(u32, u32);
typedef int (*micap_set_debug_level_fn)(u32);
typedef int (*midisp_init_fn)(void *);
typedef int (*midisp_set_debug_level_fn)(u32);
typedef int (*midisp_get_handle_fn)(void *, u32 *);
typedef int (*misys_init_fn)(const void *);
/* Returns 0 on success and stores the 64-bit virtual address through its last argument. */
typedef int (*mios_pa_to_va_fn)(u32, u32, u64 *);

struct micap_api {
    void *library;
    misys_init_fn sys_init;
    micap_init_fn init;
    micap_open_fn open;
    micap_close_fn close;
    micap_capture_one_fn capture_one;
    micap_process_buf_done_fn process_buf_done;
    micap_connect_input_fn connect_input;
    micap_disconnect_input_fn disconnect_input;
    micap_set_debug_level_fn set_debug_level;
    midisp_init_fn disp_init;
    midisp_set_debug_level_fn disp_set_debug_level;
    midisp_get_handle_fn disp_get_handle;
    mios_pa_to_va_fn pa_to_non_cached_va;
};

#ifndef MICAP_LIBRARY_PATH
#define MICAP_LIBRARY_PATH "/vendor/lib/libmi3.so"
#endif

/* Layout of the 240-byte capture description MI_CAP_CaptureOne receives, as the
 * hwcomposer fills it for a one-frame capture. Everything not listed stays zero. */
enum {
    INFO_SIZE = 0xf0,
    INFO_FLAG = 0x04,          /* byte; the screenshot path passes 1 */
    INFO_CROP = 0xa0,          /* x, y, width, height; all zero = the whole display output */
    INFO_BUFFER = 0xb0,        /* 64-bit caller buffer, 0 = the kernel allocates */
    INFO_BUFFER_SIZE = 0xb8,
    INFO_OUTPUT_WIDTH = 0xbc,
    INFO_OUTPUT_HEIGHT = 0xc0,
    INFO_FORMAT = 0xc8,        /* 2 = 4 bytes per pixel */
    INFO_PITCH = 0xd0,
    /* MI_CAP_CaptureOne writes 24 bytes through its last argument (see struct frame). */
    RESULT_SIZE = 24,
    RESULT_BUFFER_ID = 0x00,   /* 64-bit buffer identifier; its low word goes back to the driver */
    RESULT_PHYSICAL = 0x08,    /* 64-bit physical address of the frame */
    RESULT_GUARD = 0x6D494341, /* changes when a capture overruns the result */
    CAPTURE_OVERRUN = -2,      /* capture_frame: the capture overran the result */
    STATUS_MAGIC = 0x4D544B53,
    STATUS_NO_FRAMES = 1,
    MAX_SIDE = 8192,
    MAX_SAMPLES = 4,          /* samples per axis in one block of a reduced frame */
    SAMPLE_BUDGET = 24000,    /* pixel reads allowed for one reduced frame */
    MAX_FPS = 120,
    CAP_SLOTS = 10,            /* capture slots of the driver; MI_CAP_Open hands out no handle when all are in use */
    MAP_ATTEMPTS = 3,           /* the hwcomposer tries the address translation as often */
    MIN_MAPPED_ADDRESS = 0x1000, /* page 0 is never mapped: anything below is not an address */
    RETRY_DELAY_MS = 500,
    NO_FRAMES_AFTER_FAILURES = 3,
    RATE_REPORT_FRAMES = 300,
    RECORD_BYTES = 8,         /* width and height in front of every frame */
    CONNECT_TIMEOUT_MS = 1500, /* how long the app's port is tried before stdout is used */
    CONNECT_RETRY_MS = 50
};

struct geometry {
    u32 source_width, source_height;   /* size of the frame the engine delivers */
    u32 output_width, output_height;   /* size of the frames written to the stream */
    u32 fps;
    u32 flag;
    int order;                 /* 0: B,G,R,A in memory; 1: R,G,B,A */
};

struct session {
    u32 cap;
    u32 display;
};

/* MI_CAP_CaptureOne writes 24 bytes through its last argument: a 64-bit buffer
 * identifier, the 64-bit physical address of the frame and 8 bytes more, which the
 * hwcomposer ignores. An earlier version of this server reserved 20 bytes. In the ARM
 * build the 4 extra bytes landed on the capture handle of the neighbouring session, so
 * the driver rejected the frame release, the disconnect and the close of that session
 * and the capture port stayed open. The guard turns any such overrun into a logged stop. */
struct frame {
    const u8 *pixels;
    u8 result[RESULT_SIZE];
    u32 guard;                 /* must directly follow result */
};

_Static_assert(offsetof(struct frame, guard) == offsetof(struct frame, result) + RESULT_SIZE,
               "the guard must directly follow the capture result");

static volatile sig_atomic_t stop_requested = 0;

static void on_stop_signal(int signal_number) {
    (void)signal_number;
    stop_requested = 1;
}

static int write_all(int fd, const void *data, size_t length);

/* MI_SYS_Init turns fd 1 and fd 2 into a pipe of its own. Diagnostics therefore go
 * through a copy of the original stderr, taken before the vendor library is loaded. */
static int diagnostic_fd = STDERR_FILENO;

static int save_stderr(void) {
    int copy = dup(STDERR_FILENO);
    if (copy >= 0) diagnostic_fd = copy;
    return copy >= 0;
}

/* Diagnostics go to logcat and stderr; stdout carries only the frame stream. */
static void log_message(const char *format, ...) {
    char text[256];
    va_list args;
    va_start(args, format);
    vsnprintf(text, sizeof(text), format, args);
    va_end(args);
    __android_log_write(ANDROID_LOG_INFO, "MiCapCapture", text);
    size_t length = strlen(text);
    text[length++] = '\n';
    write_all(diagnostic_fd, text, length);
}

/* Periodic progress goes to logcat only: stderr may be captured to a file by the app. */
static void log_rate(const char *format, ...) {
    char text[256];
    va_list args;
    va_start(args, format);
    vsnprintf(text, sizeof(text), format, args);
    va_end(args);
    __android_log_write(ANDROID_LOG_INFO, "MiCapCapture", text);
}

static void put32(u8 *data, u32 value) {
    for (int i = 0; i < 4; i++) data[i] = (u8)(value >> (i * 8));
}

static void put64(u8 *data, u64 value) {
    put32(data, (u32)value);
    put32(data + 4, (u32)(value >> 32));
}

static u32 get32(const u8 *data) {
    return data[0] | (u32)data[1] << 8 | (u32)data[2] << 16 | (u32)data[3] << 24;
}

static u64 get64(const u8 *data) {
    return (u64)get32(data) | (u64)get32(data + 4) << 32;
}

static int write_all(int fd, const void *data, size_t length) {
    const u8 *bytes = data;
    while (length > 0) {
        ssize_t written = write(fd, bytes, length);
        if (written < 0 && errno == EINTR) continue;
        if (written <= 0) return 0;
        bytes += written;
        length -= (size_t)written;
    }
    return 1;
}

static int parse_u32(const char *text, u32 *value) {
    if (!text || !*text) return 0;
    u32 result = 0;
    while (*text) {
        if (*text < '0' || *text > '9') return 0;
        u32 digit = (u32)(*text++ - '0');
        if (result > (UINT32_MAX - digit) / 10) return 0;
        result = result * 10 + digit;
    }
    *value = result;
    return 1;
}

static int parse_int(const char *text, int *value) {
    if (!text || !*text) return 0;
    char *end = NULL;
    errno = 0;
    long parsed = strtol(text, &end, 10);
    if (errno != 0 || end == text || *end != '\0') return 0;
    *value = (int)parsed;
    return 1;
}

/* Vendor libraries print their diagnostics with printf. They must not land in the
 * frame stream: fd 1 becomes /dev/null and the stream goes through a saved copy.
 * This has to happen before libmi3.so is loaded: its constructor prints a start-up
 * line through printf as soon as the library is opened. */
static int detach_stdout(void) {
    fflush(stdout);
    int stream = dup(STDOUT_FILENO);
    int null = open("/dev/null", O_WRONLY);
    if (stream < 0 || null < 0) {
        if (stream >= 0) close(stream);
        if (null >= 0) close(null);
        return -1;
    }
    dup2(null, STDOUT_FILENO);
    close(null);
    return stream;
}

/* Any byte on stdin is a stop request; a closed or broken stdin ends the stream too. */
static int should_stop(void) {
    if (stop_requested) return 1;
    struct pollfd input = { .fd = STDIN_FILENO, .events = POLLIN };
    return poll(&input, 1, 0) > 0;
}

static void sleep_ms(unsigned milliseconds) {
    struct timespec remaining = {
        .tv_sec = milliseconds / 1000,
        .tv_nsec = (long)(milliseconds % 1000) * 1000000L
    };
    while (nanosleep(&remaining, &remaining) < 0 && errno == EINTR && !stop_requested) {
    }
}

static int64_t monotonic_ms(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return 0;
    return (int64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

/* The app listens on a loopback port before it starts this server through ADB. The
 * shell may still be starting the binary, so a refused connection is tried again for a
 * while; any other error is final. Returns the connected socket, or -1 for stdout. */
static int connect_stream(u32 port) {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return -1;
    struct sockaddr_in address;
    memset(&address, 0, sizeof(address));
    address.sin_family = AF_INET;
    address.sin_port = htons((uint16_t)port);
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    int64_t deadline = monotonic_ms() + CONNECT_TIMEOUT_MS;
    for (;;) {
        if (connect(fd, (struct sockaddr *)&address, sizeof(address)) == 0) return fd;
        if (errno != ECONNREFUSED || monotonic_ms() >= deadline || should_stop()) break;
        sleep_ms(CONNECT_RETRY_MS);
    }
    close(fd);
    return -1;
}

static int load_api(struct micap_api *api) {
    memset(api, 0, sizeof(*api));
    api->library = dlopen(MICAP_LIBRARY_PATH, RTLD_NOW | RTLD_LOCAL);
    if (!api->library) {
        log_message("%s dlopen failed: %s", MICAP_LIBRARY_PATH, dlerror());
        return -1;
    }
    api->sys_init = (misys_init_fn)dlsym(api->library, "MI_SYS_Init");
    api->init = (micap_init_fn)dlsym(api->library, "MI_CAP_Init");
    api->open = (micap_open_fn)dlsym(api->library, "MI_CAP_Open");
    api->close = (micap_close_fn)dlsym(api->library, "MI_CAP_Close");
    api->capture_one = (micap_capture_one_fn)dlsym(api->library, "MI_CAP_CaptureOne");
    api->process_buf_done = (micap_process_buf_done_fn)dlsym(api->library, "MI_CAP_ProcessBufDone");
    api->connect_input = (micap_connect_input_fn)dlsym(api->library, "MI_CAP_ConnectInput");
    api->disconnect_input = (micap_disconnect_input_fn)dlsym(api->library, "MI_CAP_DisconnectInput");
    api->set_debug_level = (micap_set_debug_level_fn)dlsym(api->library, "MI_CAP_SetDebugLevel");
    api->disp_init = (midisp_init_fn)dlsym(api->library, "MI_DISP_Init");
    api->disp_set_debug_level = (midisp_set_debug_level_fn)dlsym(api->library, "MI_DISP_SetDebugLevel");
    api->disp_get_handle = (midisp_get_handle_fn)dlsym(api->library, "MI_DISP_GetHandle");
    api->pa_to_non_cached_va = (mios_pa_to_va_fn)dlsym(api->library, "MI_OS_Pa2NonCachedVa");
    if (!api->sys_init || !api->init || !api->open || !api->close ||
        !api->capture_one || !api->process_buf_done || !api->connect_input || !api->disconnect_input ||
        !api->disp_init || !api->disp_get_handle || !api->pa_to_non_cached_va) {
        log_message("Missing MI_SYS/MI_CAP symbol in libmi3.so");
        return -1;
    }
    return 0;
}

/* Same sequence as HWComposerCapHalMiCap::startCapOneFrame: hwcMiCapOpen (MI_CAP_Init,
 * MI_CAP_Open), then hwcMiCapConnectDisp (MI_DISP_Init, MI_DISP_GetHandle,
 * MI_CAP_ConnectInput). The vendor library returns 0 for success and 2 when a module
 * was already initialised in this process.
 *
 * MI_SYS_Init comes first. It registers the memory regions of the platform in this
 * process, and MI_OS_Pa2NonCachedVa translates only addresses inside them: without
 * it no captured frame can be read. The stock `screencap` process does the same. */
static int open_session(const struct micap_api *api, struct session *session) {
    int status = api->sys_init(NULL);
    if (status != 0) {
        log_message("MI_SYS_Init ret=%d", status);
        return -1;
    }

    u8 init_param[4] = {0};
    status = api->init(init_param);
    if (status != 0 && status != 2) {
        log_message("MI_CAP_Init ret=%d", status);
        return -1;
    }
    /* With the stock debug level the library prints on every capture. */
    if (api->set_debug_level) api->set_debug_level(0);
    if (api->disp_set_debug_level) api->disp_set_debug_level(0);

    u8 open_param[4] = {0};
    u32 cap = 0;
    status = api->open(open_param, &cap);
    if (status != 0) {
        log_message("MI_CAP_Open ret=%d", status);
        return -1;
    }
    if (cap == 0) {
        /* The driver keeps CAP_SLOTS capture slots and frees one only when the program
         * that holds it calls MI_CAP_Close. A program that ends while it holds a slot
         * keeps it, and MI_CAP_Open then reports success without a handle once every
         * slot is taken. The table is cleared only when the TV is restarted. */
        log_message("No free capture slot: all %u slots of the TV driver are in use; "
                    "restarting the TV frees them", CAP_SLOTS);
        return -1;
    }

    u8 disp_param[12] = {0};
    status = api->disp_init(disp_param);
    if (status != 0 && status != 2) {
        log_message("MI_DISP_Init ret=%d", status);
        api->close(cap);
        return -1;
    }
    /* The first display name the DISP module accepts is the capture input. */
    u32 display = 0;
    int found = 0;
    for (int i = 0; i < 8 && !found; i++) {
        char name[0x40];
        char *name_pointer = name;
        snprintf(name, sizeof(name), "MI_DISP_HD%d", i);
        found = api->disp_get_handle(&name_pointer, &display) == 0;
    }
    if (!found) {
        log_message("No MI_DISP_HD* display handle");
        api->close(cap);
        return -1;
    }

    /* The hwcomposer tries the connection up to three times. */
    u8 connect_param = 0;
    for (int attempt = 0; attempt < 3; attempt++) {
        status = api->connect_input(cap, display, &connect_param);
        if (status == 0) break;
    }
    if (status != 0) {
        log_message("MI_CAP_ConnectInput ret=%d", status);
        api->close(cap);
        return -1;
    }
    log_message("Capture opened: cap=0x%x display=0x%x", cap, display);
    session->cap = cap;
    session->display = display;
    return 0;
}

/* Same two calls that end startCapOneFrame: hwcMiCapDisconnectDisp (MI_CAP_DisconnectInput),
 * then hwcMiCapClose (MI_CAP_Close).
 *
 * MI_DISP_DeInit and MI_SYS_DeInit are deliberately not called. In the hwcomposer they
 * belong to ~HWComposerMiWrapper, which runs only when SurfaceFlinger's capture object is
 * destroyed; no screenshot runs them while the TV is on. The one test run in which this
 * server called them was followed by a black screen that lasted until the TV was
 * restarted. The display and system modules therefore stay initialised in this process;
 * the driver releases the capture port when the process exits. */
static void close_session(const struct micap_api *api, const struct session *session) {
    int status = api->disconnect_input(session->cap, session->display);
    if (status != 0) log_message("MI_CAP_DisconnectInput ret=%d", status);
    status = api->close(session->cap);
    if (status != 0) log_message("MI_CAP_Close ret=%d", status);
}

/* Returns the frame buffer to the driver; logs only the first failing call. */
static int release_frame(const struct micap_api *api, const struct session *session,
                         const struct frame *frame) {
    int status = api->process_buf_done(session->cap, get32(frame->result + RESULT_BUFFER_ID));
    static int reported = 0;
    if (status != 0 && !reported) {
        reported = 1;
        log_message("MI_CAP_ProcessBufDone ret=%d", status);
    }
    return status;
}

/* Captures one frame and maps it; returns 0 or the library error code. A frame the
 * driver delivered but the process cannot map goes straight back to the driver. */
static int capture_frame(const struct micap_api *api, const struct session *session,
                         const struct geometry *g, struct frame *frame) {
    u8 info[INFO_SIZE];
    memset(info, 0, sizeof(info));
    memset(frame->result, 0, sizeof(frame->result));
    frame->guard = RESULT_GUARD;
    frame->pixels = NULL;
    info[INFO_FLAG] = (u8)g->flag;
    /* INFO_CROP stays zero: the driver then captures the whole display output. A crop
     * is in panel pixels, so the screen size would give only its top-left quarter on a
     * 4K panel. */
    put64(info + INFO_BUFFER, 0);
    put32(info + INFO_BUFFER_SIZE, g->source_width * 4 * g->source_height);
    put32(info + INFO_OUTPUT_WIDTH, g->source_width);
    put32(info + INFO_OUTPUT_HEIGHT, g->source_height);
    put32(info + INFO_FORMAT, 2);
    put32(info + INFO_PITCH, g->source_width * 4);

    int status = api->capture_one(session->cap, info, frame->result);
    if (frame->guard != RESULT_GUARD) {
        log_message("MI_CAP_CaptureOne wrote past its %u-byte result; no further frame is captured",
                    RESULT_SIZE);
        /* The identifier and the handle are intact, so a delivered frame still goes back. */
        if (status == 0) release_frame(api, session, frame);
        return CAPTURE_OVERRUN;
    }
    if (status != 0) return status;
    u64 physical = get64(frame->result + RESULT_PHYSICAL);
    if (physical == 0) {
        log_message("MI_CAP_CaptureOne returned no frame address");
        release_frame(api, session, frame);
        return -1;
    }
    /* MI_OS_Pa2NonCachedVa returns 0 and stores the address of the frame through its last
     * argument; 3 means that no registered memory region contains the physical address.
     * The hwcomposer repeats the call up to three times. */
    u64 address = 0;
    int mapped = -1;
    for (int attempt = 0; attempt < MAP_ATTEMPTS; attempt++) {
        address = 0;
        mapped = api->pa_to_non_cached_va((u32)physical, (u32)(physical >> 32), &address);
        if (mapped == 0 && address >= MIN_MAPPED_ADDRESS) break;
    }
    if (mapped != 0 || address < MIN_MAPPED_ADDRESS) {
        log_message("Mapping the frame at physical 0x%08llx failed: ret=%d address=0x%llx",
                    (unsigned long long)physical, mapped, (unsigned long long)address);
        release_frame(api, session, frame);
        return -1;
    }
    frame->pixels = (const u8 *)(uintptr_t)address;
    return 0;
}

/* One pixel of the captured frame, read as a little-endian word: byte 0, 1, 2 are its
 * colour components in the order the engine was asked for. */
static u32 frame_pixel(const u8 *pixels, u32 pitch, u32 x, u32 y) {
    return *(const u32 *)(const void *)(pixels + (size_t)y * pitch + (size_t)x * 4);
}

static void store_rgb(u8 *rgb, u32 pixel, int order) {
    u32 first = order == 0 ? pixel >> 16 : pixel;
    *rgb = (u8)first;
    rgb[1] = (u8)(pixel >> 8);
    rgb[2] = (u8)(order == 0 ? pixel : pixel >> 16);
}

/* Frame and output have the same size: every pixel is converted. */
static void convert_rgb(const struct frame *frame, const struct geometry *g, u8 *rgb) {
    u32 pitch = g->source_width * 4;
    for (u32 y = 0; y < g->source_height; y++) {
        for (u32 x = 0; x < g->source_width; x++) {
            store_rgb(rgb, frame_pixel(frame->pixels, pitch, x, y), g->order);
            rgb += 3;
        }
    }
}

/* Samples per axis in one block. The frame is mapped without cache, so every sample
 * costs a memory access (about a quarter of a microsecond on a TV). Up to four per
 * axis level out picture noise without reading more of the frame than a block of at
 * least twelve pixels can offer; the count is lowered until the whole frame needs no
 * more than SAMPLE_BUDGET reads, so that a larger output does not cost more time. */
static u32 samples_per_axis(u32 block_width, u32 block_height, u32 pixels) {
    u32 side = block_width < block_height ? block_width : block_height;
    u32 samples = side / 3;
    if (samples < 1) samples = 1;
    if (samples > MAX_SAMPLES) samples = MAX_SAMPLES;
    while (samples > 1 && pixels > SAMPLE_BUDGET / (samples * samples)) samples--;
    return samples;
}

/* Reduces the frame to the output size. Every output pixel is the mean of a grid of
 * samples spread evenly over its block of source pixels. */
static void shrink_rgb(const struct frame *frame, const struct geometry *g, u8 *rgb) {
    u32 source_width = g->source_width, source_height = g->source_height;
    u32 output_width = g->output_width, output_height = g->output_height;
    u32 pitch = source_width * 4;
    u32 samples = samples_per_axis(source_width / output_width, source_height / output_height,
                                    output_width * output_height);
    u32 divisor = samples * samples;
    for (u32 output_y = 0; output_y < output_height; output_y++) {
        u32 top = output_y * source_height / output_height;
        u32 height = (output_y + 1) * source_height / output_height - top;
        for (u32 output_x = 0; output_x < output_width; output_x++) {
            u32 left = output_x * source_width / output_width;
            u32 width = (output_x + 1) * source_width / output_width - left;
            u32 blue = 0, green = 0, red = 0;
            for (u32 j = 0; j < samples; j++) {
                u32 y = top + (2 * j + 1) * height / (2 * samples);
                for (u32 i = 0; i < samples; i++) {
                    u32 x = left + (2 * i + 1) * width / (2 * samples);
                    u32 pixel = frame_pixel(frame->pixels, pitch, x, y);
                    blue += pixel & 0xff;
                    green += (pixel >> 8) & 0xff;
                    red += pixel >> 16 & 0xff;
                }
            }
            store_rgb(rgb, ((red / divisor) << 16) | ((green / divisor) << 8) | (blue / divisor), g->order);
            rgb += 3;
        }
    }
}

static void frame_to_rgb(const struct frame *frame, const struct geometry *g, u8 *rgb) {
    if (g->source_width == g->output_width && g->source_height == g->output_height) {
        convert_rgb(frame, g, rgb);
    } else {
        shrink_rgb(frame, g, rgb);
    }
}

static int write_record(int fd, u32 first, u32 second) {
    u8 header[8];
    put32(header, first);
    put32(header + 4, second);
    return write_all(fd, header, sizeof(header));
}

static void usage(const char *name) {
    fprintf(stderr,
        "Usage: %s [--to PORT] SRC_W SRC_H OUT_W OUT_H FPS [MAX_SECONDS [FLAG [ORDER]]]\n"
        "       %s --once FILE.ppm SRC_W SRC_H OUT_W OUT_H [FLAG [ORDER]]\n",
        name, name);
}

/* Size of the delivered frame at argv[0..1], output width and height at argv[2..3].
 * The output sizes are made even, like the frames of the other MediaTek servers. */
static int parse_sizes(struct geometry *g, char **argv) {
    memset(g, 0, sizeof(*g));
    u32 values[4];
    for (int i = 0; i < 4; i++) {
        if (!parse_u32(argv[i], &values[i])) return 0;
    }
    g->source_width = values[0];
    g->source_height = values[1];
    g->output_width = (values[2] + 1) & ~1U;
    g->output_height = (values[3] + 1) & ~1U;
    if (g->source_width == 0 || g->source_height == 0 ||
        g->source_width > MAX_SIDE || g->source_height > MAX_SIDE) return 0;
    if (g->output_width == 0 || g->output_height == 0 ||
        g->output_width > MAX_SIDE || g->output_height > MAX_SIDE) return 0;
    /* The engine is given the source size; its buffer holds 4 bytes per pixel. */
    if ((u64)g->source_width * g->source_height > UINT32_MAX / 4) return 0;
    return 1;
}

static int run_once(const struct micap_api *api, const struct geometry *g, const char *path) {
    struct session session;
    if (open_session(api, &session) != 0) return 7;
    struct frame frame;
    int64_t start = monotonic_ms();
    int status = capture_frame(api, &session, g, &frame);
    int result = 8;
    u8 *rgb = NULL;
    size_t rgb_length = (size_t)g->output_width * g->output_height * 3;
    if (status != 0) {
        /* An overrun was already reported by capture_frame. */
        if (status != CAPTURE_OVERRUN) log_message("MI_CAP_CaptureOne ret=%d", status);
    } else {
        log_message("Captured one %ux%u frame in %lld ms at physical 0x%08llx",
                    g->source_width, g->source_height, (long long)(monotonic_ms() - start),
                    (unsigned long long)get64(frame.result + RESULT_PHYSICAL));
        rgb = malloc(rgb_length);
        if (rgb == NULL) {
            log_message("Out of memory");
            result = 10;
        } else {
            start = monotonic_ms();
            frame_to_rgb(&frame, g, rgb);
            log_message("Converted to %ux%u in %lld ms", g->output_width, g->output_height,
                        (long long)(monotonic_ms() - start));
            result = 0;
        }
        /* The buffer goes back to the driver only after its pixels have been read. */
        release_frame(api, &session, &frame);
    }
    close_session(api, &session);
    if (result != 0) {
        free(rgb);
        return result;
    }

    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) {
        log_message("Cannot open %s: %s", path, strerror(errno));
        free(rgb);
        return 10;
    }
    char header[64];
    int header_length = snprintf(header, sizeof(header), "P6\n%u %u\n255\n",
                                  g->output_width, g->output_height);
    int written = write_all(fd, header, (size_t)header_length) && write_all(fd, rgb, rgb_length);
    close(fd);
    free(rgb);
    if (!written) {
        log_message("Writing %s failed", path);
        return 10;
    }
    log_message("Frame written to %s", path);
    return 0;
}

static int run_stream(const struct micap_api *api, const struct geometry *g, u32 max_seconds,
                      int stream) {
    struct session session;
    if (open_session(api, &session) != 0) return 7;
    signal(SIGPIPE, SIG_IGN);
    signal(SIGTERM, on_stop_signal);
    signal(SIGINT, on_stop_signal);
    signal(SIGHUP, on_stop_signal);
    if (max_seconds != 0) {
        signal(SIGALRM, on_stop_signal);
        alarm(max_seconds);
    }

    size_t rgb_length = (size_t)g->output_width * g->output_height * 3;
    /* Every frame leaves in one write, so its header stays in front of the pixels. */
    u8 *record = malloc(RECORD_BYTES + rgb_length);
    if (record == NULL) {
        close_session(api, &session);
        return 10;
    }
    u8 *rgb = record + RECORD_BYTES;
    put32(record, g->output_width);
    put32(record + 4, g->output_height);
    int64_t origin = monotonic_ms();
    int64_t report_origin = origin;
    u64 paced_frames = 0;
    u32 frames = 0;
    u32 failed_frames = 0;
    int stream_ok = write_record(stream, STATUS_MAGIC, 0);
    while (stream_ok && !should_stop()) {
        struct frame frame;
        int64_t capture_started = monotonic_ms();
        int status = capture_frame(api, &session, g, &frame);
        /* An overrun means the library does not behave as decoded. The session is closed
         * and the stream ends; no further capture is attempted. */
        if (status == CAPTURE_OVERRUN) break;
        if (status != 0) {
            failed_frames++;
            if (failed_frames == NO_FRAMES_AFTER_FAILURES) {
                /* Keeps the app from showing a stale frame while no frames arrive. */
                stream_ok = write_record(stream, 0, STATUS_NO_FRAMES);
            }
            if (failed_frames == 1) {
                log_message("No frame: ret=%d", status);
            } else if (failed_frames % 20 == 0) {
                log_rate("No frame: ret=%d, failures=%u", status, failed_frames);
            }
            sleep_ms(RETRY_DELAY_MS);
            origin = monotonic_ms();
            paced_frames = 0;
            continue;
        }
        if (failed_frames >= NO_FRAMES_AFTER_FAILURES) log_message("Frames are back");
        failed_frames = 0;
        frames++;
        if (frames == 1) {
            log_message("First frame captured in %lld ms at physical 0x%08llx",
                        (long long)(monotonic_ms() - capture_started),
                        (unsigned long long)get64(frame.result + RESULT_PHYSICAL));
        }
        frame_to_rgb(&frame, g, rgb);
        release_frame(api, &session, &frame);
        stream_ok = write_all(stream, record, RECORD_BYTES + rgb_length);
        if (frames % RATE_REPORT_FRAMES == 0) {
            int64_t now = monotonic_ms();
            log_rate("%u frames in %lld ms", RATE_REPORT_FRAMES, (long long)(now - report_origin));
            report_origin = now;
        }
        /* After a pause without frames the pace starts over instead of catching up. */
        paced_frames++;
        if (paced_frames >= 100000) {
            origin = monotonic_ms();
            paced_frames = 0;
        }
        int64_t wait = (int64_t)paced_frames * 1000 / g->fps - (monotonic_ms() - origin);
        if (wait > 0) sleep_ms((unsigned)wait);
    }
    log_message("Stream finished: %s", stream_ok ? "stopped" : "output closed");
    close_session(api, &session);
    free(record);
    return 0;
}

int main(int argc, char **argv) {
    struct micap_api api;
    struct geometry g;
    /* argv: program, [--to, PORT], [--once, FILE], SRC_W, SRC_H, OUT_W, OUT_H, [FPS], [options] */
    int head = 1;
    u32 port = 0;
    if (argc > head && strcmp(argv[head], "--to") == 0) {
        if (argc <= head + 1 || !parse_u32(argv[head + 1], &port) || port == 0 || port > 65535) {
            usage(argv[0]);
            return 2;
        }
        head += 2;
    }
    int once = port == 0 && argc > head && strcmp(argv[head], "--once") == 0;
    /* Index of SRC_W in argv */
    int sizes = head + (once ? 2 : 0);
    int required = sizes + 4 + (once ? 0 : 1);
    int optional = once ? 2 : 3;
    if (argc < required || argc > required + optional || !parse_sizes(&g, argv + sizes)) {
        usage(argv[0]);
        return 2;
    }
    int index = sizes + 4;
    g.fps = 10;
    if (!once) {
        if (!parse_u32(argv[index], &g.fps) || g.fps == 0 || g.fps > MAX_FPS) {
            usage(argv[0]);
            return 2;
        }
        index++;
    }
    u32 max_seconds = 0;
    /* --once takes no time limit: one capture, then the session closes. */
    if (!once && argc > index && parse_u32(argv[index], &max_seconds)) index++;
    g.flag = 1;
    if (argc > index && parse_u32(argv[index], &g.flag)) index++;
    g.order = 0;
    if (argc > index && parse_int(argv[index], &g.order)) index++;
    if (index != argc) {
        usage(argv[0]);
        return 2;
    }
    if (!save_stderr()) {
        fprintf(stderr, "Cannot keep a copy of stderr\n");
        return 10;
    }
    /* The frame stream is separated from stdout before the vendor library is loaded, so
     * that the line printed by the library's constructor cannot precede the header. */
    int stream = once ? -1 : detach_stdout();
    if (!once && stream < 0) {
        log_message("Cannot separate the frame stream from stdout");
        return 10;
    }
    if (!once && port != 0) {
        int direct = connect_stream(port);
        if (direct >= 0) {
            close(stream);
            stream = direct;
            log_message("Frames go to port %u", port);
        } else {
            log_message("Port %u did not answer, frames go to stdout", port);
        }
    }
    if (load_api(&api) != 0) return 3;
    if (once) return run_once(&api, &g, argv[2]);
    return run_stream(&api, &g, max_seconds, stream);
}
