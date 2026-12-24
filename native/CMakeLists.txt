cmake_minimum_required(VERSION 3.24)
project(adnet_native VERSION 0.1.1 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_EXPORT_COMPILE_COMMANDS ON)

if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE RelWithDebInfo CACHE STRING "" FORCE)
endif()

option(ADNET_TESTS "Build the tests; they need GoogleTest" ON)
option(ADNET_BENCH "Build the micro benchmark; it needs Google Benchmark" OFF)
set(ADNET_SANITIZE "" CACHE STRING "Sanitizers for every target, for example address,undefined or thread")

add_library(warnings INTERFACE)
target_compile_options(warnings INTERFACE -Wall -Wextra -Wpedantic -Wconversion -Wshadow -Wold-style-cast -Werror)

if(ADNET_SANITIZE)
    add_compile_options(-fsanitize=${ADNET_SANITIZE} -fno-sanitize-recover=all -fno-omit-frame-pointer)
    add_link_options(-fsanitize=${ADNET_SANITIZE})
endif()

# --- adscore: scores campaigns for the ad server, which calls it from Java. See include/adscore/adscore.h.
add_library(adscore SHARED src/adscore.cpp src/score_scalar.cpp)
target_include_directories(adscore PUBLIC include PRIVATE src)
target_link_libraries(adscore PRIVATE warnings)
set_target_properties(adscore PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)
if(CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64|AMD64")
    # Only this file is built for newer processors. Whether it is used is decided when the library is loaded.
    target_sources(adscore PRIVATE src/score_avx2.cpp)
    set_source_files_properties(src/score_avx2.cpp PROPERTIES COMPILE_OPTIONS "-mavx2;-mfma")
    target_compile_definitions(adscore PRIVATE ADSCORE_X86)
endif()

# --- adtrain: learns the click model from views and clicks.
add_library(train STATIC adtrain/ftrl.cpp adtrain/metrics.cpp adtrain/model_file.cpp adtrain/samples.cpp adtrain/training.cpp)
target_include_directories(train PUBLIC include adtrain)
target_link_libraries(train PRIVATE warnings)
add_executable(adtrain adtrain/main.cpp)
target_link_libraries(adtrain PRIVATE train warnings)
target_compile_definitions(adtrain PRIVATE ADNET_VERSION="${PROJECT_VERSION}")

# --- adstorm: sends requests at a fixed rate and measures how long the answers take.
find_package(Threads REQUIRED)
add_library(storm STATIC adstorm/histogram.cpp adstorm/storm.cpp)
target_include_directories(storm PUBLIC adstorm)
target_link_libraries(storm PUBLIC Threads::Threads PRIVATE warnings)
add_executable(adstorm adstorm/main.cpp)
target_link_libraries(adstorm PRIVATE storm warnings)
target_compile_definitions(adstorm PRIVATE ADNET_VERSION="${PROJECT_VERSION}")

if(ADNET_TESTS)
    enable_testing()
    find_package(GTest REQUIRED)
    include(GoogleTest)
    add_executable(native_tests
        tests/features_test.cpp tests/score_test.cpp tests/training_test.cpp tests/histogram_test.cpp tests/storm_test.cpp)
    # The tests reach behind the C interface, to run every variant this processor can run and not only the chosen one.
    target_sources(native_tests PRIVATE src/adscore.cpp src/score_scalar.cpp)
    if(CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64|AMD64")
        target_sources(native_tests PRIVATE src/score_avx2.cpp)
        target_compile_definitions(native_tests PRIVATE ADSCORE_X86)
    endif()
    target_include_directories(native_tests PRIVATE include src)
    target_link_libraries(native_tests PRIVATE train storm warnings GTest::gtest_main)
    gtest_discover_tests(native_tests)
endif()

if(ADNET_BENCH)
    find_package(benchmark REQUIRED)
    add_executable(score_bench bench/score_bench.cpp src/score_scalar.cpp)
    if(CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64|AMD64")
        target_sources(score_bench PRIVATE src/score_avx2.cpp)
        target_compile_definitions(score_bench PRIVATE ADSCORE_X86)
    endif()
    target_include_directories(score_bench PRIVATE include src)
    target_link_libraries(score_bench PRIVATE warnings benchmark::benchmark_main)
endif()
