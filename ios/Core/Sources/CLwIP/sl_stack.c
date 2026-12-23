#include "sl_stack.h"

#include <string.h>
#include <time.h>
#if defined(__linux__)
#include <sys/random.h>
#endif

#include "lwip/init.h"
#include "lwip/ip.h"
#include "lwip/netif.h"
#include "lwip/pbuf.h"
#include "lwip/priv/tcp_priv.h"
#include "lwip/tcp.h"
#include "lwip/timeouts.h"

#define SL_OUTPUT_MAX 2048
/* Keep room for this many segments, so one write never runs out of queue entries. */
#define SL_QUEUE_RESERVE 24

struct sl_conn {
    struct tcp_pcb *pcb;
    struct pbuf *rx;
    bool app_finished;
    void *ctx;
};

static sl_callbacks cb;
static struct netif tun;
static bool initialised;

uint32_t sl_random(void) {
#if defined(__linux__)
    uint32_t value = 0;
    if (getrandom(&value, sizeof value, 0) != sizeof value) abort();
    return value;
#else
    return arc4random();
#endif
}

u32_t sys_now(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (u32_t)((uint64_t)ts.tv_sec * 1000u + (uint64_t)ts.tv_nsec / 1000000u);
}

/* Address conversion */

static ip_addr_t to_lwip(sl_endpoint e) {
    ip_addr_t out;
    memset(&out, 0, sizeof out);
    if (e.is_v6) {
        memcpy(ip_2_ip6(&out)->addr, e.addr, 16);
        IP_SET_TYPE_VAL(out, IPADDR_TYPE_V6);
    } else {
        memcpy(&ip_2_ip4(&out)->addr, e.addr, 4);
        IP_SET_TYPE_VAL(out, IPADDR_TYPE_V4);
    }
    return out;
}

static sl_endpoint from_lwip(const ip_addr_t *ip, u16_t port) {
    sl_endpoint out;
    memset(&out, 0, sizeof out);
    out.port = port;
    out.is_v6 = IP_IS_V6(ip);
    if (out.is_v6) {
        memcpy(out.addr, ip_2_ip6(ip)->addr, 16);
    } else {
        memcpy(out.addr, &ip_2_ip4(ip)->addr, 4);
    }
    return out;
}

/* Interface */

static void emit(struct pbuf *p, bool is_v6) {
    if (p->next == NULL) {
        cb.output(cb.ctx, p->payload, p->tot_len, is_v6);
        return;
    }
    uint8_t flat[SL_OUTPUT_MAX];
    if (p->tot_len > sizeof flat) return;
    pbuf_copy_partial(p, flat, p->tot_len, 0);
    cb.output(cb.ctx, flat, p->tot_len, is_v6);
}

static err_t output_v4(struct netif *netif, struct pbuf *p, const ip4_addr_t *dst) {
    LWIP_UNUSED_ARG(netif);
    LWIP_UNUSED_ARG(dst);
    emit(p, false);
    return ERR_OK;
}

static err_t output_v6(struct netif *netif, struct pbuf *p, const ip6_addr_t *dst) {
    LWIP_UNUSED_ARG(netif);
    LWIP_UNUSED_ARG(dst);
    emit(p, true);
    return ERR_OK;
}

static u16_t tun_mtu;

static err_t tun_init(struct netif *netif) {
    netif->name[0] = 's';
    netif->name[1] = 'l';
    netif->mtu = tun_mtu;
#if LWIP_ND6_ALLOW_RA_UPDATES
    netif->mtu6 = tun_mtu;
#endif
    netif->output = output_v4;
    netif->output_ip6 = output_v6;
    return ERR_OK;
}

void sl_stack_init(sl_callbacks callbacks, uint16_t mtu) {
    LWIP_ASSERT("MTU fits the output buffer", mtu <= SL_OUTPUT_MAX);
    cb = callbacks;
    if (initialised) return;
    initialised = true;
    tun_mtu = mtu;
    lwip_init();
    ip4_addr_t any, mask;
    ip4_addr_set_any(&any);
    IP4_ADDR(&mask, 255, 255, 255, 255);
    netif_add(&tun, &any, &mask, &any, NULL, tun_init, ip_input);
    netif_set_default(&tun);
    netif_set_up(&tun);
    netif_set_link_up(&tun);
}

