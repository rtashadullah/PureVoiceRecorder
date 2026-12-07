cmake_minimum_required(VERSION 3.22.1)
project(purevoice_engine LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# ---- Oboe (Prefab) ----
find_package(oboe REQUIRED CONFIG)

# ---- RNNoise ----
# Expect Xiph RNNoise sources cloned into ${CMAKE_CURRENT_SOURCE_DIR}/rnnoise
# Supported layout:
#   rnnoise/include/rnnoise.h
#   rnnoise/src/*.c
set(RNNOISE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/rnnoise)
set(RNNOISE_SRC_DIR ${RNNOISE_DIR}/src)
set(RNNOISE_INCLUDE_DIR ${RNNOISE_DIR}/include)

if(NOT EXISTS "${RNNOISE_INCLUDE_DIR}/rnnoise.h")
    message(FATAL_ERROR
        "RNNoise header not found: ${RNNOISE_INCLUDE_DIR}/rnnoise.h\n"
        "Clone Xiph RNNoise into app/src/main/cpp/rnnoise.\n"
        "Example:\n"
        "  git clone --depth 1 https://github.com/xiph/rnnoise.git app/src/main/cpp/rnnoise")
endif()

# RNNoise library sources (from upstream Makefile.am RNNOISE_SOURCES).
# rnnoise_data.c/h are generated/downloaded by rnnoise/download_model.sh.
# We also accept a copy in app/src/main/cpp/ (checked into this repo) so CI builds work
# without running the download script inside the rnnoise checkout.
set(_RNNOISE_DATA_C "${RNNOISE_SRC_DIR}/rnnoise_data.c")
set(_RNNOISE_DATA_H "${RNNOISE_SRC_DIR}/rnnoise_data.h")
if(NOT EXISTS "${_RNNOISE_DATA_C}")
    if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/rnnoise_data.c")
        set(_RNNOISE_DATA_C "${CMAKE_CURRENT_SOURCE_DIR}/rnnoise_data.c")
    endif()
endif()
if(NOT EXISTS "${_RNNOISE_DATA_H}")
    if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/rnnoise_data.h")
        set(_RNNOISE_DATA_H "${CMAKE_CURRENT_SOURCE_DIR}/rnnoise_data.h")
    endif()
endif()

set(RNNOISE_SOURCES
    ${RNNOISE_SRC_DIR}/denoise.c
    ${RNNOISE_SRC_DIR}/rnn.c
    ${RNNOISE_SRC_DIR}/pitch.c
    ${RNNOISE_SRC_DIR}/kiss_fft.c
    ${RNNOISE_SRC_DIR}/celt_lpc.c
    ${RNNOISE_SRC_DIR}/nnet.c
    ${RNNOISE_SRC_DIR}/nnet_default.c
    ${RNNOISE_SRC_DIR}/parse_lpcnet_weights.c
    ${_RNNOISE_DATA_C}
    ${RNNOISE_SRC_DIR}/rnnoise_tables.c
)

foreach(_src IN LISTS RNNOISE_SOURCES)
    if(NOT EXISTS "${_src}")
        message(FATAL_ERROR "RNNoise source not found: ${_src}\nMake sure you cloned Xiph RNNoise into app/src/main/cpp/rnnoise and ran ./download_model.sh (or keep rnnoise_data.c/h in app/src/main/cpp/).")
    endif()
endforeach()
if(NOT EXISTS "${_RNNOISE_DATA_H}")
    message(FATAL_ERROR "RNNoise header not found: ${_RNNOISE_DATA_H}")
endif()

message(STATUS "RNNoise sources: ${RNNOISE_SOURCES}")

add_library(rnnoise STATIC ${RNNOISE_SOURCES})
target_include_directories(rnnoise PUBLIC
    ${RNNOISE_INCLUDE_DIR}
    ${RNNOISE_SRC_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}
)
target_compile_options(rnnoise PRIVATE -O3 -fPIC -Wno-unused-function -Wno-unused-parameter)
if(ANDROID)
    target_compile_definitions(rnnoise PRIVATE -DANDROID)
endif()

# ---- Engine ----
add_library(purevoice_engine SHARED
    native-lib.cpp
    AudioEngine.cpp
    WavFileWriter.cpp
)

target_include_directories(purevoice_engine PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${RNNOISE_INCLUDE_DIR}
)

target_compile_definitions(purevoice_engine PRIVATE
    -DANDROID
)

target_compile_options(purevoice_engine PRIVATE
    -Wall
    -Wextra
    -Werror=return-type
    -O2
)

find_library(log-lib log)

target_link_libraries(purevoice_engine
    oboe::oboe
    rnnoise
    ${log-lib}
    android
)
