# Native audio and speech for VideoTBD: whisper.cpp, RNNoise and the DSP ported from the desktop editor.
cmake_minimum_required(VERSION 3.22.1)
project(videotbd_native C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
  add_compile_options(-O3)
endif()

include(FetchContent)

# --- whisper.cpp (same pinned release as the desktop editor) -------------------------------------------
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(CMAKE_POLICY_DEFAULT_CMP0077 NEW)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_CURL OFF CACHE BOOL "" FORCE)
set(WHISPER_SDL2 OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_CCACHE OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a")
  # Dot product and half floats: every arm64 phone core since ~2019 (Cortex-A55/A75 and later).
  set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()
FetchContent_Declare(whisper
  URL      https://github.com/ggml-org/whisper.cpp/archive/refs/tags/v1.9.5.tar.gz
  URL_HASH SHA256=ff1a9053feb509ff9d7729703355541ae9690073a6b1c40eb692c962e0dc1720)
FetchContent_MakeAvailable(whisper)

# --- RNNoise 0.2 (its release ships the trained weights in src/rnnoise_data.c) -------------------------------
FetchContent_Declare(rnnoise
  URL      https://github.com/xiph/rnnoise/releases/download/v0.2/rnnoise-0.2.tar.gz
  URL_HASH SHA256=90fce4b00b9ff24c08dbfe31b82ffd43bae383d85c5535676d28b0a2b11c0d37)
FetchContent_GetProperties(rnnoise)
if(NOT rnnoise_POPULATED)
  FetchContent_Populate(rnnoise)
endif()
set(RNN ${rnnoise_SOURCE_DIR}/src)
add_library(rnnoise STATIC
  ${RNN}/denoise.c ${RNN}/rnn.c ${RNN}/pitch.c ${RNN}/kiss_fft.c ${RNN}/celt_lpc.c ${RNN}/nnet.c
  ${RNN}/nnet_default.c ${RNN}/parse_lpcnet_weights.c ${RNN}/rnnoise_data.c ${RNN}/rnnoise_tables.c)
target_include_directories(rnnoise PUBLIC ${rnnoise_SOURCE_DIR}/include PRIVATE ${RNN} ${CMAKE_CURRENT_SOURCE_DIR}/compat)
target_compile_options(rnnoise PRIVATE -O3 -w)
target_link_libraries(rnnoise PRIVATE m)

# --- Our code ------------------------------------------------------------------------------------------------
add_library(videotbd_native SHARED
  jni.cpp AudioCleaner.cpp Resampler.cpp VoiceFx.cpp Beats.cpp SpeechToText.cpp
  ported/AudioRepair.cpp ported/Loudness.cpp)
target_include_directories(videotbd_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_link_libraries(videotbd_native PRIVATE whisper rnnoise log m)
# 16 KB page alignment (required for new apps on Android 15+ devices with 16 KB pages).
target_link_options(videotbd_native PRIVATE "-Wl,-z,max-page-size=16384")
