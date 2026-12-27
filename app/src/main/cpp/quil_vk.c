/*
 * Vulkan Compute do Quil (V5 §14/§17), carregado SÓ no processo isolado da GPU (GpuSandboxService): um kernel que
 * trave ou derrube o driver derruba só esse processo. Funções:
 *  - info: o que o driver Vulkan informa (dispositivos, limites, subgrupos, memória, timestamps);
 *  - compile: GLSL -> SPIR-V com o shaderc do NDK (glslang + SPIRV-Tools), alvo Vulkan 1.1;
 *  - run: SPIR-V + até 8 storage buffers (binding 0..n-1, set 0) + push constants (até 128 bytes) -> dispatch, com
 *    tempo total e, se o driver der timestamps na fila de compute, tempo medido na GPU.
 * Nada aqui é simulado: se o aparelho não tem Vulkan ou a fila de compute, a resposta diz isso.
 */
#include <jni.h>
#include <string.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <time.h>
#include <vulkan/vulkan.h>
#ifdef QUIL_SHADERC
#include <shaderc/shaderc.h>
#endif

#define MAX_BUFFERS 8
#define MAX_PUSH 128

static VkInstance g_instance = VK_NULL_HANDLE;
static VkPhysicalDevice g_phys = VK_NULL_HANDLE;
static VkDevice g_device = VK_NULL_HANDLE;
static VkQueue g_queue = VK_NULL_HANDLE;
static uint32_t g_family = 0;
static uint32_t g_ts_bits = 0;
static float g_ts_period = 0;
static char g_error[512];

static double now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000.0 + t.tv_nsec / 1e6;
}

static const char *type_name(VkPhysicalDeviceType t) {
    switch (t) {
        case VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU: return "integrated-gpu";
        case VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU: return "discrete-gpu";
        case VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU: return "virtual-gpu";
        case VK_PHYSICAL_DEVICE_TYPE_CPU: return "cpu";
        default: return "other";
    }
}

/* Cria instância e dispositivo uma vez por processo. 0 = ok. */
static int ensure_device(void) {
    if (g_device) return 0;
    uint32_t api = VK_API_VERSION_1_0;
    PFN_vkEnumerateInstanceVersion eiv = (PFN_vkEnumerateInstanceVersion) vkGetInstanceProcAddr(NULL, "vkEnumerateInstanceVersion");
    if (eiv) eiv(&api);
    VkApplicationInfo app = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .pApplicationName = "Quil Production",
                             .apiVersion = api >= VK_API_VERSION_1_1 ? VK_API_VERSION_1_1 : VK_API_VERSION_1_0};
    VkInstanceCreateInfo ici = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app};
    VkResult r = vkCreateInstance(&ici, NULL, &g_instance);
    if (r != VK_SUCCESS) { snprintf(g_error, sizeof g_error, "vkCreateInstance falhou (%d): sem Vulkan neste aparelho", r); return -1; }
    uint32_t n = 0;
    vkEnumeratePhysicalDevices(g_instance, &n, NULL);
    if (n == 0) { snprintf(g_error, sizeof g_error, "nenhum dispositivo Vulkan"); return -1; }
    VkPhysicalDevice devs[8];
    if (n > 8) n = 8;
    vkEnumeratePhysicalDevices(g_instance, &n, devs);
    int best = -1, best_score = -1;
    uint32_t best_family = 0;
    for (uint32_t i = 0; i < n; i++) {
        uint32_t qn = 0;
        vkGetPhysicalDeviceQueueFamilyProperties(devs[i], &qn, NULL);
        VkQueueFamilyProperties qf[16];
        if (qn > 16) qn = 16;
        vkGetPhysicalDeviceQueueFamilyProperties(devs[i], &qn, qf);
        for (uint32_t q = 0; q < qn; q++) {
            if (!(qf[q].queueFlags & VK_QUEUE_COMPUTE_BIT)) continue;
            VkPhysicalDeviceProperties p;
            vkGetPhysicalDeviceProperties(devs[i], &p);
            int score = p.deviceType == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU ? 4 : p.deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU ? 3
                      : p.deviceType == VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU ? 2 : 1;
            if (score > best_score) { best = (int) i; best_score = score; best_family = q; g_ts_bits = qf[q].timestampValidBits; }
            break;
        }
    }
    if (best < 0) { snprintf(g_error, sizeof g_error, "nenhum dispositivo Vulkan com fila de compute"); return -1; }
    g_phys = devs[best];
    g_family = best_family;
    VkPhysicalDeviceProperties props;
    vkGetPhysicalDeviceProperties(g_phys, &props);
    g_ts_period = props.limits.timestampPeriod;
    float prio = 1.0f;
    VkDeviceQueueCreateInfo qci = {.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = g_family, .queueCount = 1, .pQueuePriorities = &prio};
    VkDeviceCreateInfo dci = {.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1, .pQueueCreateInfos = &qci};
    r = vkCreateDevice(g_phys, &dci, NULL, &g_device);
    if (r != VK_SUCCESS) { snprintf(g_error, sizeof g_error, "vkCreateDevice falhou (%d)", r); g_device = VK_NULL_HANDLE; return -1; }
    vkGetDeviceQueue(g_device, g_family, 0, &g_queue);
    return 0;
}

