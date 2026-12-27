/* Programa de janela do Windows para os testes do Quil: desenha com o GDI, tem um botão, responde ao teclado e guarda a contagem num arquivo. */
#include "win.h"
static int count; static HWND button;
static void save(void) { DWORD n; HANDLE f = CreateFileA("contagem.txt", 0x40000000, 0, 0, 2, 0x80, 0); char c = '0' + count % 10; if (f != (HANDLE)-1) { WriteFile(f, &c, 1, &n, 0); CloseHandle(f); } }
static void load(void) { DWORD n; HANDLE f = CreateFileA("contagem.txt", 0x80000000, 1, 0, 3, 0x80, 0); char c = '0'; if (f != (HANDLE)-1) { ReadFile(f, &c, 1, &n, 0); CloseHandle(f); count = c - '0'; } }
static LRESULT CALLBACK proc(HWND w, UINT m, WPARAM a, LPARAM b) {
    if (m == 0x000F) { /* WM_PAINT */
        PAINTSTRUCT p; HDC d = BeginPaint(w, &p); RECT r = { 0, 0, 640, 90 }; char t[] = "Quil abriu este programa: 0"; HBRUSH h = CreateSolidBrush(0x00FF7C8B);
        FillRect(d, &r, h); DeleteObject(h); t[26] = '0' + count % 10; TextOutA(d, 20, 30, t, 27); EndPaint(w, &p); return 0; }
    if (m == 0x0111 || m == 0x0100) { count++; save(); InvalidateRect(w, 0, 1); if (m == 0x0111) SetFocus(w); return 0; } /* WM_COMMAND, WM_KEYDOWN */
    if (m == 0x0002) { PostQuitMessage(0); return 0; }
    return DefWindowProcA(w, m, a, b);
}
void start(void) {
    WNDCLASSA c = { 0 }; MSG m; HWND w; HINSTANCE i = GetModuleHandleA(0);
    load(); c.lpfnWndProc = proc; c.hInstance = i; c.hbrBackground = (HBRUSH)6; c.hCursor = LoadCursorA(0, (LPCSTR)32512); c.lpszClassName = "Quil"; RegisterClassA(&c);
    w = CreateWindowExA(0, "Quil", "Janela do Quil", 0x10CF0000, 40, 40, 480, 300, 0, 0, i, 0);
    button = CreateWindowExA(0, "BUTTON", "Contar", 0x50000000, 20, 120, 160, 60, w, (HMENU)1, i, 0);
    while (GetMessageA(&m, 0, 0, 0) > 0) { TranslateMessage(&m); DispatchMessageA(&m); }
    ExitProcess(0);
}
