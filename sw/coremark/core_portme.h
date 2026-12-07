#ifndef J2_CORE_PORTME_H
#define J2_CORE_PORTME_H

#include <stddef.h>
#include <stdint.h>

#define HAS_FLOAT   0
#define HAS_TIME_H  0
#define USE_CLOCK   0
#define HAS_STDIO   0
#define HAS_PRINTF  0
#define SEED_METHOD SEED_VOLATILE
#ifdef J2_COREMARK_QUAD
#define MEM_METHOD      MEM_STACK
#define MULTITHREAD     3
#define PARALLEL_METHOD "mailbox CPU1-3; CPU0 collector"
void quad_coremark_init(void);
void quad_coremark_fini(void);
#else
#define MEM_METHOD  MEM_STATIC
#define MULTITHREAD 1
#endif
#define MAIN_HAS_NOARGC   1
#define MAIN_HAS_NORETURN 0
#define COMPILER_VERSION  "GCC " __VERSION__
#define COMPILER_FLAGS    J2_COMPILER_FLAGS
#if defined(J2_COREMARK_ROM)
#define MEM_LOCATION "Code/rodata in on-chip ROM; data/stack in SRAM"
#elif defined(J2_COREMARK_DDR)
#define MEM_LOCATION "Code/rodata/data/stacks in shared DDR3; 2000 bytes per worker"
#elif defined(J2_COREMARK_SDRAM)
#define MEM_LOCATION "Code/rodata/data/stack in Tang SDRAM"
#elif defined(J2_COREMARK_SRAM)
#define MEM_LOCATION "Code/rodata/data/stack in on-chip SRAM"
#else
#define MEM_LOCATION "Code/rodata in SPI XIP flash; data/stack in SRAM; memory/core 1:1"
#endif

typedef int16_t   ee_s16;
typedef uint16_t  ee_u16;
typedef int32_t   ee_s32;
typedef uint32_t  ee_u32;
typedef uint8_t   ee_u8;
typedef uintptr_t ee_ptr_int;
typedef size_t    ee_size_t;
typedef uint32_t  CORE_TICKS;
#define align_mem(x) ((void *)(((uintptr_t)(x) + 3u) & ~(uintptr_t)3u))
typedef struct {
    ee_u8 portable_id;
} core_portable;
extern ee_u32 default_num_contexts;
void          portable_init(core_portable *p, int *argc, char *argv[]);
void          portable_fini(core_portable *p);
int           ee_printf(const char *format, ...);

#endif