/* Texto JSON seguro (escapa aspas, barras e controles). */
static void json_str(char *out, size_t cap, const char *s) {
    size_t o = 0;
    if (cap < 3) return;
    out[o++] = '"';
    for (; *s && o + 7 < cap; s++) {
        unsigned char c = (unsigned char) *s;
        if (c == '"' || c == '\\') { out[o++] = '\\'; out[o++] = (char) c; }
        else if (c < 0x20) o += (size_t) snprintf(out + o, cap - o, "\\u%04x", c);
        else out[o++] = (char) c;
    }
    out[o++] = '"';
    out[o] = 0;
}

JNIEXPORT jstring JNICALL
Java_com_santiovox_quilproduction_runtime_VulkanNative_info(JNIEnv *env, jclass cls) {
    (void) cls;
    static char buf[16384];
    if (ensure_device() != 0) {
        char e[600];
        json_str(e, sizeof e, g_error);
        snprintf(buf, sizeof buf, "{\"available\":false,\"reason\":%s}", e);
        return (*env)->NewStringUTF(env, buf);
    }
    uint32_t inst = VK_API_VERSION_1_0;
    PFN_vkEnumerateInstanceVersion eiv = (PFN_vkEnumerateInstanceVersion) vkGetInstanceProcAddr(NULL, "vkEnumerateInstanceVersion");
    if (eiv) eiv(&inst);
    VkPhysicalDeviceProperties p;
    vkGetPhysicalDeviceProperties(g_phys, &p);
    uint32_t subgroup = 0, subgroupOps = 0;
    if (p.apiVersion >= VK_API_VERSION_1_1) {
        VkPhysicalDeviceSubgroupProperties sg = {.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES};
        VkPhysicalDeviceProperties2 p2 = {.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2, .pNext = &sg};
        PFN_vkGetPhysicalDeviceProperties2 gp2 = (PFN_vkGetPhysicalDeviceProperties2) vkGetInstanceProcAddr(g_instance, "vkGetPhysicalDeviceProperties2");
        if (gp2) { gp2(g_phys, &p2); subgroup = sg.subgroupSize; subgroupOps = sg.supportedOperations; }
    }
    VkPhysicalDeviceMemoryProperties mem;
    vkGetPhysicalDeviceMemoryProperties(g_phys, &mem);
    char heaps[1024] = "";
    size_t ho = 0;
    for (uint32_t i = 0; i < mem.memoryHeapCount && ho < sizeof heaps - 80; i++) {
        ho += (size_t) snprintf(heaps + ho, sizeof heaps - ho, "%s{\"bytes\":%llu,\"deviceLocal\":%s}", i ? "," : "",
                                (unsigned long long) mem.memoryHeaps[i].size, (mem.memoryHeaps[i].flags & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) ? "true" : "false");
    }
    char name[600];
    json_str(name, sizeof name, p.deviceName);
    const VkPhysicalDeviceLimits *l = &p.limits;
    snprintf(buf, sizeof buf,
             "{\"available\":true,\"api\":\"Vulkan compute\",\"instanceVersion\":\"%u.%u.%u\",\"device\":%s,\"deviceType\":\"%s\","
             "\"apiVersion\":\"%u.%u.%u\",\"driverVersion\":%u,\"vendorId\":%u,\"deviceId\":%u,"
             "\"maxWorkGroupCount\":[%u,%u,%u],\"maxWorkGroupSize\":[%u,%u,%u],\"maxInvocations\":%u,"
             "\"maxStorageBufferRange\":%u,\"maxPushConstantsBytes\":%u,\"maxSharedMemoryBytes\":%u,"
             "\"subgroupSize\":%u,\"subgroupOperations\":%u,\"timestampBits\":%u,\"timestampPeriodNs\":%.4f,\"memoryHeaps\":[%s],\"queueFamily\":%u}",
             VK_VERSION_MAJOR(inst), VK_VERSION_MINOR(inst), VK_VERSION_PATCH(inst), name, type_name(p.deviceType),
             VK_VERSION_MAJOR(p.apiVersion), VK_VERSION_MINOR(p.apiVersion), VK_VERSION_PATCH(p.apiVersion), p.driverVersion, p.vendorID, p.deviceID,
             l->maxComputeWorkGroupCount[0], l->maxComputeWorkGroupCount[1], l->maxComputeWorkGroupCount[2],
             l->maxComputeWorkGroupSize[0], l->maxComputeWorkGroupSize[1], l->maxComputeWorkGroupSize[2], l->maxComputeWorkGroupInvocations,
             l->maxStorageBufferRange, l->maxPushConstantsSize, l->maxComputeSharedMemorySize,
             subgroup, subgroupOps, g_ts_bits, l->timestampPeriod, heaps, g_family);
    return (*env)->NewStringUTF(env, buf);
}

