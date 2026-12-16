#include "test_support.h"
#include <stdarg.h>
#include <sys/system_properties.h>

int allocations, sockets, last_socket = -1, udp_calls, resolved_calls;
static int tracked_sockets[64], tracked_socket_count;
int tcp_calls, icmp_calls;
int string_refs, string_calls, fail_string_call, exceptions, file_closes;
int capture_packets, capture_dhcp, fake_proc;
const char *proc_contents;
const char *proc6_contents;
int proc6_open_error;
int fail_cache_alloc;
int uid_cache_allocations;
const char *fail_alloc_tag;
int fail_alloc_match, fail_fcntl_call, fcntl_calls;
char last_log[2048];
int uid_probe_logs;
char last_proxy_log[2048];
int proxy_logs;
int socket_mtu_fd = -1, socket_mtu_value;
bool test_wall_time_enabled;
time_t test_wall_time;
int log_errno, log_result;
int address_formats;
bool count_memory_comparisons;
int memory_comparisons;
#ifndef INVIZIBLE_BASELINE_TESTS
int __real_memcmp(const void *left, const void *right, size_t length);
int __wrap_memcmp(const void *left, const void *right, size_t length) {
    if (count_memory_comparisons)
        memory_comparisons++;
    return __real_memcmp(left, right, length);
}
#endif
int tcp_sendbuf_queries, tcp_outq_queries;
int tcp_capacity_fd = -1, tcp_capacity_available;
int socket_error_fd = -1, socket_error_value;
ssize_t (*error_queue_recv)(int, struct msghdr *, int);
ssize_t (*packet_recv)(int, struct msghdr *, int);
int sendto_error_fd = -1, sendto_error_value;
int recv_error_fd = -1, recv_error_value;

ssize_t __real_recv(int fd, void *buffer, size_t length, int flags);
ssize_t __wrap_recv(int fd, void *buffer, size_t length, int flags) {
    if (recv_error_fd >= 0 && fd == recv_error_fd) {
        errno = recv_error_value;
        recv_error_fd = -1;
        return -1;
    }
    return __real_recv(fd, buffer, length, flags);
}

// Bionic's fortified recv() delegates to recvfrom().
ssize_t __real_recvfrom(int, void *, size_t, int, struct sockaddr *, socklen_t *);
ssize_t __wrap_recvfrom(int fd, void *buffer, size_t length, int flags,
                        struct sockaddr *address, socklen_t *address_length) {
    if (recv_error_fd >= 0 && fd == recv_error_fd) {
        errno = recv_error_value;
        recv_error_fd = -1;
        return -1;
    }
    return __real_recvfrom(fd, buffer, length, flags, address, address_length);
}

ssize_t __real_recvmsg(int fd, struct msghdr *message, int flags);
ssize_t __wrap_recvmsg(int fd, struct msghdr *message, int flags) {
    if (!(flags & MSG_ERRQUEUE) && recv_error_fd >= 0 && fd == recv_error_fd) {
        errno = recv_error_value;
        recv_error_fd = -1;
        return -1;
    }
    if (error_queue_recv != NULL && (flags & MSG_ERRQUEUE))
        return error_queue_recv(fd, message, flags);
    if (packet_recv != NULL && !(flags & MSG_ERRQUEUE))
        return packet_recv(fd, message, flags);
    return __real_recvmsg(fd, message, flags);
}

int __real_getsockopt(int fd, int level, int option, void *value, socklen_t *length);
int __wrap_getsockopt(int fd, int level, int option, void *value, socklen_t *length) {
    if (fd == socket_mtu_fd && ((level == IPPROTO_IP && option == IP_MTU) ||
                               (level == IPPROTO_IPV6 && option == IPV6_MTU))) {
        if (socket_mtu_value < 0) { errno = ENOPROTOOPT; return -1; }
        assert(*length >= sizeof(int));
        *(int *) value = socket_mtu_value; *length = sizeof(int);
        return 0;
    }
    if (fd == socket_error_fd && level == SOL_SOCKET && option == SO_ERROR) {
        assert(*length >= sizeof(int));
        *(int *) value = socket_error_value;
        *length = sizeof(int);
        return 0;
    }
    if (level == SOL_SOCKET && option == SO_SNDBUF) {
        tcp_sendbuf_queries++;
        if (tcp_capacity_fd >= 0 && fd == tcp_capacity_fd) {
            assert(*length >= sizeof(int));
            *(int *) value = 65536;
            *length = sizeof(int);
            return 0;
        }
    }
    return __real_getsockopt(fd, level, option, value, length);
}

