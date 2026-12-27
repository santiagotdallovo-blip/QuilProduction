# Configuração mínima para find_package(SPIRV-Headers CONFIG) do ggml-vulkan (o Quil usa só os cabeçalhos).
# Cabeçalhos: KhronosGroup/SPIRV-Headers vulkan-sdk-1.4.363.0 (licença em ../LICENSE).
if (NOT TARGET SPIRV-Headers::SPIRV-Headers)
    add_library(SPIRV-Headers::SPIRV-Headers INTERFACE IMPORTED)
    set_target_properties(SPIRV-Headers::SPIRV-Headers PROPERTIES
        INTERFACE_INCLUDE_DIRECTORIES "${CMAKE_CURRENT_LIST_DIR}/../include")
endif ()
set(SPIRV-Headers_FOUND TRUE)