void sl_stack_input(const uint8_t *data, size_t len, sl_endpoint destination) {
    if (len == 0 || len > 0xffff) return;
    struct pbuf *p = pbuf_alloc(PBUF_RAW, (u16_t)len, PBUF_RAM);
    if (p == NULL) return;
    memcpy(p->payload, data, len);

    /*
     * lwIP only accepts packets addressed to its own interface. We stand in for every server on
     * the internet, so the interface takes on each packet's destination address. Connections are
     * looked up by their own addresses, which makes this safe.
     */
    if (destination.is_v6) {
        memcpy(ip_2_ip6(&tun.ip6_addr[0])->addr, destination.addr, 16);
        tun.ip6_addr_state[0] = IP6_ADDR_PREFERRED;
    } else {
        memcpy(&ip_2_ip4(&tun.ip_addr)->addr, destination.addr, 4);
    }
    if (tun.input(p, &tun) != ERR_OK) pbuf_free(p);
}

uint32_t sl_stack_tick(void) {
    sys_check_timeouts();
    if (tcp_active_pcbs == NULL && tcp_tw_pcbs == NULL) return UINT32_MAX;
    return sys_timeouts_sleeptime();
}

/* Connections */

static err_t on_recv(void *arg, struct tcp_pcb *pcb, struct pbuf *p, err_t err) {
    sl_conn *conn = arg;
    LWIP_UNUSED_ARG(pcb);
    if (conn == NULL || err != ERR_OK) {
        if (p != NULL) pbuf_free(p);
        return ERR_OK;
    }
    if (p == NULL) {
        conn->app_finished = true;
    } else if (conn->rx == NULL) {
        conn->rx = p;
    } else {
        pbuf_cat(conn->rx, p);
    }
    if (conn->ctx != NULL) cb.readable(cb.ctx, conn->ctx);
    return ERR_OK;
}

static err_t on_sent(void *arg, struct tcp_pcb *pcb, u16_t len) {
    sl_conn *conn = arg;
    LWIP_UNUSED_ARG(pcb);
    LWIP_UNUSED_ARG(len);
    if (conn != NULL && conn->ctx != NULL) cb.writable(cb.ctx, conn->ctx);
    return ERR_OK;
}

static void on_error(void *arg, err_t err) {
    sl_conn *conn = arg;
    LWIP_UNUSED_ARG(err);
    if (conn == NULL) return;
    conn->pcb = NULL; /* lwIP has already freed it */
    if (conn->ctx != NULL) cb.failed(cb.ctx, conn->ctx);
}

static err_t on_accept(void *arg, struct tcp_pcb *pcb, err_t err) {
    LWIP_UNUSED_ARG(arg);
    if (err != ERR_OK || pcb == NULL) return ERR_VAL;
    sl_conn *conn = calloc(1, sizeof *conn);
    if (conn == NULL) return ERR_MEM; /* lwIP resets the connection */
    conn->pcb = pcb;
    tcp_arg(pcb, conn);
    tcp_recv(pcb, on_recv);
    tcp_sent(pcb, on_sent);
    tcp_err(pcb, on_error);
    tcp_nagle_disable(pcb);
    cb.accepted(cb.ctx, conn, from_lwip(&pcb->remote_ip, pcb->remote_port),
                from_lwip(&pcb->local_ip, pcb->local_port));
    return ERR_OK;
}

static struct tcp_pcb_listen *find_listener(const ip_addr_t *ip, u16_t port) {
    for (struct tcp_pcb_listen *l = tcp_listen_pcbs.listen_pcbs; l != NULL; l = l->next) {
        if (l->local_port == port && ip_addr_cmp(&l->local_ip, ip)) return l;
    }
    return NULL;
}

