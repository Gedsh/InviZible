#ifndef INVIZIBLE_TEST_SUPPORT_H
#define INVIZIBLE_TEST_SUPPORT_H

#include "invizible.h"
#ifdef INVIZIBLE_PACKET_OWNER
typedef struct packet_owner test_packet_owner;
static inline test_packet_owner test_owner(jint uid) {
    return (test_packet_owner) {.uid = uid};
}
#else
typedef jint test_packet_owner;
static inline test_packet_owner test_owner(jint uid) { return uid; }
#endif
#include <assert.h>

#ifdef INVIZIBLE_DNS_QUERY_POLICY
jboolean handle_udp(const struct arguments *args,
                    const uint8_t *pkt, size_t length, const uint8_t *payload,
                    test_packet_owner owner, struct allowed *redirect, int epoll_fd);
#endif

#ifdef INVIZIBLE_COMBINED_TCP_SEGMENTS
#define TCP_SEGMENT_ALLOCS 1
#else
#define TCP_SEGMENT_ALLOCS 2
#endif
struct segment *new_test_segment(uint16_t length);
extern unsigned int tcp_sequence_compares;
void test_tcp_queue_storage(const struct arguments *args, int kind);

// Turn native assertions into JUnit failures through the shared JNI checkpoint.
void native_test_fail(const char *condition, const char *file, int line)
        __attribute__((noreturn));
#undef assert
#define assert(condition) ((condition) ? (void) 0 : native_test_fail(#condition, __FILE__, __LINE__))

