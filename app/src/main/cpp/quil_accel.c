/*
 * Sondas e execução de aceleradores (V5 §12/§14/§15), no processo isolado da GPU, sem ligar o APK a bibliotecas do
 * fabricante: tudo por dlopen, então aparelhos sem OpenCL ou com Android antigo continuam funcionando.
 *  - OpenCL: plataformas e dispositivos do driver do fabricante (libOpenCL.so); compila OpenCL C e executa kernels
 *    com buffers e argumentos escalares, com tempo do evento (profiling) quando o driver deixa.
 *  - NNAPI (Android 10+): os dispositivos que o Android declara (CPU, GPU, ACELERADOR = NPU/DSP do fabricante), os
 *    operadores que cada um aceita e um modelo de teste (FULLY_CONNECTED float32) compilado e executado EM CADA
 *    dispositivo separado, com o resultado conferido. Só assim dá para dizer que a NPU executou de verdade.
 */
#include <jni.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <math.h>
#define CL_TARGET_OPENCL_VERSION 120
#include <CL/cl.h>
#include <android/NeuralNetworks.h>

static double ms_now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000.0 + t.tv_nsec / 1e6;
}

/* snprintf devolve o tamanho que TERIA escrito: somar sem limitar faz o índice passar do buffer e o próximo
 * "sizeof buf - o" dar a volta (escrita fora do buffer). */
static size_t clampadd(size_t at, int wrote, size_t cap) {
    if (wrote < 0) return at;
    size_t n = at + (size_t) wrote;
    return n >= cap ? cap - 1 : n;
}

static void jstr(char *out, size_t cap, const char *s) {
    size_t o = 0;
    out[o++] = '"';
    for (; s && *s && o + 8 < cap; s++) {
        unsigned char c = (unsigned char) *s;
        if (c == '"' || c == '\\') { out[o++] = '\\'; out[o++] = (char) c; }
        else if (c < 0x20) o += (size_t) snprintf(out + o, cap - o, "\\u%04x", c);
        else out[o++] = (char) c;
    }
    out[o++] = '"';
    out[o] = 0;
}

/* ====================================================================== OpenCL */

#define CLF(name) static __typeof__(&name) p_##name
CLF(clGetPlatformIDs); CLF(clGetPlatformInfo); CLF(clGetDeviceIDs); CLF(clGetDeviceInfo); CLF(clCreateContext);
CLF(clCreateCommandQueue); CLF(clCreateProgramWithSource); CLF(clBuildProgram); CLF(clGetProgramBuildInfo);
CLF(clCreateKernel); CLF(clCreateBuffer); CLF(clSetKernelArg); CLF(clEnqueueNDRangeKernel); CLF(clEnqueueReadBuffer);
CLF(clFinish); CLF(clGetEventProfilingInfo); CLF(clReleaseMemObject); CLF(clReleaseKernel); CLF(clReleaseProgram);
CLF(clReleaseCommandQueue); CLF(clReleaseContext); CLF(clReleaseEvent);
static void *cl_lib = NULL;
static char cl_why[256];

