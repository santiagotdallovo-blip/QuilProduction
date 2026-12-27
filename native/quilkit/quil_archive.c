// Leitor de arquivos compactados (RAR 4 e 5, CAB, LHA, ISO, 7z sem LZMA, tar, cpio, xar, zip) com o libarchive.
// Roda num processo ISOLADO do Android: só recebe descritores já abertos e só escreve quadros num pipe. Nunca abre, cria
// ou apaga um arquivo: quem confere nomes, tamanhos e destino é o Quil, do outro lado do pipe.
//
// Quadros (inteiros em ordem de rede): 'F' formato | 'E' entrada | 'D' dados | 'e' fim da entrada | 'X' erro | 'Z' fim.
#include <errno.h>
#include <jni.h>
#include <locale.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/types.h>
#include <unistd.h>
#include "archive.h"
#include "archive_entry.h"

#define BLOCK (256 * 1024)

typedef struct { int fd; int64_t size; char *buf; } Volume;
typedef struct { int fd; int broken; } Out;

static void put(Out *o, const void *p, size_t n) {
    const char *c = p;
    while (n && !o->broken) {
        ssize_t w = write(o->fd, c, n);
        if (w < 0) { if (errno == EINTR) continue; o->broken = 1; return; }
        c += w; n -= (size_t) w;
    }
}
static void put32(Out *o, uint32_t v) { unsigned char b[4] = {v >> 24, v >> 16, v >> 8, v}; put(o, b, 4); }
static void put64(Out *o, int64_t v) { put32(o, (uint32_t) ((uint64_t) v >> 32)); put32(o, (uint32_t) v); }
static void text(Out *o, const char *s) { size_t n = s ? strlen(s) : 0; if (n > 8192) n = 8192; put32(o, (uint32_t) n); put(o, s, n); }
static void fail(Out *o, const char *s) { put(o, "X", 1); text(o, s ? s : "arquivo ilegivel"); }

static la_ssize_t on_read(struct archive *a, void *d, const void **out) {
    Volume *v = d; ssize_t n;
    do n = read(v->fd, v->buf, BLOCK); while (n < 0 && errno == EINTR);
    if (n < 0) { archive_set_error(a, errno, "falha de leitura"); return ARCHIVE_FATAL; }
    *out = v->buf; return n;
}
static la_int64_t on_skip(struct archive *a, void *d, la_int64_t n) {
    Volume *v = d; off64_t at = lseek64(v->fd, 0, SEEK_CUR); (void) a;
    if (at < 0) return 0;
    if (n > v->size - at) n = v->size - at;
    if (n <= 0 || lseek64(v->fd, n, SEEK_CUR) < 0) return 0;
    return n;
}
static la_int64_t on_seek(struct archive *a, void *d, la_int64_t off, int whence) {
    Volume *v = d; off64_t r = lseek64(v->fd, off, whence);
    if (r < 0) { archive_set_error(a, errno, "o arquivo nao permite voltar"); return ARCHIVE_FATAL; }
    return r;
}
static int on_switch(struct archive *a, void *d1, void *d2) { Volume *v = d2; (void) a; (void) d1; lseek64(v->fd, 0, SEEK_SET); return ARCHIVE_OK; }