enum failure { NONE, PROTECT, GETFL, SETFL, CONNECT, PIPE, MUTEX, SHUTDOWN };
extern enum failure failure;
extern int allocations, sockets, last_socket, udp_calls, resolved_calls;
extern int tcp_calls, icmp_calls;
extern test_packet_owner captured_owner;
void test_uid_destination(struct arguments *args, int kind);
void test_uid_lazy_logging(void);
void set_uid_test_clock(int64_t now);
void set_uid_test_clock_failure(bool failure);
void test_tcp_uid_activity(const struct arguments *args);
void test_udp_uid_activity(const struct arguments *args);
size_t test_uid_dns_response(uint8_t *data, int version, bool alias);
void test_dns_uid_mappings(struct arguments *args, int kind);
void test_dns_uid_answer_order(struct arguments *args);
void test_dns_uid_distinct_addresses(struct arguments *args);
void test_dns_uid_overflow_batches(struct arguments *args);
void test_uid_domain(struct arguments *args, int kind);
void test_uid_shared_domains(struct arguments *args);
void test_uid_domain_work(struct arguments *args);
void test_uid_relevant_domain_work(struct arguments *args);
void test_uid_inference_policy(struct arguments *args);
void test_uid_dns_history(struct arguments *args);
void test_uid_dns_unique_updates(struct arguments *args);
void test_uid_dns_slot_hint(struct arguments *args);
void test_uid_owner_slot_hint(struct arguments *args);
void test_uid_activity_batch(struct arguments *args);
void test_udp_inferred_owner(struct arguments *args);
extern int string_refs, string_calls, fail_string_call, exceptions, file_closes;
extern int capture_packets, capture_dhcp, fake_proc;
extern const char *proc_contents;
extern const char *proc6_contents;
extern int proc6_open_error;
extern int fail_cache_alloc;
extern const char *fail_alloc_tag;
extern int fail_alloc_match, fail_fcntl_call, fcntl_calls;
extern char last_log[2048];
extern int uid_clock_reads;
extern int uid_probe_logs;
extern char last_proxy_log[2048];
extern int proxy_logs;
extern int socket_mtu_fd, socket_mtu_value;
extern int log_errno, log_result;
extern bool test_monotonic_enabled;
extern long long test_monotonic_ms;
extern int test_monotonic_failures, test_monotonic_fail_at, test_monotonic_calls;
void test_monotonic_clock(void);
void test_tcp_probe_clock_failure(const struct arguments *args);
void test_event_clock_failure(struct arguments *args, int kind);
extern int address_formats;
extern bool count_memory_comparisons;
extern int memory_comparisons;
extern int tcp_sendbuf_queries, tcp_outq_queries;
extern int tcp_capacity_fd, tcp_capacity_available;
void test_tcp_scaled_capacity(const struct arguments *args, int version);
void test_tcp_capacity_reuse(const struct arguments *args);
void test_tcp_memory_budget(const struct arguments *args, int kind);
void test_tcp_memory_wakeup(const struct arguments *args);
void test_tcp_memory_rescan(struct arguments *args, int kind);
void test_tcp_monitor_cache(struct arguments *args, int kind);
void test_tcp_dns_memory(int kind);
extern int udp_lookups, uid_lookups, policy_checks, deny_address;
extern jint uid_lookup_result, policy_uid;
extern char policy_flags[10];
extern char policy_dns_query[DNS_QNAME_MAX + 1];
void test_ip_dns_query(const struct arguments *args);
extern bool policy_requires_known_uid;
extern int tcp_last_allowed;
extern struct allowed policy_redirect;
extern bool mock_uid_routes, uid_route_tor, uid_route_proxy;
extern const char *uid_peer_address;
extern uint16_t uid_peer_port;
extern int uid_peer_error, uid_peer_queries;
void test_tcp_uid_retry(struct arguments *args, int kind);
void test_dns_uid_restore(struct arguments *args, int protocol);
void test_dns_policy(struct arguments *args, int kind);
void test_unknown_uid_policy(struct arguments *args);
void test_denied_icmp_uid(struct arguments *args);
void test_icmp_capacity(struct arguments *args);
void test_tcp_syn_capacity(struct arguments *args);
void test_tcp_fin_uid_recovery(struct arguments *args);
void test_udp_retry_routes(struct arguments *args);
void test_udp_uid_retry(struct arguments *args, int kind);
void test_udp_inferred_uid_failure(struct arguments *args);
void test_blocked_udp_uid_retry(struct arguments *args, int kind);
extern int udp_lookup_supplied;
extern struct ng_session *udp_lookup_session;
void test_udp_packet_lookup(struct arguments *args, int kind);
void test_udp_lookup_states(struct arguments *args);
extern int real_exit_reports, exit_reports;
extern int uid_cache_size;
#ifndef INVIZIBLE_BASELINE_TESTS
extern int uid_cache_capacity;
#endif
extern int uid_cache_allocations;
void test_uid_proc_parser(int kind);
void test_uid_proc_recovery(void);
void test_uid_ipv4_fallback(void);
void test_restore_uid_addresses(const struct arguments *args);
void test_restore_uid_flow(const struct arguments *args, int version, int protocol);
void test_restore_uid_states(const struct arguments *args, int version, int protocol);
void test_restore_uid_icmp(const struct arguments *args, int version);
void test_tcp_uid_update(const struct arguments *args);
void test_udp_uid_update(const struct arguments *args);
void test_icmp_uid_update(const struct arguments *args);
void test_icmp_echo_validation(const struct arguments *args);
void test_ip_icmp_validation(struct arguments *args);
void test_icmp_blocked_unreachable(const struct arguments *args);
void test_icmp_upstream_unreachable(const struct arguments *args);
void test_icmp_unreachable_bounds(const struct arguments *args);
void test_tcp_socket_error_reset(const struct arguments *args);
extern int socket_error_fd, socket_error_value;
extern ssize_t (*error_queue_recv)(int, struct msghdr *, int);
extern ssize_t (*packet_recv)(int, struct msghdr *, int);
extern int sendto_error_fd, sendto_error_value;
extern int recv_error_fd, recv_error_value;
void test_icmp_recv_mtu(const struct arguments *args);
void test_icmp_reply_validation(const struct arguments *args);
void test_icmp_real_round_trip(const struct arguments *args, int version);
void test_udp_proxy_round_trip(const struct arguments *args, int kind);
void test_udp_proxy_handshake(const struct arguments *args, int version);
void test_proxy_mtu(const struct arguments *args);
void test_tcp_syn_ack_mss(const struct arguments *args);
void test_tcp_proxy_families(const struct arguments *args);
bool limit_proxy_control_send(int fd, size_t *length);
void test_udp_proxy_failures(const struct arguments *args, int kind);
void test_udp_proxy_capacity(const struct arguments *args, int kind);
void test_udp_proxy_configuration(const struct arguments *args, int version);
void test_udp_proxy_failure_logging(const struct arguments *args, int version);
extern bool test_wall_time_enabled;
extern time_t test_wall_time;
void test_udp_proxy_bad_handshakes(const struct arguments *args);
void test_udp_proxy_uid_routes(struct arguments *args);
void test_udp_proxy_socket_errors(const struct arguments *args);
void test_udp_proxy_reset_replies(const struct arguments *args);
void test_session_reload_caches(struct arguments *args, int guards);
void test_icmp_error_rate_limit(const struct arguments *args);
void test_icmp_reply_bounds(const struct arguments *args);
void test_icmp_error_queue(const struct arguments *args);
void test_icmp_error_queue_bounds(const struct arguments *args);
void test_icmp_send_mtu(const struct arguments *args);
void test_icmp_real_error_queue(const struct arguments *args);
void test_uid_live_proc(int version, int protocol, bool mapped);
void test_uid_indexed_updates(int kind);
void test_uid_indexed_growth_failure(void);
extern struct uid_cache_entry *uid_cache;
// Older baseline exports do not define the cache cap; only current code runs these cases.
#ifndef UID_CACHE_MAX
#define UID_CACHE_MAX 4096
#endif
#ifndef UDP_BLOCKED_MAX
#define UDP_BLOCKED_MAX 1024
#endif
extern int real_network, real_udp_packets, block_domain, trace_dns;
extern uint64_t accounted_sent, accounted_received;
extern unsigned int cases;
extern int destination_calls;
extern int connect_errno, connect_fd;
void expect_destination(int version, const char *address, uint16_t port);
extern const struct JNINativeInterface jni;