int __real_ioctl(int fd, int request, ...);
int __wrap_ioctl(int fd, int request, ...) {
    va_list ap;
    va_start(ap, request);
    void *value = va_arg(ap, void *);
    va_end(ap);
    if (request == SIOCOUTQ) {
        tcp_outq_queries++;
        if (tcp_capacity_fd >= 0 && fd == tcp_capacity_fd) {
            *(int *) value = 65536 - tcp_capacity_available;
            return 0;
        }
    }
    return __real_ioctl(fd, request, value);
}
int udp_lookups, uid_lookups, policy_checks, deny_address;
jint uid_lookup_result, policy_uid;
char policy_flags[10];
char policy_dns_query[DNS_QNAME_MAX + 1];
bool policy_requires_known_uid;
int tcp_last_allowed;
struct allowed policy_redirect;
bool mock_uid_routes, uid_route_tor, uid_route_proxy;
const char *uid_peer_address;
uint16_t uid_peer_port;
int uid_peer_error, uid_peer_queries;

jboolean __real_is_redirect_to_tor(const struct arguments *, int, const char *, int);
jboolean __wrap_is_redirect_to_tor(const struct arguments *args, int uid, const char *dest, int port) {
    return mock_uid_routes ? uid_route_tor : __real_is_redirect_to_tor(args, uid, dest, port);
}
jboolean __real_is_redirect_to_proxy(const struct arguments *, int, const char *, int);
jboolean __wrap_is_redirect_to_proxy(const struct arguments *args, int uid, const char *dest, int port) {
    return mock_uid_routes ? uid_route_proxy : __real_is_redirect_to_proxy(args, uid, dest, port);
}
int __real_getpeername(int, struct sockaddr *, socklen_t *);
int __wrap_getpeername(int socket, struct sockaddr *peer, socklen_t *length) {
    if (uid_peer_address == NULL && uid_peer_error == 0)
        return __real_getpeername(socket, peer, length);
    uid_peer_queries++;
    if (uid_peer_error) { errno = uid_peer_error; return -1; }
    if (strchr(uid_peer_address, ':') == NULL) {
        struct sockaddr_in address = {.sin_family = AF_INET, .sin_port = htons(uid_peer_port)};
        assert(*length >= sizeof(address));
        assert(inet_pton(AF_INET, uid_peer_address, &address.sin_addr) == 1);
        memcpy(peer, &address, sizeof(address));
        *length = sizeof(address);
    } else {
        struct sockaddr_in6 address = {.sin6_family = AF_INET6, .sin6_port = htons(uid_peer_port)};
        assert(*length >= sizeof(address));
        assert(inet_pton(AF_INET6, uid_peer_address, &address.sin6_addr) == 1);
        memcpy(peer, &address, sizeof(address));
        *length = sizeof(address);
    }
    return 0;
}
int udp_lookup_supplied;
test_packet_owner captured_owner;
struct ng_session *udp_lookup_session;

#ifndef INVIZIBLE_BASELINE_TESTS
struct ng_session *__real_find_udp_session(const struct arguments *, const uint8_t *, const uint8_t *);
struct ng_session *__wrap_find_udp_session(const struct arguments *args, const uint8_t *pkt,
                                           const uint8_t *payload) {
    udp_lookups++;
    return __real_find_udp_session(args, pkt, payload);
}

jboolean __real_handle_udp_with_lookup(const struct arguments *, const uint8_t *, size_t,
        const uint8_t *, test_packet_owner, struct allowed *, int, const struct udp_session_lookup *);
jboolean __wrap_handle_udp_with_lookup(const struct arguments *args, const uint8_t *pkt,
        size_t length, const uint8_t *payload, test_packet_owner uid, struct allowed *redirect, int epoll_fd,
        const struct udp_session_lookup *lookup) {
    udp_lookup_supplied = lookup != NULL;
    captured_owner = uid;
    udp_lookup_session = lookup == NULL ? NULL : lookup->session;
    if (capture_packets) {
        assert(payload + sizeof(struct udphdr) <= pkt + length);
        udp_calls++;
        return 1;
    }
    return __real_handle_udp_with_lookup(args, pkt, length, payload, uid, redirect, epoll_fd, lookup);
}
#endif

