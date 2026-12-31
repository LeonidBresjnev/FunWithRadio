cmake_minimum_required(VERSION 3.20)
project(radio_native LANGUAGES C CXX)

find_package(JNI REQUIRED)

set(WELLE_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/welle.io")
set(WELLE_BACKEND_SOURCES
    ${WELLE_ROOT}/src/backend/dab-audio.cpp
    ${WELLE_ROOT}/src/backend/decoder_adapter.cpp
    ${WELLE_ROOT}/src/backend/dabplus_decoder.cpp
    ${WELLE_ROOT}/src/backend/charsets.cpp
    ${WELLE_ROOT}/src/backend/dab-constants.cpp
    ${WELLE_ROOT}/src/backend/mot_manager.cpp
    ${WELLE_ROOT}/src/backend/pad_decoder.cpp
    ${WELLE_ROOT}/src/backend/eep-protection.cpp
    ${WELLE_ROOT}/src/backend/fib-processor.cpp
    ${WELLE_ROOT}/src/backend/fic-handler.cpp
    ${WELLE_ROOT}/src/backend/msc-handler.cpp
    ${WELLE_ROOT}/src/backend/freq-interleaver.cpp
    ${WELLE_ROOT}/src/backend/ofdm-decoder.cpp
    ${WELLE_ROOT}/src/backend/ofdm-processor.cpp
    ${WELLE_ROOT}/src/backend/phasereference.cpp
    ${WELLE_ROOT}/src/backend/phasetable.cpp
    ${WELLE_ROOT}/src/backend/tii-decoder.cpp
    ${WELLE_ROOT}/src/backend/protTables.cpp
    ${WELLE_ROOT}/src/backend/radio-receiver.cpp
    ${WELLE_ROOT}/src/backend/tools.cpp
    ${WELLE_ROOT}/src/backend/uep-protection.cpp
    ${WELLE_ROOT}/src/backend/viterbi.cpp
    ${WELLE_ROOT}/src/various/Socket.cpp
    ${WELLE_ROOT}/src/various/Xtan2.cpp
    ${WELLE_ROOT}/src/various/channels.cpp
    ${WELLE_ROOT}/src/various/fft.cpp
    ${WELLE_ROOT}/src/various/profiling.cpp
    ${WELLE_ROOT}/src/various/wavfile.c
    ${WELLE_ROOT}/src/libs/fec/decode_rs_char.c
    ${WELLE_ROOT}/src/libs/fec/encode_rs_char.c
    ${WELLE_ROOT}/src/libs/fec/init_rs_char.c
)

set(WELLE_FAAD_SOURCES
    ${WELLE_ROOT}/src/libs/faad2/libfaad/bits.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/cfft.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/common.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/decoder.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/drc.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/drm_dec.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/error.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/filtbank.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/hcr.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/huffman.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/ic_predict.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/is.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/lt_predict.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/mdct.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/mp4.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/ms.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/output.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/pns.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/ps_dec.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/ps_syntax.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/pulse.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/rvlc.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/sbr_dct.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/sbr_dec.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/sbr_e_nf.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/sbr_fbt.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/sbr_hfadj.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/sbr_hfgen.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/sbr_huff.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/sbr_qmf.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/sbr_syntax.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/sbr_tf_grid.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/specrec.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/ssr.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/ssr_fb.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/ssr_ipqf.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/syntax.c
    ${WELLE_ROOT}/src/libs/faad2/libfaad/tns.c
)

add_library(welle_dab_core STATIC
    ${WELLE_BACKEND_SOURCES}
    ${WELLE_FAAD_SOURCES}
    ${WELLE_ROOT}/src/libs/kiss_fft/kiss_fft.c
)
target_compile_features(welle_dab_core PRIVATE cxx_std_17)
target_compile_definitions(welle_dab_core PRIVATE KISSFFT HAVE_CONFIG_H DABLIN_AAC_FAAD2 WELLE_DABPLUS_ONLY OPT_GENERIC _CRT_SECURE_NO_WARNINGS _USE_MATH_DEFINES)
if (MSVC)
    target_compile_options(welle_dab_core PRIVATE /FIiso646.h)
endif()
target_include_directories(welle_dab_core PRIVATE
    ${WELLE_ROOT}/src
    ${WELLE_ROOT}/src/backend
    ${WELLE_ROOT}/src/various
    ${WELLE_ROOT}/src/input
    ${WELLE_ROOT}/src/libs/fec
    ${WELLE_ROOT}/src/libs/kiss_fft
    ${WELLE_ROOT}/src/libs/faad2
    ${WELLE_ROOT}/src/libs/faad2/include
    ${WELLE_ROOT}/src/libs/faad2/libfaad
    ${WELLE_ROOT}/src/libs/faad2/libfaad/codebook
)

add_executable(rds_test EXCLUDE_FROM_ALL tests/RdsTest.cpp src/RdsDecoder.cpp)
target_include_directories(rds_test PRIVATE src)
target_compile_features(rds_test PRIVATE cxx_std_17)

add_executable(ais_test EXCLUDE_FROM_ALL tests/AisTest.cpp)
target_include_directories(ais_test PRIVATE src)
target_compile_features(ais_test PRIVATE cxx_std_17)

add_library(radio_native SHARED
    src/JniBridge.cpp
    src/RdsDecoder.cpp
    src/RtlSdrDevice.cpp
    src/RadioReceiver.cpp
    src/WelleDabDevice.cpp
)

target_compile_features(radio_native PRIVATE cxx_std_17)
target_compile_definitions(radio_native PRIVATE KISSFFT _USE_MATH_DEFINES)
if (MSVC)
    target_compile_options(radio_native PRIVATE /FIiso646.h)
endif()
target_include_directories(radio_native PRIVATE
    ${JNI_INCLUDE_DIRS}
    src
    ${WELLE_ROOT}/src
    ${WELLE_ROOT}/src/backend
    ${WELLE_ROOT}/src/various
    ${WELLE_ROOT}/src/input
    ${WELLE_ROOT}/src/libs/fec
    ${WELLE_ROOT}/src/libs/kiss_fft
    ${WELLE_ROOT}/src/libs/faad2
    ${WELLE_ROOT}/src/libs/faad2/include
)
target_link_libraries(radio_native PRIVATE welle_dab_core)
if (WIN32)
    target_link_libraries(radio_native PRIVATE kernel32 winmm)
endif()

set(NATIVE_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/bin")
set_target_properties(radio_native PROPERTIES
    RUNTIME_OUTPUT_DIRECTORY "${NATIVE_OUTPUT_DIRECTORY}"
    RUNTIME_OUTPUT_DIRECTORY_DEBUG "${NATIVE_OUTPUT_DIRECTORY}"
    RUNTIME_OUTPUT_DIRECTORY_RELEASE "${NATIVE_OUTPUT_DIRECTORY}"
    RUNTIME_OUTPUT_DIRECTORY_RELWITHDEBINFO "${NATIVE_OUTPUT_DIRECTORY}"
    RUNTIME_OUTPUT_DIRECTORY_MINSIZEREL "${NATIVE_OUTPUT_DIRECTORY}"
)