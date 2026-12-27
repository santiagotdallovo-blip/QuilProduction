/*
 * Cena de referência do Quil para os motores gráficos do Windows (V5 AD-12): os mesmos 126 cubos iluminados e texturizados desenhados por Direct3D 9, 11, 12
 * ou OpenGL, com o ângulo dado pelo número do quadro, para comparar imagem e tempo entre os caminhos (WineD3D, DXVK, VKD3D-Proton).
 *
 * cena3d.exe <d3d9|d3d11|d3d12|gl> <quadros, 0 = até fechar> [arquivo.bmp do quadro 30] [som = toca ao abrir|mudo] [LARGURAxALTURA, largura múltipla de 64] [arquivo de referência]
 * Escreve uma linha JSON. Código de saída: 0 certo; 2 a API não abriu aqui (com "passo" e "erro"); 3 fechou antes do fim.
 * Esc fecha; espaço troca a cor (prova de entrada). Nenhuma biblioteca é obrigatória: tudo o que é gráfico é procurado na hora.
 */
#define COBJMACROS
#define INITGUID
#define WIDL_C_INLINE_WRAPPERS
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <mmsystem.h>
#include <d3d9.h>
#include <d3d11.h>
#include <d3d12.h>
#include <dxgi1_4.h>
#include <d3dcompiler.h>
#include <GL/gl.h>
__declspec(dllimport) int __cdecl sprintf(char *, const char *, ...);
__declspec(dllimport) double __cdecl sin(double);
__declspec(dllimport) double __cdecl cos(double);
int __cdecl atoi(const char *);
int __cdecl strcmp(const char *, const char *);
void *__cdecl memset(void *d, int v, size_t n) { unsigned char *p = d; while (n--) *p++ = (unsigned char) v; return d; }
void *__cdecl memcpy(void *d, const void *s, size_t n) { unsigned char *p = d; const unsigned char *q = s; while (n--) *p++ = *q++; return d; }
int _fltused = 1;

enum { CUBES = 126, MAXF = 4096, MW = 1920, MH = 1080 };
static int W = 640, H = 480;
typedef struct { float p[3], n[3], t[2]; } vertex;
typedef struct { float m[4][4]; } mat;
static HWND win; static BOOL quit; static int tint; static const char *step = ""; static LONG err; static char gpu[256]; static float ms[MAXF]; static int frames_done;
static vertex vb[24]; static WORD ib[36]; static DWORD tex[64 * 64]; static unsigned char shot[MW * MH * 4]; static BOOL has_shot;
#define TRY(name, e) do { step = name; err = (LONG) (e); if (FAILED(err)) return FALSE; } while (0)

static int sound(void);
static LRESULT CALLBACK proc(HWND h, UINT m, WPARAM w, LPARAM l) {
    if (m == WM_KEYDOWN) { if (w == VK_ESCAPE) quit = TRUE; if (w == VK_SPACE) { tint ^= 1; sound(); } }
    if (m == WM_CLOSE || m == WM_DESTROY) { quit = TRUE; return 0; }
    return DefWindowProcA(h, m, w, l);
}
static mat mul(mat a, mat b) { mat r; for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) { float s = 0; for (int k = 0; k < 4; k++) s += a.m[i][k] * b.m[k][j]; r.m[i][j] = s; } return r; }
/* vetor-linha, mão esquerda, z de 0 a 1: a convenção do Direct3D */
static mat PROJ = {{{1.8107f * 3 / 4 * 1.0f, 0, 0, 0}, {0, 1.8107f, 0, 0}, {0, 0, 1.00503f, 1}, {0, 0, -0.50251f, 0}}};
static mat world(int i, int frame) {
    float a = frame * 0.02f + i * 0.37f, b = frame * 0.013f + i * 0.21f, ca = (float) cos(a), sa = (float) sin(a), cb = (float) cos(b), sb = (float) sin(b);
    mat r = {{{ca, sa * sb, -sa * cb, 0}, {0, cb, sb, 0}, {sa, -ca * sb, ca * cb, 0}, {(float) (i % 9 - 4) * 1.75f, (float) (i / 9 % 7 - 3) * 1.75f, 13.0f + (float) (i / 63) * 2.5f, 1}}}; return r;
}
static void geometry(void) {
    static const float n[6][3] = {{0,0,-1},{0,0,1},{-1,0,0},{1,0,0},{0,1,0},{0,-1,0}}, u[6][3] = {{1,0,0},{-1,0,0},{0,0,-1},{0,0,1},{1,0,0},{1,0,0}};
    for (int f = 0; f < 6; f++) {
        float v[3] = {n[f][1] * u[f][2] - n[f][2] * u[f][1], n[f][2] * u[f][0] - n[f][0] * u[f][2], n[f][0] * u[f][1] - n[f][1] * u[f][0]};
        for (int k = 0; k < 4; k++) { float s = k == 0 || k == 3 ? -0.5f : 0.5f, t = k < 2 ? -0.5f : 0.5f; vertex *q = &vb[f * 4 + k]; for (int c = 0; c < 3; c++) { q->p[c] = n[f][c] * 0.5f + u[f][c] * s + v[c] * t; q->n[c] = n[f][c]; } q->t[0] = s + 0.5f; q->t[1] = t + 0.5f; }
        static const WORD o[6] = {0, 1, 2, 0, 2, 3}; for (int k = 0; k < 6; k++) ib[f * 6 + k] = (WORD) (f * 4 + o[k]);
    }
    for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) tex[y * 64 + x] = ((x / 8 + y / 8) & 1) ? 0xFF7C5CFF : 0xFFF2F0FF; /* ARGB */
}
static BOOL pump(void) { MSG m; while (PeekMessageA(&m, NULL, 0, 0, PM_REMOVE)) { TranslateMessage(&m); DispatchMessageA(&m); } return !quit; }
static double now(void) { static LARGE_INTEGER f; LARGE_INTEGER t; if (!f.QuadPart) QueryPerformanceFrequency(&f); QueryPerformanceCounter(&t); return t.QuadPart * 1000.0 / f.QuadPart; }
static void keep(const unsigned char *src, int pitch, BOOL rgba, BOOL up) { /* guarda em BGRA, de cima para baixo */
    for (int y = 0; y < H; y++) { const unsigned char *s = src + (up ? H - 1 - y : y) * pitch; unsigned char *d = shot + y * W * 4; for (int x = 0; x < W; x++, s += 4, d += 4) { d[0] = s[rgba ? 2 : 0]; d[1] = s[1]; d[2] = s[rgba ? 0 : 2]; d[3] = 255; } }
    has_shot = TRUE;
}
static void *get(const char *dll, const char *name) { HMODULE m = LoadLibraryA(dll); return m ? (void *) GetProcAddress(m, name) : NULL; }
/* o laço comum: desenha [draw], mede de um quadro ao outro e guarda o quadro 30 */
typedef BOOL (*draw_fn)(int frame, BOOL want_shot);
static BOOL loop(int frames, draw_fn draw) {
    double last = now();
    for (int f = 0; frames == 0 || f < frames; f++) {
        if (!pump()) return frames == 0;
        if (!draw(f, f == 30)) return FALSE;
        double t = now(); if (f > 0 && f - 1 < MAXF && f != 30 && f != 31) ms[frames_done++] = (float) (t - last); last = t;
        if (frames_done >= MAXF) frames_done = MAXF - 1;
    }
    return TRUE;
}