static int cl_load(void) {
    if (cl_lib) return 0;
    const char *paths[] = {"libOpenCL.so", "libOpenCL-pixel.so", "/vendor/lib64/libOpenCL.so", "/vendor/lib/libOpenCL.so", "/system/vendor/lib64/libOpenCL.so",
                           "/system/lib64/libOpenCL.so", "libOpenCL_adreno.so", NULL};
    for (int i = 0; paths[i] && !cl_lib; i++) cl_lib = dlopen(paths[i], RTLD_NOW | RTLD_LOCAL);
    if (!cl_lib) { snprintf(cl_why, sizeof cl_why, "o aparelho não oferece OpenCL aos apps (libOpenCL.so ausente ou fora da lista pública do fabricante)"); return -1; }
#define LOAD(name) if (!(p_##name = (__typeof__(&name)) dlsym(cl_lib, #name))) { snprintf(cl_why, sizeof cl_why, "OpenCL incompleto: falta " #name); return -1; }
    LOAD(clGetPlatformIDs) LOAD(clGetPlatformInfo) LOAD(clGetDeviceIDs) LOAD(clGetDeviceInfo) LOAD(clCreateContext)
    LOAD(clCreateCommandQueue) LOAD(clCreateProgramWithSource) LOAD(clBuildProgram) LOAD(clGetProgramBuildInfo)
    LOAD(clCreateKernel) LOAD(clCreateBuffer) LOAD(clSetKernelArg) LOAD(clEnqueueNDRangeKernel) LOAD(clEnqueueReadBuffer)
    LOAD(clFinish) LOAD(clGetEventProfilingInfo) LOAD(clReleaseMemObject) LOAD(clReleaseKernel) LOAD(clReleaseProgram)
    LOAD(clReleaseCommandQueue) LOAD(clReleaseContext) LOAD(clReleaseEvent)
#undef LOAD
    return 0;
}

static int cl_first_device(cl_platform_id *pl, cl_device_id *dev) {
    cl_uint np = 0;
    if (p_clGetPlatformIDs(0, NULL, &np) != CL_SUCCESS || np == 0) return -1;
    cl_platform_id plats[8];
    if (np > 8) np = 8;
    p_clGetPlatformIDs(np, plats, NULL);
    for (cl_uint i = 0; i < np; i++) {
        if (p_clGetDeviceIDs(plats[i], CL_DEVICE_TYPE_GPU, 1, dev, NULL) == CL_SUCCESS) { *pl = plats[i]; return 0; }
    }
    for (cl_uint i = 0; i < np; i++) {
        if (p_clGetDeviceIDs(plats[i], CL_DEVICE_TYPE_ALL, 1, dev, NULL) == CL_SUCCESS) { *pl = plats[i]; return 0; }
    }
    return -1;
}