bool sl_listen(sl_endpoint destination) {
    ip_addr_t ip = to_lwip(destination);
    if (find_listener(&ip, destination.port) != NULL) return true;
    struct tcp_pcb *pcb = tcp_new_ip_type(IP_GET_TYPE(&ip));
    if (pcb == NULL) return false;
    /* Other connections to the same server already use this address and port. */
    ip_set_option(pcb, SOF_REUSEADDR);
    if (tcp_bind(pcb, &ip, destination.port) != ERR_OK) {
        tcp_abort(pcb);
        return false;
    }
    struct tcp_pcb *listener = tcp_listen(pcb);
    if (listener == NULL) {
        tcp_abort(pcb);
        return false;
    }
    tcp_accept(listener, on_accept);
    return true;
}

void sl_unlisten(sl_endpoint destination) {
    ip_addr_t ip = to_lwip(destination);
    struct tcp_pcb_listen *l = find_listener(&ip, destination.port);
    if (l != NULL) tcp_close((struct tcp_pcb *)l);
}

void sl_conn_set_context(sl_conn *conn, void *conn_ctx) {
    conn->ctx = conn_ctx;
}

int sl_conn_peek(sl_conn *conn, struct iovec *iov, int max_iov, size_t max_bytes) {
    int count = 0;
    for (struct pbuf *p = conn->rx; p != NULL && count < max_iov && max_bytes > 0; p = p->next) {
        if (p->len == 0) continue;
        size_t take = p->len < max_bytes ? p->len : max_bytes;
        iov[count].iov_base = p->payload;
        iov[count].iov_len = take;
        max_bytes -= take;
        count++;
    }
    return count;
}

void sl_conn_consume(sl_conn *conn, size_t bytes) {
    size_t left = bytes;
    while (left > 0 && conn->rx != NULL) {
        u16_t step = left > 0xffff ? 0xffff : (u16_t)left;
        if (step > conn->rx->tot_len) step = conn->rx->tot_len;
        conn->rx = pbuf_free_header(conn->rx, step);
        if (conn->pcb != NULL) tcp_recved(conn->pcb, step);
        left -= step;
    }
}

size_t sl_conn_pending(const sl_conn *conn) {
    return conn->rx == NULL ? 0 : conn->rx->tot_len;
}

bool sl_conn_app_finished(const sl_conn *conn) {
    return conn->app_finished;
}

size_t sl_conn_space(const sl_conn *conn) {
    if (conn->pcb == NULL) return 0;
    if (tcp_sndqueuelen(conn->pcb) + SL_QUEUE_RESERVE > TCP_SND_QUEUELEN) return 0;
    return tcp_sndbuf(conn->pcb);
}

bool sl_conn_write(sl_conn *conn, const uint8_t *data, size_t len) {
    if (conn->pcb == NULL || len > 0xffff) return false;
    return tcp_write(conn->pcb, data, (u16_t)len, TCP_WRITE_FLAG_COPY) == ERR_OK;
}

void sl_conn_flush(sl_conn *conn) {
    if (conn->pcb != NULL) tcp_output(conn->pcb);
}

void sl_conn_finish_writing(sl_conn *conn) {
    if (conn->pcb != NULL) tcp_shutdown(conn->pcb, 0, 1);
}

static void detach(sl_conn *conn) {
    if (conn->pcb != NULL) {
        tcp_arg(conn->pcb, NULL);
        tcp_recv(conn->pcb, NULL);
        tcp_sent(conn->pcb, NULL);
        tcp_err(conn->pcb, NULL);
    }
    if (conn->rx != NULL) pbuf_free(conn->rx);
    conn->rx = NULL;
}

void sl_conn_close(sl_conn *conn) {
    detach(conn);
    if (conn->pcb != NULL && tcp_close(conn->pcb) != ERR_OK) tcp_abort(conn->pcb);
    free(conn);
}

void sl_conn_abort(sl_conn *conn) {
    detach(conn);
    if (conn->pcb != NULL) tcp_abort(conn->pcb);
    free(conn);
}