/* GLSL -> SPIR-V. Devolve os bytes, ou null com a mensagem do compilador em errorOut[0]. */
JNIEXPORT jbyteArray JNICALL
Java_com_santiovox_quilproduction_runtime_VulkanNative_compile(JNIEnv *env, jclass cls, jstring source, jobjectArray errorOut) {
    (void) cls;
#ifdef QUIL_SHADERC
    const char *src = (*env)->GetStringUTFChars(env, source, NULL);
    shaderc_compiler_t compiler = shaderc_compiler_initialize();
    shaderc_compile_options_t opts = shaderc_compile_options_initialize();
    shaderc_compile_options_set_target_env(opts, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_1);
    shaderc_compile_options_set_optimization_level(opts, shaderc_optimization_level_performance);
    shaderc_compilation_result_t res = shaderc_compile_into_spv(compiler, src, strlen(src), shaderc_compute_shader, "kernel.comp", "main", opts);
    (*env)->ReleaseStringUTFChars(env, source, src);
    jbyteArray out = NULL;
    if (shaderc_result_get_compilation_status(res) == shaderc_compilation_status_success) {
        size_t n = shaderc_result_get_length(res);
        out = (*env)->NewByteArray(env, (jsize) n);
        (*env)->SetByteArrayRegion(env, out, 0, (jsize) n, (const jbyte *) shaderc_result_get_bytes(res));
    } else {
        (*env)->SetObjectArrayElement(env, errorOut, 0, (*env)->NewStringUTF(env, shaderc_result_get_error_message(res)));
    }
    shaderc_result_release(res);
    shaderc_compile_options_release(opts);
    shaderc_compiler_release(compiler);
    return out;
#else
    (void) source;
    (*env)->SetObjectArrayElement(env, errorOut, 0, (*env)->NewStringUTF(env, "compilador GLSL não incluído nesta build"));
    return NULL;
#endif
}