JNIEXPORT jstring JNICALL
Java_com_santiovox_quilproduction_runtime_AccelNative_openclInfo(JNIEnv *env, jclass cls) {
    (void) cls;
    static char buf[8192];
    char w[300];
    if (cl_load() != 0) { jstr(w, sizeof w, cl_why); snprintf(buf, sizeof buf, "{\"available\":false,\"reason\":%s}", w); return (*env)->NewStringUTF(env, buf); }
    cl_uint np = 0;
    if (p_clGetPlatformIDs(0, NULL, &np) != CL_SUCCESS || np == 0) return (*env)->NewStringUTF(env, "{\"available\":false,\"reason\":\"OpenCL sem plataformas\"}");
    cl_platform_id plats[8];
    if (np > 8) np = 8;
    p_clGetPlatformIDs(np, plats, NULL);
    size_t o = (size_t) snprintf(buf, sizeof buf, "{\"available\":true,\"platforms\":[");
    for (cl_uint i = 0; i < np && o < sizeof buf - 600; i++) {
        char name[256] = "", ver[256] = "", vend[256] = "", e1[300], e2[300], e3[300];
        p_clGetPlatformInfo(plats[i], CL_PLATFORM_NAME, sizeof name, name, NULL);
        p_clGetPlatformInfo(plats[i], CL_PLATFORM_VERSION, sizeof ver, ver, NULL);
        p_clGetPlatformInfo(plats[i], CL_PLATFORM_VENDOR, sizeof vend, vend, NULL);
        jstr(e1, sizeof e1, name); jstr(e2, sizeof e2, ver); jstr(e3, sizeof e3, vend);
        o = clampadd(o, snprintf(buf + o, sizeof buf - o, "%s{\"name\":%s,\"version\":%s,\"vendor\":%s,\"devices\":[", i ? "," : "", e1, e2, e3), sizeof buf);
        cl_device_id devs[8];
        cl_uint nd = 0;
        if (p_clGetDeviceIDs(plats[i], CL_DEVICE_TYPE_ALL, 8, devs, &nd) != CL_SUCCESS) nd = 0;
        for (cl_uint d = 0; d < nd && o < sizeof buf - 500; d++) {
            char dn[256] = "", dv[256] = "", drv[256] = "";
            cl_uint cu = 0, freq = 0;
            cl_ulong gmem = 0, lmem = 0;
            size_t wg = 0;
            cl_device_type type = 0;
            p_clGetDeviceInfo(devs[d], CL_DEVICE_NAME, sizeof dn, dn, NULL);
            p_clGetDeviceInfo(devs[d], CL_DEVICE_VERSION, sizeof dv, dv, NULL);
            p_clGetDeviceInfo(devs[d], CL_DRIVER_VERSION, sizeof drv, drv, NULL);
            p_clGetDeviceInfo(devs[d], CL_DEVICE_MAX_COMPUTE_UNITS, sizeof cu, &cu, NULL);
            p_clGetDeviceInfo(devs[d], CL_DEVICE_MAX_CLOCK_FREQUENCY, sizeof freq, &freq, NULL);
            p_clGetDeviceInfo(devs[d], CL_DEVICE_GLOBAL_MEM_SIZE, sizeof gmem, &gmem, NULL);
            p_clGetDeviceInfo(devs[d], CL_DEVICE_LOCAL_MEM_SIZE, sizeof lmem, &lmem, NULL);
            p_clGetDeviceInfo(devs[d], CL_DEVICE_MAX_WORK_GROUP_SIZE, sizeof wg, &wg, NULL);
            p_clGetDeviceInfo(devs[d], CL_DEVICE_TYPE, sizeof type, &type, NULL);
            char a[300], b[300], c[300];
            jstr(a, sizeof a, dn); jstr(b, sizeof b, dv); jstr(c, sizeof c, drv);
            o = clampadd(o, snprintf(buf + o, sizeof buf - o,
                                   "%s{\"name\":%s,\"version\":%s,\"driver\":%s,\"type\":\"%s\",\"computeUnits\":%u,\"maxClockMHz\":%u,"
                                   "\"globalMemBytes\":%llu,\"localMemBytes\":%llu,\"maxWorkGroupSize\":%zu}",
                                   d ? "," : "", a, b, c, (type & CL_DEVICE_TYPE_GPU) ? "gpu" : (type & CL_DEVICE_TYPE_ACCELERATOR) ? "accelerator" : (type & CL_DEVICE_TYPE_CPU) ? "cpu" : "other",
                                   cu, freq, (unsigned long long) gmem, (unsigned long long) lmem, wg), sizeof buf);
        }
        o = clampadd(o, snprintf(buf + o, sizeof buf - o, "]}"), sizeof buf);
    }
    snprintf(buf + o, sizeof buf - o, "]}");
    return (*env)->NewStringUTF(env, buf);
}

/*
 * Executa um kernel OpenCL C. args: na ordem do kernel; [kinds] 0 = buffer (dados em [inputs][i] ou null = zeros, com
 * [sizes][i] bytes), 1 = int32 escalar ([scalars][i]), 2 = float32 escalar. Buffers com read=true voltam em [outputs].
 */
