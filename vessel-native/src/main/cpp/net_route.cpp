/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// NetShim (docs/10 §4.3, §12.2, §12.3): installed in every process of an instance whose network
// policy is PROXY, before guest code runs. bytehook PLT hooks on libc (callers other than libc,
// libvessel and libbytehook):
//  - DNS (getaddrinfo, android_getaddrinfofornet, gethostbyname*): a non-literal, non-local name
//    gets a fake IPv4 from 198.19.0.0/16, built by libc from the literal so libc frees it; no AAAA.
//  - connect: TCP to a non-local address goes to the NetRelay on 127.0.0.1:<port> instead, with the
//    caller's blocking or non-blocking semantics untouched; the source port is then registered with
//    the relay (source port -> name or address, port) over a Unix datagram socket. If registration
//    cannot be sent the connection is shut down: fail-closed, never direct.
//  - getpeername on a redirected fd reports the original destination.
//  - UDP: connect/sendto/sendmsg/sendmmsg to a non-local address fail with ENETUNREACH (QUIC falls
//    back to TCP; an app's own DNS falls back to getaddrinfo); TCP Fast Open to one as well.
//  - Raw queries to the system resolver (libnetd_client's resNetworkQuery/resNetworkSend, behind
//    android_res_nquery/nsend and Java's DnsResolver) for a routed name fail with EPERM: they reach
//    netd over its own socket, not through the hooks above, so they would resolve the name on the
//    local network (Gecko's HTTPS-record lookups did; a DNS leak).
// Loopback, RFC 1918, link-local, ULA and multicast stay direct (docs/10 §10).

#include <android/log.h>
#include <arpa/inet.h>
#include <atomic>
#include <bytehook.h>
#include <cerrno>
#include <chrono>
#include <cstddef>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <iterator>
#include <list>
#include <mutex>
#include <netdb.h>
#include <netinet/in.h>
#include <string>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <unordered_map>

#include "net_route.h"

