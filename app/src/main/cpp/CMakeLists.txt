cmake_minimum_required(VERSION 3.22.1)
project(tabloffmpeg LANGUAGES C CXX)

add_library(tabloffmpeg SHARED native_ffmpeg.cpp)

target_include_directories(tabloffmpeg PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/ffmpeg-include"
)

target_compile_features(tabloffmpeg PRIVATE cxx_std_17)

set(FFMPEG_LIB_DIR "${CMAKE_CURRENT_SOURCE_DIR}/ffmpeg-libs")

target_link_options(tabloffmpeg PRIVATE
    "-L${FFMPEG_LIB_DIR}"
    "-Wl,--no-as-needed"
    "-Wl,--start-group"
    "-lavformat_neon"
    "-lavcodec_neon"
    "-lavfilter_neon"
    "-lswscale_neon"
    "-lswresample_neon"
    "-lavutil_neon"
    "-Wl,--end-group"
    "-Wl,--as-needed"
)

find_library(log-lib log)
find_library(android-lib android)
find_library(mediandk-lib mediandk)
target_link_libraries(tabloffmpeg PRIVATE ${log-lib} ${android-lib} ${mediandk-lib})