/** Modo 0 = listar, 1 = extrair tudo, 2 = conferir (le e descomprime sem devolver os dados). [only] = indice da entrada ou -1. */
JNIEXPORT void JNICALL
Java_com_santiovox_quilproduction_runtime_NativeArchive_run(JNIEnv *env, jclass cls, jintArray fds, jint out, jint mode, jstring password, jintArray only) {
    (void) cls;
    setlocale(LC_ALL, "C.UTF-8");
    Out o = {out, 0};
    jsize count = (*env)->GetArrayLength(env, fds);
    jint *f = (*env)->GetIntArrayElements(env, fds, NULL);
    jsize wanted = only ? (*env)->GetArrayLength(env, only) : -1;
    jint *w = only ? (*env)->GetIntArrayElements(env, only, NULL) : NULL;
    Volume *vols = calloc((size_t) count, sizeof(Volume));
    struct archive *a = archive_read_new();
    if (!vols || !a) { fail(&o, "sem memoria"); goto done; }
    archive_read_support_filter_all(a);
    archive_read_support_format_rar(a); archive_read_support_format_rar5(a); archive_read_support_format_cab(a); archive_read_support_format_lha(a);
    archive_read_support_format_iso9660(a); archive_read_support_format_7zip(a); archive_read_support_format_tar(a); archive_read_support_format_cpio(a);
    archive_read_support_format_ar(a); archive_read_support_format_zip(a);
    if (password) { const char *p = (*env)->GetStringUTFChars(env, password, NULL); if (p) { if (*p) archive_read_add_passphrase(a, p); (*env)->ReleaseStringUTFChars(env, password, p); } }
    for (jsize i = 0; i < count; i++) {
        vols[i].fd = f[i]; vols[i].size = lseek64(f[i], 0, SEEK_END); lseek64(f[i], 0, SEEK_SET);
        vols[i].buf = malloc(BLOCK);
        if (!vols[i].buf) { fail(&o, "sem memoria"); goto done; }
        if (i == 0) archive_read_set_callback_data(a, &vols[0]); else archive_read_append_callback_data(a, &vols[i]);
    }
    archive_read_set_read_callback(a, on_read); archive_read_set_skip_callback(a, on_skip); archive_read_set_seek_callback(a, on_seek); archive_read_set_switch_callback(a, on_switch);
    if (archive_read_open1(a) != ARCHIVE_OK) { fail(&o, archive_error_string(a)); goto done; }
    int announced = 0, index = -1, at = 0;
    for (;;) {
        struct archive_entry *e; int r = archive_read_next_header(a, &e);
        if (r == ARCHIVE_EOF) break;
        if (r == ARCHIVE_RETRY) continue;
        if (r < ARCHIVE_WARN) { fail(&o, archive_error_string(a)); goto done; }
        index++;
        if (!announced) { announced = 1; put(&o, "F", 1); text(&o, archive_format_name(a)); put32(&o, (uint32_t) (archive_read_has_encrypted_entries(a) == 1)); }
        const char *name = archive_entry_pathname_utf8(e); if (!name) name = archive_entry_pathname(e);
        const char *link = archive_entry_hardlink_utf8(e); if (!link) link = archive_entry_symlink_utf8(e);
        char type = link ? 'l' : archive_entry_filetype(e) == AE_IFDIR ? 'd' : archive_entry_filetype(e) == AE_IFREG || archive_entry_filetype(e) == 0 ? 'f' : 'o';
        put(&o, "E", 1); put32(&o, (uint32_t) index); put(&o, &type, 1); put32(&o, (uint32_t) (archive_entry_is_encrypted(e) ? 1 : 0));
        put64(&o, archive_entry_size_is_set(e) ? archive_entry_size(e) : -1); put64(&o, archive_entry_mtime_is_set(e) ? (int64_t) archive_entry_mtime(e) : 0); text(&o, name ? name : "");
        int take = mode != 0 && type == 'f';
        if (take && wanted >= 0) { while (at < wanted && w[at] < index) at++; take = at < wanted && w[at] == index; }
        if (take) {
            for (;;) {
                const void *b; size_t n; la_int64_t off; r = archive_read_data_block(a, &b, &n, &off);
                if (r == ARCHIVE_EOF) break;
                if (r == ARCHIVE_RETRY) continue;
                if (r < ARCHIVE_WARN) { fail(&o, archive_error_string(a)); goto done; }
                if (mode == 1) { put(&o, "D", 1); put64(&o, off); put32(&o, (uint32_t) n); put(&o, b, n); }
                else { put(&o, "D", 1); put64(&o, off + (int64_t) n); put32(&o, 0); }
                if (o.broken) goto done;
            }
            put(&o, "e", 1);
            if (wanted >= 0 && at + 1 >= wanted) break; // já veio tudo o que foi pedido
        }
        if (o.broken) goto done;
    }
    put(&o, "Z", 1);
done:
    if (a) archive_read_free(a);
    if (vols) { for (jsize i = 0; i < count; i++) free(vols[i].buf); free(vols); }
    if (w) (*env)->ReleaseIntArrayElements(env, only, w, JNI_ABORT);
    (*env)->ReleaseIntArrayElements(env, fds, f, JNI_ABORT);
}
