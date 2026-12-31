#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

/**
 * Intercepts open/open64/openat/openat64/__open_2 for /proc/self/fd/<N> and /dev/fd/<N>.
 * On Android 10+, opening /proc/self/fd/<N> on a SAF MediaProvider FD fails with EACCES
 * because the kernel re-checks FUSE/SELinux path access. Duplicating the already-open FD
 * with dup() bypasses the path re-open while keeping zero-copy access to >4GB ISOs.
 */
static int try_dup_proc_fd(const char *path, int flags) {
    if (!path) return -2;

    const char *num_str = NULL;
    if (strncmp(path, "/proc/self/fd/", 14) == 0) {
        num_str = path + 14;
    } else if (strncmp(path, "/dev/fd/", 8) == 0) {
        num_str = path + 8;
    } else {
        return -2;
    }

    if (*num_str < '0' || *num_str > '9') return -2;
    char *end = NULL;
    long fd_val = strtol(num_str, &end, 10);
    if (end == num_str || *end != '\0' || fd_val < 3 || fd_val > 65535) {
        return -2;
    }

    int acc = flags & O_ACCMODE;
    if (acc == O_WRONLY || acc == O_RDWR) {
        errno = EROFS;
        return -1;
    }

    int new_fd = (flags & O_CLOEXEC) ? fcntl((int)fd_val, F_DUPFD_CLOEXEC, 3) : dup((int)fd_val);
    if (new_fd >= 0) {
        lseek(new_fd, 0, SEEK_SET);
    }
    return new_fd;
}

typedef int (*orig_open_t)(const char *, int, ...);
typedef int (*orig_openat_t)(int, const char *, int, ...);
typedef int (*orig_open2_t)(const char *, int);

int open(const char *pathname, int flags, ...) {
    int hooked = try_dup_proc_fd(pathname, flags);
    if (hooked != -2) return hooked;

    static orig_open_t real_open = NULL;
    if (!real_open) real_open = (orig_open_t)dlsym(RTLD_NEXT, "open");
    if (flags & O_CREAT) {
        va_list ap;
        va_start(ap, flags);
        mode_t mode = (mode_t)va_arg(ap, int);
        va_end(ap);
        return real_open(pathname, flags, mode);
    }
    return real_open(pathname, flags);
}

int open64(const char *pathname, int flags, ...) {
    int hooked = try_dup_proc_fd(pathname, flags);
    if (hooked != -2) return hooked;

    static orig_open_t real_open64 = NULL;
    if (!real_open64) real_open64 = (orig_open_t)dlsym(RTLD_NEXT, "open64");
    if (flags & O_CREAT) {
        va_list ap;
        va_start(ap, flags);
        mode_t mode = (mode_t)va_arg(ap, int);
        va_end(ap);
        return real_open64(pathname, flags, mode);
    }
    return real_open64(pathname, flags);
}

int __open_2(const char *pathname, int flags) {
    int hooked = try_dup_proc_fd(pathname, flags);
    if (hooked != -2) return hooked;

    static orig_open2_t real_open2 = NULL;
    if (!real_open2) real_open2 = (orig_open2_t)dlsym(RTLD_NEXT, "__open_2");
    return real_open2(pathname, flags);
}

int openat(int dirfd, const char *pathname, int flags, ...) {
    int hooked = try_dup_proc_fd(pathname, flags);
    if (hooked != -2) return hooked;

    static orig_openat_t real_openat = NULL;
    if (!real_openat) real_openat = (orig_openat_t)dlsym(RTLD_NEXT, "openat");
    if (flags & O_CREAT) {
        va_list ap;
        va_start(ap, flags);
        mode_t mode = (mode_t)va_arg(ap, int);
        va_end(ap);
        return real_openat(dirfd, pathname, flags, mode);
    }
    return real_openat(dirfd, pathname, flags);
}

int openat64(int dirfd, const char *pathname, int flags, ...) {
    int hooked = try_dup_proc_fd(pathname, flags);
    if (hooked != -2) return hooked;

    static orig_openat_t real_openat64 = NULL;
    if (!real_openat64) real_openat64 = (orig_openat_t)dlsym(RTLD_NEXT, "openat64");
    if (flags & O_CREAT) {
        va_list ap;
        va_start(ap, flags);
        mode_t mode = (mode_t)va_arg(ap, int);
        va_end(ap);
        return real_openat64(dirfd, pathname, flags, mode);
    }
    return real_openat64(dirfd, pathname, flags);
}
