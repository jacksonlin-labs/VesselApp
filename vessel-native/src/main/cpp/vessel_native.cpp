/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

#include <jni.h>
#include <bytehook.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <limits.h>
#include <string>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <unistd.h>
#include <utility>
#include <vector>

#include "net_route.h"

namespace {
// Published once, before hooks are installed; a guest process cannot change identity.
std::vector<std::pair<std::string, std::string>> rules;
std::atomic<int> failures{0};
bool installed = false;

std::string normalize(const std::string &path) {
    std::vector<std::string> parts;
    for (size_t start = 0; start < path.size();) {
        size_t end = path.find('/', start);
        if (end == std::string::npos) end = path.size();
        auto part = path.substr(start, end - start);
        if (part == "..") { if (!parts.empty()) parts.pop_back(); }
        else if (!part.empty() && part != ".") parts.push_back(part);
        start = end + 1;
    }
    std::string result;
    for (const auto &part : parts) result += "/" + part;
    return result.empty() ? "/" : result;
}

// Relative *at paths resolve from their actual descriptor, not from the app's data directory.
// Calls made by this library are excluded from hooking, including readlink/getcwd below.
class Path {
    std::string value;
    const char *original;
public:
    explicit Path(const char *path, int fd = AT_FDCWD) : original(path) {
        if (!path || !*path) return; // preserve EFAULT and AT_EMPTY_PATH semantics
        std::string absolute(path);
        if (*path != '/') {
            char base[PATH_MAX + 1];
            if (fd == AT_FDCWD) {
                if (!getcwd(base, sizeof(base))) return;
            } else {
                char link[64];
                snprintf(link, sizeof(link), "/proc/self/fd/%d", fd);
                auto n = readlink(link, base, PATH_MAX);
                if (n <= 0 || n == PATH_MAX) return;
                base[n] = '\0';
            }
            absolute = std::string(base) + "/" + path;
        }
        auto clean = normalize(absolute);
        for (const auto &[source, target] : rules) {
            if (clean == source || (clean.starts_with(source) && clean[source.size()] == '/')) {
                value = target + clean.substr(source.size());
                return;
            }
        }
    }
    const char *get() const { return value.empty() ? original : value.c_str(); }
};

bool allow(const char *caller, void *) {
    // Never hook our own resolver, the hook engine, or libc's implementation internals.
    const char *name = strrchr(caller, '/'); name = name ? name + 1 : caller;
    return strcmp(name, "libvessel.so") && strcmp(name, "libbytehook.so") && strcmp(name, "libc.so");
}
void hooked(bytehook_stub_t, int status, const char *caller, const char *symbol, void *, void *, void *) {
    if (status != BYTEHOOK_STATUS_CODE_OK && status != BYTEHOOK_STATUS_CODE_NOSYM &&
        status != BYTEHOOK_STATUS_CODE_ORIG_ADDR && status != BYTEHOOK_STATUS_CODE_IGNORE) {
        failures.fetch_add(1);
        __android_log_print(ANDROID_LOG_ERROR, "VesselFiles", "%s in %s: hook error %d", symbol, caller, status);
    }
}

int route_open(const char *path, int flags, ...) {
    BYTEHOOK_STACK_SCOPE();
    mode_t mode = 0;
    if ((flags & O_CREAT) || (flags & O_TMPFILE) == O_TMPFILE) {
        va_list args; va_start(args, flags); mode = va_arg(args, int); va_end(args);
    }
    int saved = errno; Path mapped(path); errno = saved;
    return BYTEHOOK_CALL_PREV(route_open, mapped.get(), flags, mode);
}

int route_open64(const char *path, int flags, ...) {
    BYTEHOOK_STACK_SCOPE();
    mode_t mode = 0;
    if ((flags & O_CREAT) || (flags & O_TMPFILE) == O_TMPFILE) {
        va_list args; va_start(args, flags); mode = va_arg(args, int); va_end(args);
    }
    int saved = errno; Path mapped(path); errno = saved;
    return BYTEHOOK_CALL_PREV(route_open64, mapped.get(), flags, mode);
}

int route_openat(int fd, const char *path, int flags, ...) {
    BYTEHOOK_STACK_SCOPE();
    mode_t mode = 0;
    if ((flags & O_CREAT) || (flags & O_TMPFILE) == O_TMPFILE) {
        va_list args; va_start(args, flags); mode = va_arg(args, int); va_end(args);
    }
    int saved = errno; Path mapped(path, fd); errno = saved;
    return BYTEHOOK_CALL_PREV(route_openat, fd, mapped.get(), flags, mode);
}

int route_openat64(int fd, const char *path, int flags, ...) {
    BYTEHOOK_STACK_SCOPE();
    mode_t mode = 0;
    if ((flags & O_CREAT) || (flags & O_TMPFILE) == O_TMPFILE) {
        va_list args; va_start(args, flags); mode = va_arg(args, int); va_end(args);
    }
    int saved = errno; Path mapped(path, fd); errno = saved;
    return BYTEHOOK_CALL_PREV(route_openat64, fd, mapped.get(), flags, mode);
}

int route___open_2(const char *path, int flags) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route___open_2, mapped_path.get(), flags);
}