/* ------------------------------------------------------------------ Direct3D 9, sem shader: luz e textura do próprio sistema */
static IDirect3DDevice9 *d9; static IDirect3DVertexBuffer9 *v9; static IDirect3DIndexBuffer9 *i9; static IDirect3DTexture9 *t9;
static BOOL draw9(int f, BOOL want) {
    IDirect3DDevice9_Clear(d9, 0, NULL, D3DCLEAR_TARGET | D3DCLEAR_ZBUFFER, 0xFF101018, 1, 0); IDirect3DDevice9_BeginScene(d9);
    D3DMATERIAL9 m = {.Diffuse = {1, tint ? 0.4f : 1, 1, 1}, .Ambient = {1, tint ? 0.4f : 1, 1, 1}}; IDirect3DDevice9_SetMaterial(d9, &m);
    for (int i = 0; i < CUBES; i++) { mat w = world(i, f); IDirect3DDevice9_SetTransform(d9, D3DTS_WORLD, (D3DMATRIX *) &w); IDirect3DDevice9_DrawIndexedPrimitive(d9, D3DPT_TRIANGLELIST, 0, 0, 24, 0, 12); }
    IDirect3DDevice9_EndScene(d9);
    if (want) {
        IDirect3DSurface9 *b, *s; D3DLOCKED_RECT r; TRY("ler o quadro", IDirect3DDevice9_GetBackBuffer(d9, 0, 0, D3DBACKBUFFER_TYPE_MONO, &b)); TRY("superfície", IDirect3DDevice9_CreateOffscreenPlainSurface(d9, W, H, D3DFMT_X8R8G8B8, D3DPOOL_SYSTEMMEM, &s, NULL));
        TRY("GetRenderTargetData", IDirect3DDevice9_GetRenderTargetData(d9, b, s)); TRY("LockRect", IDirect3DSurface9_LockRect(s, &r, NULL, D3DLOCK_READONLY)); keep(r.pBits, r.Pitch, FALSE, FALSE); IDirect3DSurface9_UnlockRect(s); IDirect3DSurface9_Release(s); IDirect3DSurface9_Release(b);
    }
    TRY("Present", IDirect3DDevice9_Present(d9, NULL, NULL, NULL, NULL)); return TRUE;
}
static BOOL run9(int frames) {
    IDirect3D9 *(WINAPI *make)(UINT) = get("d3d9.dll", "Direct3DCreate9"); step = "d3d9.dll"; err = E_NOINTERFACE; if (!make) return FALSE;
    IDirect3D9 *d = make(D3D_SDK_VERSION); step = "Direct3DCreate9"; err = E_FAIL; if (!d) return FALSE;
    D3DADAPTER_IDENTIFIER9 id; if (SUCCEEDED(IDirect3D9_GetAdapterIdentifier(d, 0, 0, &id))) lstrcpynA(gpu, id.Description, 255);
    D3DPRESENT_PARAMETERS p = {.BackBufferWidth = W, .BackBufferHeight = H, .BackBufferFormat = D3DFMT_X8R8G8B8, .BackBufferCount = 1, .SwapEffect = D3DSWAPEFFECT_DISCARD, .hDeviceWindow = win, .Windowed = TRUE, .EnableAutoDepthStencil = TRUE, .AutoDepthStencilFormat = D3DFMT_D24S8, .PresentationInterval = D3DPRESENT_INTERVAL_IMMEDIATE};
    TRY("CreateDevice", IDirect3D9_CreateDevice(d, 0, D3DDEVTYPE_HAL, win, D3DCREATE_HARDWARE_VERTEXPROCESSING, &p, &d9));
    void *q; TRY("CreateVertexBuffer", IDirect3DDevice9_CreateVertexBuffer(d9, sizeof(vb), D3DUSAGE_WRITEONLY, D3DFVF_XYZ | D3DFVF_NORMAL | D3DFVF_TEX1, D3DPOOL_DEFAULT, &v9, NULL)); IDirect3DVertexBuffer9_Lock(v9, 0, 0, &q, 0); memcpy(q, vb, sizeof(vb)); IDirect3DVertexBuffer9_Unlock(v9);
    TRY("CreateIndexBuffer", IDirect3DDevice9_CreateIndexBuffer(d9, sizeof(ib), D3DUSAGE_WRITEONLY, D3DFMT_INDEX16, D3DPOOL_DEFAULT, &i9, NULL)); IDirect3DIndexBuffer9_Lock(i9, 0, 0, &q, 0); memcpy(q, ib, sizeof(ib)); IDirect3DIndexBuffer9_Unlock(i9);
    D3DLOCKED_RECT r; TRY("CreateTexture", IDirect3DDevice9_CreateTexture(d9, 64, 64, 1, 0, D3DFMT_A8R8G8B8, D3DPOOL_MANAGED, &t9, NULL)); IDirect3DTexture9_LockRect(t9, 0, &r, NULL, 0); for (int y = 0; y < 64; y++) memcpy((char *) r.pBits + y * r.Pitch, tex + y * 64, 256); IDirect3DTexture9_UnlockRect(t9, 0);
    IDirect3DDevice9_SetStreamSource(d9, 0, v9, 0, sizeof(vertex)); IDirect3DDevice9_SetIndices(d9, i9); IDirect3DDevice9_SetFVF(d9, D3DFVF_XYZ | D3DFVF_NORMAL | D3DFVF_TEX1); IDirect3DDevice9_SetTexture(d9, 0, (IDirect3DBaseTexture9 *) t9);
    static const mat one = {{{1,0,0,0},{0,1,0,0},{0,0,1,0},{0,0,0,1}}}; IDirect3DDevice9_SetTransform(d9, D3DTS_VIEW, (D3DMATRIX *) &one); /* no Direct3D 9 o centro do ponto fica no canto: meio ponto de deslocamento alinha a imagem com a das outras APIs */ mat pj = PROJ; pj.m[2][0] -= 1.0f / W; pj.m[2][1] += 1.0f / H; IDirect3DDevice9_SetTransform(d9, D3DTS_PROJECTION, (D3DMATRIX *) &pj);
    D3DLIGHT9 l = {.Type = D3DLIGHT_DIRECTIONAL, .Diffuse = {0.75f, 0.75f, 0.75f, 1}, .Direction = {-0.4f, -0.6f, 0.6928f}}; IDirect3DDevice9_SetLight(d9, 0, &l); IDirect3DDevice9_LightEnable(d9, 0, TRUE); IDirect3DDevice9_SetRenderState(d9, D3DRS_LIGHTING, TRUE); IDirect3DDevice9_SetRenderState(d9, D3DRS_AMBIENT, 0xFF404040);
    IDirect3DDevice9_SetRenderState(d9, D3DRS_CULLMODE, D3DCULL_NONE); IDirect3DDevice9_SetSamplerState(d9, 0, D3DSAMP_MINFILTER, D3DTEXF_LINEAR); IDirect3DDevice9_SetSamplerState(d9, 0, D3DSAMP_MAGFILTER, D3DTEXF_LINEAR);
    IDirect3DDevice9_SetTextureStageState(d9, 0, D3DTSS_COLOROP, D3DTOP_MODULATE); IDirect3DDevice9_SetTextureStageState(d9, 0, D3DTSS_COLORARG1, D3DTA_TEXTURE); IDirect3DDevice9_SetTextureStageState(d9, 0, D3DTSS_COLORARG2, D3DTA_DIFFUSE);
    return loop(frames, draw9);
}