const char *__real_inet_ntop(int family, const void *address, char *text, socklen_t size);
const char *__wrap_inet_ntop(int family, const void *address, char *text, socklen_t size) {
    address_formats++;
    return __real_inet_ntop(family, address, text, size);
}
int real_exit_reports, exit_reports;
int real_network, real_udp_packets, block_domain, trace_dns;
uint64_t accounted_sent, accounted_received;
enum failure failure;
static struct sockaddr_storage expected_destination;
static socklen_t destination_length;
int destination_calls;
int connect_errno, connect_fd = -1;

void expect_destination(int version, const char *address, uint16_t port) {
    memset(&expected_destination, 0, sizeof(expected_destination));
    if (version == 4) {
        struct sockaddr_in *addr = (void *) &expected_destination;
        addr->sin_family = AF_INET;
        addr->sin_port = htons(port);
        assert(inet_pton(AF_INET, address, &addr->sin_addr) == 1);
        destination_length = sizeof(*addr);
    } else {
        struct sockaddr_in6 *addr = (void *) &expected_destination;
        addr->sin6_family = AF_INET6;
        addr->sin6_port = htons(port);
        assert(inet_pton(AF_INET6, address, &addr->sin6_addr) == 1);
        destination_length = sizeof(*addr);
    }
    destination_calls = 0;
}

static void check_destination(const struct sockaddr *addr, socklen_t len) {
    assert(len == destination_length);
    assert(memcmp(addr, &expected_destination, len) == 0);
    destination_calls++;
}

void *__wrap_ng_malloc(size_t n, const char *tag) {
    if (strncmp(tag, "uid_cache", 9) == 0)
        uid_cache_allocations++;
    if (fail_alloc_tag != NULL && strcmp(tag, fail_alloc_tag) == 0 && --fail_alloc_match == 0)
        return NULL;
    if (fail_cache_alloc && strncmp(tag, "uid_cache", 9) == 0)
        return NULL;
    void *p = malloc(n);
    assert(p != NULL);
    allocations++;
    return p;
}

void *__real_ng_realloc(void *p, size_t n, const char *tag);
void *__wrap_ng_realloc(void *p, size_t n, const char *tag) {
    if (strncmp(tag, "uid_cache", 9) == 0)
        uid_cache_allocations++;
    if (fail_alloc_tag != NULL && strcmp(tag, fail_alloc_tag) == 0 && --fail_alloc_match == 0)
        return NULL;
    if (fail_cache_alloc && strncmp(tag, "uid_cache", 9) == 0)
        return NULL;
    void *resized = __real_ng_realloc(p, n, tag);
    assert(resized != NULL);
    if (p == NULL)
        allocations++;
    return resized;
}

void *__wrap_ng_calloc(size_t n, size_t size, const char *tag) {
    if (fail_alloc_tag != NULL && strcmp(tag, fail_alloc_tag) == 0 && --fail_alloc_match == 0)
        return NULL;
    void *p = calloc(n, size);
    assert(p != NULL);
    allocations++;
    return p;
}

void __wrap_ng_free(void *p, const char *file, int line) {
    if (p != NULL)
        allocations--;
    free(p);
}

int __real_socket(int domain, int type, int protocol);
int __wrap_socket(int domain, int type, int protocol) {
    assert(tracked_socket_count < (int) (sizeof(tracked_sockets) / sizeof(*tracked_sockets)));
    if (!real_network && (protocol == IPPROTO_ICMP || protocol == IPPROTO_ICMPV6))
        // Pollable local surrogate; outgoing ping traffic is captured by sendto.
        last_socket = __real_socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    else
        last_socket = (real_network ? __real_socket(domain, type, protocol) : open("/dev/null", O_RDWR));
    assert(last_socket >= 0);
    tracked_sockets[tracked_socket_count++] = last_socket;
    sockets++;
    return last_socket;
}

int __real_close(int fd);
int __wrap_close(int fd) {
    for (int i = 0; i < tracked_socket_count; i++) {
        if (fd == tracked_sockets[i]) {
            tracked_sockets[i] = tracked_sockets[--tracked_socket_count];
            last_socket = tracked_socket_count == 0 ? -1 : tracked_sockets[tracked_socket_count - 1];
            sockets--;
            break;
        }
    }
    return __real_close(fd);
}

