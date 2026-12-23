// Minimal test helpers, so host tests need no third-party framework.
#pragma once
#include <cstdio>
#include <cstdlib>

#define CHECK(cond)                                                          \
  do {                                                                       \
    if (!(cond)) {                                                           \
      std::fprintf(stderr, "%s:%d: CHECK failed: %s\n", __FILE__, __LINE__, #cond); \
      std::exit(1);                                                          \
    }                                                                        \
  } while (0)

#define CHECK_NEAR(actual, expected, tolerance)                                              \
  do {                                                                                       \
    const double a_ = static_cast<double>(actual), e_ = static_cast<double>(expected);       \
    if (a_ < e_ - (tolerance) || a_ > e_ + (tolerance)) {                                    \
      std::fprintf(stderr, "%s:%d: %s = %.2f, expected %.2f +/- %.2f\n", __FILE__, __LINE__, \
                   #actual, a_, e_, static_cast<double>(tolerance));                         \
      std::exit(1);                                                                          \
    }                                                                                        \
  } while (0)

#define RUN(test)                    \
  do {                               \
    test();                          \
    std::printf("ok   %s\n", #test); \
  } while (0)