JNIEXPORT jstring JNICALL
Java_com_santiovox_quilproduction_runtime_AccelNative_openclRun(JNIEnv *env, jclass cls, jstring source, jstring kernelName, jintArray kindsArr,
                                                             jobjectArray inputs, jintArray sizesArr, jdoubleArray scalarsArr, jobjectArray outputs,
                                                             jlongArray globalArr, jlongArray localArr) {
    (void) cls;
    char buf[8192], w[2048];
    if (cl_load() != 0) { jstr(w, sizeof w, cl_why); snprintf(buf, sizeof buf, "{\"unsupported\":%s}", w); return (*env)->NewStringUTF(env, buf); }
    cl_platform_id pl;
    cl_device_id dev;
    if (cl_first_device(&pl, &dev) != 0) return (*env)->NewStringUTF(env, "{\"unsupported\":\"OpenCL sem dispositivo\"}");
    double t0 = ms_now();
    jsize n = (*env)->GetArrayLength(env, kindsArr);
    if (n < 1 || n > 16) return (*env)->NewStringUTF(env, "{\"error\":\"de 1 a 16 argumentos\"}");
    jint kinds[16], sizes[16];
    jdouble scal[16];
    jlong g[3], l[3];
    (*env)->GetIntArrayRegion(env, kindsArr, 0, n, kinds);
    (*env)->GetIntArrayRegion(env, sizesArr, 0, n, sizes);
    (*env)->GetDoubleArrayRegion(env, scalarsArr, 0, n, scal);
    (*env)->GetLongArrayRegion(env, globalArr, 0, 3, g);
    jboolean hasLocal = localArr != NULL;
    if (hasLocal) (*env)->GetLongArrayRegion(env, localArr, 0, 3, l);
    cl_int err = 0;
    const char *step = "contexto";
    cl_context ctx = p_clCreateContext(NULL, 1, &dev, NULL, NULL, &err);
    cl_command_queue q = NULL;
    cl_program prog = NULL;
    cl_kernel k = NULL;
    cl_mem mems[16] = {0};
    cl_event ev = NULL;
    double gpuMs = -1, buildMs = 0;
    int ok = 0;
    w[0] = 0;
    if (err != CL_SUCCESS) goto done;
    step = "fila";
    q = p_clCreateCommandQueue(ctx, dev, CL_QUEUE_PROFILING_ENABLE, &err);
    if (err != CL_SUCCESS) goto done;
    const char *src = (*env)->GetStringUTFChars(env, source, NULL);
    double tb = ms_now();
    prog = p_clCreateProgramWithSource(ctx, 1, &src, NULL, &err);
    if (err == CL_SUCCESS) err = p_clBuildProgram(prog, 1, &dev, "-cl-std=CL1.2", NULL, NULL);
    buildMs = ms_now() - tb;
    (*env)->ReleaseStringUTFChars(env, source, src);
    step = "compilar o kernel";
    if (err != CL_SUCCESS) {
        char log[1800] = "";
        if (prog) p_clGetProgramBuildInfo(prog, dev, CL_PROGRAM_BUILD_LOG, sizeof log - 1, log, NULL);
        jstr(w, sizeof w, log);
        goto done;
    }
    const char *kn = (*env)->GetStringUTFChars(env, kernelName, NULL);
    k = p_clCreateKernel(prog, kn, &err);
    (*env)->ReleaseStringUTFChars(env, kernelName, kn);
    step = "kernel não encontrado";
    if (err != CL_SUCCESS) goto done;
    for (int i = 0; i < n; i++) {
        if (kinds[i] == 0) {
            step = "criar buffer";
            if (sizes[i] <= 0) { err = CL_INVALID_BUFFER_SIZE; goto done; }
            jbyteArray in = (jbyteArray) (*env)->GetObjectArrayElement(env, inputs, i);
            void *tmp = calloc(1, (size_t) sizes[i]);
            if (!tmp) { if (in) (*env)->DeleteLocalRef(env, in); err = CL_OUT_OF_HOST_MEMORY; goto done; }
            if (in) { jsize len = (*env)->GetArrayLength(env, in); (*env)->GetByteArrayRegion(env, in, 0, len < sizes[i] ? len : sizes[i], (jbyte *) tmp); (*env)->DeleteLocalRef(env, in); }
            /* COPY_HOST_PTR: o driver copia os dados (ou zeros) na criação; não precisa de clEnqueueWriteBuffer. */
            mems[i] = p_clCreateBuffer(ctx, CL_MEM_READ_WRITE | CL_MEM_COPY_HOST_PTR, (size_t) sizes[i], tmp, &err);
            free(tmp);
            if (err != CL_SUCCESS) goto done;
            err = p_clSetKernelArg(k, (cl_uint) i, sizeof(cl_mem), &mems[i]);
        } else if (kinds[i] == 1) {
            cl_int v = (cl_int) scal[i];
            err = p_clSetKernelArg(k, (cl_uint) i, sizeof v, &v);
        } else {
            cl_float v = (cl_float) scal[i];
            err = p_clSetKernelArg(k, (cl_uint) i, sizeof v, &v);
        }
        step = "argumento do kernel";
        if (err != CL_SUCCESS) goto done;
    }
    size_t gs[3] = {(size_t) g[0], (size_t) g[1], (size_t) g[2]}, ls[3] = {(size_t) l[0], (size_t) l[1], (size_t) l[2]};
    cl_uint dims = gs[2] > 1 ? 3 : gs[1] > 1 ? 2 : 1;
    step = "executar";
    err = p_clEnqueueNDRangeKernel(q, k, dims, NULL, gs, hasLocal ? ls : NULL, 0, NULL, &ev);
    if (err != CL_SUCCESS) goto done;
    p_clFinish(q);
    cl_ulong start = 0, end = 0;
    if (p_clGetEventProfilingInfo(ev, CL_PROFILING_COMMAND_START, sizeof start, &start, NULL) == CL_SUCCESS &&
        p_clGetEventProfilingInfo(ev, CL_PROFILING_COMMAND_END, sizeof end, &end, NULL) == CL_SUCCESS && end >= start)
        gpuMs = (double) (end - start) / 1e6;
    for (int i = 0; i < n; i++) {
        jbyteArray out = (jbyteArray) (*env)->GetObjectArrayElement(env, outputs, i);
        if (!out || kinds[i] != 0) continue;
        void *tmp = malloc((size_t) sizes[i]);
        step = "ler resultado";
        err = p_clEnqueueReadBuffer(q, mems[i], CL_TRUE, 0, (size_t) sizes[i], tmp, 0, NULL, NULL);
        if (err == CL_SUCCESS) (*env)->SetByteArrayRegion(env, out, 0, sizes[i], (const jbyte *) tmp);
        free(tmp);
        (*env)->DeleteLocalRef(env, out);
        if (err != CL_SUCCESS) goto done;
    }
    ok = 1;
done:
    if (ev) p_clReleaseEvent(ev);
    for (int i = 0; i < n; i++) if (mems[i]) p_clReleaseMemObject(mems[i]);
    if (k) p_clReleaseKernel(k);
    if (prog) p_clReleaseProgram(prog);
    if (q) p_clReleaseCommandQueue(q);
    if (ctx) p_clReleaseContext(ctx);
    char dn[256] = "", e[300];
    p_clGetDeviceInfo(dev, CL_DEVICE_NAME, sizeof dn, dn, NULL);
    jstr(e, sizeof e, dn);
    if (!ok) {
        char s[200];
        jstr(s, sizeof s, step);
        snprintf(buf, sizeof buf, "{\"error\":%s,\"clError\":%d,\"log\":%s}", s, err, w[0] ? w : "null");
    } else if (gpuMs >= 0) snprintf(buf, sizeof buf, "{\"ok\":true,\"device\":%s,\"buildMs\":%.3f,\"gpuMs\":%.4f,\"totalMs\":%.3f}", e, buildMs, gpuMs, ms_now() - t0);
    else snprintf(buf, sizeof buf, "{\"ok\":true,\"device\":%s,\"buildMs\":%.3f,\"gpuMs\":null,\"totalMs\":%.3f}", e, buildMs, ms_now() - t0);
    return (*env)->NewStringUTF(env, buf);
}