int __real_fcntl(int fd, int cmd, ...);
int __wrap_fcntl(int fd, int cmd, ...) {
    if (++fcntl_calls == fail_fcntl_call || (cmd == F_GETFL && failure == GETFL) ||
        (cmd == F_SETFL && failure == SETFL)) {
        errno = EIO;
        return -1;
    }
    if (real_network) {
        if (cmd == F_GETFL)
            return __real_fcntl(fd, cmd);
        va_list ap;
        va_start(ap, cmd);
        int flags = va_arg(ap, int);
        va_end(ap);
        return __real_fcntl(fd, cmd, flags);
    }
    return 0;
}

int __real_pipe(int descriptors[2]);
int __wrap_pipe(int descriptors[2]) {
    if (failure == PIPE) {
        errno = EMFILE;
        return -1;
    }
    return __real_pipe(descriptors);
}

int __real_pthread_mutex_init(pthread_mutex_t *mutex, const pthread_mutexattr_t *attributes);
int __wrap_pthread_mutex_init(pthread_mutex_t *mutex, const pthread_mutexattr_t *attributes) {
    if (failure == MUTEX)
        return EAGAIN;
    return __real_pthread_mutex_init(mutex, attributes);
}

int __real_connect(int fd, const struct sockaddr *addr, socklen_t len);
int __wrap_connect(int fd, const struct sockaddr *addr, socklen_t len) {
    connect_fd = fd;
    if (destination_length)
        check_destination(addr, len);
    if (real_network)
        return __real_connect(fd, addr, len);
    if (connect_errno) {
        errno = connect_errno;
        return -1;
    }
    errno = (failure == CONNECT ? ECONNREFUSED : EINPROGRESS);
    return -1;
}

ssize_t __real_sendto(int, const void *, size_t, int, const struct sockaddr *, socklen_t);
ssize_t __wrap_sendto(int fd, const void *buffer, size_t length, int flags,
                      const struct sockaddr *addr, socklen_t addrlen) {
    // Bionic's fortified send() delegates to sendto().
    if (!limit_proxy_control_send(fd, &length)) return -1;
    if (sendto_error_fd >= 0 && fd == sendto_error_fd) {
        errno = sendto_error_value;
        sendto_error_fd = -1;
        return -1;
    }
    if (destination_length) {
        check_destination(addr, addrlen);
        return (ssize_t) length;
    }
    return __real_sendto(fd, buffer, length, flags, addr, addrlen);
}

int __wrap_protect_socket(const struct arguments *args, int fd, int uid) {
    return (failure == PROTECT ? -1 : 0);
}

int __real_shutdown(int fd, int how);
int __wrap_shutdown(int fd, int how) {
    if (failure == SHUTDOWN) {
        errno = EIO;
        return -1;
    }
    return __real_shutdown(fd, how);
}

ssize_t __real_write_udp(const struct arguments *, const struct udp_session *, uint8_t *, size_t);
ssize_t __wrap_write_udp(const struct arguments *args, const struct udp_session *s,
                         uint8_t *data, size_t len) {
    if (real_udp_packets)
        return __real_write_udp(args, s, data, len);
    if (capture_dhcp) {
        const uint8_t lease[] = {0, 0, 14, 16};
        assert(len == 500);
        assert(data[sizeof(dhcp_packet)] == 53);
        assert(data[sizeof(dhcp_packet) + 15] == 51);
        assert(memcmp(data + sizeof(dhcp_packet) + 17, lease, sizeof(lease)) == 0);
        capture_dhcp = 0;
    }
    return (ssize_t) len;
}

void __wrap_dns_resolved(const struct arguments *args, const char *qname,
                         const char *aname, const char *cname, const char *hinfo,
                         const char *resource, int rcode) {
    assert(strlen(qname) <= DNS_QNAME_MAX);
    assert(strlen(aname) <= DNS_QNAME_MAX);
    assert(strlen(cname) <= DNS_QNAME_MAX);
    if (trace_dns)
        printf("DNS %s %s %s %s %s %d\n", qname, aname, cname, hinfo, resource, rcode);
    resolved_calls++;
}

jboolean __wrap_is_domain_blocked(const struct arguments *args, const char *name) {
    return block_domain;
}