extern int own_uid, tor_dns_port, tor_socks5_port, proxy_socks5_port;
extern bool bypass_lan, tor_isolate_uid;
#ifdef INVIZIBLE_ATOMIC_FLAGS
extern atomic_bool tor_connection_available;
#else
extern bool tor_connection_available;
#endif
extern char tor_socks5_addr[INET6_ADDRSTRLEN + 1], proxy_socks5_addr[INET6_ADDRSTRLEN + 1];
extern char tor_socks5_username[128], tor_socks5_password[128];
extern char proxy_socks5_username[128], proxy_socks5_password[128];
void Java_pan_alexander_tordnscrypt_vpn_service_ServiceVPN_jni_1socks5_1for_1proxy(
        JNIEnv *, jobject, jstring, jint, jstring, jstring);
void Java_pan_alexander_tordnscrypt_vpn_service_ServiceVPN_jni_1socks5_1for_1tor(
        JNIEnv *, jobject, jstring, jint, jstring, jstring, jboolean, jint);
void Java_pan_alexander_tordnscrypt_vpn_service_ServiceVPN_jni_1validate_1socks5(
        JNIEnv *, jobject, jstring, jstring, jstring);

int __real_socket(int domain, int type, int protocol);
int __real_connect(int fd, const struct sockaddr *address, socklen_t length);
int __real_close(int fd);
FILE *__real_fopen(const char *path, const char *mode);
int __real_fclose(FILE *file);
void reset_test_state(void);
void set_test_sessions(struct context *ctx, struct ng_session *head);
void assert_test_session_index(const struct context *ctx);
void test_session_index_keys(struct arguments *args, int version);
void test_session_index_churn(struct arguments *args);
void test_session_index_policy(struct arguments *args);
uint32_t fingerprint(const void *data, size_t len);
uint16_t load16(const uint8_t *p);
void store16(uint8_t *p, uint16_t value);
void readable_at(int fd, int line);
#define readable(fd) readable_at(fd, __LINE__)
size_t tun_packet(int fd, uint8_t *packet, int version, int protocol);
size_t ip_header(uint8_t *packet, int version, int protocol, size_t data_len,
                 const char *destination);
void packet_checksums(uint8_t *packet, size_t length, size_t payload, int protocol);
void test_ip_checksums(const struct arguments *args, int kind);