/* ====================================================================== NNAPI */

typedef int (*f_getDeviceCount)(uint32_t *);
typedef int (*f_getDevice)(uint32_t, ANeuralNetworksDevice **);
typedef int (*f_devGetName)(const ANeuralNetworksDevice *, const char **);
typedef int (*f_devGetType)(const ANeuralNetworksDevice *, int32_t *);
typedef int (*f_devGetVersion)(const ANeuralNetworksDevice *, const char **);
typedef int (*f_devGetFeatureLevel)(const ANeuralNetworksDevice *, int64_t *);
typedef int (*f_modelCreate)(ANeuralNetworksModel **);
typedef void (*f_modelFree)(ANeuralNetworksModel *);
typedef int (*f_addOperand)(ANeuralNetworksModel *, const ANeuralNetworksOperandType *);
typedef int (*f_setOperandValue)(ANeuralNetworksModel *, int32_t, const void *, size_t);
typedef int (*f_addOperation)(ANeuralNetworksModel *, ANeuralNetworksOperationType, uint32_t, const uint32_t *, uint32_t, const uint32_t *);
typedef int (*f_identify)(ANeuralNetworksModel *, uint32_t, const uint32_t *, uint32_t, const uint32_t *);
typedef int (*f_finish)(ANeuralNetworksModel *);
typedef int (*f_supported)(const ANeuralNetworksModel *, const ANeuralNetworksDevice *const *, uint32_t, bool *);
typedef int (*f_compileForDevices)(ANeuralNetworksModel *, const ANeuralNetworksDevice *const *, uint32_t, ANeuralNetworksCompilation **);
typedef int (*f_compFinish)(ANeuralNetworksCompilation *);
typedef void (*f_compFree)(ANeuralNetworksCompilation *);
typedef int (*f_execCreate)(ANeuralNetworksCompilation *, ANeuralNetworksExecution **);
typedef int (*f_execSetInput)(ANeuralNetworksExecution *, int32_t, const ANeuralNetworksOperandType *, const void *, size_t);
typedef int (*f_execSetOutput)(ANeuralNetworksExecution *, int32_t, const ANeuralNetworksOperandType *, void *, size_t);
typedef int (*f_execCompute)(ANeuralNetworksExecution *);
typedef void (*f_execFree)(ANeuralNetworksExecution *);

