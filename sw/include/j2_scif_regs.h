#ifndef J2_SCIF_REGS_H
#define J2_SCIF_REGS_H

#ifndef J2_SCIF_BASE
#define J2_SCIF_BASE 0x40001000
#endif

/* SH7265 SCIF layout at every configured FIFO depth, including zero. */
#define J2_SCIF_SCSMR       0x00
#define J2_SCIF_SCBRR       0x04
#define J2_SCIF_SCSCR       0x08
#define J2_SCIF_SCFTDR      0x0c
#define J2_SCIF_SCFSR       0x10
#define J2_SCIF_SCFRDR      0x14
#define J2_SCIF_SCFCR       0x18
#define J2_SCIF_SCFDR       0x1c
#define J2_SCIF_SCSPTR      0x20
#define J2_SCIF_SCLSR       0x24
#define J2_SCIF_SCEMR       0x28
#define J2_SCIF_SCR_TIE     0x80
#define J2_SCIF_SCR_RIE     0x40
#define J2_SCIF_SCR_TE      0x20
#define J2_SCIF_SCR_RE      0x10
#define J2_SCIF_SCR_REIE    0x08
#define J2_SCIF_FSR_ER      0x80
#define J2_SCIF_FSR_TEND    0x40
#define J2_SCIF_FSR_TDFE    0x20
#define J2_SCIF_FSR_BRK     0x10
#define J2_SCIF_FSR_FER     0x08
#define J2_SCIF_FSR_PER     0x04
#define J2_SCIF_FSR_RDF     0x02
#define J2_SCIF_FSR_DR      0x01
#define J2_SCIF_FSR_ERRORS  (J2_SCIF_FSR_ER | J2_SCIF_FSR_BRK | J2_SCIF_FSR_FER | J2_SCIF_FSR_PER)
#define J2_SCIF_LSR_ORER    0x01
#define J2_SCIF_FCR_TFRST   0x04
#define J2_SCIF_FCR_RFRST   0x02
#define J2_SCIF_FCR_TX_ZERO 0x30

#endif
