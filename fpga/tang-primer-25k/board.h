#ifndef J2_BOARD_H
#define J2_BOARD_H

#define J2_BOARD_NAME     "tang-primer-25k"
#define J2_INPUT_CLOCK_HZ 50000000
#if defined(J2_BOARD_CLOCK_OVERRIDE) && !defined(J2_CLOCK_HZ)
#define J2_CLOCK_HZ J2_BOARD_CLOCK_OVERRIDE
#endif
#ifndef J2_CLOCK_HZ
#define J2_CLOCK_HZ 32000000
#endif
#if J2_CLOCK_HZ != 25000000 && J2_CLOCK_HZ != 32000000
#error Tang Primer 25K supports 25 MHz and 32 MHz PLL clocks
#endif
#ifndef J2_UART_BAUD
#define J2_UART_BAUD 19200
#endif

#define J2_SCIF_FIFO_DEPTH        4
#define J2_SCIF_BASE              0x40001000
#define J2_CMT_BASE               0x40003000
#define J2_SPI_CONTROL_BASE       0x40002000
#define J2_XIP_CACHE_CONTROL_BASE 0x40004000
#define J2_I2C_BASE               0x40005000

#define J2_SRAM_BYTES                0x00008000
#define J2_MEMORY_BASE               0x80000000
#define J2_MEMORY_BYTES              0x04000000
#define J2_XIP_BASE                  0x10000000
#define J2_XIP_BYTES                 0x00100000
#define J2_FLASH_OFFSET              0x00100000
#define J2_FLASH_BYTES               0x00800000
#define J2_CONFIGURATION_FLASH_BYTES 0x00100000
#define J2_CONFIGURATION_SLOT_BYTES  0
#define J2_FLASH_MICRON              0
#define J2_FLASH_SHARED_SPI_NOR      1
#define J2_FLASH_ID_SUPPORTED(id)    ((id) == 0xef4017u || (id) == 0x0b4017u) /* W25Q64 or XT25F64 */

#define J2_INTC_SOURCE_COUNT 12
#define J2_IRQ_CMT0          0
#define J2_IRQ_CMT1          1
#define J2_IRQ_SCIF_ERI      2
#define J2_IRQ_SCIF_RXI      3
#define J2_IRQ_SCIF_TXI      4
#define J2_IRQ_SCIF_BRI      5
#define J2_IRQ_PIO           6
#define J2_IRQ_I2C_TXI       7
#define J2_IRQ_I2C_TEI       8
#define J2_IRQ_I2C_RXI       9
#define J2_IRQ_I2C_NAKI      10
#define J2_IRQ_I2C_STPI      11

#define J2_VECTOR_CMT0     (64 + J2_IRQ_CMT0)
#define J2_VECTOR_CMT1     (64 + J2_IRQ_CMT1)
#define J2_VECTOR_SCIF_ERI (64 + J2_IRQ_SCIF_ERI)
#define J2_VECTOR_SCIF_RXI (64 + J2_IRQ_SCIF_RXI)
#define J2_VECTOR_SCIF_TXI (64 + J2_IRQ_SCIF_TXI)
#define J2_VECTOR_SCIF_BRI (64 + J2_IRQ_SCIF_BRI)
#define J2_VECTOR_PIO      (64 + J2_IRQ_PIO)
#define J2_VECTOR_I2C_TXI  (64 + J2_IRQ_I2C_TXI)
#define J2_VECTOR_I2C_TEI  (64 + J2_IRQ_I2C_TEI)
#define J2_VECTOR_I2C_RXI  (64 + J2_IRQ_I2C_RXI)
#define J2_VECTOR_I2C_NAKI (64 + J2_IRQ_I2C_NAKI)
#define J2_VECTOR_I2C_STPI (64 + J2_IRQ_I2C_STPI)

#endif