int route_creat(const char *path, mode_t mode) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_creat, mapped_path.get(), mode);
}

int route_creat64(const char *path, mode_t mode) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_creat64, mapped_path.get(), mode);
}

FILE * route_fopen(const char *path, const char *mode) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_fopen, mapped_path.get(), mode);
}

FILE * route_fopen64(const char *path, const char *mode) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_fopen64, mapped_path.get(), mode);
}

FILE * route_freopen(const char *path, const char *mode, FILE *stream) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_freopen, mapped_path.get(), mode, stream);
}

DIR * route_opendir(const char *path) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_opendir, mapped_path.get());
}

int route_access(const char *path, int mode) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_access, mapped_path.get(), mode);
}

int route_mkdir(const char *path, mode_t mode) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_mkdir, mapped_path.get(), mode);
}

int route_chmod(const char *path, mode_t mode) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_chmod, mapped_path.get(), mode);
}

int route_chown(const char *path, uid_t uid, gid_t gid) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_chown, mapped_path.get(), uid, gid);
}

int route_lchown(const char *path, uid_t uid, gid_t gid) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_lchown, mapped_path.get(), uid, gid);
}

int route_stat(const char *path, struct stat *buf) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_stat, mapped_path.get(), buf);
}

int route_lstat(const char *path, struct stat *buf) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_lstat, mapped_path.get(), buf);
}

int route_stat64(const char *path, struct stat64 *buf) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_stat64, mapped_path.get(), buf);
}

int route_lstat64(const char *path, struct stat64 *buf) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_lstat64, mapped_path.get(), buf);
}

int route_statfs(const char *path, struct statfs *buf) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_statfs, mapped_path.get(), buf);
}

int route_unlink(const char *path) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_unlink, mapped_path.get());
}

int route_remove(const char *path) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_remove, mapped_path.get());
}

int route_rmdir(const char *path) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_rmdir, mapped_path.get());
}

int route_chdir(const char *path) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_chdir, mapped_path.get());
}

int route_truncate(const char *path, off_t length) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_truncate, mapped_path.get(), length);
}

int route_truncate64(const char *path, off64_t length) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_truncate64, mapped_path.get(), length);
}

ssize_t route_readlink(const char *path, char *buf, size_t size) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_readlink, mapped_path.get(), buf, size);
}

char * route_realpath(const char *path, char *resolved) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_realpath, mapped_path.get(), resolved);
}

int route_rename(const char *from, const char *to) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_from(from, AT_FDCWD);
    Path mapped_to(to, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_rename, mapped_from.get(), mapped_to.get());
}

int route_link(const char *from, const char *to) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_from(from, AT_FDCWD);
    Path mapped_to(to, AT_FDCWD);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_link, mapped_from.get(), mapped_to.get());
}

int route_symlink(const char *from, const char *to) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_from(from && from[0] == '/' ? from : nullptr);
    Path mapped_to(to);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_symlink, from && from[0] == '/' ? mapped_from.get() : from, mapped_to.get());
}

