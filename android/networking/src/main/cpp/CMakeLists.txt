cmake_minimum_required(VERSION 3.22)
project(speedbreaker C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE RelWithDebInfo)
endif()

set(LWIP third_party/lwip/src)
add_library(lwip STATIC
  ${LWIP}/core/def.c ${LWIP}/core/inet_chksum.c ${LWIP}/core/init.c ${LWIP}/core/ip.c
  ${LWIP}/core/mem.c ${LWIP}/core/memp.c ${LWIP}/core/netif.c ${LWIP}/core/pbuf.c
  ${LWIP}/core/tcp.c ${LWIP}/core/tcp_in.c ${LWIP}/core/tcp_out.c
  ${LWIP}/core/ipv4/ip4.c ${LWIP}/core/ipv4/ip4_addr.c
  ${LWIP}/core/ipv6/icmp6.c ${LWIP}/core/ipv6/ip6.c ${LWIP}/core/ipv6/ip6_addr.c ${LWIP}/core/ipv6/nd6.c)
target_include_directories(lwip SYSTEM PUBLIC ${LWIP}/include engine)

add_library(engine STATIC engine/engine.cc engine/packet.cc engine/shaper.cc)
target_link_libraries(engine PUBLIC lwip)
target_compile_options(engine PRIVATE -Wall -Wextra)

if(ANDROID)
  add_library(speedbreaker SHARED jni/jni.cc)
  target_link_libraries(speedbreaker PRIVATE engine log)
  target_compile_options(speedbreaker PRIVATE -Wall -Wextra)
else()
  option(SANITIZE "Build with address and undefined-behaviour sanitizers" OFF)
  if(SANITIZE)
    add_compile_options(-fsanitize=address,undefined -fno-omit-frame-pointer)
    target_compile_options(engine PUBLIC -fsanitize=address,undefined)
    target_compile_options(lwip PRIVATE -fsanitize=address,undefined)
    add_link_options(-fsanitize=address,undefined)
    target_link_options(engine PUBLIC -fsanitize=address,undefined)
  endif()
  find_package(Threads REQUIRED)
  target_link_libraries(engine PUBLIC Threads::Threads)

  enable_testing()
  foreach(name shaper_test packet_test)
    add_executable(${name} host/${name}.cc)
    target_link_libraries(${name} PRIVATE engine)
    add_test(NAME ${name} COMMAND ${name})
  endforeach()
  add_executable(tunnel_host host/tunnel_host.cc)
  target_link_libraries(tunnel_host PRIVATE engine)
endif()