namespace {

constexpr const char *kTag = "VesselNet";
std::atomic<int> logged{0};
constexpr int kLogLimit = 300;
template <typename... A> void trace(const char *fmt, A... args) {
    if (logged.fetch_add(1) < kLogLimit) __android_log_print(ANDROID_LOG_INFO, kTag, fmt, args...);
}

bool installed = false;
std::atomic<uint16_t> relay_port{0}; // host order; replaced when the relay moves (vessel_net_update)
uint32_t self_vuid = 0;
sockaddr_un registry{};
socklen_t registry_len = 0;
std::mutex registry_lock;
int registry_fd = -1;

std::atomic<long> dns_names{0}, tcp_redirected{0}, tcp_failed{0}, udp_blocked{0}, dns_queries_blocked{0};

// --- fake-IP table (docs/10 §12.3) --------------------------------------------------------
constexpr uint32_t kFakeBase = (198u << 24) | (19u << 16); // 198.19.0.0/16
constexpr uint32_t kFakeMask = 0xFFFF0000u;
constexpr size_t kFakeCapacity = 65534;
constexpr auto kMinAge = std::chrono::minutes(10);

struct FakeEntry { std::string name; std::chrono::steady_clock::time_point allocated; std::list<uint32_t>::iterator lru; };
std::mutex table_lock;
std::unordered_map<uint32_t, FakeEntry> by_ip;
std::unordered_map<std::string, uint32_t> by_name;
std::list<uint32_t> lru; // front = least recently used
uint32_t next_host = 1;

bool is_fake(uint32_t ip) { return (ip & kFakeMask) == kFakeBase; }

std::string normalized(const char *node) {
    std::string n(node);
    for (auto &c : n) c = static_cast<char>(tolower(static_cast<unsigned char>(c)));
    while (!n.empty() && n.back() == '.') n.pop_back();
    return n;
}

// 0 when the table is full of entries younger than kMinAge.
uint32_t fake_for(const std::string &name) {
    std::lock_guard<std::mutex> g(table_lock);
    auto now = std::chrono::steady_clock::now();
    if (auto it = by_name.find(name); it != by_name.end()) {
        lru.splice(lru.end(), lru, by_ip[it->second].lru);
        return it->second;
    }
    uint32_t ip = 0;
    if (by_ip.size() < kFakeCapacity) {
        while (by_ip.count(kFakeBase | next_host)) next_host = next_host % 65534 + 1;
        ip = kFakeBase | next_host;
        next_host = next_host % 65534 + 1;
    } else {
        uint32_t oldest = lru.front();
        if (now - by_ip[oldest].allocated < kMinAge) return 0;
        by_name.erase(by_ip[oldest].name);
        by_ip.erase(oldest);
        lru.pop_front();
        ip = oldest;
    }
    lru.push_back(ip);
    by_ip[ip] = FakeEntry{name, now, std::prev(lru.end())};
    by_name[name] = ip;
    return ip;
}

bool name_of(uint32_t ip, std::string &out) {
    std::lock_guard<std::mutex> g(table_lock);
    auto it = by_ip.find(ip);
    if (it == by_ip.end()) return false;
    lru.splice(lru.end(), lru, it->second.lru);
    out = it->second.name;
    return true;
}

// --- address classification ------------------------------------------------------------
bool is_local_v4(uint32_t ip) {
    return (ip >> 24) == 127 || (ip >> 24) == 10 || (ip >> 24) == 0 ||
           (ip & 0xFFF00000u) == 0xAC100000u || (ip & 0xFFFF0000u) == 0xC0A80000u ||
           (ip & 0xFFFF0000u) == 0xA9FE0000u || (ip & 0xF0000000u) == 0xE0000000u || ip == 0xFFFFFFFFu;
}

bool is_local_v6(const in6_addr &a) {
    if (IN6_IS_ADDR_LOOPBACK(&a) || IN6_IS_ADDR_LINKLOCAL(&a) || IN6_IS_ADDR_UNSPECIFIED(&a) || IN6_IS_ADDR_MULTICAST(&a)) return true;
    return (a.s6_addr[0] & 0xFE) == 0xFC; // ULA fc00::/7
}

bool v4_mapped(const in6_addr &a, uint32_t &ip) {
    if (!IN6_IS_ADDR_V4MAPPED(&a)) return false;
    memcpy(&ip, a.s6_addr + 12, 4); ip = ntohl(ip);
    return true;
}

// A routed destination's registration fields: type 1 IPv4, 4 IPv6, 3 name.
struct Dest { uint8_t type; std::string name; uint8_t raw[16]; uint16_t port; char shown[INET6_ADDRSTRLEN + 1]; };

enum class Route { DIRECT, RELAY, UNKNOWN_FAKE };

Route classify(const sockaddr *addr, Dest &d) {
    d.type = 0; d.shown[0] = 0;
    uint32_t ip;
    if (addr->sa_family == AF_INET) {
        auto *in = reinterpret_cast<const sockaddr_in *>(addr);
        ip = ntohl(in->sin_addr.s_addr); d.port = ntohs(in->sin_port);
        inet_ntop(AF_INET, &in->sin_addr, d.shown, sizeof(d.shown));
    } else {
        auto *in6 = reinterpret_cast<const sockaddr_in6 *>(addr);
        d.port = ntohs(in6->sin6_port);
        inet_ntop(AF_INET6, &in6->sin6_addr, d.shown, sizeof(d.shown));
        if (!v4_mapped(in6->sin6_addr, ip)) {
            if (is_local_v6(in6->sin6_addr)) return Route::DIRECT;
            d.type = 4; memcpy(d.raw, &in6->sin6_addr, 16);
            return Route::RELAY;
        }
    }
    if (is_fake(ip)) {
        d.type = 3;
        return name_of(ip, d.name) ? Route::RELAY : Route::UNKNOWN_FAKE;
    }
    if (is_local_v4(ip)) return Route::DIRECT;
    d.type = 1; uint32_t n = htonl(ip); memcpy(d.raw, &n, 4);
    return Route::RELAY;
}

// --- registration (docs/10 §12.2) ---------------------------------------------------------
bool send_registration(uint8_t type, uint16_t src_port, const Dest &d) {
    uint8_t m[300]; size_t n = 0;
    auto put16 = [&](uint16_t v) { memcpy(m + n, &v, 2); n += 2; };
    auto put32 = [&](uint32_t v) { memcpy(m + n, &v, 4); n += 4; };
    put16(0x564E); m[n++] = 1; m[n++] = type;
    put16(src_port); put16(d.port); put32(self_vuid); put32(static_cast<uint32_t>(getpid()));
    m[n++] = d.type;
    if (d.type == 3) { m[n++] = static_cast<uint8_t>(d.name.size()); memcpy(m + n, d.name.data(), d.name.size()); n += d.name.size(); }
    else { uint8_t len = d.type == 1 ? 4 : 16; m[n++] = len; memcpy(m + n, d.raw, len); n += len; }
    std::lock_guard<std::mutex> g(registry_lock);
    for (int attempt = 0; attempt < 2; ++attempt) {
        if (registry_fd < 0) {
            registry_fd = socket(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0);
            if (registry_fd < 0) return false;
            if (::connect(registry_fd, reinterpret_cast<sockaddr *>(&registry), registry_len) != 0) {
                close(registry_fd); registry_fd = -1;
                return false;
            }
        }
        if (send(registry_fd, m, n, MSG_NOSIGNAL) == static_cast<ssize_t>(n)) return true;
        close(registry_fd); registry_fd = -1; // the relay restarted: reconnect once
    }
    return false;
}

uint16_t local_port(int fd) {
    sockaddr_storage ss{}; socklen_t l = sizeof(ss);
    if (getsockname(fd, reinterpret_cast<sockaddr *>(&ss), &l) != 0) return 0;
    return ntohs(ss.ss_family == AF_INET ? reinterpret_cast<sockaddr_in *>(&ss)->sin_port : reinterpret_cast<sockaddr_in6 *>(&ss)->sin6_port);
}

// fd -> original destination, for getpeername; trusted only while the fd's real peer is the relay.
std::mutex peers_lock;
std::unordered_map<int, sockaddr_storage> peers;

bool peer_is_relay(int fd) {
    sockaddr_storage ss{}; socklen_t l = sizeof(ss);
    if (getpeername(fd, reinterpret_cast<sockaddr *>(&ss), &l) != 0) return false;
    if (ss.ss_family == AF_INET) {
        auto *in = reinterpret_cast<sockaddr_in *>(&ss);
        return ntohl(in->sin_addr.s_addr) == INADDR_LOOPBACK && ntohs(in->sin_port) == relay_port;
    }
    auto *in6 = reinterpret_cast<sockaddr_in6 *>(&ss);
    uint32_t ip;
    return v4_mapped(in6->sin6_addr, ip) && ip == INADDR_LOOPBACK && ntohs(in6->sin6_port) == relay_port;
}

int socket_type(int fd) {
    int type = 0; socklen_t tl = sizeof(type);
    return getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &tl) == 0 ? type : -1;
}