#ifdef INVIZIBLE_DNS_QUERY_POLICY
// Direct UDP fixtures bypass handle_ip(), which normally validates the DNS question.
jboolean handle_udp(const struct arguments *args,
                    const uint8_t *pkt, size_t length, const uint8_t *payload,
                    test_packet_owner owner, struct allowed *redirect, int epoll_fd) {
    const size_t offset = (size_t) (payload - pkt);
    if (offset > length || length - offset < sizeof(struct udphdr))
        return 0;
    const struct udphdr *udp = (const void *) payload;
    if (ntohs(udp->dest) == 53) {
        char qname[DNS_QNAME_MAX + 1];
        if (!get_dns_query(payload + sizeof(*udp), length - offset - sizeof(*udp), qname))
            return 0;
    }
    return handle_udp_with_lookup(args, pkt, length, payload, owner, redirect, epoll_fd, NULL);
}
#endif

jboolean __real_handle_udp(const struct arguments *, const uint8_t *, size_t,
                           const uint8_t *, test_packet_owner, struct allowed *, int);
jboolean __wrap_handle_udp(const struct arguments *args, const uint8_t *pkt, size_t len,
                           const uint8_t *payload, test_packet_owner uid, struct allowed *r, int epoll_fd) {
    if (capture_packets) {
        assert(payload + sizeof(struct udphdr) <= pkt + len);
        udp_calls++;
        return 1;
    }
    return __real_handle_udp(args, pkt, len, payload, uid, r, epoll_fd);
}

jint __wrap_get_uid_q(const struct arguments *args, jint version, jint protocol,
                      const char *source, jint sport, const char *dest, jint dport) {
    uid_lookups++;
    return uid_lookup_result;
}

jboolean __real_handle_tcp(const struct arguments *, const uint8_t *, size_t,
                           const uint8_t *, test_packet_owner, int, struct allowed *, int);
jboolean __wrap_handle_tcp(const struct arguments *args, const uint8_t *pkt, size_t len,
                           const uint8_t *payload, test_packet_owner uid, int allowed, struct allowed *r, int epoll_fd) {
    captured_owner = uid;
    if (capture_packets) { tcp_calls++; tcp_last_allowed = allowed; return 1; }
    return __real_handle_tcp(args, pkt, len, payload, uid, allowed, r, epoll_fd);
}

jboolean __real_handle_icmp(const struct arguments *, const uint8_t *, size_t, const uint8_t *, int, int);
jboolean __wrap_handle_icmp(const struct arguments *args, const uint8_t *pkt, size_t len,
                            const uint8_t *payload, int uid, int epoll_fd) {
    if (capture_packets) { icmp_calls++; return 1; }
    return __real_handle_icmp(args, pkt, len, payload, uid, epoll_fd);
}

jobject __wrap_create_packet(const struct arguments *args, jint version, jint protocol,
                             const char *flags, const char *source, jint sport,
                             const char *dest, jint dport, const char *data, jint uid,
                             jboolean allowed
#ifdef INVIZIBLE_DNS_QUERY_POLICY
                             , const char *dns_query
#endif
                             ) {
    policy_uid = uid;
    snprintf(policy_flags, sizeof(policy_flags), "%s", flags);
#ifdef INVIZIBLE_DNS_QUERY_POLICY
    snprintf(policy_dns_query, sizeof(policy_dns_query), "%s", dns_query == NULL ? "" : dns_query);
#endif
    return NULL;
}

struct allowed *__wrap_is_address_allowed(const struct arguments *args, jobject packet) {
    policy_checks++;
    return deny_address || (policy_requires_known_uid && policy_uid < 0) ? NULL : &policy_redirect;
}

void __real_report_exit(const struct arguments *args, const char *fmt, ...);
void __wrap_report_exit(const struct arguments *args, const char *fmt, ...) {
    exit_reports++;
    if (real_exit_reports) {
        char reason[1024];
        va_list ap;
        va_start(ap, fmt);
        if (fmt != NULL)
            vsnprintf(reason, sizeof(reason), fmt, ap);
        va_end(ap);
        __real_report_exit(args, fmt == NULL ? NULL : "%s", reason);
    }
}

void __wrap_account_usage(const struct arguments *args, jint version, jint protocol,
                           const char *daddr, jint dport, jint uid, jlong sent, jlong received) {
    accounted_sent += sent;
    accounted_received += received;
}

int __real_access(const char *, int);
int __wrap_access(const char *path, int mode) {
    // A synthetic ICMPv6 table must not depend on the device kernel exposing it.
    if (fake_proc && mode == F_OK && strcmp(path, "/proc/net/icmp6") == 0)
        return 0;
    return __real_access(path, mode);
}