static int32_t find_memory(uint32_t bits, VkMemoryPropertyFlags want) {
    VkPhysicalDeviceMemoryProperties mp;
    vkGetPhysicalDeviceMemoryProperties(g_phys, &mp);
    for (uint32_t i = 0; i < mp.memoryTypeCount; i++)
        if ((bits & (1u << i)) && (mp.memoryTypes[i].propertyFlags & want) == want) return (int32_t) i;
    return -1;
}

/*
 * run: [inputs] tem os dados de cada buffer (ou null = zeros) e [sizes] o tamanho; [outputs] recebe a cópia dos
 * buffers com read=true (já alocados pelo Kotlin, mesmo tamanho). Devolve JSON {ok, totalMs, gpuMs|null, ...} ou
 * {error}. [timeoutMs] limita a espera pela GPU (passou: o processo é encerrado pelo lado do Quil).
 */
JNIEXPORT jstring JNICALL
Java_com_santiovox_quilproduction_runtime_VulkanNative_run(JNIEnv *env, jclass cls, jbyteArray spirv, jobjectArray inputs, jintArray sizesArr,
                                                         jobjectArray outputs, jintArray groupsArr, jbyteArray pushArr, jlong timeoutMs) {
    (void) cls;
    char buf[1024];
    if (ensure_device() != 0) {
        char e[600];
        json_str(e, sizeof e, g_error);
        snprintf(buf, sizeof buf, "{\"unsupported\":%s}", e);
        return (*env)->NewStringUTF(env, buf);
    }
    double t0 = now_ms();
    jsize codeLen = (*env)->GetArrayLength(env, spirv);
    jsize n = (*env)->GetArrayLength(env, sizesArr);
    if (codeLen < 20 || codeLen % 4 != 0 || n < 1 || n > MAX_BUFFERS) return (*env)->NewStringUTF(env, "{\"error\":\"SPIR-V ou buffers inválidos\"}");
    jbyte *code = (*env)->GetByteArrayElements(env, spirv, NULL);
    if (*(uint32_t *) code != 0x07230203u) {
        (*env)->ReleaseByteArrayElements(env, spirv, code, JNI_ABORT);
        return (*env)->NewStringUTF(env, "{\"error\":\"não é SPIR-V (número mágico)\"}");
    }
    jint sizes[MAX_BUFFERS], groups[3];
    (*env)->GetIntArrayRegion(env, sizesArr, 0, n, sizes);
    (*env)->GetIntArrayRegion(env, groupsArr, 0, 3, groups);
    jsize pushLen = pushArr ? (*env)->GetArrayLength(env, pushArr) : 0;
    if (pushLen > MAX_PUSH || pushLen % 4 != 0) {
        (*env)->ReleaseByteArrayElements(env, spirv, code, JNI_ABORT);
        return (*env)->NewStringUTF(env, "{\"error\":\"push constants: até 128 bytes, múltiplos de 4\"}");
    }
    VkPhysicalDeviceProperties props;
    vkGetPhysicalDeviceProperties(g_phys, &props);
    for (int i = 0; i < 3; i++) {
        if (groups[i] < 1 || (uint32_t) groups[i] > props.limits.maxComputeWorkGroupCount[i]) {
            (*env)->ReleaseByteArrayElements(env, spirv, code, JNI_ABORT);
            snprintf(buf, sizeof buf, "{\"error\":\"dispatch[%d] fora do limite do aparelho (1..%u)\"}", i, props.limits.maxComputeWorkGroupCount[i]);
            return (*env)->NewStringUTF(env, buf);
        }
    }

    VkResult r;
    const char *step = "";
    VkBuffer bufs[MAX_BUFFERS] = {0};
    VkDeviceMemory mems[MAX_BUFFERS] = {0};
    void *maps[MAX_BUFFERS] = {0};
    VkShaderModule shader = VK_NULL_HANDLE;
    VkDescriptorSetLayout dsl = VK_NULL_HANDLE;
    VkPipelineLayout pl = VK_NULL_HANDLE;
    VkPipeline pipe = VK_NULL_HANDLE;
    VkDescriptorPool pool = VK_NULL_HANDLE;
    VkCommandPool cpool = VK_NULL_HANDLE;
    VkFence fence = VK_NULL_HANDLE;
    VkQueryPool qp = VK_NULL_HANDLE;
    int ok = 0;
    double gpuMs = -1, submitMs = 0;

    for (int i = 0; i < n; i++) {
        step = "criar buffer";
        VkBufferCreateInfo bci = {.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = (VkDeviceSize) sizes[i], .usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,
                                  .sharingMode = VK_SHARING_MODE_EXCLUSIVE};
        if ((r = vkCreateBuffer(g_device, &bci, NULL, &bufs[i])) != VK_SUCCESS) goto fail;
        VkMemoryRequirements req;
        vkGetBufferMemoryRequirements(g_device, bufs[i], &req);
        int32_t type = find_memory(req.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        step = "memória visível ao processador";
        if (type < 0) { r = VK_ERROR_FEATURE_NOT_PRESENT; goto fail; }
        VkMemoryAllocateInfo mai = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = req.size, .memoryTypeIndex = (uint32_t) type};
        step = "alocar memória";
        if ((r = vkAllocateMemory(g_device, &mai, NULL, &mems[i])) != VK_SUCCESS) goto fail;
        vkBindBufferMemory(g_device, bufs[i], mems[i], 0);
        step = "mapear memória";
        if ((r = vkMapMemory(g_device, mems[i], 0, VK_WHOLE_SIZE, 0, &maps[i])) != VK_SUCCESS) goto fail;
        jbyteArray in = (jbyteArray) (*env)->GetObjectArrayElement(env, inputs, i);
        if (in) {
            jsize len = (*env)->GetArrayLength(env, in);
            (*env)->GetByteArrayRegion(env, in, 0, len < sizes[i] ? len : sizes[i], (jbyte *) maps[i]);
            (*env)->DeleteLocalRef(env, in);
        } else memset(maps[i], 0, (size_t) sizes[i]);
    }

    step = "módulo SPIR-V";
    VkShaderModuleCreateInfo smci = {.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, .codeSize = (size_t) codeLen, .pCode = (const uint32_t *) code};
    if ((r = vkCreateShaderModule(g_device, &smci, NULL, &shader)) != VK_SUCCESS) goto fail;
    VkDescriptorSetLayoutBinding binds[MAX_BUFFERS];
    for (int i = 0; i < n; i++)
        binds[i] = (VkDescriptorSetLayoutBinding) {.binding = (uint32_t) i, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, .descriptorCount = 1,
                                                   .stageFlags = VK_SHADER_STAGE_COMPUTE_BIT};
    VkDescriptorSetLayoutCreateInfo dslci = {.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO, .bindingCount = (uint32_t) n, .pBindings = binds};
    step = "layout dos buffers";
    if ((r = vkCreateDescriptorSetLayout(g_device, &dslci, NULL, &dsl)) != VK_SUCCESS) goto fail;
    VkPushConstantRange pcr = {.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT, .offset = 0, .size = (uint32_t) pushLen};
    VkPipelineLayoutCreateInfo plci = {.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO, .setLayoutCount = 1, .pSetLayouts = &dsl,
                                       .pushConstantRangeCount = pushLen > 0 ? 1u : 0u, .pPushConstantRanges = &pcr};
    step = "layout do pipeline";
    if ((r = vkCreatePipelineLayout(g_device, &plci, NULL, &pl)) != VK_SUCCESS) goto fail;
    VkComputePipelineCreateInfo cpci = {.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO,
                                        .stage = {.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, .stage = VK_SHADER_STAGE_COMPUTE_BIT,
                                                  .module = shader, .pName = "main"},
                                        .layout = pl};
    step = "pipeline de compute (o driver recusou o SPIR-V)";
    if ((r = vkCreateComputePipelines(g_device, VK_NULL_HANDLE, 1, &cpci, NULL, &pipe)) != VK_SUCCESS) goto fail;
    VkDescriptorPoolSize ps = {.type = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, .descriptorCount = (uint32_t) n};
    VkDescriptorPoolCreateInfo dpci = {.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO, .maxSets = 1, .poolSizeCount = 1, .pPoolSizes = &ps};
    step = "descritores";
    if ((r = vkCreateDescriptorPool(g_device, &dpci, NULL, &pool)) != VK_SUCCESS) goto fail;
    VkDescriptorSet set;
    VkDescriptorSetAllocateInfo dsai = {.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO, .descriptorPool = pool, .descriptorSetCount = 1, .pSetLayouts = &dsl};
    if ((r = vkAllocateDescriptorSets(g_device, &dsai, &set)) != VK_SUCCESS) goto fail;
    VkDescriptorBufferInfo dbi[MAX_BUFFERS];
    VkWriteDescriptorSet wds[MAX_BUFFERS];
    for (int i = 0; i < n; i++) {
        dbi[i] = (VkDescriptorBufferInfo) {.buffer = bufs[i], .offset = 0, .range = VK_WHOLE_SIZE};
        wds[i] = (VkWriteDescriptorSet) {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = set, .dstBinding = (uint32_t) i, .descriptorCount = 1,
                                         .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, .pBufferInfo = &dbi[i]};
    }
    vkUpdateDescriptorSets(g_device, (uint32_t) n, wds, 0, NULL);
    if (g_ts_bits > 0) {
        VkQueryPoolCreateInfo qpci = {.sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO, .queryType = VK_QUERY_TYPE_TIMESTAMP, .queryCount = 2};
        if (vkCreateQueryPool(g_device, &qpci, NULL, &qp) != VK_SUCCESS) qp = VK_NULL_HANDLE;
    }
    VkCommandPoolCreateInfo cpi = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .queueFamilyIndex = g_family};
    step = "comandos";
    if ((r = vkCreateCommandPool(g_device, &cpi, NULL, &cpool)) != VK_SUCCESS) goto fail;
    VkCommandBuffer cb;
    VkCommandBufferAllocateInfo cbai = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = cpool, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
                                        .commandBufferCount = 1};
    if ((r = vkAllocateCommandBuffers(g_device, &cbai, &cb)) != VK_SUCCESS) goto fail;
    VkCommandBufferBeginInfo cbbi = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
    vkBeginCommandBuffer(cb, &cbbi);
    if (qp) {
        vkCmdResetQueryPool(cb, qp, 0, 2);
        vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, qp, 0);
    }
    vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipe);
    vkCmdBindDescriptorSets(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pl, 0, 1, &set, 0, NULL);
    if (pushLen > 0) {
        jbyte *push = (*env)->GetByteArrayElements(env, pushArr, NULL);
        vkCmdPushConstants(cb, pl, VK_SHADER_STAGE_COMPUTE_BIT, 0, (uint32_t) pushLen, push);
        (*env)->ReleaseByteArrayElements(env, pushArr, push, JNI_ABORT);
    }
    vkCmdDispatch(cb, (uint32_t) groups[0], (uint32_t) groups[1], (uint32_t) groups[2]);
    if (qp) vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, qp, 1);
    VkMemoryBarrier mb = {.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT, .dstAccessMask = VK_ACCESS_HOST_READ_BIT};
    vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 1, &mb, 0, NULL, 0, NULL);
    vkEndCommandBuffer(cb);
    VkFenceCreateInfo fci = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    vkCreateFence(g_device, &fci, NULL, &fence);
    VkSubmitInfo si = {.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &cb};
    double ts = now_ms();
    step = "enviar à GPU";
    if ((r = vkQueueSubmit(g_queue, 1, &si, fence)) != VK_SUCCESS) goto fail;
    step = "esperar a GPU";
    r = vkWaitForFences(g_device, 1, &fence, VK_TRUE, (uint64_t) timeoutMs * 1000000ull);
    if (r == VK_TIMEOUT) {
        /* A GPU AINDA está executando: destruir fila, buffers ou memória agora é comportamento indefinido (pode
         * derrubar o driver). Não libera nada; o serviço responde e encerra este processo isolado, e o driver recolhe
         * tudo junto com o processo. */
        (*env)->ReleaseByteArrayElements(env, spirv, code, JNI_ABORT);
        return (*env)->NewStringUTF(env, "{\"timeout\":true}");
    }
    if (r != VK_SUCCESS) goto fail;
    submitMs = now_ms() - ts;
    if (qp) {
        uint64_t t[2];
        if (vkGetQueryPoolResults(g_device, qp, 0, 2, sizeof t, t, sizeof(uint64_t), VK_QUERY_RESULT_64_BIT) == VK_SUCCESS && t[1] >= t[0]) {
            uint64_t mask = g_ts_bits >= 64 ? ~0ull : ((1ull << g_ts_bits) - 1);
            gpuMs = (double) ((t[1] - t[0]) & mask) * g_ts_period / 1e6;
        }
    }
    for (int i = 0; i < n; i++) {
        jbyteArray out = (jbyteArray) (*env)->GetObjectArrayElement(env, outputs, i);
        if (out) {
            (*env)->SetByteArrayRegion(env, out, 0, sizes[i], (const jbyte *) maps[i]);
            (*env)->DeleteLocalRef(env, out);
        }
    }
    ok = 1;