// Entry points grouped by the production source they exercise.
void test_socks5(void); // invizible.c
void test_native_initialization(void);
void test_jni_load_failures(void);
void test_tcp_destination(const struct arguments *args);
void test_tcp_connect_logging(const struct arguments *args);
void test_udp_destination(const struct arguments *args);
void test_icmp_destination(const struct arguments *args);
void test_bounded_logging(void);
void test_lazy_logging(void);
void test_logging_errno(void);
void test_lazy_tcp_logging(const struct arguments *args);
void test_lazy_udp_logging(const struct arguments *args);
void test_packet_buffers(const struct arguments *args);
void test_tun_buffer_reuse(const struct arguments *args);
void test_tcp_buffer_reuse(const struct arguments *args);
extern long long tcp_test_clock;
void test_tcp_backpressure(const struct arguments *args, int kind);
void test_tcp_window_reopen(const struct arguments *args, int version);
void test_tcp_probe_deadlines(struct arguments *args);
void test_udp_buffer_reuse(const struct arguments *args);
void test_icmp_buffer_reuse(const struct arguments *args);
void test_icmp_short_replies(const struct arguments *args);
void test_icmp6_forward_checksums(const struct arguments *args);
void test_event_buffer_cleanup(struct arguments *args);
void test_exception_failures(void);
void test_atomic_flags(void);
void test_tcp_allocation_failure(const struct arguments *args);
void test_tcp_queue_limits(const struct arguments *args, int kind);
void test_tcp_gap_recovery(const struct arguments *args, int kind);
void test_tcp_partial_retransmission(const struct arguments *args);
void test_jni_allocation_failures(int kind);
void test_jni_wall_clock(void);
void test_jni_uid_exceptions(void);
void test_jni_udp_proxy(void);
void test_udp_allocation_failure(const struct arguments *args);
void test_icmp_allocation_failure(const struct arguments *args);
void test_dns_allocation_failure(const struct arguments *args);
void test_dhcp_allocation_failure(const struct arguments *args);
void test_tun_allocation_failure(const struct arguments *args);
void test_names(void); // dns.c
void test_dns(const struct arguments *args);
void test_dns_question_counts(void);
void test_dns_tcp_framing(void);
void test_udp_dns_counts(int version, int response);
void test_tcp_dns_counts(int version);
void test_tcp_dns_buffer(int kind);
void dns_flows(void);
void test_packets(struct arguments *args); // ip.c
void test_uid_file_cleanup(void);
void test_uid_cache_allocation_failure(void);
void test_uid_cache_refresh(void);
void test_uid_cache_limit(void);
void test_uid_cache_keys(void);
void test_uid_cache_clock(int kind);
void test_udp_short_dns(struct arguments *args); // udp.c
void test_udp_socket_cleanup(const struct arguments *args);
void test_udp_blocked_limit(struct arguments *args, int version);
void test_udp_blocked_duplicates(struct arguments *args);
void udp_flow(int version, int redirect, int extension);
void test_tcp(const struct arguments *args); // tcp.c
void test_tcp_socket_cleanup(const struct arguments *args);
void test_tcp_connect_failure(int version, int transient);
void test_tcp_data_cleanup(void);
void test_tcp_closed_data_cleanup(const struct arguments *args);
void test_tcp_half_close(int kind);
void tcp_flow(int version);
void socks_flow(int version, int authentication, int max_credentials);
void test_icmp_socket_cleanup(const struct arguments *args); // icmp.c
void test_icmp_epoll_cleanup(const struct arguments *args);
void test_icmp_packet_bounds(const struct arguments *args);
void test_udp_packet_bounds(const struct arguments *args);
void icmp_packets(int version);
void test_dhcp_response_bounds(const struct arguments *args); // dhcp.c
void dhcp_offer(void);
void test_event_loop_shutdown(struct arguments *args); // session.c
void test_closed_session_limit(struct arguments *args, int kind);
void test_event_loop_idle_cleanup(struct arguments *args, int kind);
void test_session_timeout_range(struct arguments *args, int protocol);
void test_session_limit(struct arguments *args, int kind);
void compatibility_suite(void); // Multiple sources; valid-input comparison only.

#endif