FILE *__real_fopen(const char *, const char *);
FILE *__wrap_fopen(const char *path, const char *mode) {
    static char proc[] = "header\ninvalid entry\n";
    const char *contents = (proc_contents == NULL ? proc : proc_contents);
    if (fake_proc && (strcmp(path, "/proc/net/tcp6") == 0 ||
                      strcmp(path, "/proc/net/udp6") == 0)) {
        if (proc6_open_error != 0) {
            errno = proc6_open_error;
            return NULL;
        }
        if (proc6_contents != NULL)
            contents = proc6_contents;
    }
    return (fake_proc ? fmemopen((void *) contents, strlen(contents), "r") : __real_fopen(path, mode));
}

int __real_fclose(FILE *file);
int __wrap_fclose(FILE *file) {
    file_closes++;
    return __real_fclose(file);
}

int __android_log_print(int prio, const char *tag, const char *fmt, ...) {
    va_list capture;
    va_start(capture, fmt);
    vsnprintf(last_log, sizeof(last_log), fmt, capture);
    va_end(capture);
    if (strncmp(last_log, "UID diagnostic ", 15) == 0 || strncmp(last_log, "UID capacity ", 13) == 0)
        uid_probe_logs++;
    if (strncmp(last_log, "UDP SOCKS5", 10) == 0) {
        snprintf(last_proxy_log, sizeof(last_proxy_log), "%s", last_log);
        proxy_logs++;
    }
    if (real_network) {
        va_list ap;
        va_start(ap, fmt);
        vfprintf(stderr, fmt, ap);
        va_end(ap);
        fputc('\n', stderr);
    }
    if (log_errno != 0)
        errno = log_errno;
    return log_result;
}
int __system_property_get(const char *key, char *value) { *value = 0; return 0; }

// The x86 NEON emulation header has stricter alignment than ARM NEON loads.
// Keep checksum reads instrumented without depending on that host emulation.
uint16_t __wrap_calc_checksum(uint16_t start, const uint8_t *data, size_t len) {
    uint32_t sum = start;
    while (len >= 2) {
        sum += (uint16_t) ((uint16_t) data[1] << 8 | data[0]);
        data += 2;
        len -= 2;
    }
    if (len != 0)
        sum += *data;
    while (sum >> 16)
        sum = (sum & 0xFFFF) + (sum >> 16);
    return (uint16_t) sum;
}

static jsize JNICALL utf_length(JNIEnv *env, jstring value) {
    return (jsize) strlen((const char *) value);
}

static const char *JNICALL utf_chars(JNIEnv *env, jstring value, jboolean *copy) {
    if (++string_calls == fail_string_call)
        return NULL;
    string_refs++;
    return (const char *) value;
}

static void JNICALL release_chars(JNIEnv *env, jstring value, const char *chars) {
    string_refs--;
}

static jclass JNICALL find_class(JNIEnv *env, const char *name) { return (jclass) name; }
static jint JNICALL throw_new(JNIEnv *env, jclass cls, const char *message) {
    exceptions++;
    return 0;
}
static void JNICALL delete_ref(JNIEnv *env, jobject ref) {}

const struct JNINativeInterface jni = {
    .GetStringUTFLength = utf_length,
    .GetStringUTFChars = utf_chars,
    .ReleaseStringUTFChars = release_chars,
    .FindClass = find_class,
    .ThrowNew = throw_new,
    .DeleteLocalRef = delete_ref,
};

unsigned int cases;

uint32_t fingerprint(const void *data, size_t len) {
    const uint8_t *bytes = data;
    uint32_t hash = 2166136261u;
    for (size_t i = 0; i < len; i++)
        hash = (hash ^ bytes[i]) * 16777619u;
    return hash;
}

uint16_t load16(const uint8_t *p) {
    return (uint16_t) ((uint16_t) p[0] << 8 | p[1]);
}

void store16(uint8_t *p, uint16_t value) {
    p[0] = (uint8_t) (value >> 8);
    p[1] = (uint8_t) value;
}

void readable_at(int fd, int line) {
    struct pollfd pollfd = {.fd = fd, .events = POLLIN};
    int ready = poll(&pollfd, 1, 5000);
    if (ready != 1 || !(pollfd.revents & POLLIN))
        fprintf(stderr, "No input on descriptor %d at test line %d (poll=%d events=%d errno=%d)\n",
                fd, line, ready, pollfd.revents, errno);
    assert(ready == 1 && (pollfd.revents & POLLIN));
}

