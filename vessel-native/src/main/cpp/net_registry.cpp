/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// NetRelay's half of the registration protocol (docs/10 §12.2), run in the :net process: a Unix
// datagram socket in the host's private files receives NetShim's REGISTER/CANCEL datagrams (source
// port -> destination). Each datagram's sender credentials are checked (SO_PASSCRED): only this
// app's own UID is accepted. The relay takes an entry by the source port of a connection it
// accepted, waiting briefly for a datagram that is still on its way. Entries nobody takes expire.

#include <android/log.h>
#include <arpa/inet.h>
#include <cerrno>
#include <chrono>
#include <condition_variable>
#include <cstddef>
#include <cstring>
#include <mutex>
#include <string>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <thread>
#include <unistd.h>
#include <unordered_map>

#include "net_route.h"

namespace {

constexpr const char *kTag = "VesselRelay";
constexpr auto kTtl = std::chrono::seconds(10);

struct Entry { std::string value; std::chrono::steady_clock::time_point at; };
std::mutex lock;
std::condition_variable arrived;
std::unordered_map<uint16_t, Entry> entries;
int registry_fd = -1;
long rejected = 0;

void expire(std::chrono::steady_clock::time_point now) {
    for (auto it = entries.begin(); it != entries.end();) it = now - it->second.at > kTtl ? entries.erase(it) : std::next(it);
}

// "vuid|host|port" from a REGISTER datagram, or empty when malformed.
std::string parse(const uint8_t *m, size_t n, uint8_t &type, uint16_t &src) {
    if (n < 18) return {};
    uint16_t magic; memcpy(&magic, m, 2);
    if (magic != 0x564E || m[2] != 1) return {};
    type = m[3];
    memcpy(&src, m + 4, 2);
    uint16_t port; memcpy(&port, m + 6, 2);
    uint32_t vuid; memcpy(&vuid, m + 8, 4);
    uint8_t atype = m[16], alen = m[17];
    if (18u + alen > n) return {};
    std::string host;
    if (atype == 3 && alen > 0) host.assign(reinterpret_cast<const char *>(m + 18), alen);
    else if (atype == 1 && alen == 4) { char t[INET_ADDRSTRLEN]; inet_ntop(AF_INET, m + 18, t, sizeof(t)); host = t; }
    else if (atype == 4 && alen == 16) { char t[INET6_ADDRSTRLEN]; inet_ntop(AF_INET6, m + 18, t, sizeof(t)); host = t; }
    else return {};
    for (char c : host) if (c == '|' || c == '\0' || c == '\n') return {};
    return std::to_string(vuid) + "|" + host + "|" + std::to_string(port);
}

void receive_loop(int fd) {
    const uid_t self = getuid();
    for (;;) {
        uint8_t buf[512];
        alignas(cmsghdr) char control[CMSG_SPACE(sizeof(ucred))];
        iovec iov{buf, sizeof(buf)};
        msghdr msg{}; msg.msg_iov = &iov; msg.msg_iovlen = 1; msg.msg_control = control; msg.msg_controllen = sizeof(control);
        ssize_t n = recvmsg(fd, &msg, 0);
        if (n < 0) { if (errno == EINTR) continue; __android_log_print(ANDROID_LOG_ERROR, kTag, "registry receive: %s", strerror(errno)); return; }
        const ucred *cred = nullptr;
        for (cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c))
            if (c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_CREDENTIALS) cred = reinterpret_cast<const ucred *>(CMSG_DATA(c));
        uint8_t type = 0; uint16_t src = 0;
        std::string value = cred && cred->uid == self ? parse(buf, static_cast<size_t>(n), type, src) : std::string();
        std::lock_guard<std::mutex> g(lock);
        if (value.empty() || src == 0) { ++rejected; continue; }
        auto now = std::chrono::steady_clock::now();
        expire(now);
        if (type == 2) entries.erase(src);
        else entries[src] = Entry{value, now};
        arrived.notify_all();
    }
}

} // namespace

int vessel_registry_open(const char *path) {
    std::lock_guard<std::mutex> g(lock);
    if (registry_fd >= 0) return 0;
    sockaddr_un addr{}; addr.sun_family = AF_UNIX;
    if (strlen(path) >= sizeof(addr.sun_path)) return -1;
    strncpy(addr.sun_path, path, sizeof(addr.sun_path) - 1);
    unlink(path);
    int fd = socket(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -errno;
    int on = 1;
    socklen_t len = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + strlen(addr.sun_path) + 1);
    if (setsockopt(fd, SOL_SOCKET, SO_PASSCRED, &on, sizeof(on)) != 0 || bind(fd, reinterpret_cast<sockaddr *>(&addr), len) != 0) {
        int e = errno; close(fd); return -e;
    }
    chmod(path, 0600);
    registry_fd = fd;
    std::thread(receive_loop, fd).detach();
    __android_log_print(ANDROID_LOG_INFO, kTag, "registry listening at %s", path);
    return 0;
}

std::string vessel_registry_take(uint16_t src_port, int timeout_ms) {
    std::unique_lock<std::mutex> g(lock);
    auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout_ms);
    for (;;) {
        if (auto it = entries.find(src_port); it != entries.end()) {
            std::string value = it->second.value;
            entries.erase(it);
            return value;
        }
        if (arrived.wait_until(g, deadline) == std::cv_status::timeout && !entries.count(src_port)) return {};
    }
}

long vessel_registry_rejected() {
    std::lock_guard<std::mutex> g(lock);
    return rejected;
}