// --- hooks ----------------------------------------------------------------------------------
bool allow(const char *caller, void *) {
    const char *name = strrchr(caller, '/'); name = name ? name + 1 : caller;
    return strcmp(name, "libvessel.so") && strcmp(name, "libbytehook.so") && strcmp(name, "libc.so");
}

void hooked(bytehook_stub_t, int status, const char *caller, const char *symbol, void *, void *, void *) {
    if (status != BYTEHOOK_STATUS_CODE_OK && status != BYTEHOOK_STATUS_CODE_NOSYM &&
        status != BYTEHOOK_STATUS_CODE_ORIG_ADDR && status != BYTEHOOK_STATUS_CODE_IGNORE)
        __android_log_print(ANDROID_LOG_ERROR, kTag, "%s in %s: hook error %d", symbol, caller, status);
}

bool node_is_routed(const char *node, const addrinfo *hints) {
    if (!node || !*node || (hints && (hints->ai_flags & AI_NUMERICHOST))) return false;
    std::string n = normalized(node);
    if (n.empty() || n == "localhost" || n.ends_with(".localhost") || n.ends_with(".local") || n == "ip6-localhost") return false;
    in_addr a4; in6_addr a6;
    return inet_pton(AF_INET, node, &a4) != 1 && inet_pton(AF_INET6, node, &a6) != 1;
}

void literal(uint32_t fake, char *out, size_t size) { in_addr a{htonl(fake)}; inet_ntop(AF_INET, &a, out, static_cast<socklen_t>(size)); }

int fake_addrinfo(const char *node, const char *service, const addrinfo *hints, addrinfo **res) {
    dns_names.fetch_add(1);
    if (hints && hints->ai_family == AF_INET6) return EAI_NODATA;
    uint32_t fake = fake_for(normalized(node));
    if (!fake) return EAI_AGAIN;
    char text[INET_ADDRSTRLEN]; literal(fake, text, sizeof(text));
    addrinfo h{}; if (hints) h = *hints;
    h.ai_family = AF_INET;
    h.ai_flags = (h.ai_flags & ~(AI_ADDRCONFIG | AI_CANONNAME)) | AI_NUMERICHOST;
    return ::getaddrinfo(text, service, &h, res); // libc's own: the literal needs no routing
}

