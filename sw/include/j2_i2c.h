#ifndef J2_I2C_H
#define J2_I2C_H

/* Byte offsets from the board-selected base. Each register uses APB lane 3. */
#define J2_I2C_ICCR1  0x00
#define J2_I2C_ICCR2  0x04
#define J2_I2C_ICMR   0x08
#define J2_I2C_ICIER  0x0c
#define J2_I2C_ICSR   0x10
#define J2_I2C_SAR    0x14
#define J2_I2C_ICDRT  0x18
#define J2_I2C_ICDRR  0x1c
#define J2_I2C_NF2CYC 0x20

#define J2_I2C_ICCR1_ICE  0x80
#define J2_I2C_ICCR1_RCVD 0x40
#define J2_I2C_ICCR1_MST  0x20
#define J2_I2C_ICCR1_TRS  0x10
#define J2_I2C_ICCR1_CKS  0x0f

#define J2_I2C_ICCR2_BBSY   0x80
#define J2_I2C_ICCR2_SCP    0x40
#define J2_I2C_ICCR2_SDAO   0x20
#define J2_I2C_ICCR2_SDAOP  0x10
#define J2_I2C_ICCR2_SCLO   0x08
#define J2_I2C_ICCR2_IICRST 0x02

#define J2_I2C_ICIER_TIE   0x80
#define J2_I2C_ICIER_TEIE  0x40
#define J2_I2C_ICIER_RIE   0x20
#define J2_I2C_ICIER_NAKIE 0x10
#define J2_I2C_ICIER_STIE  0x08
#define J2_I2C_ICIER_ACKE  0x04
#define J2_I2C_ICIER_ACKBR 0x02
#define J2_I2C_ICIER_ACKBT 0x01

#define J2_I2C_ICSR_TDRE  0x80
#define J2_I2C_ICSR_TEND  0x40
#define J2_I2C_ICSR_RDRF  0x20
#define J2_I2C_ICSR_NACKF 0x10
#define J2_I2C_ICSR_STOP  0x08
#define J2_I2C_ICSR_AL    0x04
#define J2_I2C_ICSR_AAS   0x02
#define J2_I2C_ICSR_ADZ   0x01

#ifndef __ASSEMBLER__
#include <stdint.h>

#define J2_I2C_REG8(base, offset) (*(volatile uint8_t *)((uintptr_t)(base) + (offset)))
#endif

#endif
