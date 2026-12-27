cmake_minimum_required(VERSION 3.31.6)
project(quil_llm LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED TRUE)

# llama.cpp (fontes em native/llama.cpp, ver ORIGEM.txt). As opções vêm do Gradle.
# Em 32 bits não há variantes por geração de processador (o "ALL_VARIANTS" do ggml só conhece ARM64 e x86_64):
# uma biblioteca de CPU com a base da arquitetura (ARMv7 com NEON; x86 com o mínimo do Android).
if (ANDROID_ABI STREQUAL "armeabi-v7a" OR ANDROID_ABI STREQUAL "x86")
    set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
endif ()

# V5 Fase 2 (LLM acelerado): backend Vulkan do llama.cpp nos 64 bits. Exige native/vulkan-tools (gerador de shaders,
# tools/vulkan/preparar_llama_vulkan.ps1), native/vulkan-headers (vulkan.hpp) e native/spirv-headers. Sem eles, só CPU.
set(QUIL_NATIVE ${CMAKE_CURRENT_LIST_DIR}/../../../../native)
if (CMAKE_HOST_SYSTEM_NAME STREQUAL "Windows")
    set(QUIL_VK_GEN ${QUIL_NATIVE}/vulkan-tools/vulkan-shaders-gen.exe)
    set(QUIL_GLSLC ${ANDROID_NDK}/shader-tools/windows-x86_64/glslc.exe)
else ()
    set(QUIL_VK_GEN ${QUIL_NATIVE}/vulkan-tools/vulkan-shaders-gen)
    set(QUIL_GLSLC ${ANDROID_NDK}/shader-tools/${CMAKE_HOST_SYSTEM_NAME}-x86_64/glslc)
endif ()
if ((ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64") AND EXISTS ${QUIL_VK_GEN} AND EXISTS ${QUIL_NATIVE}/vulkan-headers/include/vulkan/vulkan.hpp)
    # O ggml-vulkan chama vkGetPhysicalDeviceFeatures2 (Vulkan 1.1) direto: a libvulkan.so do Android só exporta isso a
    # partir da API 28. Esta biblioteca é aberta por dlopen só quando o app pede GPU; num Android 8 o dlopen falha e o
    # Quil responde "GPU indisponível" (o modo CPU não depende dela).
    set(QUIL_LIBVULKAN ${CMAKE_SYSROOT}/usr/lib/${CMAKE_LIBRARY_ARCHITECTURE}/28/libvulkan.so)
    if (NOT EXISTS ${QUIL_LIBVULKAN})
        message(FATAL_ERROR "libvulkan.so da API 28 não encontrada: ${QUIL_LIBVULKAN}")
    endif ()
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
    set(GGML_VULKAN_SHADERS_GEN_EXE ${QUIL_VK_GEN} CACHE FILEPATH "" FORCE)
    set(Vulkan_INCLUDE_DIR ${QUIL_NATIVE}/vulkan-headers/include CACHE PATH "" FORCE)
    set(Vulkan_LIBRARY ${QUIL_LIBVULKAN} CACHE FILEPATH "" FORCE)
    set(Vulkan_GLSLC_EXECUTABLE ${QUIL_GLSLC} CACHE FILEPATH "" FORCE)
    set(SPIRV-Headers_DIR ${QUIL_NATIVE}/spirv-headers/cmake CACHE PATH "" FORCE)
    set(QUIL_LLM_VULKAN ON)
else ()
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
endif ()
add_subdirectory(${CMAKE_CURRENT_LIST_DIR}/../../../../native/llama.cpp llama-build)
if (QUIL_LLM_VULKAN)
    # Nome próprio: o carregador automático do ggml (libggml-*.so) não o pega; o Quil só o carrega quando o app pede GPU.
    set_target_properties(ggml-vulkan PROPERTIES OUTPUT_NAME "quilggmlvk")
endif ()

add_library(quil_llm SHARED quil_llm.cpp)
target_include_directories(quil_llm PRIVATE
        ${CMAKE_CURRENT_LIST_DIR}/../../../../native/llama.cpp/include
        ${CMAKE_CURRENT_LIST_DIR}/../../../../native/llama.cpp/ggml/include)
target_link_libraries(quil_llm PRIVATE llama ggml log)

# Inicia programas com descritores extras (processos isolados do shell e do Python).
add_library(quilspawn SHARED quil_spawn.c)

# V5 §14: Vulkan Compute (carregado só no processo isolado da GPU). GLSL -> SPIR-V com o shaderc do NDK, compilado por
# tools/vulkan/preparar_shaderc.ps1 em native/shaderc (sem ele, só SPIR-V pronto).
add_library(quilvk SHARED quil_vk.c)
target_link_libraries(quilvk PRIVATE vulkan log)
set(QUIL_SHADERC_DIR ${CMAKE_CURRENT_LIST_DIR}/../../../../native/shaderc)
if (EXISTS ${QUIL_SHADERC_DIR}/libs/${ANDROID_ABI}/libshaderc_combined.a)
    add_library(shaderc_combined STATIC IMPORTED)
    set_target_properties(shaderc_combined PROPERTIES IMPORTED_LOCATION ${QUIL_SHADERC_DIR}/libs/${ANDROID_ABI}/libshaderc_combined.a)
    target_include_directories(quilvk PRIVATE ${QUIL_SHADERC_DIR}/include)
    target_compile_definitions(quilvk PRIVATE QUIL_SHADERC=1)
    target_link_libraries(quilvk PRIVATE shaderc_combined)
    set_target_properties(quilvk PROPERTIES LINKER_LANGUAGE CXX)
endif ()

# V5 §12/§15: OpenCL do fabricante e NNAPI, ambos por dlopen (cabeçalhos Khronos em native/opencl; sem ligar a nenhuma
# biblioteca do aparelho). Também só no processo isolado da GPU.
add_library(quilaccel SHARED quil_accel.c)
target_include_directories(quilaccel PRIVATE ${CMAKE_CURRENT_LIST_DIR}/../../../../native/opencl)
target_link_libraries(quilaccel PRIVATE dl log m)

# CPython nativo (pacotes oficiais de python.org, só 64 bits): o lançador vai no APK como libquilpython.so, ao lado das
# bibliotecas preparadas por tools/python/preparar.py em src/main/jniLibsPython/<abi>/.
if (ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    set(QUIL_PY_LIBS ${CMAKE_CURRENT_LIST_DIR}/../jniLibsPython/${ANDROID_ABI})
    add_library(python314 SHARED IMPORTED)
    set_target_properties(python314 PROPERTIES IMPORTED_LOCATION ${QUIL_PY_LIBS}/libpython3.14.so)
    add_executable(quilpython quil_python.c)
    target_include_directories(quilpython PRIVATE
            ${CMAKE_CURRENT_LIST_DIR}/../../../../native/python/${ANDROID_ABI}/include/python3.14)
    target_link_libraries(quilpython PRIVATE python314)
    # O AGP empacota os .so da pasta de bibliotecas do CMake: o executável vai para lá com nome de biblioteca.
    set_target_properties(quilpython PROPERTIES
            OUTPUT_NAME "libquilpython.so" SUFFIX ""
            RUNTIME_OUTPUT_DIRECTORY ${CMAKE_LIBRARY_OUTPUT_DIRECTORY})
endif ()