int route_getaddrinfo(const char *node, const char *service, const addrinfo *hints, addrinfo **res) {
    BYTEHOOK_STACK_SCOPE();
    if (!node_is_routed(node, hints)) return BYTEHOOK_CALL_PREV(route_getaddrinfo, node, service, hints, res);
    return fake_addrinfo(node, service, hints, res);
}

int route_android_getaddrinfofornet(const char *node, const char *service, const addrinfo *hints, unsigned netid, unsigned mark, addrinfo **res) {
    BYTEHOOK_STACK_SCOPE();
    if (!node_is_routed(node, hints)) return BYTEHOOK_CALL_PREV(route_android_getaddrinfofornet, node, service, hints, netid, mark, res);
    return fake_addrinfo(node, service, hints, res);
}

hostent *route_gethostbyname(const char *name) {
    BYTEHOOK_STACK_SCOPE();
    if (!node_is_routed(name, nullptr)) return BYTEHOOK_CALL_PREV(route_gethostbyname, name);
    dns_names.fetch_add(1);
    uint32_t fake = fake_for(normalized(name));
    if (!fake) { h_errno = TRY_AGAIN; return nullptr; }
    char text[INET_ADDRSTRLEN]; literal(fake, text, sizeof(text));
    return ::gethostbyname(text);
}

hostent *route_gethostbyname2(const char *name, int af) {
    BYTEHOOK_STACK_SCOPE();
    if (!node_is_routed(name, nullptr)) return BYTEHOOK_CALL_PREV(route_gethostbyname2, name, af);
    if (af != AF_INET) { h_errno = NO_DATA; return nullptr; }
    dns_names.fetch_add(1);
    uint32_t fake = fake_for(normalized(name));
    if (!fake) { h_errno = TRY_AGAIN; return nullptr; }
    char text[INET_ADDRSTRLEN]; literal(fake, text, sizeof(text));
    return ::gethostbyname2(text, AF_INET);
}

int route_gethostbyname_r(const char *name, hostent *ret, char *buf, size_t len, hostent **result, int *err) {
    BYTEHOOK_STACK_SCOPE();
    if (!node_is_routed(name, nullptr)) return BYTEHOOK_CALL_PREV(route_gethostbyname_r, name, ret, buf, len, result, err);
    dns_names.fetch_add(1);
    uint32_t fake = fake_for(normalized(name));
    if (!fake) { *result = nullptr; *err = TRY_AGAIN; return EAGAIN; }
    char text[INET_ADDRSTRLEN]; literal(fake, text, sizeof(text));
    return ::gethostbyname_r(text, ret, buf, len, result, err);
}

// The first question's name of a DNS message, dotted; false if the message is malformed.
bool query_name(const uint8_t *msg, size_t len, std::string &out) {
    out.clear();
    for (size_t i = 12; i < len;) {
        uint8_t label = msg[i++];
        if (label == 0) return !out.empty();
        if (label > 63 || i + label > len || out.size() + label > 253) return false; // compression is not used in a question
        if (!out.empty()) out.push_back('.');
        out.append(reinterpret_cast<const char *>(msg + i), label);
        i += label;
    }
    return false;
}

int refused_query(const char *name) {
    auto n = dns_queries_blocked.fetch_add(1) + 1;
    trace("dns query #%ld %s blocked", n, name);
    return -EPERM;
}

int route_resNetworkQuery(unsigned net, const char *name, int ns_class, int ns_type, uint32_t flags) {
    BYTEHOOK_STACK_SCOPE();
    if (node_is_routed(name, nullptr)) return refused_query(name);
    return BYTEHOOK_CALL_PREV(route_resNetworkQuery, net, name, ns_class, ns_type, flags);
}

int route_resNetworkSend(unsigned net, const uint8_t *msg, size_t len, uint32_t flags) {
    BYTEHOOK_STACK_SCOPE();
    std::string name;
    if (!msg || !query_name(msg, len, name) || node_is_routed(name.c_str(), nullptr)) return refused_query(name.empty() ? "?" : name.c_str());
    return BYTEHOOK_CALL_PREV(route_resNetworkSend, net, msg, len, flags);
}