/* ------------------------------------------------------------------ os mesmos cálculos em HLSL, para o 11 e o 12 */
static const char HLSL[] = "cbuffer C:register(b0){row_major float4x4 wvp;row_major float4x4 w;float4 tint;};Texture2D t:register(t0);SamplerState s:register(s0);struct V{float4 p:SV_Position;float4 c:COLOR;float2 u:TEXCOORD;};"
    "V vs(float3 p:POSITION,float3 n:NORMAL,float2 u:TEXCOORD){V o;o.p=mul(float4(p,1),wvp);o.c=saturate(0.25+0.75*max(0,dot(mul(n,(float3x3)w),float3(0.4,0.6,-0.6928))))*tint;o.u=u;return o;}float4 ps(V i):SV_Target{return float4((t.Sample(s,i.u)*i.c).rgb,1);}";
typedef struct { mat wvp, w; float tint[4]; } constants;
static constants cube(int i, int f) { constants c; c.w = world(i, f); c.wvp = mul(c.w, PROJ); c.tint[0] = c.tint[2] = c.tint[3] = 1; c.tint[1] = tint ? 0.4f : 1; return c; }
static HRESULT compile(const char *entry, const char *target, ID3DBlob **out) { static pD3DCompile f; if (!f) f = (pD3DCompile) get("d3dcompiler_47.dll", "D3DCompile"); return f ? f(HLSL, sizeof(HLSL) - 1, "cena", NULL, NULL, entry, target, 0, 0, out, NULL) : E_NOINTERFACE; }
static void describe(IDXGIAdapter *a) { DXGI_ADAPTER_DESC d; if (a && SUCCEEDED(IDXGIAdapter_GetDesc(a, &d))) WideCharToMultiByte(CP_UTF8, 0, d.Description, -1, gpu, 255, NULL, NULL); }

