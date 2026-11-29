# j2_i2c peripheral

`j2.periph.j2_i2c` is a reusable APB4 peripheral for 7-bit I²C controller and target operation. Its programming model follows the SH7214/SH7216 IIC3. The controller supports buffered writes, repeated START, multi-byte reads, clock stretching and arbitration-loss reporting. The target recognizes its programmed address and general-call writes. [Renesas hardware manual, chapter 19, especially tables 19.2–19.3](https://www.renesas.com/en/document/mah/sh7214-group-sh7216-group-users-manual-hardware)

## Integration and register map

Instantiate the peripheral in the clock domain of its APB4 port. APB PCLK supplies Pφ for the CKS divider, input sampling and transfer state machine. Feed the resolved pin levels into `io.scl` and `io.sda`. Each corresponding `DriveLow` output is an active-high pad output enable with the output value tied to zero. Both lines need pull-ups. Both Tang Primer targets select base `0x40005000` and route SCL/SDA to the J2 side header. [Tang Primer pin and interrupt assignments](tang-primer.md)

J2 places each byte register in bits 31–24 of a separate aligned APB word. On the big-endian CPU, use a byte access at the listed offset. The APB bridge supplies no read-byte strobes, so isolating ICDRR ensures that reading ICSR or ICDRT cannot consume receive data. Writes require PSTRB[3]. The other lanes read zero. Unaligned APB addresses and offsets past 0x20 return PSLVERR. Firmware can use `J2_I2C_REG8(base, offset)`. [Firmware definitions](../sw/include/j2_i2c.h)

| Offset | Register | Reset | Behavior |
|---:|---|---:|---|
| 0x00 | ICCR1 | 0x00 | ICE enables the pads, MST selects the controller role, TRS selects transmit, RCVD selects the final received byte, and CKS selects the clock. |
| 0x04 | ICCR2 | 0x7d | BBSY tracks observed START/STOP conditions. A write with SCP clear requests START or STOP through BBSY. SDAO and SCLO report the local outputs. Clearing SDAOP allows a manual SDA write. IICRST resets transfer state. |
| 0x08 | ICMR | 0x38 | Fixed MSB-first, eight data bits and one ACK clock. Reads return 0x38. |
| 0x0c | ICIER | 0x00 | Interrupt enables, received ACK in ACKBR, outgoing ACK in ACKBT. ACKE enables NACK detection and halts queued controller writes after NACK. |
| 0x10 | ICSR | 0x00 | TDRE, TEND, RDRF, NACKF, STOP, AL, AAS and ADZ. Read the flags, then write zero to the flags being serviced. Hardware events take priority over a simultaneous clear. |
| 0x14 | SAR | 0x00 | Target address in bits 7–1. Bit 0 reads zero for I²C format. |
| 0x18 | ICDRT | 0xff | Transmit holding register. A write clears TDRE and TEND. TDRE returns when the byte moves into the shifter. |
| 0x1c | ICDRR | 0xff | Receive holding register. Reading clears RDRF. A dummy read starts controller reception. |
| 0x20 | NF2CYC | 0x00 | A pin change requires two consecutive matching PCLK samples when bit 0 is clear and three when set. |

The registered level outputs on `io.interrupt[4:0]` are STPI, NAKI, RXI, TEI and TXI respectively. Each flag has a corresponding enable. NAKI combines NACKF and AL. An arbitration loss releases the pads and clears MST and TRS. IICRST releases the pads, cancels queued work and clears status while retaining the clock selection, interrupt enables and target address.

## Clock and transfers

In ascending CKS order, the SCL period within an unstretched byte is 64, 72, 84, 92, 100, 108, 120, 124, 256, 288, 336, 368, 400, 432, 480 or 496 peripheral clocks. For example, CKS=12 gives 100 kHz at a 40 MHz peripheral clock. The controller waits for the resolved SCL level when a target holds it low.

Renesas specifies IIC3 **input** timing using the peripheral clock period (`T = 1/Pφ`). At the Tang Primer's 32 MHz PCLK, `T = 31.25 ns`. The FPGA simulation drives the target at the rounded-up clock counts below. [Renesas hardware manual, table 33.18 and figure 33.55](https://www.renesas.com/en/document/mah/sh7214-group-sh7216-group-users-manual-hardware)

| Input interval | Minimum | Whole clocks at 32 MHz |
|---|---:|---:|
| SCL period | 12T + 600 ns | 32 |
| SCL high | 3T + 300 ns | 13 |
| SCL low | 5T + 300 ns | 15 |
| Bus free after STOP | 5T | 5 |
| START hold, repeated START setup, STOP setup | 3T each | 3 |
| SDA setup | T + 20 ns | 2 |
| SDA hold | 0 ns | 0 |

The manual also specifies a 300 ns maximum input rise and fall time. Those are electrical measurements at the pins. Section 19.4.7 specifies two or three matching PCLK samples for the input noise filter.

For controller transmission, figures 19.5 and 19.6 show SDA changing during SCL low and remaining stable through SCL high. The manual gives no numerical controller output-hold interval. J2 schedules each in-byte transition one quarter into the selected low phase, rounded up to a whole APB PCLK, and waits for filtered SCL to be low. For example, CKS=15 gives 496 PCLKs per bit, 248 per low phase, and a data transition after 62 PCLKs (1.94 µs at 32 MHz). In target mode, the external controller sets the bus timing and the peripheral responds to filtered SCL edges. [Renesas hardware manual, figures 19.5–19.6 and table 33.18](https://www.renesas.com/en/document/mah/sh7214-group-sh7216-group-users-manual-hardware)

For a register read from a target device, firmware can follow the Renesas EEPROM sequence. [Renesas EEPROM application note, figures 7–13](https://www.renesas.com/en/document/apn/readingwriting-eeprom-using-i2c-bus-interface-3)

1. Enable ICE, select a clock, and check that BBSY is clear. Set MST and TRS. Write ICCR2 with BBSY set, SCP clear and SDAOP set to issue START.
2. Write the target address byte with its write bit, then the register index. TDRE means another byte can be queued. TEND means the last queued byte reached its ACK clock. Check ACKBR or enable ACKE and check NACKF.
3. Request START again, send the address byte with its read bit, wait for TEND and check the ACK. Clear TEND, switch TRS to receive, then clear TDRE.
4. For a one-byte read, set RCVD and ACKBT before the dummy ICDRR read. For a longer read, begin with both clear. Read each byte on RDRF. Set RCVD and ACKBT **before reading the penultimate byte**, so the controller sends NACK on the last byte.
5. On the final RDRF, clear any previously observed STOP flag, then write ICCR2 with BBSY and SCP clear and SDAOP set. Wait for STOP, read the final byte and return to target receive mode.

In target receive mode, the first ICDRR value is the matched write address byte, including R/W. The shifter can receive the next eight bits while ICDRR is full. If RDRF is still set on the eighth falling SCL edge, the target holds SCL low before the ACK. Firmware can set ACKBT and then read ICDRR to choose the reply and release the stretch. The ninth rising edge transfers the new byte to ICDRR. A controller can issue STOP after the last ACK while that byte awaits software. [Renesas hardware manual, §19.4.5, figures 19.11–19.12](https://www.renesas.com/en/document/mah/sh7214-group-sh7216-group-users-manual-hardware)

A matching read address sets TRS and selects target transmit mode. The target stretches SCL while waiting for ICDRT. Firmware can queue the following byte when TDRE is set. A controller NACK is recorded in ACKBR. With ACKE set it also raises NACKF and ends transmission. With ACKE clear the target can continue with a queued byte. To finish a software-controlled transmission, clear TEND, clear TRS, read ICDRR to release the clock, then clear TDRE. [Renesas hardware manual, §19.4.4, figures 19.9–19.10](https://www.renesas.com/en/document/mah/sh7214-group-sh7216-group-users-manual-hardware)

This model implements the IIC3 byte-oriented I²C format. The Renesas clocked synchronous serial format, variable-length frames, and programmable bit-counter readback are outside its scope.

## Verification

Run `source ../tools/env.sh` and `sbt -batch 'testOnly j2.periph.J2I2CSpec'` from `spinal/`. The test drives APB transactions and resolves the two open-drain lines against an independent peer. [Wire-level simulation](../spinal/src/test/scala/j2/periph/j2_i2c_spec.scala)