int route___openat_2(int fd, const char *path, int flags) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, fd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route___openat_2, fd, mapped_path.get(), flags);
}

int route_mkdirat(int fd, const char *path, mode_t mode) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, fd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_mkdirat, fd, mapped_path.get(), mode);
}

int route_faccessat(int fd, const char *path, int mode, int flags) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, fd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_faccessat, fd, mapped_path.get(), mode, flags);
}

int route_fchmodat(int fd, const char *path, mode_t mode, int flags) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, fd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_fchmodat, fd, mapped_path.get(), mode, flags);
}

int route_fchownat(int fd, const char *path, uid_t uid, gid_t gid, int flags) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, fd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_fchownat, fd, mapped_path.get(), uid, gid, flags);
}

int route_fstatat(int fd, const char *path, struct stat *buf, int flags) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, fd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_fstatat, fd, mapped_path.get(), buf, flags);
}

int route_fstatat64(int fd, const char *path, struct stat64 *buf, int flags) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, fd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_fstatat64, fd, mapped_path.get(), buf, flags);
}

int route_unlinkat(int fd, const char *path, int flags) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, fd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_unlinkat, fd, mapped_path.get(), flags);
}

ssize_t route_readlinkat(int fd, const char *path, char *buf, size_t size) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, fd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_readlinkat, fd, mapped_path.get(), buf, size);
}

int route_utimensat(int fd, const char *path, const struct timespec times[2], int flags) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_path(path, fd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_utimensat, fd, mapped_path.get(), times, flags);
}

int route_renameat(int fromfd, const char *from, int tofd, const char *to) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_from(from, fromfd);
    Path mapped_to(to, tofd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_renameat, fromfd, mapped_from.get(), tofd, mapped_to.get());
}

