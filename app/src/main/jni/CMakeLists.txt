cmake_minimum_required(VERSION 3.18)
project(mtk_thal_capture C)

# Standalone root binary for MediaTek THAL screen capture.
# Uses libthal_capture.so (HIDL client) → do_capture_window() with DMA heap.
# Built as executable but named lib*.so so Android Gradle packages it in the APK.
add_executable(libmtk_thal_capture_server.so
    mtk_thal_capture_server.c
)

target_link_libraries(libmtk_thal_capture_server.so
    log
    dl
)

set_target_properties(libmtk_thal_capture_server.so PROPERTIES
    PREFIX ""
    SUFFIX ""
)

# Захват MediaTek на прошивках с AIDL-сервисом ICapture (без libthal_capture.so).
# Работает через libthal_display.so → thal_capture_do_capture_window(), уменьшает DIP.
add_executable(libmtk_aidl_capture_server.so
    mtk_aidl_capture_server.c
)
target_link_libraries(libmtk_aidl_capture_server.so log dl)
set_target_properties(libmtk_aidl_capture_server.so PROPERTIES PREFIX "" SUFFIX "")

# Standalone root server for MediaTek/MStar TVs with MI_CAP capture (/dev/mik!cap).
# Vendor libraries and headers are not shipped: the MI_CAP_* / MI_DISP_* / MI_OS_*
# symbols are looked up in /vendor/lib/libmi3.so at start.
# Built for the "full" flavor only (GitHub / RuStore): app/build.gradle.kts passes
# -DUA_MICAP_CAPTURE_SERVER=ON for it. The Google Play flavor ships without the binary.
option(UA_MICAP_CAPTURE_SERVER "Build the MStar MI_CAP capture server" OFF)
if(UA_MICAP_CAPTURE_SERVER)
    add_executable(libmtk_micap_capture_server.so
        micap_capture_server.c
    )
    target_link_libraries(libmtk_micap_capture_server.so log dl)
    set_target_properties(libmtk_micap_capture_server.so PROPERTIES PREFIX "" SUFFIX "")
endif()

# Самостоятельный сервер VSS для ARM32. Фирменные библиотеки и заголовки
# не включаются: символы MTVSS_* загружаются из /vendor/lib при запуске.
add_executable(libmstar_vss_server.so
    mstar_vss_server.c
)
target_link_libraries(libmstar_vss_server.so dl)
set_target_properties(libmstar_vss_server.so PROPERTIES PREFIX "" SUFFIX "")