static ID3D11Device *d11; static ID3D11DeviceContext *c11; static IDXGISwapChain *s11; static ID3D11RenderTargetView *r11; static ID3D11DepthStencilView *z11; static ID3D11Buffer *k11;
static BOOL draw11(int f, BOOL want) {
    static const float bg[4] = {16 / 255.f, 16 / 255.f, 24 / 255.f, 1}; ID3D11DeviceContext_OMSetRenderTargets(c11, 1, &r11, z11); ID3D11DeviceContext_ClearRenderTargetView(c11, r11, bg); ID3D11DeviceContext_ClearDepthStencilView(c11, z11, D3D11_CLEAR_DEPTH, 1, 0);
    for (int i = 0; i < CUBES; i++) { constants c = cube(i, f); D3D11_MAPPED_SUBRESOURCE m; TRY("Map", ID3D11DeviceContext_Map(c11, (ID3D11Resource *) k11, 0, D3D11_MAP_WRITE_DISCARD, 0, &m)); memcpy(m.pData, &c, sizeof(c)); ID3D11DeviceContext_Unmap(c11, (ID3D11Resource *) k11, 0); ID3D11DeviceContext_DrawIndexed(c11, 36, 0, 0); }
    if (want) {
        ID3D11Texture2D *b, *s; D3D11_TEXTURE2D_DESC d; D3D11_MAPPED_SUBRESOURCE m; TRY("GetBuffer", IDXGISwapChain_GetBuffer(s11, 0, &IID_ID3D11Texture2D, (void **) &b)); ID3D11Texture2D_GetDesc(b, &d); d.Usage = D3D11_USAGE_STAGING; d.BindFlags = 0; d.CPUAccessFlags = D3D11_CPU_ACCESS_READ; d.MiscFlags = 0;
        TRY("textura de leitura", ID3D11Device_CreateTexture2D(d11, &d, NULL, &s)); ID3D11DeviceContext_CopyResource(c11, (ID3D11Resource *) s, (ID3D11Resource *) b); TRY("ler o quadro", ID3D11DeviceContext_Map(c11, (ID3D11Resource *) s, 0, D3D11_MAP_READ, 0, &m)); keep(m.pData, m.RowPitch, FALSE, FALSE); ID3D11DeviceContext_Unmap(c11, (ID3D11Resource *) s, 0); ID3D11Texture2D_Release(s); ID3D11Texture2D_Release(b);
    }
    TRY("Present", IDXGISwapChain_Present(s11, 0, 0)); return TRUE;
}
static BOOL run11(int frames) {
    PFN_D3D11_CREATE_DEVICE_AND_SWAP_CHAIN make = get("d3d11.dll", "D3D11CreateDeviceAndSwapChain"); step = "d3d11.dll"; err = E_NOINTERFACE; if (!make) return FALSE;
    DXGI_SWAP_CHAIN_DESC s = {.BufferDesc = {W, H, {0, 1}, DXGI_FORMAT_B8G8R8A8_UNORM}, .SampleDesc = {1, 0}, .BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT, .BufferCount = 1, .OutputWindow = win, .Windowed = TRUE}; D3D_FEATURE_LEVEL want[] = {D3D_FEATURE_LEVEL_11_0, D3D_FEATURE_LEVEL_10_1, D3D_FEATURE_LEVEL_10_0}, got;
    TRY("D3D11CreateDevice", make(NULL, D3D_DRIVER_TYPE_HARDWARE, NULL, 0, want, 3, D3D11_SDK_VERSION, &s, &s11, &d11, &got, &c11));
    IDXGIDevice *g; IDXGIAdapter *a; if (SUCCEEDED(ID3D11Device_QueryInterface(d11, &IID_IDXGIDevice, (void **) &g)) && SUCCEEDED(IDXGIDevice_GetAdapter(g, &a))) describe(a); sprintf(gpu + lstrlenA(gpu), " (nivel %x.%x)", got >> 12, got >> 8 & 15);
    ID3D11Texture2D *b, *z; TRY("GetBuffer", IDXGISwapChain_GetBuffer(s11, 0, &IID_ID3D11Texture2D, (void **) &b)); TRY("CreateRenderTargetView", ID3D11Device_CreateRenderTargetView(d11, (ID3D11Resource *) b, NULL, &r11)); ID3D11Texture2D_Release(b);
    D3D11_TEXTURE2D_DESC zd = {W, H, 1, 1, DXGI_FORMAT_D24_UNORM_S8_UINT, {1, 0}, D3D11_USAGE_DEFAULT, D3D11_BIND_DEPTH_STENCIL}; TRY("profundidade", ID3D11Device_CreateTexture2D(d11, &zd, NULL, &z)); TRY("CreateDepthStencilView", ID3D11Device_CreateDepthStencilView(d11, (ID3D11Resource *) z, NULL, &z11));
    ID3DBlob *vs, *ps; ID3D11VertexShader *v; ID3D11PixelShader *p; TRY("compilar o vertex shader", compile("vs", "vs_4_0", &vs)); TRY("compilar o pixel shader", compile("ps", "ps_4_0", &ps));
    TRY("CreateVertexShader", ID3D11Device_CreateVertexShader(d11, ID3D10Blob_GetBufferPointer(vs), ID3D10Blob_GetBufferSize(vs), NULL, &v)); TRY("CreatePixelShader", ID3D11Device_CreatePixelShader(d11, ID3D10Blob_GetBufferPointer(ps), ID3D10Blob_GetBufferSize(ps), NULL, &p));
    D3D11_INPUT_ELEMENT_DESC e[] = {{"POSITION", 0, DXGI_FORMAT_R32G32B32_FLOAT, 0, 0}, {"NORMAL", 0, DXGI_FORMAT_R32G32B32_FLOAT, 0, 12}, {"TEXCOORD", 0, DXGI_FORMAT_R32G32_FLOAT, 0, 24}}; ID3D11InputLayout *l; TRY("CreateInputLayout", ID3D11Device_CreateInputLayout(d11, e, 3, ID3D10Blob_GetBufferPointer(vs), ID3D10Blob_GetBufferSize(vs), &l));
    D3D11_BUFFER_DESC bd = {sizeof(vb), D3D11_USAGE_IMMUTABLE, D3D11_BIND_VERTEX_BUFFER}; D3D11_SUBRESOURCE_DATA bs = {vb}; ID3D11Buffer *v11, *i11; TRY("CreateBuffer", ID3D11Device_CreateBuffer(d11, &bd, &bs, &v11)); bd.ByteWidth = sizeof(ib); bd.BindFlags = D3D11_BIND_INDEX_BUFFER; bs.pSysMem = ib; TRY("CreateBuffer", ID3D11Device_CreateBuffer(d11, &bd, &bs, &i11));
    D3D11_BUFFER_DESC kd = {(sizeof(constants) + 15) & ~15u, D3D11_USAGE_DYNAMIC, D3D11_BIND_CONSTANT_BUFFER, D3D11_CPU_ACCESS_WRITE}; TRY("CreateBuffer", ID3D11Device_CreateBuffer(d11, &kd, NULL, &k11));
    D3D11_TEXTURE2D_DESC td = {64, 64, 1, 1, DXGI_FORMAT_B8G8R8A8_UNORM, {1, 0}, D3D11_USAGE_IMMUTABLE, D3D11_BIND_SHADER_RESOURCE}; D3D11_SUBRESOURCE_DATA ts = {tex, 256}; ID3D11Texture2D *t; ID3D11ShaderResourceView *tv; TRY("CreateTexture2D", ID3D11Device_CreateTexture2D(d11, &td, &ts, &t)); TRY("CreateShaderResourceView", ID3D11Device_CreateShaderResourceView(d11, (ID3D11Resource *) t, NULL, &tv));
    D3D11_SAMPLER_DESC sd = {D3D11_FILTER_MIN_MAG_MIP_LINEAR, D3D11_TEXTURE_ADDRESS_WRAP, D3D11_TEXTURE_ADDRESS_WRAP, D3D11_TEXTURE_ADDRESS_WRAP, 0, 1, D3D11_COMPARISON_NEVER, {0}, 0, D3D11_FLOAT32_MAX}; ID3D11SamplerState *sm; TRY("CreateSamplerState", ID3D11Device_CreateSamplerState(d11, &sd, &sm));
    D3D11_RASTERIZER_DESC rd = {.FillMode = D3D11_FILL_SOLID, .CullMode = D3D11_CULL_NONE, .DepthClipEnable = TRUE}; ID3D11RasterizerState *rs; TRY("CreateRasterizerState", ID3D11Device_CreateRasterizerState(d11, &rd, &rs));
    UINT st = sizeof(vertex), of = 0; D3D11_VIEWPORT vp = {0, 0, W, H, 0, 1}; ID3D11DeviceContext_IASetInputLayout(c11, l); ID3D11DeviceContext_IASetVertexBuffers(c11, 0, 1, &v11, &st, &of); ID3D11DeviceContext_IASetIndexBuffer(c11, i11, DXGI_FORMAT_R16_UINT, 0); ID3D11DeviceContext_IASetPrimitiveTopology(c11, D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
    ID3D11DeviceContext_VSSetShader(c11, v, NULL, 0); ID3D11DeviceContext_VSSetConstantBuffers(c11, 0, 1, &k11); ID3D11DeviceContext_PSSetShader(c11, p, NULL, 0); ID3D11DeviceContext_PSSetShaderResources(c11, 0, 1, &tv); ID3D11DeviceContext_PSSetSamplers(c11, 0, 1, &sm); ID3D11DeviceContext_RSSetState(c11, rs); ID3D11DeviceContext_RSSetViewports(c11, 1, &vp);
    return loop(frames, draw11);
}

/* ------------------------------------------------------------------ Direct3D 12 */
static ID3D12Device *d12; static ID3D12CommandQueue *q12; static IDXGISwapChain3 *s12; static ID3D12Resource *back[2], *z12, *up12, *tx12, *rb12; static ID3D12DescriptorHeap *hr, *hz, *hs; static ID3D12CommandAllocator *a12; static ID3D12GraphicsCommandList *l12; static ID3D12Fence *f12; static UINT64 fv; static HANDLE ev; static ID3D12RootSignature *rs12; static ID3D12PipelineState *ps12; static UINT rinc;
static void barrier(ID3D12Resource *r, D3D12_RESOURCE_STATES a, D3D12_RESOURCE_STATES b) { D3D12_RESOURCE_BARRIER x = {.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION}; x.Transition.pResource = r; x.Transition.Subresource = 0; x.Transition.StateBefore = a; x.Transition.StateAfter = b; ID3D12GraphicsCommandList_ResourceBarrier(l12, 1, &x); }
static BOOL submit(void) { TRY("Close", ID3D12GraphicsCommandList_Close(l12)); ID3D12CommandList *x = (ID3D12CommandList *) l12; ID3D12CommandQueue_ExecuteCommandLists(q12, 1, &x); return TRUE; }
static BOOL settle(void) { TRY("Signal", ID3D12CommandQueue_Signal(q12, f12, ++fv)); if (ID3D12Fence_GetCompletedValue(f12) < fv) { TRY("SetEventOnCompletion", ID3D12Fence_SetEventOnCompletion(f12, fv, ev)); if (WaitForSingleObject(ev, 20000) != WAIT_OBJECT_0) { step = "a GPU não respondeu"; err = E_FAIL; return FALSE; } } TRY("GetDeviceRemovedReason", ID3D12Device_GetDeviceRemovedReason(d12)); return TRUE; }
static D3D12_CPU_DESCRIPTOR_HANDLE cpu(ID3D12DescriptorHeap *h) { return ID3D12DescriptorHeap_GetCPUDescriptorHandleForHeapStart(h); }
static HRESULT buffer(UINT64 n, D3D12_HEAP_TYPE type, D3D12_RESOURCE_STATES st, ID3D12Resource **out) { D3D12_HEAP_PROPERTIES hp = {.Type = type}; D3D12_RESOURCE_DESC d = {.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER, .Width = n, .Height = 1, .DepthOrArraySize = 1, .MipLevels = 1, .SampleDesc = {1, 0}, .Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR}; return ID3D12Device_CreateCommittedResource(d12, &hp, D3D12_HEAP_FLAG_NONE, &d, st, NULL, &IID_ID3D12Resource, (void **) out); }
static BOOL draw12(int f, BOOL want) {
    UINT n = IDXGISwapChain3_GetCurrentBackBufferIndex(s12); ID3D12CommandAllocator_Reset(a12); TRY("Reset", ID3D12GraphicsCommandList_Reset(l12, a12, ps12)); static const float bg[4] = {16 / 255.f, 16 / 255.f, 24 / 255.f, 1};
    D3D12_CPU_DESCRIPTOR_HANDLE r = cpu(hr), z = cpu(hz); r.ptr += n * rinc; D3D12_VIEWPORT vp = {0, 0, W, H, 0, 1}; D3D12_RECT sc = {0, 0, W, H}; D3D12_GPU_DESCRIPTOR_HANDLE g = ID3D12DescriptorHeap_GetGPUDescriptorHandleForHeapStart(hs);
    D3D12_GPU_VIRTUAL_ADDRESS at = ID3D12Resource_GetGPUVirtualAddress(up12); D3D12_VERTEX_BUFFER_VIEW v = {at, sizeof(vb), sizeof(vertex)}; D3D12_INDEX_BUFFER_VIEW i = {at + 1024, sizeof(ib), DXGI_FORMAT_R16_UINT};
    barrier(back[n], D3D12_RESOURCE_STATE_PRESENT, D3D12_RESOURCE_STATE_RENDER_TARGET); ID3D12GraphicsCommandList_OMSetRenderTargets(l12, 1, &r, FALSE, &z); ID3D12GraphicsCommandList_ClearRenderTargetView(l12, r, bg, 0, NULL); ID3D12GraphicsCommandList_ClearDepthStencilView(l12, z, D3D12_CLEAR_FLAG_DEPTH, 1, 0, 0, NULL);
    ID3D12GraphicsCommandList_SetGraphicsRootSignature(l12, rs12); ID3D12GraphicsCommandList_SetDescriptorHeaps(l12, 1, &hs); ID3D12GraphicsCommandList_SetGraphicsRootDescriptorTable(l12, 1, g); ID3D12GraphicsCommandList_RSSetViewports(l12, 1, &vp); ID3D12GraphicsCommandList_RSSetScissorRects(l12, 1, &sc);
    ID3D12GraphicsCommandList_IASetPrimitiveTopology(l12, D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST); ID3D12GraphicsCommandList_IASetVertexBuffers(l12, 0, 1, &v); ID3D12GraphicsCommandList_IASetIndexBuffer(l12, &i);
    for (int k = 0; k < CUBES; k++) { constants c = cube(k, f); ID3D12GraphicsCommandList_SetGraphicsRoot32BitConstants(l12, 0, sizeof(c) / 4, &c, 0); ID3D12GraphicsCommandList_DrawIndexedInstanced(l12, 36, 1, 0, 0, 0); }
    if (want) {
        D3D12_TEXTURE_COPY_LOCATION a = {.pResource = back[n], .Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX}, b = {.pResource = rb12, .Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT}; b.PlacedFootprint.Footprint.Format = DXGI_FORMAT_R8G8B8A8_UNORM; b.PlacedFootprint.Footprint.Width = W; b.PlacedFootprint.Footprint.Height = H; b.PlacedFootprint.Footprint.Depth = 1; b.PlacedFootprint.Footprint.RowPitch = W * 4;
        barrier(back[n], D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_COPY_SOURCE); ID3D12GraphicsCommandList_CopyTextureRegion(l12, &b, 0, 0, 0, &a, NULL); barrier(back[n], D3D12_RESOURCE_STATE_COPY_SOURCE, D3D12_RESOURCE_STATE_PRESENT);
    } else barrier(back[n], D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_PRESENT);
    if (!submit()) return FALSE;
    TRY("Present", IDXGISwapChain3_Present(s12, 0, 0)); if (!settle()) return FALSE;
    if (want) { void *p; TRY("ler o quadro", ID3D12Resource_Map(rb12, 0, NULL, &p)); keep(p, W * 4, TRUE, FALSE); ID3D12Resource_Unmap(rb12, 0, NULL); }
    return TRUE;
}
static BOOL run12(int frames) {
    PFN_D3D12_CREATE_DEVICE make = get("d3d12.dll", "D3D12CreateDevice"); PFN_D3D12_SERIALIZE_ROOT_SIGNATURE ser = get("d3d12.dll", "D3D12SerializeRootSignature"); HRESULT (WINAPI *fac)(UINT, REFIID, void **) = get("dxgi.dll", "CreateDXGIFactory2"); step = "d3d12.dll"; err = E_NOINTERFACE; if (!make || !ser || !fac) return FALSE;
    IDXGIFactory4 *g; IDXGIAdapter *ad; TRY("CreateDXGIFactory2", fac(0, &IID_IDXGIFactory4, (void **) &g)); if (SUCCEEDED(IDXGIFactory4_EnumAdapters(g, 0, &ad))) describe(ad); TRY("D3D12CreateDevice", make(NULL, D3D_FEATURE_LEVEL_11_0, &IID_ID3D12Device, (void **) &d12));
    D3D12_COMMAND_QUEUE_DESC qd = {0}; TRY("CreateCommandQueue", ID3D12Device_CreateCommandQueue(d12, &qd, &IID_ID3D12CommandQueue, (void **) &q12));
    DXGI_SWAP_CHAIN_DESC1 sd = {.Width = W, .Height = H, .Format = DXGI_FORMAT_R8G8B8A8_UNORM, .SampleDesc = {1, 0}, .BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT, .BufferCount = 2, .SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD}; IDXGISwapChain1 *s1; TRY("CreateSwapChainForHwnd", IDXGIFactory4_CreateSwapChainForHwnd(g, (IUnknown *) q12, win, &sd, NULL, NULL, &s1)); TRY("IDXGISwapChain3", IDXGISwapChain1_QueryInterface(s1, &IID_IDXGISwapChain3, (void **) &s12));
    D3D12_DESCRIPTOR_HEAP_DESC h = {D3D12_DESCRIPTOR_HEAP_TYPE_RTV, 2}; TRY("heap", ID3D12Device_CreateDescriptorHeap(d12, &h, &IID_ID3D12DescriptorHeap, (void **) &hr)); h.Type = D3D12_DESCRIPTOR_HEAP_TYPE_DSV; h.NumDescriptors = 1; TRY("heap", ID3D12Device_CreateDescriptorHeap(d12, &h, &IID_ID3D12DescriptorHeap, (void **) &hz)); h.Type = D3D12_DESCRIPTOR_HEAP_TYPE_CBV_SRV_UAV; h.Flags = D3D12_DESCRIPTOR_HEAP_FLAG_SHADER_VISIBLE; TRY("heap", ID3D12Device_CreateDescriptorHeap(d12, &h, &IID_ID3D12DescriptorHeap, (void **) &hs));
    rinc = ID3D12Device_GetDescriptorHandleIncrementSize(d12, D3D12_DESCRIPTOR_HEAP_TYPE_RTV); for (UINT i = 0; i < 2; i++) { TRY("GetBuffer", IDXGISwapChain3_GetBuffer(s12, i, &IID_ID3D12Resource, (void **) &back[i])); D3D12_CPU_DESCRIPTOR_HANDLE c = cpu(hr); c.ptr += i * rinc; ID3D12Device_CreateRenderTargetView(d12, back[i], NULL, c); }
    D3D12_HEAP_PROPERTIES hp = {.Type = D3D12_HEAP_TYPE_DEFAULT}; D3D12_RESOURCE_DESC zd = {.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D, .Width = W, .Height = H, .DepthOrArraySize = 1, .MipLevels = 1, .Format = DXGI_FORMAT_D32_FLOAT, .SampleDesc = {1, 0}, .Flags = D3D12_RESOURCE_FLAG_ALLOW_DEPTH_STENCIL}; D3D12_CLEAR_VALUE cv = {.Format = DXGI_FORMAT_D32_FLOAT, .DepthStencil = {1, 0}};
    TRY("profundidade", ID3D12Device_CreateCommittedResource(d12, &hp, D3D12_HEAP_FLAG_NONE, &zd, D3D12_RESOURCE_STATE_DEPTH_WRITE, &cv, &IID_ID3D12Resource, (void **) &z12)); ID3D12Device_CreateDepthStencilView(d12, z12, NULL, cpu(hz));
    TRY("buffer", buffer(65536, D3D12_HEAP_TYPE_UPLOAD, D3D12_RESOURCE_STATE_GENERIC_READ, &up12)); TRY("buffer", buffer(W * H * 4, D3D12_HEAP_TYPE_READBACK, D3D12_RESOURCE_STATE_COPY_DEST, &rb12)); char *m; TRY("Map", ID3D12Resource_Map(up12, 0, NULL, (void **) &m)); memcpy(m, vb, sizeof(vb)); memcpy(m + 1024, ib, sizeof(ib)); for (int y = 0; y < 64; y++) memcpy(m + 4096 + y * 256, tex + y * 64, 256);
    D3D12_RESOURCE_DESC td = {.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D, .Width = 64, .Height = 64, .DepthOrArraySize = 1, .MipLevels = 1, .Format = DXGI_FORMAT_B8G8R8A8_UNORM, .SampleDesc = {1, 0}}; TRY("textura", ID3D12Device_CreateCommittedResource(d12, &hp, D3D12_HEAP_FLAG_NONE, &td, D3D12_RESOURCE_STATE_COPY_DEST, NULL, &IID_ID3D12Resource, (void **) &tx12)); ID3D12Device_CreateShaderResourceView(d12, tx12, NULL, cpu(hs));
    D3D12_DESCRIPTOR_RANGE ra = {D3D12_DESCRIPTOR_RANGE_TYPE_SRV, 1, 0, 0, 0}; D3D12_ROOT_PARAMETER rp[2] = {{.ParameterType = D3D12_ROOT_PARAMETER_TYPE_32BIT_CONSTANTS, .Constants = {0, 0, sizeof(constants) / 4}}, {.ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE, .DescriptorTable = {1, &ra}, .ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL}};
    D3D12_STATIC_SAMPLER_DESC ss = {.Filter = D3D12_FILTER_MIN_MAG_MIP_LINEAR, .AddressU = D3D12_TEXTURE_ADDRESS_MODE_WRAP, .AddressV = D3D12_TEXTURE_ADDRESS_MODE_WRAP, .AddressW = D3D12_TEXTURE_ADDRESS_MODE_WRAP, .MaxLOD = D3D12_FLOAT32_MAX, .ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL}; D3D12_ROOT_SIGNATURE_DESC rd = {2, rp, 1, &ss, D3D12_ROOT_SIGNATURE_FLAG_ALLOW_INPUT_ASSEMBLER_INPUT_LAYOUT}; ID3DBlob *sb, *vs, *ps;
    TRY("D3D12SerializeRootSignature", ser(&rd, D3D_ROOT_SIGNATURE_VERSION_1, &sb, NULL)); TRY("CreateRootSignature", ID3D12Device_CreateRootSignature(d12, 0, ID3D10Blob_GetBufferPointer(sb), ID3D10Blob_GetBufferSize(sb), &IID_ID3D12RootSignature, (void **) &rs12)); TRY("compilar o vertex shader", compile("vs", "vs_5_0", &vs)); TRY("compilar o pixel shader", compile("ps", "ps_5_0", &ps));
    D3D12_INPUT_ELEMENT_DESC e[] = {{"POSITION", 0, DXGI_FORMAT_R32G32B32_FLOAT, 0, 0}, {"NORMAL", 0, DXGI_FORMAT_R32G32B32_FLOAT, 0, 12}, {"TEXCOORD", 0, DXGI_FORMAT_R32G32_FLOAT, 0, 24}}; D3D12_GRAPHICS_PIPELINE_STATE_DESC pd = {.pRootSignature = rs12, .VS = {ID3D10Blob_GetBufferPointer(vs), ID3D10Blob_GetBufferSize(vs)}, .PS = {ID3D10Blob_GetBufferPointer(ps), ID3D10Blob_GetBufferSize(ps)}, .SampleMask = ~0u, .InputLayout = {e, 3}, .PrimitiveTopologyType = D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE, .NumRenderTargets = 1, .RTVFormats = {DXGI_FORMAT_R8G8B8A8_UNORM}, .DSVFormat = DXGI_FORMAT_D32_FLOAT, .SampleDesc = {1, 0}};
    pd.RasterizerState.FillMode = D3D12_FILL_MODE_SOLID; pd.RasterizerState.CullMode = D3D12_CULL_MODE_NONE; pd.RasterizerState.DepthClipEnable = TRUE; pd.BlendState.RenderTarget[0].RenderTargetWriteMask = 15; pd.DepthStencilState.DepthEnable = TRUE; pd.DepthStencilState.DepthWriteMask = D3D12_DEPTH_WRITE_MASK_ALL; pd.DepthStencilState.DepthFunc = D3D12_COMPARISON_FUNC_LESS;
    TRY("CreateGraphicsPipelineState", ID3D12Device_CreateGraphicsPipelineState(d12, &pd, &IID_ID3D12PipelineState, (void **) &ps12)); TRY("CreateCommandAllocator", ID3D12Device_CreateCommandAllocator(d12, D3D12_COMMAND_LIST_TYPE_DIRECT, &IID_ID3D12CommandAllocator, (void **) &a12)); TRY("CreateCommandList", ID3D12Device_CreateCommandList(d12, 0, D3D12_COMMAND_LIST_TYPE_DIRECT, a12, NULL, &IID_ID3D12GraphicsCommandList, (void **) &l12)); TRY("CreateFence", ID3D12Device_CreateFence(d12, 0, D3D12_FENCE_FLAG_NONE, &IID_ID3D12Fence, (void **) &f12)); ev = CreateEventA(NULL, FALSE, FALSE, NULL);
    D3D12_TEXTURE_COPY_LOCATION a = {.pResource = up12, .Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT}, b = {.pResource = tx12, .Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX}; a.PlacedFootprint.Offset = 4096; a.PlacedFootprint.Footprint.Format = DXGI_FORMAT_B8G8R8A8_UNORM; a.PlacedFootprint.Footprint.Width = 64; a.PlacedFootprint.Footprint.Height = 64; a.PlacedFootprint.Footprint.Depth = 1; a.PlacedFootprint.Footprint.RowPitch = 256;
    ID3D12GraphicsCommandList_CopyTextureRegion(l12, &b, 0, 0, 0, &a, NULL); barrier(tx12, D3D12_RESOURCE_STATE_COPY_DEST, D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE); if (!submit() || !settle()) return FALSE;
    return loop(frames, draw12);
}

/* ------------------------------------------------------------------ OpenGL antigo, como nos jogos dos anos 2000 */
static HDC dcg; static void (WINAPI *pBegin)(GLenum), (WINAPI *pEnd)(void), (WINAPI *pClear)(GLbitfield), (WINAPI *pLoad)(const GLfloat *), (WINAPI *pMode)(GLenum), (WINAPI *pDraw)(GLenum, GLsizei, GLenum, const void *), (WINAPI *pMat)(GLenum, GLenum, const GLfloat *), (WINAPI *pRead)(GLint, GLint, GLsizei, GLsizei, GLenum, GLenum, void *), (WINAPI *pFinish)(void); static BOOL (WINAPI *pSwap)(HDC);
static BOOL drawgl(int f, BOOL want) {
    pClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT); GLfloat m[4] = {1, tint ? 0.4f : 1, 1, 1}; pMat(GL_FRONT_AND_BACK, GL_AMBIENT_AND_DIFFUSE, m);
    for (int i = 0; i < CUBES; i++) { mat w = world(i, f); pLoad(&w.m[0][0]); pDraw(GL_TRIANGLES, 36, GL_UNSIGNED_SHORT, ib); }
    if (want) { static unsigned char b[MW * MH * 4]; pRead(0, 0, W, H, GL_RGBA, GL_UNSIGNED_BYTE, b); keep(b, W * 4, TRUE, TRUE); }
    pSwap(dcg); return TRUE;
}
static BOOL rungl(int frames) {
    HMODULE g = LoadLibraryA("opengl32.dll"); step = "opengl32.dll"; err = E_NOINTERFACE; if (!g) return FALSE;
#define G(t, n) t = (void *) GetProcAddress(g, n)
    HGLRC (WINAPI *cc)(HDC); BOOL (WINAPI *mc)(HDC, HGLRC); BOOL (WINAPI *spf)(HDC, int, const PIXELFORMATDESCRIPTOR *) = get("gdi32.dll", "SetPixelFormat"); int (WINAPI *cpf)(HDC, const PIXELFORMATDESCRIPTOR *) = get("gdi32.dll", "ChoosePixelFormat"); pSwap = get("gdi32.dll", "SwapBuffers"); G(cc, "wglCreateContext"); G(mc, "wglMakeCurrent");
    const GLubyte *(WINAPI *gs)(GLenum); void (WINAPI *en)(GLenum), (WINAPI *cl)(GLclampf, GLclampf, GLclampf, GLclampf), (WINAPI *lt)(GLenum, GLenum, const GLfloat *), (WINAPI *lm)(GLenum, const GLfloat *), (WINAPI *cs)(GLenum), (WINAPI *ap)(GLint, GLenum, GLsizei, const void *), (WINAPI *np)(GLenum, GLsizei, const void *), (WINAPI *ti)(GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, const void *), (WINAPI *tp)(GLenum, GLenum, GLint), (WINAPI *tc)(GLint, GLenum, GLsizei, const void *);
    G(gs, "glGetString"); G(en, "glEnable"); G(cl, "glClearColor"); G(lt, "glLightfv"); G(lm, "glLightModelfv"); G(cs, "glEnableClientState"); G(ap, "glVertexPointer"); G(np, "glNormalPointer"); G(tc, "glTexCoordPointer"); G(ti, "glTexImage2D"); G(tp, "glTexParameteri"); G(pClear, "glClear"); G(pLoad, "glLoadMatrixf"); G(pMode, "glMatrixMode"); G(pDraw, "glDrawElements"); G(pMat, "glMaterialfv"); G(pRead, "glReadPixels");
    PIXELFORMATDESCRIPTOR p = {.nSize = sizeof(p), .nVersion = 1, .dwFlags = PFD_DRAW_TO_WINDOW | PFD_SUPPORT_OPENGL | PFD_DOUBLEBUFFER, .cColorBits = 32, .cDepthBits = 24}; dcg = GetDC(win); step = "SetPixelFormat"; err = E_FAIL; if (!spf(dcg, cpf(dcg, &p), &p)) return FALSE; HGLRC rc = cc(dcg); step = "wglCreateContext"; if (!rc || !mc(dcg, rc)) return FALSE;
    const char *r = (const char *) gs(GL_RENDERER), *v = (const char *) gs(GL_VERSION); if (r) lstrcpynA(gpu, r, 200); if (v) { lstrcatA(gpu, " / "); lstrcpynA(gpu + lstrlenA(gpu), v, 50); }
    mat pj = PROJ; pj.m[2][2] = 2 * PROJ.m[2][2] - 1; pj.m[3][2] = 2 * PROJ.m[3][2]; pMode(GL_PROJECTION); pLoad(&pj.m[0][0]); pMode(GL_MODELVIEW); static const mat one = {{{1,0,0,0},{0,1,0,0},{0,0,1,0},{0,0,0,1}}}; pLoad(&one.m[0][0]);
    static const GLfloat d[4] = {0.4f, 0.6f, -0.6928f, 0}, c[4] = {0.75f, 0.75f, 0.75f, 1}, am[4] = {0.25f, 0.25f, 0.25f, 1}, no[4] = {0, 0, 0, 1}; lt(GL_LIGHT0, GL_POSITION, d); lt(GL_LIGHT0, GL_DIFFUSE, c); lt(GL_LIGHT0, GL_AMBIENT, no); lm(GL_LIGHT_MODEL_AMBIENT, am); en(GL_LIGHTING); en(GL_LIGHT0); en(GL_DEPTH_TEST); en(GL_TEXTURE_2D); cl(16 / 255.f, 16 / 255.f, 24 / 255.f, 1);
    ti(GL_TEXTURE_2D, 0, GL_RGBA, 64, 64, 0, GL_BGRA_EXT, GL_UNSIGNED_BYTE, tex); tp(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); tp(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    cs(GL_VERTEX_ARRAY); cs(GL_NORMAL_ARRAY); cs(GL_TEXTURE_COORD_ARRAY); ap(3, GL_FLOAT, sizeof(vertex), vb[0].p); np(GL_FLOAT, sizeof(vertex), vb[0].n); tc(2, GL_FLOAT, sizeof(vertex), vb[0].t);
    return loop(frames, drawgl);
}

/* ------------------------------------------------------------------ som: um lá de meio segundo pelo winmm */
static short pcm[22050]; static WAVEHDR wh; static HWAVEOUT wo;
static int sound(void) {
    MMRESULT (WINAPI *op)(LPHWAVEOUT, UINT, LPCWAVEFORMATEX, DWORD_PTR, DWORD_PTR, DWORD) = get("winmm.dll", "waveOutOpen"); MMRESULT (WINAPI *pr)(HWAVEOUT, LPWAVEHDR, UINT) = get("winmm.dll", "waveOutPrepareHeader"); MMRESULT (WINAPI *wr)(HWAVEOUT, LPWAVEHDR, UINT) = get("winmm.dll", "waveOutWrite"); if (!op || !pr || !wr) return -1;
    if (wo) return wh.dwFlags & WHDR_DONE ? (int) wr(wo, &wh, sizeof(wh)) : 0;
    for (int i = 0; i < 22050; i++) pcm[i] = (short) (9000 * sin(i * 2 * 3.14159265 * 440 / 44100)); WAVEFORMATEX f = {WAVE_FORMAT_PCM, 1, 44100, 88200, 2, 16, 0}; int e = (int) op(&wo, WAVE_MAPPER, &f, 0, 0, 0); if (e) return e; wh.lpData = (char *) pcm; wh.dwBufferLength = sizeof(pcm); pr(wo, &wh, sizeof(wh)); return (int) wr(wo, &wh, sizeof(wh));
}

/* A imagem em 16x12 médias de brilho: com o arquivo de referência, devolve a diferença média (0 a 255) para ele; sem o arquivo, ele é criado. */
static double compare(const char *path) {
    static unsigned char mine[192], ref[192]; DWORD n = 0; double d = 0;
    for (int cy = 0; cy < 12; cy++) for (int cx = 0; cx < 16; cx++) { unsigned s = 0, k = 0; for (int y = cy * H / 12; y < (cy + 1) * H / 12; y += 2) for (int x = cx * W / 16; x < (cx + 1) * W / 16; x += 2) { unsigned char *p = shot + (y * W + x) * 4; s += p[0] + p[1] * 2 + p[2]; k += 4; } mine[cy * 16 + cx] = (unsigned char) (s / k); }
    HANDLE f = CreateFileA(path, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
    if (f != INVALID_HANDLE_VALUE) { ReadFile(f, ref, 192, &n, NULL); CloseHandle(f); if (n != 192) return 255; for (int i = 0; i < 192; i++) d += mine[i] > ref[i] ? mine[i] - ref[i] : ref[i] - mine[i]; return d / 192; }
    f = CreateFileA(path, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, 0, NULL); if (f != INVALID_HANDLE_VALUE) { WriteFile(f, mine, 192, &n, NULL); CloseHandle(f); } return 0;
}

static void bmp(const char *path) {
    unsigned char h[54] = {'B', 'M'}; *(DWORD *) (h + 2) = 54 + W * H * 4; *(DWORD *) (h + 10) = 54; *(DWORD *) (h + 14) = 40; *(LONG *) (h + 18) = W; *(LONG *) (h + 22) = -H; h[26] = 1; h[28] = 32; DWORD n;
    HANDLE f = CreateFileA(path, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, 0, NULL); if (f == INVALID_HANDLE_VALUE) return; WriteFile(f, h, 54, &n, NULL); WriteFile(f, shot, W * H * 4, &n, NULL); CloseHandle(f);
}
void start(void) {
    char *a = GetCommandLineA(), *v[8]; int n = 0; BOOL q = FALSE; static char line[1024];
    while (*a && n < 8) { while (*a == ' ') a++; if (!*a) break; if (*a == '"') { v[n++] = ++a; q = TRUE; } else v[n++] = a; while (*a && (q ? *a != '"' : *a != ' ')) a++; q = FALSE; if (*a) *a++ = 0; }
    const char *api = n > 1 ? v[1] : "d3d9"; int frames = n > 2 ? atoi(v[2]) : 0, snd = -2; if (frames > MAXF) frames = MAXF;
    if (n > 5) { int w = atoi(v[5]), h = 0; for (char *c = v[5]; *c; c++) if (*c == 'x') h = atoi(c + 1); if (w >= 320 && w <= MW && h >= 200 && h <= MH && !(w & 63)) { W = w; H = h; PROJ.m[0][0] = PROJ.m[1][1] * H / W; } }
    WNDCLASSA wc = {.lpfnWndProc = proc, .hInstance = GetModuleHandleA(NULL), .hCursor = LoadCursorA(NULL, (LPCSTR) IDC_ARROW), .lpszClassName = "QuilCena"}; RegisterClassA(&wc); RECT r = {0, 0, W, H}; AdjustWindowRect(&r, WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU, FALSE);
    win = CreateWindowExA(0, "QuilCena", "Quil: cena de referencia", WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_VISIBLE, 20, 20, r.right - r.left, r.bottom - r.top, NULL, NULL, wc.hInstance, NULL); geometry(); pump(); if (n > 4 && !strcmp(v[4], "som")) snd = sound();
    double t0 = now(); BOOL ok = !strcmp(api, "d3d9") ? run9(frames) : !strcmp(api, "d3d11") ? run11(frames) : !strcmp(api, "d3d12") ? run12(frames) : rungl(frames); double total = now() - t0;
    for (int i = 1; i < frames_done; i++) { float x = ms[i]; int j = i; for (; j > 0 && ms[j - 1] > x; j--) ms[j] = ms[j - 1]; ms[j] = x; }
    if (ok && has_shot && n > 3 && strcmp(v[3], "-")) bmp(v[3]); double dif = n > 6 && ok && has_shot ? compare(v[6]) : -1; for (char *c = gpu; *c; c++) if (*c == '"' || *c == '\\') *c = ' ';
    sprintf(line, "{\"api\":\"%s\",\"ok\":%s,\"gpu\":\"%s\",\"quadros\":%d,\"mediana\":%.2f,\"p95\":%.2f,\"total\":%.0f,\"cor\":%d,\"som\":%d,\"difere\":%.1f,\"passo\":\"%s\",\"erro\":\"%08lx\"}\r\n", api, ok ? "true" : "false", gpu, frames_done, frames_done ? ms[frames_done / 2] : 0, frames_done ? ms[frames_done * 95 / 100] : 0, total, tint, snd, dif, ok ? "" : step, ok ? 0 : err);
    if (snd == 0) { double w = now(); while (!(wh.dwFlags & WHDR_DONE) && now() - w < 1500) Sleep(20); }
    DWORD x; WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), line, lstrlenA(line), &x, NULL); ExitProcess(ok ? 0 : quit ? 3 : 2);
}