#define NN_N 64 /* entrada 1×64, pesos 64×64: FULLY_CONNECTED float32 */

/* Monta o modelo de teste: out = in · Wᵀ + b, sem ativação. W e B precisam viver até o modelo ser liberado (acima de
 * 128 bytes o NNAPI guarda o ponteiro, não copia): por isso são estáticos. */
static ANeuralNetworksModel *nn_model(void *lib, float *weights, float *bias) {
    f_modelCreate create = (f_modelCreate) dlsym(lib, "ANeuralNetworksModel_create");
    f_addOperand addOperand = (f_addOperand) dlsym(lib, "ANeuralNetworksModel_addOperand");
    f_setOperandValue setValue = (f_setOperandValue) dlsym(lib, "ANeuralNetworksModel_setOperandValue");
    f_addOperation addOperation = (f_addOperation) dlsym(lib, "ANeuralNetworksModel_addOperation");
    f_identify identify = (f_identify) dlsym(lib, "ANeuralNetworksModel_identifyInputsAndOutputs");
    f_finish finish = (f_finish) dlsym(lib, "ANeuralNetworksModel_finish");
    if (!create || !addOperand || !setValue || !addOperation || !identify || !finish) return NULL;
    ANeuralNetworksModel *m = NULL;
    if (create(&m) != ANEURALNETWORKS_NO_ERROR) return NULL;
    uint32_t dIn[2] = {1, NN_N}, dW[2] = {NN_N, NN_N}, dB[1] = {NN_N}, dOut[2] = {1, NN_N};
    ANeuralNetworksOperandType tIn = {ANEURALNETWORKS_TENSOR_FLOAT32, 2, dIn, 0, 0};
    ANeuralNetworksOperandType tW = {ANEURALNETWORKS_TENSOR_FLOAT32, 2, dW, 0, 0};
    ANeuralNetworksOperandType tB = {ANEURALNETWORKS_TENSOR_FLOAT32, 1, dB, 0, 0};
    ANeuralNetworksOperandType tAct = {ANEURALNETWORKS_INT32, 0, NULL, 0, 0};
    ANeuralNetworksOperandType tOut = {ANEURALNETWORKS_TENSOR_FLOAT32, 2, dOut, 0, 0};
    addOperand(m, &tIn); addOperand(m, &tW); addOperand(m, &tB); addOperand(m, &tAct); addOperand(m, &tOut);
    int32_t act = ANEURALNETWORKS_FUSED_NONE;
    setValue(m, 1, weights, sizeof(float) * NN_N * NN_N);
    setValue(m, 2, bias, sizeof(float) * NN_N);
    setValue(m, 3, &act, sizeof act);
    uint32_t ins[4] = {0, 1, 2, 3}, outs[1] = {4};
    addOperation(m, ANEURALNETWORKS_FULLY_CONNECTED, 4, ins, 1, outs);
    uint32_t mi[1] = {0}, mo[1] = {4};
    identify(m, 1, mi, 1, mo);
    if (finish(m) != ANEURALNETWORKS_NO_ERROR) return NULL;
    return m;
}

