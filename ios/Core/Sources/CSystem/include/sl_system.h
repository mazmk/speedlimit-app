/* System facts that Swift can't reach directly. */
#ifndef SL_SYSTEM_H
#define SL_SYSTEM_H

#include <stddef.h>
#include <stdint.h>

#define SL_DNS_TEXT 64

/*
 * Writes the network's DNS servers as text, each at a multiple of SL_DNS_TEXT.
 * Returns how many were written.
 */
int sl_dns_servers(char *out, int max);

/* Memory charged to this process, which is what iOS compares with an extension's limit. */
uint64_t sl_memory_footprint(void);

#endif
