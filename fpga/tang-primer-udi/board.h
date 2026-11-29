#ifndef J2_BOARD_H
#define J2_BOARD_H

#define J2_BOARD_NAME     "tang-primer-udi"
#define J2_INPUT_CLOCK_HZ 24000000
#if defined(J2_BOARD_CLOCK_OVERRIDE) && !defined(J2_CLOCK_HZ)
#define J2_CLOCK_HZ J2_BOARD_CLOCK_OVERRIDE
#endif
#ifndef J2_CLOCK_HZ
#define J2_CLOCK_HZ 32000000
#endif
#ifndef J2_UART_BAUD
#define J2_UART_BAUD 19200
#endif
#define J2_UART_DEVICE "/dev/ttyACM0"

#define J2_SCIF_FIFO_DEPTH        4
#define J2_SCIF_BASE              0x40001000
#define J2_CMT_BASE               0x40003000
#define J2_SPI_CONTROL_BASE       0x40002000
#define J2_XIP_CACHE_CONTROL_BASE 0x40004000

#define J2_SRAM_BYTES                0x00008000
#define J2_MEMORY_BASE               0x80000000
#define J2_MEMORY_BYTES              0x00800000
#define J2_XIP_BASE                  0x10000000
#define J2_XIP_BYTES                 0x00100000
#define J2_FLASH_OFFSET              0x00000000
#define J2_FLASH_BYTES               0x01000000
#define J2_CONFIGURATION_FLASH_BYTES 0
#define J2_CONFIGURATION_SLOT_BYTES  0
#define J2_FLASH_MICRON              0

#define J2_INTC_SOURCE_COUNT 7
#define J2_IRQ_CMT0          0
#define J2_IRQ_CMT1          1
#define J2_IRQ_SCIF_ERI      2
#define J2_IRQ_SCIF_RXI      3
#define J2_IRQ_SCIF_TXI      4
#define J2_IRQ_SCIF_BRI      5
#define J2_IRQ_PIO           6

#define J2_VECTOR_CMT0     (64 + J2_IRQ_CMT0)
#define J2_VECTOR_CMT1     (64 + J2_IRQ_CMT1)
#define J2_VECTOR_SCIF_ERI (64 + J2_IRQ_SCIF_ERI)
#define J2_VECTOR_SCIF_RXI (64 + J2_IRQ_SCIF_RXI)
#define J2_VECTOR_SCIF_TXI (64 + J2_IRQ_SCIF_TXI)
#define J2_VECTOR_SCIF_BRI (64 + J2_IRQ_SCIF_BRI)
#define J2_VECTOR_PIO      (64 + J2_IRQ_PIO)

#endif
