cmake_minimum_required(VERSION 3.22.1)
project(purevoice_engine LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# ---- Oboe (Prefab) ----
find_package(oboe REQUIRED CONFIG)

# ---- RNNoise ----
# Expect Xiph RNNoise sources cloned into ${CMAKE_CURRENT_SOURCE_DIR}/rnnoise
# Supported layouts:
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

# Collect RNNoise C sources, excluding the demo program.
file(GLOB RNNOISE_SOURCES "${RNNOISE_SRC_DIR}/*.c")
if(RNNOISE_SOURCES)
    list(FILTER RNNOISE_SOURCES EXCLUDE REGEX ".*rnnoise_demo\\.c$")
endif()

if(NOT RNNOISE_SOURCES)
    message(FATAL_ERROR
        "No RNNoise .c sources found in ${RNNOISE_SRC_DIR}.\n"
        "Clone Xiph RNNoise into app/src/main/cpp/rnnoise.")
endif()

message(STATUS "RNNoise sources: ${RNNOISE_SOURCES}")

add_library(rnnoise STATIC ${RNNOISE_SOURCES})
target_include_directories(rnnoise PUBLIC
    ${RNNOISE_INCLUDE_DIR}
    ${RNNOISE_SRC_DIR}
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