size_t tun_packet(int fd, uint8_t *packet, int version, int protocol) {
    readable(fd);
    ssize_t len = read(fd, packet, 2048);
    assert(len > 0 && packet[0] >> 4 == version);
    if (version == 4) {
        const struct iphdr *ip = (const void *) packet;
        assert(ntohs(ip->tot_len) == len && ip->protocol == protocol);
    } else {
        const struct ip6_hdr *ip = (const void *) packet;
        assert(ntohs(ip->ip6_plen) + 40 == len && ip->ip6_nxt == protocol);
    }
    return (size_t) len;
}

// Independent, byte-oriented network-order reference; do not reuse production SIMD code.
static uint32_t reference_sum(uint32_t sum, const uint8_t *data, size_t length) {
    while (length >= 2) {
        sum += (uint32_t) data[0] << 8 | data[1];
        data += 2; length -= 2;
    }
    if (length) sum += (uint32_t) data[0] << 8;
    while (sum >> 16) sum = (sum & 0xFFFF) + (sum >> 16);
    return sum;
}

void packet_checksums(uint8_t *packet, size_t length, size_t payload, int protocol) {
    int version = packet[0] >> 4;
    size_t offset = protocol == IPPROTO_UDP ? 6 : protocol == IPPROTO_TCP ? 16 : 2;
    assert(payload <= length && length - payload >= offset + 2);
    store16(packet + payload + offset, 0);
    uint32_t sum = 0;
    size_t len = length - payload;
    if (protocol != IPPROTO_ICMP) {
        sum = reference_sum(0, packet + (version == 4 ? 12 : 8), version == 4 ? 8 : 32);
        sum += (uint32_t) (len >> 16) + (len & 0xFFFF) + protocol;
    }
    uint16_t checksum = (uint16_t) ~reference_sum(sum, packet + payload, len);
    if (protocol == IPPROTO_UDP && checksum == 0) checksum = UINT16_MAX;
    store16(packet + payload + offset, checksum);
    if (version == 4) {
        size_t header = (size_t) (packet[0] & 15) * 4;
        assert(header >= 20 && header <= length);
        store16(packet + 10, 0);
        store16(packet + 10, (uint16_t) ~reference_sum(0, packet, header));
    }
}

size_t ip_header(uint8_t *packet, int version, int protocol, size_t data_len,
                         const char *destination) {
    size_t off = (version == 4 ? 20 : 40);
    memset(packet, 0, off + data_len);
    if (version == 4) {
        struct iphdr *ip = (void *) packet;
        ip->version = 4; ip->ihl = 5; ip->ttl = 64;
        ip->protocol = protocol; ip->tot_len = htons(off + data_len);
        assert(inet_pton(AF_INET, "10.0.0.2", &ip->saddr) == 1);
        assert(inet_pton(AF_INET, destination, &ip->daddr) == 1);
    } else {
        struct ip6_hdr *ip = (void *) packet;
        ip->ip6_vfc = 0x60; ip->ip6_plen = htons(data_len);
        ip->ip6_nxt = protocol; ip->ip6_hlim = 64;
        assert(inet_pton(AF_INET6, "2001:db8::1", &ip->ip6_src) == 1);
        assert(inet_pton(AF_INET6, destination, &ip->ip6_dst) == 1);
    }
    return off;
}

// Fixtures may supply stack records or a prebuilt list. Publish fully initialized
// keys through the same insertion path as production, in the original list order.
void set_test_sessions(struct context *ctx, struct ng_session *head) {
#ifndef INVIZIBLE_BASELINE_TESTS
    memset(ctx->session_bucket, 0, sizeof(ctx->session_bucket));
    ctx->ng_session = NULL;
    struct ng_session *reversed = NULL;
    while (head != NULL) {
        struct ng_session *next = head->next;
        head->next = reversed;
        reversed = head;
        head = next;
    }
    while (reversed != NULL) {
        struct ng_session *next = reversed->next;
        add_session(ctx, reversed);
        reversed = next;
    }
#else
    ctx->ng_session = head;
#endif
}

