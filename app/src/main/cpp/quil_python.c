/*
 * Lançador do CPython nativo do Quil. Vai no APK como "libquilpython.so" (o Android só instala e só deixa executar
 * arquivos da pasta de bibliotecas do app que se chamem lib*.so). É executado dentro de um processo isolado do
 * Android (PythonSandboxService), sem rede e sem arquivos graváveis.
 */
#include <Python.h>

int main(int argc, char **argv) {
    return Py_BytesMain(argc, argv);
}
