#ifndef J2_SPI_FLASH_REGS_H
#define J2_SPI_FLASH_REGS_H

#define J2_SPI_DATA_OFFSET           0x00
#define J2_SPI_FIFO_STATUS_OFFSET    0x04
#define J2_SPI_CONFIG_OFFSET         0x08
#define J2_SPI_INTERRUPT_OFFSET      0x0c
#define J2_SPI_SCLK_TOGGLE_OFFSET    0x20
#define J2_SPI_SS_SETUP_OFFSET       0x24
#define J2_SPI_SS_HOLD_OFFSET        0x28
#define J2_SPI_SS_DISABLE_OFFSET     0x2c
#define J2_SPI_SS_ACTIVE_HIGH_OFFSET 0x30
#define J2_SPI_XIP_ENABLE_OFFSET     0x40
#define J2_SPI_XIP_CONFIG_OFFSET     0x44
#define J2_SPI_XIP_MODE_OFFSET       0x48

#define J2_SPI_FIFO_AVAILABLE_MASK 0xffff
#define J2_SPI_CMD_VALID           0x10000
#define J2_SPI_RESPONSE_EMPTY      0x80000000

#ifndef __ASSEMBLER__
#include "j2_mmio.h"

#define J2_SPI_REG(offset) J2_LE32(J2_SPI_CONTROL_BASE + (offset))
#endif

#endif
