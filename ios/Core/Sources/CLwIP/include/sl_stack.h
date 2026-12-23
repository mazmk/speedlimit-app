/*
 * Narrow interface around lwIP, so the rest of the app never sees lwIP types.
 * It turns the packets of any TCP connection into a byte stream and back.
 *
 * Not thread-safe. Everything must be called from the engine thread.
 */
#ifndef SL_STACK_H
#define SL_STACK_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/uio.h>

/* Address and port of one side. IPv4 uses the first 4 bytes. Port is in host order. */
typedef struct {
    uint8_t addr[16];
    uint16_t port;
    bool is_v6;
} sl_endpoint;

typedef struct sl_conn sl_conn;

typedef struct {
    void *ctx;
    /* A packet for the tunnel. The buffer is only valid during the call. */
    void (*output)(void *ctx, const uint8_t *data, size_t len, bool is_v6);
    /* An app finished its handshake. Ownership of conn passes to the callee. */
    void (*accepted)(void *ctx, sl_conn *conn, sl_endpoint app, sl_endpoint remote);
    /* These three may not free or abort the connection. Defer that until the call returns. */
    void (*readable)(void *ctx, void *conn_ctx);
    void (*writable)(void *ctx, void *conn_ctx);
    void (*failed)(void *ctx, void *conn_ctx);
} sl_callbacks;

void sl_stack_init(sl_callbacks callbacks, uint16_t mtu);
void sl_stack_input(const uint8_t *data, size_t len, sl_endpoint destination);

/* Runs due timers. Returns milliseconds until the next one, or UINT32_MAX when idle. */
uint32_t sl_stack_tick(void);

/* Accept connections to one destination. Returns false on failure. */
bool sl_listen(sl_endpoint destination);
void sl_unlisten(sl_endpoint destination);

void sl_conn_set_context(sl_conn *conn, void *conn_ctx);

/* App to internet. Data stays in the window until consumed, which slows the app down. */
int sl_conn_peek(sl_conn *conn, struct iovec *iov, int max_iov, size_t max_bytes);
void sl_conn_consume(sl_conn *conn, size_t bytes);
size_t sl_conn_pending(const sl_conn *conn);
bool sl_conn_app_finished(const sl_conn *conn);

/* Internet to app. */
size_t sl_conn_space(const sl_conn *conn);
bool sl_conn_write(sl_conn *conn, const uint8_t *data, size_t len);
void sl_conn_flush(sl_conn *conn);
void sl_conn_finish_writing(sl_conn *conn);

/* Both free conn. Close delivers what was written, abort resets the connection. */
void sl_conn_close(sl_conn *conn);
void sl_conn_abort(sl_conn *conn);

#endif
