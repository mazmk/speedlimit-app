#ifndef SL_LWIPOPTS_H
#define SL_LWIPOPTS_H

/* Apple's system headers define different structs with these names. */
#define ip6_hdr                         sl_ip6_hdr
#define icmp6_hdr                       sl_icmp6_hdr

/* Single-threaded, callback API only. The engine thread owns the stack. */
#define NO_SYS                          1
#define SYS_LIGHTWEIGHT_PROT            0
#define LWIP_TIMERS                     1
#define LWIP_NETCONN                    0
#define LWIP_SOCKET                     0

/* Allocate on demand, so idle memory stays small inside the extension. */
#define MEM_LIBC_MALLOC                 1
#define MEMP_MEM_MALLOC                 1
#define MEM_ALIGNMENT                   8

/* One virtual interface without a link layer. */
#define LWIP_SINGLE_NETIF               1
#define LWIP_ARP                        0
#define LWIP_ETHERNET                   0
#define LWIP_HAVE_LOOPIF                0
#define LWIP_NETIF_LOOPBACK             0

/* Only TCP goes through lwIP. UDP is relayed by the engine itself. */
#define LWIP_RAW                        0
#define LWIP_UDP                        0
#define LWIP_TCP                        1
#define LWIP_ICMP                       1
#define IP_REASSEMBLY                   0
#define IP_FRAG                         0

#define LWIP_IPV4                       1
#define LWIP_IPV6                       1
#define LWIP_ICMP6                      1
#define LWIP_IPV6_MLD                   0
#define LWIP_IPV6_AUTOCONFIG            0
#define LWIP_IPV6_SEND_ROUTER_SOLICIT   0
#define LWIP_IPV6_DUP_DETECT_ATTEMPTS   0
#define LWIP_IPV6_SCOPES                0
#define LWIP_IPV6_FRAG                  0
#define LWIP_IPV6_REASS                 0
#define LWIP_ND6_QUEUEING               0

/* Buffers per connection. These bound memory: at most 64 KB each way. */
#define TCP_MSS                         1460
#define TCP_WND                         65535
#define TCP_SND_BUF                     65535
#define TCP_SND_QUEUELEN                200
#define MEMP_NUM_TCP_SEG                200
#define TCP_LISTEN_BACKLOG              0
#define TCP_MSL                         2000UL
#define LWIP_TCP_KEEPALIVE              0

/* Listeners share an address and port with live connections. See sl_stack.c. */
#define SO_REUSE                        1

/* Packets come from this device's own kernel, so incoming checksums add cost and no safety. */
#define CHECKSUM_CHECK_IP               0
#define CHECKSUM_CHECK_TCP              0
#define CHECKSUM_CHECK_ICMP             0
#define CHECKSUM_CHECK_ICMP6            0

#define LWIP_STATS                      0

#endif