void assert_test_session_index(const struct context *ctx) {
#ifndef INVIZIBLE_BASELINE_TESTS
    size_t listed = 0, indexed = 0;
    for (const struct ng_session *s = ctx->ng_session; s; s = s->next) listed++;
    for (size_t i = 0; i < SESSION_BUCKETS; i++) {
        for (const struct ng_session *s = ctx->session_bucket[i]; s; s = s->hash_next) {
            assert(++indexed <= listed); // Also detect cycles.
            const struct ng_session *live = ctx->ng_session;
            while (live != NULL && live != s) live = live->next;
            assert(live != NULL); // Check membership before dereferencing a possibly freed record.
        }
    }
    assert(indexed == listed);
#endif
}

unsigned int tcp_sequence_compares;
#ifndef INVIZIBLE_BASELINE_TESTS
int __real_compare_u32(uint32_t a, uint32_t b);
int __wrap_compare_u32(uint32_t a, uint32_t b) {
    tcp_sequence_compares++;
    return __real_compare_u32(a, b);
}
#endif

struct segment *new_test_segment(uint16_t length) {
#ifdef INVIZIBLE_COMBINED_TCP_SEGMENTS
    struct segment *segment = ng_calloc(1, sizeof(*segment) + length, "test segment");
#else
    struct segment *segment = ng_calloc(1, sizeof(*segment), "test segment");
    segment->data = ng_malloc(length, "test payload");
#endif
    assert(segment != NULL);
    segment->len = length;
    return segment;
}

void reset_test_state(void) {
    test_wall_time_enabled = false;
    error_queue_recv = NULL;
    packet_recv = NULL;
    sendto_error_fd = -1;
    sendto_error_value = 0;
    recv_error_fd = -1;
    recv_error_value = 0;
    socket_error_fd = -1;
    socket_error_value = 0;
    socket_mtu_fd = -1; socket_mtu_value = 0;
    count_memory_comparisons = false;
    memory_comparisons = 0;
    test_monotonic_enabled = false;
    test_monotonic_ms = 0;
    test_monotonic_failures = test_monotonic_fail_at = test_monotonic_calls = 0;
    tcp_sendbuf_queries = tcp_outq_queries = 0;
    tcp_capacity_fd = -1;
    tcp_capacity_available = 0;
    udp_lookups = uid_lookups = policy_checks = deny_address = 0;
    udp_lookup_supplied = 0;
    udp_lookup_session = NULL;
    address_formats = 0;
    destination_length = destination_calls = 0;
    connect_errno = 0;
    connect_fd = -1;
    allocations = sockets = udp_calls = resolved_calls = 0;
    tcp_calls = icmp_calls = 0;
    string_refs = string_calls = fail_string_call = exceptions = file_closes = 0;
    capture_packets = capture_dhcp = fake_proc = 0;
    proc_contents = NULL;
    proc6_contents = NULL;
    proc6_open_error = 0;
    fail_cache_alloc = 0;
    uid_cache_allocations = 0;
    fail_alloc_tag = NULL;
    fail_alloc_match = fail_fcntl_call = fcntl_calls = 0;
    last_log[0] = 0;
    uid_probe_logs = 0;
    last_proxy_log[0] = 0;
    proxy_logs = 0;
    log_errno = log_result = 0;
    real_exit_reports = exit_reports = 0;
    real_network = real_udp_packets = block_domain = trace_dns = 0;
    accounted_sent = accounted_received = 0;
    failure = NONE;
    last_socket = -1;
    tracked_socket_count = 0;
    cases = 0;
    tor_socks5_addr[0] = tor_socks5_username[0] = tor_socks5_password[0] = 0;
    proxy_socks5_addr[0] = proxy_socks5_username[0] = proxy_socks5_password[0] = 0;
    tor_socks5_port = proxy_socks5_port = tor_dns_port = 0;
    tor_isolate_uid = tor_connection_available = false;
    bypass_lan = true;
    own_uid = getuid();
    uid_lookup_result = own_uid;
    policy_uid = -1;
    policy_flags[0] = 0;
    policy_dns_query[0] = 0;
    policy_requires_known_uid = false;
    mock_uid_routes = uid_route_tor = uid_route_proxy = false;
    uid_peer_address = NULL;
    uid_peer_port = 0;
    uid_peer_error = uid_peer_queries = 0;
    tcp_last_allowed = -1;
    memset(&policy_redirect, 0, sizeof(policy_redirect));
    srand(1);
}