int route_linkat(int fromfd, const char *from, int tofd, const char *to, int flags) {
    BYTEHOOK_STACK_SCOPE();
    const int saved = errno;
    Path mapped_from(from, fromfd);
    Path mapped_to(to, tofd);
    errno = saved;
    return BYTEHOOK_CALL_PREV(route_linkat, fromfd, mapped_from.get(), tofd, mapped_to.get(), flags);
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_io_github_jacksonlin_1labs_vessel_nativebridge_NativeBridge_install(
        JNIEnv *env, jobject, jobjectArray sources, jobjectArray targets) {
    std::vector<std::pair<std::string, std::string>> requested;
    const auto count = env->GetArrayLength(sources);
    if (count <= 0 || count != env->GetArrayLength(targets)) return -1;
    for (jsize i = 0; i < count; ++i) {
        auto source = static_cast<jstring>(env->GetObjectArrayElement(sources, i));
        auto target = static_cast<jstring>(env->GetObjectArrayElement(targets, i));
        const char *s = env->GetStringUTFChars(source, nullptr);
        const char *t = env->GetStringUTFChars(target, nullptr);
        requested.emplace_back(s, t);
        env->ReleaseStringUTFChars(source, s); env->ReleaseStringUTFChars(target, t);
        env->DeleteLocalRef(source); env->DeleteLocalRef(target);
    }
    std::sort(requested.begin(), requested.end(), [](const auto &a, const auto &b) { return a.first.size() > b.first.size(); });
    if (installed) return requested == rules && failures.load() == 0 ? 0 : -2;
    rules = std::move(requested);
    installed = true;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "open", reinterpret_cast<void *>(route_open), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "open64", reinterpret_cast<void *>(route_open64), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "openat", reinterpret_cast<void *>(route_openat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "openat64", reinterpret_cast<void *>(route_openat64), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "__open_2", reinterpret_cast<void *>(route___open_2), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "creat", reinterpret_cast<void *>(route_creat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "creat64", reinterpret_cast<void *>(route_creat64), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "fopen", reinterpret_cast<void *>(route_fopen), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "fopen64", reinterpret_cast<void *>(route_fopen64), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "freopen", reinterpret_cast<void *>(route_freopen), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "opendir", reinterpret_cast<void *>(route_opendir), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "access", reinterpret_cast<void *>(route_access), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "mkdir", reinterpret_cast<void *>(route_mkdir), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "chmod", reinterpret_cast<void *>(route_chmod), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "chown", reinterpret_cast<void *>(route_chown), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "lchown", reinterpret_cast<void *>(route_lchown), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "stat", reinterpret_cast<void *>(route_stat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "lstat", reinterpret_cast<void *>(route_lstat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "stat64", reinterpret_cast<void *>(route_stat64), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "lstat64", reinterpret_cast<void *>(route_lstat64), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "statfs", reinterpret_cast<void *>(route_statfs), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "unlink", reinterpret_cast<void *>(route_unlink), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "remove", reinterpret_cast<void *>(route_remove), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "rmdir", reinterpret_cast<void *>(route_rmdir), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "chdir", reinterpret_cast<void *>(route_chdir), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "truncate", reinterpret_cast<void *>(route_truncate), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "truncate64", reinterpret_cast<void *>(route_truncate64), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "readlink", reinterpret_cast<void *>(route_readlink), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "realpath", reinterpret_cast<void *>(route_realpath), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "rename", reinterpret_cast<void *>(route_rename), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "link", reinterpret_cast<void *>(route_link), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "symlink", reinterpret_cast<void *>(route_symlink), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "__openat_2", reinterpret_cast<void *>(route___openat_2), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "mkdirat", reinterpret_cast<void *>(route_mkdirat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "faccessat", reinterpret_cast<void *>(route_faccessat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "fchmodat", reinterpret_cast<void *>(route_fchmodat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "fchownat", reinterpret_cast<void *>(route_fchownat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "fstatat", reinterpret_cast<void *>(route_fstatat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "fstatat64", reinterpret_cast<void *>(route_fstatat64), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "unlinkat", reinterpret_cast<void *>(route_unlinkat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "readlinkat", reinterpret_cast<void *>(route_readlinkat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "utimensat", reinterpret_cast<void *>(route_utimensat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "renameat", reinterpret_cast<void *>(route_renameat), hooked, nullptr)) return -3;
    if (!bytehook_hook_partial(allow, nullptr, "libc.so", "linkat", reinterpret_cast<void *>(route_linkat), hooked, nullptr)) return -3;
    return failures.load();
}

// Network isolation (docs/10 §12.2): NetShim in a PROXY guest process; the registry in :net.
extern "C" JNIEXPORT jint JNICALL
Java_io_github_jacksonlin_1labs_vessel_nativebridge_NativeBridge_installNet(JNIEnv *env, jobject, jint port, jstring registry, jint vuid) {
    const char *path = env->GetStringUTFChars(registry, nullptr);
    int result = vessel_net_install(port, path, static_cast<unsigned>(vuid));
    env->ReleaseStringUTFChars(registry, path);
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_jacksonlin_1labs_vessel_nativebridge_NativeBridge_updateNet(JNIEnv *env, jobject, jint port, jstring registry) {
    const char *path = env->GetStringUTFChars(registry, nullptr);
    int result = vessel_net_update(port, path);
    env->ReleaseStringUTFChars(registry, path);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_jacksonlin_1labs_vessel_nativebridge_NativeBridge_netStats(JNIEnv *env, jobject) {
    char line[512];
    vessel_net_stats(line, sizeof(line));
    return env->NewStringUTF(line);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_jacksonlin_1labs_vessel_nativebridge_NativeBridge_registryOpen(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    int result = vessel_registry_open(p);
    env->ReleaseStringUTFChars(path, p);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_jacksonlin_1labs_vessel_nativebridge_NativeBridge_registryTake(JNIEnv *env, jobject, jint srcPort, jint timeoutMs) {
    std::string value = vessel_registry_take(static_cast<uint16_t>(srcPort), timeoutMs);
    return value.empty() ? nullptr : env->NewStringUTF(value.c_str());
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_jacksonlin_1labs_vessel_nativebridge_NativeBridge_registryRejected(JNIEnv *, jobject) {
    return vessel_registry_rejected();
}
