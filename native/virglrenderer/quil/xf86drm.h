/* O virglrenderer inclui este cabeçalho da libdrm mesmo sem DRM. O Android não a tem para apps: aqui ficam só os nomes que o código compilado cita. */
#pragma once
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#define DRM_CLOEXEC O_CLOEXEC
#define DRM_RDWR O_RDWR
