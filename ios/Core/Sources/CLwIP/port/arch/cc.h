#ifndef SL_ARCH_CC_H
#define SL_ARCH_CC_H

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/time.h>

#define LWIP_NO_CTYPE_H 0
#define LWIP_TIMEVAL_PRIVATE 0

#define LWIP_PLATFORM_DIAG(x) do { printf x; } while (0)
/* A failed assertion means the stack's state is unsafe. Crashing lets iOS remove the tunnel. */
#define LWIP_PLATFORM_ASSERT(x) do { fprintf(stderr, "lwIP assertion: %s\n", x); abort(); } while (0)

uint32_t sl_random(void);
#define LWIP_RAND() sl_random()

#endif
