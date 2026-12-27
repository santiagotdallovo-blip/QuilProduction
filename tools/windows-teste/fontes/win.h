/* O pouco da API do Windows que os programas de teste usam: declarado aqui para compilar com o clang do NDK, sem o SDK do Windows. */
typedef unsigned int UINT; typedef unsigned long DWORD; typedef unsigned short WORD; typedef int BOOL; typedef void *HANDLE; typedef HANDLE HWND, HDC, HBRUSH, HMENU, HINSTANCE, HCURSOR, HICON; typedef const char *LPCSTR; typedef long LONG; typedef unsigned char BYTE;
#ifdef _WIN64
typedef unsigned long long WPARAM; typedef long long LPARAM, LRESULT;
#else
typedef unsigned int WPARAM; typedef long LPARAM, LRESULT;
#endif
#define CALLBACK __stdcall
#define API __declspec(dllimport)
typedef struct { LONG left, top, right, bottom; } RECT; typedef struct { HDC hdc; BOOL e; RECT r; BOOL a, b; BYTE x[32]; } PAINTSTRUCT; typedef struct { LONG x, y; } POINT;
typedef struct { HWND w; UINT m; WPARAM a; LPARAM b; DWORD t; POINT p; DWORD z; } MSG; typedef LRESULT(CALLBACK *WNDPROC)(HWND, UINT, WPARAM, LPARAM);
typedef struct { UINT style; WNDPROC lpfnWndProc; int c1, c2; HINSTANCE hInstance; HICON hIcon; HCURSOR hCursor; HBRUSH hbrBackground; LPCSTR lpszMenuName, lpszClassName; } WNDCLASSA;
API HANDLE __stdcall GetStdHandle(DWORD); API BOOL __stdcall WriteFile(HANDLE, const void *, DWORD, DWORD *, void *); API BOOL __stdcall ReadFile(HANDLE, void *, DWORD, DWORD *, void *);
API HANDLE __stdcall CreateFileA(LPCSTR, DWORD, DWORD, void *, DWORD, DWORD, HANDLE); API BOOL __stdcall CloseHandle(HANDLE); API DWORD __stdcall GetCurrentDirectoryA(DWORD, char *); API char *__stdcall GetCommandLineA(void);
API void __stdcall ExitProcess(UINT); API HINSTANCE __stdcall GetModuleHandleA(LPCSTR);
API HDC __stdcall BeginPaint(HWND, PAINTSTRUCT *); API BOOL __stdcall EndPaint(HWND, const PAINTSTRUCT *); API int __stdcall FillRect(HDC, const RECT *, HBRUSH); API BOOL __stdcall InvalidateRect(HWND, const RECT *, BOOL); API HWND __stdcall SetFocus(HWND);
API void __stdcall PostQuitMessage(int); API LRESULT __stdcall DefWindowProcA(HWND, UINT, WPARAM, LPARAM); API HCURSOR __stdcall LoadCursorA(HINSTANCE, LPCSTR); API WORD __stdcall RegisterClassA(const WNDCLASSA *);
API HWND __stdcall CreateWindowExA(DWORD, LPCSTR, LPCSTR, DWORD, int, int, int, int, HWND, HMENU, HINSTANCE, void *); API BOOL __stdcall GetMessageA(MSG *, HWND, UINT, UINT); API BOOL __stdcall TranslateMessage(const MSG *); API LRESULT __stdcall DispatchMessageA(const MSG *);
API HBRUSH __stdcall CreateSolidBrush(DWORD); API BOOL __stdcall DeleteObject(HANDLE); API BOOL __stdcall TextOutA(HDC, int, int, LPCSTR, int);