int route_connect(int fd, const sockaddr *addr, socklen_t len) {
    BYTEHOOK_STACK_SCOPE();
    auto prev = reinterpret_cast<int (*)(int, const sockaddr *, socklen_t)>(bytehook_get_prev_func(reinterpret_cast<void *>(route_connect)));
    if (!addr || (addr->sa_family != AF_INET && addr->sa_family != AF_INET6)) return prev(fd, addr, len);
    { std::lock_guard<std::mutex> g(peers_lock); peers.erase(fd); }
    Dest d{};
    Route route = classify(addr, d);
    if (route == Route::DIRECT) return prev(fd, addr, len);
    if (socket_type(fd) != SOCK_STREAM) {
        auto n = udp_blocked.fetch_add(1) + 1;
        trace("udp connect #%ld %s:%u blocked", n, d.shown, d.port);
        errno = ENETUNREACH; return -1;
    }
    if (route == Route::UNKNOWN_FAKE) { tcp_failed.fetch_add(1); errno = EHOSTUNREACH; return -1; }

    // To the relay, in the fd's own family (a dual-stack AF_INET6 socket uses the mapped address).
    sockaddr_storage relay{}; socklen_t relay_len;
    if (addr->sa_family == AF_INET) {
        auto *r = reinterpret_cast<sockaddr_in *>(&relay);
        r->sin_family = AF_INET; r->sin_port = htons(relay_port); r->sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        relay_len = sizeof(sockaddr_in);
    } else {
        auto *r = reinterpret_cast<sockaddr_in6 *>(&relay);
        r->sin6_family = AF_INET6; r->sin6_port = htons(relay_port);
        r->sin6_addr.s6_addr[10] = 0xFF; r->sin6_addr.s6_addr[11] = 0xFF;
        uint32_t lo = htonl(INADDR_LOOPBACK); memcpy(r->sin6_addr.s6_addr + 12, &lo, 4);
        relay_len = sizeof(sockaddr_in6);
    }
    int result = prev(fd, reinterpret_cast<sockaddr *>(&relay), relay_len);
    int saved = errno;
    if (result == 0 || saved == EINPROGRESS) {
        uint16_t src = local_port(fd);
        if (!src || !send_registration(1, src, d)) {
            shutdown(fd, SHUT_RDWR);
            tcp_failed.fetch_add(1);
            trace("tcp connect %s%s%s:%u: relay registration failed", d.name.c_str(), d.name.empty() ? "" : "=", d.shown, d.port);
            errno = ECONNREFUSED; return -1;
        }
        sockaddr_storage original{}; memcpy(&original, addr, len < sizeof(original) ? len : sizeof(original));
        { std::lock_guard<std::mutex> g(peers_lock); peers[fd] = original; }
        auto n = tcp_redirected.fetch_add(1) + 1;
        trace("tcp connect #%ld %s%s%s:%u -> relay (src %u)", n, d.name.c_str(), d.name.empty() ? "" : "=", d.shown, d.port, src);
    }
    errno = saved;
    return result;
}

int route_getpeername(int fd, sockaddr *addr, socklen_t *len) {
    BYTEHOOK_STACK_SCOPE();
    int result = BYTEHOOK_CALL_PREV(route_getpeername, fd, addr, len);
    if (result != 0 || !addr || !len) return result;
    sockaddr_storage original;
    {
        std::lock_guard<std::mutex> g(peers_lock);
        auto it = peers.find(fd);
        if (it == peers.end()) return result;
        original = it->second;
    }
    if (!peer_is_relay(fd)) return result;
    socklen_t real = original.ss_family == AF_INET ? sizeof(sockaddr_in) : sizeof(sockaddr_in6);
    memcpy(addr, &original, *len < real ? *len : real);
    *len = real;
    return 0;
}

bool blocked_send(int fd, const sockaddr *to) {
    if (!to || (to->sa_family != AF_INET && to->sa_family != AF_INET6)) return false;
    Dest d{};
    if (classify(to, d) == Route::DIRECT) return false;
    // UDP to a routed address, or TCP Fast Open to one (not supported): both fail closed.
    auto n = udp_blocked.fetch_add(1) + 1;
    trace("%s send #%ld %s:%u blocked", socket_type(fd) == SOCK_STREAM ? "tfo" : "udp", n, d.shown, d.port);
    return true;
}

ssize_t route_sendto(int fd, const void *buf, size_t n, int flags, const sockaddr *to, socklen_t tolen) {
    BYTEHOOK_STACK_SCOPE();
    if (blocked_send(fd, to)) { errno = ENETUNREACH; return -1; }
    return BYTEHOOK_CALL_PREV(route_sendto, fd, buf, n, flags, to, tolen);
}

