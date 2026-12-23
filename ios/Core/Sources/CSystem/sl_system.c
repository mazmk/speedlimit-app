#include "sl_system.h"

#include <arpa/inet.h>
#include <netinet/in.h>
#include <string.h>

#if defined(__APPLE__)
#include <mach/mach.h>
#include <resolv.h>

int sl_dns_servers(char *out, int max) {
    struct __res_state state;
    memset(&state, 0, sizeof state);
    if (res_ninit(&state) != 0) return 0;
    union res_sockaddr_union servers[MAXNS];
    int found = res_getservers(&state, servers, MAXNS);
    int written = 0;
    for (int i = 0; i < found && written < max; i++) {
        const void *address = NULL;
        int family = servers[i].sin.sin_family;
        if (family == AF_INET) address = &servers[i].sin.sin_addr;
        if (family == AF_INET6) address = &servers[i].sin6.sin6_addr;
        if (address != NULL && inet_ntop(family, address, out + written * SL_DNS_TEXT, SL_DNS_TEXT) != NULL) written++;
    }
    res_ndestroy(&state);
    return written;
}

uint64_t sl_memory_footprint(void) {
    task_vm_info_data_t info;
    mach_msg_type_number_t count = TASK_VM_INFO_COUNT;
    if (task_info(mach_task_self(), TASK_VM_INFO, (task_info_t)&info, &count) != KERN_SUCCESS) return 0;
    return info.phys_footprint;
}

#else
#include <stdio.h>
#include <unistd.h>

/* Linux is only used to test the engine. */
int sl_dns_servers(char *out, int max) {
    (void)out;
    (void)max;
    return 0;
}

uint64_t sl_memory_footprint(void) {
    unsigned long total = 0, resident = 0;
    FILE *f = fopen("/proc/self/statm", "r");
    if (f == NULL) return 0;
    int n = fscanf(f, "%lu %lu", &total, &resident);
    fclose(f);
    return n == 2 ? (uint64_t)resident * (uint64_t)sysconf(_SC_PAGESIZE) : 0;
}
#endif
