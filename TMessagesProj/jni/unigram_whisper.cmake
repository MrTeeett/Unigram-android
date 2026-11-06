function(unigram_add_whisper)
    set(CMAKE_POLICY_DEFAULT_CMP0077 NEW)
    set(CMAKE_POLICY_DEFAULT_CMP0126 NEW)
    string(REGEX REPLACE "-flto(=[^ ]+)?" "" CMAKE_C_FLAGS "${CMAKE_C_FLAGS}")
    string(REGEX REPLACE "-flto(=[^ ]+)?" "" CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS}")
    set(BUILD_SHARED_LIBS OFF)
    set(CMAKE_POSITION_INDEPENDENT_CODE ON)
    # Optimize Whisper and GGML kernels in Debug, not just the JNI wrapper.
    # Function scope keeps Telegram's other native libraries unchanged.
    foreach(language IN ITEMS C CXX)
        string(APPEND CMAKE_${language}_FLAGS_DEBUG " -O3")
    endforeach()
    foreach(option IN ITEMS
        WHISPER_BUILD_IS_DEV WHISPER_BUILD_TESTS WHISPER_BUILD_EXAMPLES
        WHISPER_BUILD_SERVER WHISPER_CURL WHISPER_COREML WHISPER_OPENVINO
        WHISPER_ALL_WARNINGS WHISPER_ALL_WARNINGS_3RD_PARTY
        GGML_BUILD_TESTS GGML_BUILD_EXAMPLES GGML_OPENMP GGML_NATIVE GGML_LTO
        GGML_BACKEND_DL GGML_RPC GGML_CPU_KLEIDIAI GGML_ACCELERATE GGML_BLAS
        GGML_CUDA GGML_VULKAN GGML_OPENCL GGML_METAL
        GGML_AVX GGML_AVX2 GGML_FMA GGML_F16C GGML_AVX512)
        set(${option} OFF)
    endforeach()
    message(STATUS "Unigram Whisper: CPU only")
    set(GGML_CPU ON)
    if (ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_CPU_ARM_ARCH "armv8-a")
    endif()
    add_subdirectory(third_party/whisper.cpp whisper-build EXCLUDE_FROM_ALL)
endfunction()
unigram_add_whisper()
include(${CMAKE_CURRENT_LIST_DIR}/../../.fork/transcription/unigram_gguf.cmake)

add_library(unigram_whisper SHARED whisper_jni.cpp)
target_compile_features(unigram_whisper PRIVATE cxx_std_17)
target_compile_options(unigram_whisper PRIVATE -O3 -fvisibility=hidden -fvisibility-inlines-hidden)
target_link_options(unigram_whisper PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384" "-Wl,--exclude-libs,ALL")
target_link_libraries(unigram_whisper PRIVATE whisper log android)
target_link_libraries(unigram_whisper PRIVATE unigram_gguf)