ssize_t route_sendmsg(int fd, const msghdr *msg, int flags) {
    BYTEHOOK_STACK_SCOPE();
    if (msg && blocked_send(fd, static_cast<const sockaddr *>(msg->msg_name))) { errno = ENETUNREACH; return -1; }
    return BYTEHOOK_CALL_PREV(route_sendmsg, fd, msg, flags);
}

int route_sendmmsg(int fd, mmsghdr *msgs, unsigned int count, int flags) {
    BYTEHOOK_STACK_SCOPE();
    for (unsigned int i = 0; msgs && i < count; ++i)
        if (blocked_send(fd, static_cast<const sockaddr *>(msgs[i].msg_hdr.msg_name))) { errno = ENETUNREACH; return -1; }
    return BYTEHOOK_CALL_PREV(route_sendmmsg, fd, msgs, count, flags);
}

const char *self_name() {
    static char name[128] = {0};
    if (!name[0]) {
        int fd = open("/proc/self/cmdline", O_RDONLY | O_CLOEXEC);
        if (fd >= 0) { auto n = read(fd, name, sizeof(name) - 1); name[n > 0 ? n : 0] = 0; close(fd); }
    }
    return name;
}

} // namespace

int vessel_net_update(int port, const char *registry_path) {
    if (port <= 0 || port > 65535 || strlen(registry_path) >= sizeof(registry.sun_path)) return -1;
    std::lock_guard<std::mutex> g(registry_lock);
    registry = sockaddr_un{};
    registry.sun_family = AF_UNIX;
    strncpy(registry.sun_path, registry_path, sizeof(registry.sun_path) - 1);
    registry_len = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + strlen(registry.sun_path) + 1);
    if (registry_fd >= 0) { close(registry_fd); registry_fd = -1; } // connected to the old relay's socket
    relay_port = static_cast<uint16_t>(port);
    return 0;
}

int vessel_net_install(int port, const char *registry_path, unsigned vuid) {
    if (installed) return 0;
    if (vessel_net_update(port, registry_path) != 0) return -1;
    self_vuid = vuid;
    installed = true;
    const struct { const char *symbol; void *hook; } hooks[] = {
        {"connect", reinterpret_cast<void *>(route_connect)},
        {"getpeername", reinterpret_cast<void *>(route_getpeername)},
        {"sendto", reinterpret_cast<void *>(route_sendto)},
        {"sendmsg", reinterpret_cast<void *>(route_sendmsg)},
        {"sendmmsg", reinterpret_cast<void *>(route_sendmmsg)},
        {"getaddrinfo", reinterpret_cast<void *>(route_getaddrinfo)},
        {"android_getaddrinfofornet", reinterpret_cast<void *>(route_android_getaddrinfofornet)},
        {"gethostbyname", reinterpret_cast<void *>(route_gethostbyname)},
        {"gethostbyname2", reinterpret_cast<void *>(route_gethostbyname2)},
        {"gethostbyname_r", reinterpret_cast<void *>(route_gethostbyname_r)},
    };
    for (const auto &h : hooks)
        if (!bytehook_hook_partial(allow, nullptr, "libc.so", h.symbol, h.hook, hooked, nullptr)) return -3;
    const struct { const char *symbol; void *hook; } resolver_hooks[] = {
        {"resNetworkQuery", reinterpret_cast<void *>(route_resNetworkQuery)},
        {"resNetworkSend", reinterpret_cast<void *>(route_resNetworkSend)},
    };
    for (const auto &h : resolver_hooks)
        if (!bytehook_hook_partial(allow, nullptr, "libnetd_client.so", h.symbol, h.hook, hooked, nullptr)) return -3;
    __android_log_print(ANDROID_LOG_INFO, kTag, "[%s] NetShim installed: relay 127.0.0.1:%d, vuid %u", self_name(), port, vuid);
    return 0;
}

void vessel_net_stats(char *out, size_t size) {
    snprintf(out, size, "[%s] dns_names=%ld tcp_redirected=%ld tcp_failed=%ld udp_blocked=%ld dns_queries_blocked=%ld",
             self_name(), dns_names.load(), tcp_redirected.load(), tcp_failed.load(), udp_blocked.load(), dns_queries_blocked.load());
}
