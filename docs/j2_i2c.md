# j2_i2c peripheral

`j2.periph.j2_i2c` is a reusable APB4 peripheral for 7-bit I²C controller and target operation. Its programming model follows the SH7214/SH7216 IIC3. The controller supports buffered writes, repeated START, multi-byte reads, clock stretching and arbitration-loss reporting. The target recognizes its programmed address and general-call writes. [Renesas hardware manual, chapter 19, especially tables 19.2–19.3](https://www.renesas.com/en/document/mah/sh7214-group-sh7216-group-users-manual-hardware)

## Integration and register map

Connect `io.bus` to a J2 local APB4 port. Feed the resolved pin levels into `io.scl` and `io.sda`. Each corresponding `DriveLow` output is an active-high pad output enable with the output value tied to zero. Both lines need pull-ups. The board selects the address, pins and INTC indices.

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
| 0x20 | NF2CYC | 0x00 | Bit 0 selects one or two consecutive synchronized samples to accept a pin change. |

The registered level outputs on `io.interrupt[4:0]` are STPI, NAKI, RXI, TEI and TXI respectively. Each flag has a corresponding enable. NAKI combines NACKF and AL. An arbitration loss releases the pads and clears MST and TRS. IICRST releases the pads, cancels queued work and clears status while retaining the clock selection, interrupt enables and target address.

## Clock and transfers

In ascending CKS order, the SCL period within an unstretched byte is 64, 72, 84, 92, 100, 108, 120, 124, 256, 288, 336, 368, 400, 432, 480 or 496 peripheral clocks. For example, CKS=12 gives 100 kHz at a 40 MHz peripheral clock. The controller waits for the resolved SCL level when a target holds it low.

For a register read from a target device, firmware can follow the Renesas EEPROM sequence. [Renesas EEPROM application note, figures 7–13](https://www.renesas.com/en/document/apn/readingwriting-eeprom-using-i2c-bus-interface-3)

1. Enable ICE, select a clock, and check that BBSY is clear. Set MST and TRS. Write ICCR2 with BBSY set, SCP clear and SDAOP set to issue START.
2. Write the target address byte with its write bit, then the register index. TDRE means another byte can be queued. TEND means the last queued byte reached its ACK clock. Check ACKBR or enable ACKE and check NACKF.
3. Request START again, send the address byte with its read bit, wait for TEND and check the ACK. Clear TEND, switch TRS to receive, then clear TDRE.
4. For a one-byte read, set RCVD and ACKBT before the dummy ICDRR read. For a longer read, begin with both clear. Read each byte on RDRF. Set RCVD and ACKBT **before reading the penultimate byte**, so the controller sends NACK on the last byte.
5. On the final RDRF, clear any previously observed STOP flag, then write ICCR2 with BBSY and SCP clear and SDAOP set. Wait for STOP, read the final byte and return to target receive mode.

In target receive mode, the first ICDRR value is the matched address byte. Read it to release SCL for the payload. The J2 target stretches between received bytes while RDRF is set and before transmitting while it awaits ICDRT. A matching read address switches TRS to transmit. An external STOP or repeated START ends the previous selection.

This model implements the IIC3 byte-oriented I²C format. The Renesas clocked synchronous serial format, variable-length frames, and programmable bit-counter readback are outside its scope. Board integration and electrical timing validation are separate from the standalone RTL simulations.

## Verification

Run `source ../tools/env.sh` and `sbt -batch 'testOnly j2.periph.J2I2CSpec'` from `spinal/`. The test drives APB transactions and resolves the two open-drain lines against an independent peer. [Wire-level simulation](../spinal/src/test/scala/j2/periph/j2_i2c_spec.scala)