fail:
    if (fence) vkDestroyFence(g_device, fence, NULL);
    if (cpool) vkDestroyCommandPool(g_device, cpool, NULL);
    if (qp) vkDestroyQueryPool(g_device, qp, NULL);
    if (pool) vkDestroyDescriptorPool(g_device, pool, NULL);
    if (pipe) vkDestroyPipeline(g_device, pipe, NULL);
    if (pl) vkDestroyPipelineLayout(g_device, pl, NULL);
    if (dsl) vkDestroyDescriptorSetLayout(g_device, dsl, NULL);
    if (shader) vkDestroyShaderModule(g_device, shader, NULL);
    for (int i = 0; i < n; i++) {
        if (maps[i]) vkUnmapMemory(g_device, mems[i]);
        if (bufs[i]) vkDestroyBuffer(g_device, bufs[i], NULL);
        if (mems[i]) vkFreeMemory(g_device, mems[i], NULL);
    }
    (*env)->ReleaseByteArrayElements(env, spirv, code, JNI_ABORT);
    if (!ok) {
        char e[300];
        json_str(e, sizeof e, step);
        snprintf(buf, sizeof buf, "{\"error\":%s,\"vkResult\":%d}", e, r);
        return (*env)->NewStringUTF(env, buf);
    }
    char name[600];
    json_str(name, sizeof name, props.deviceName);
    if (gpuMs >= 0) snprintf(buf, sizeof buf, "{\"ok\":true,\"device\":%s,\"totalMs\":%.3f,\"submitMs\":%.3f,\"gpuMs\":%.4f}", name, now_ms() - t0, submitMs, gpuMs);
    else snprintf(buf, sizeof buf, "{\"ok\":true,\"device\":%s,\"totalMs\":%.3f,\"submitMs\":%.3f,\"gpuMs\":null}", name, now_ms() - t0, submitMs);
    return (*env)->NewStringUTF(env, buf);
}