JNIEXPORT jstring JNICALL
Java_com_santiovox_quilproduction_runtime_AccelNative_nnapiProbe(JNIEnv *env, jclass cls) {
    (void) cls;
    static char buf[8192];
    void *lib = dlopen("libneuralnetworks.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib) return (*env)->NewStringUTF(env, "{\"available\":false,\"reason\":\"sem libneuralnetworks.so\"}");
    f_getDeviceCount count = (f_getDeviceCount) dlsym(lib, "ANeuralNetworks_getDeviceCount");
    f_getDevice getDevice = (f_getDevice) dlsym(lib, "ANeuralNetworks_getDevice");
    f_devGetName getName = (f_devGetName) dlsym(lib, "ANeuralNetworksDevice_getName");
    f_devGetType getType = (f_devGetType) dlsym(lib, "ANeuralNetworksDevice_getType");
    f_devGetVersion getVersion = (f_devGetVersion) dlsym(lib, "ANeuralNetworksDevice_getVersion");
    f_devGetFeatureLevel getLevel = (f_devGetFeatureLevel) dlsym(lib, "ANeuralNetworksDevice_getFeatureLevel");
    f_supported supported = (f_supported) dlsym(lib, "ANeuralNetworksModel_getSupportedOperationsForDevices");
    f_compileForDevices compileFor = (f_compileForDevices) dlsym(lib, "ANeuralNetworksCompilation_createForDevices");
    f_compFinish compFinish = (f_compFinish) dlsym(lib, "ANeuralNetworksCompilation_finish");
    f_compFree compFree = (f_compFree) dlsym(lib, "ANeuralNetworksCompilation_free");
    f_execCreate execCreate = (f_execCreate) dlsym(lib, "ANeuralNetworksExecution_create");
    f_execSetInput setInput = (f_execSetInput) dlsym(lib, "ANeuralNetworksExecution_setInput");
    f_execSetOutput setOutput = (f_execSetOutput) dlsym(lib, "ANeuralNetworksExecution_setOutput");
    f_execCompute compute = (f_execCompute) dlsym(lib, "ANeuralNetworksExecution_compute");
    f_execFree execFree = (f_execFree) dlsym(lib, "ANeuralNetworksExecution_free");
    f_modelFree modelFree = (f_modelFree) dlsym(lib, "ANeuralNetworksModel_free");
    if (!count || !getDevice || !getName || !getType || !compileFor || !compute) {
        return (*env)->NewStringUTF(env, "{\"available\":false,\"reason\":\"NNAPI sem enumeração de dispositivos (Android 10+ é necessário)\"}");
    }
    uint32_t nd = 0;
    count(&nd);
    /* dados do teste: pesos e entrada determinísticos, resposta conferida na CPU */
    static float W[NN_N * NN_N], B[NN_N], X[NN_N], expect[NN_N];
    for (int i = 0; i < NN_N * NN_N; i++) W[i] = (float) ((i % 13) - 6) / 8.0f;
    for (int i = 0; i < NN_N; i++) { B[i] = (float) (i % 5) / 4.0f; X[i] = (float) ((i % 7) - 3) / 2.0f; }
    for (int o = 0; o < NN_N; o++) { float s = B[o]; for (int i = 0; i < NN_N; i++) s += X[i] * W[o * NN_N + i]; expect[o] = s; }
    ANeuralNetworksModel *model = nn_model(lib, W, B);
    size_t off = (size_t) snprintf(buf, sizeof buf, "{\"available\":true,\"devices\":[");
    for (uint32_t d = 0; d < nd && d < 16 && off < sizeof buf - 600; d++) {
        ANeuralNetworksDevice *dev = NULL;
        getDevice(d, &dev);
        const char *name = "?", *ver = "?";
        int32_t type = 0;
        int64_t level = 0;
        getName(dev, &name);
        getType(dev, &type);
        if (getVersion) getVersion(dev, &ver);
        if (getLevel) getLevel(dev, &level);
        const char *tname = type == ANEURALNETWORKS_DEVICE_CPU ? "cpu" : type == ANEURALNETWORKS_DEVICE_GPU ? "gpu"
                          : type == ANEURALNETWORKS_DEVICE_ACCELERATOR ? "accelerator" : "other";
        bool sup = false;
        int compiled = 0, executed = 0, correct = 0;
        double compileMs = -1, runMs = -1;
        const ANeuralNetworksDevice *one[1] = {dev};
        if (model && supported) supported(model, one, 1, &sup);
        if (model && sup) {
            ANeuralNetworksCompilation *comp = NULL;
            double tc = ms_now();
            if (compileFor(model, one, 1, &comp) == ANEURALNETWORKS_NO_ERROR && compFinish(comp) == ANEURALNETWORKS_NO_ERROR) {
                compiled = 1;
                compileMs = ms_now() - tc;
                ANeuralNetworksExecution *ex = NULL;
                float out[NN_N];
                memset(out, 0, sizeof out);
                if (execCreate(comp, &ex) == ANEURALNETWORKS_NO_ERROR) {
                    setInput(ex, 0, NULL, X, sizeof X);
                    setOutput(ex, 0, NULL, out, sizeof out);
                    double tr = ms_now();
                    if (compute(ex) == ANEURALNETWORKS_NO_ERROR) {
                        executed = 1;
                        runMs = ms_now() - tr;
                        correct = 1;
                        for (int i = 0; i < NN_N; i++) if (fabsf(out[i] - expect[i]) > 1e-2f) { correct = 0; break; }
                    }
                    execFree(ex);
                }
            }
            if (comp) compFree(comp);
        }
        char n1[300], n2[300], cm[32], rm[32];
        jstr(n1, sizeof n1, name);
        jstr(n2, sizeof n2, ver);
        if (compileMs >= 0) snprintf(cm, sizeof cm, "%.3f", compileMs); else snprintf(cm, sizeof cm, "null");
        if (runMs >= 0) snprintf(rm, sizeof rm, "%.3f", runMs); else snprintf(rm, sizeof rm, "null");
        off = clampadd(off, snprintf(buf + off, sizeof buf - off,
                                 "%s{\"name\":%s,\"type\":\"%s\",\"version\":%s,\"featureLevel\":%lld,\"fullyConnectedSupported\":%s,"
                                 "\"compiled\":%s,\"executed\":%s,\"correct\":%s,\"compileMs\":%s,\"runMs\":%s}",
                                 d ? "," : "", n1, tname, n2, (long long) level, sup ? "true" : "false", compiled ? "true" : "false",
                                 executed ? "true" : "false", correct ? "true" : "false", cm, rm), sizeof buf);
    }
    if (model && modelFree) modelFree(model);
    snprintf(buf + off, sizeof buf - off, "],\"testModel\":\"FULLY_CONNECTED float32 1x%d · %dx%d\"}", NN_N, NN_N, NN_N);
    return (*env)->NewStringUTF(env, buf);
}
