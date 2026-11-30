ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST)))/../..)
include $(ROOT)/sw/endian.mk
BOARD ?= tang-primer
BOARD_DIR := $(ROOT)/fpga/$(BOARD)
OUT ?= $(ROOT)/build$(ENDIAN_DIR)/$(BOARD)/app-xip
J2_SRAM_BYTES := $(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get sramBytes)
CROSS ?= $(if $(shell command -v sh-elf-gcc),sh-elf-,sh-none-elf-)
CC := $(CROSS)gcc
CFLAGS := -m2 $(ENDIAN) -Os -Wall -ffreestanding -fno-builtin -nostdlib \
	-I$(BOARD_DIR) -include $(BOARD_DIR)/board.h -I$(ROOT)/sw/include -I$(ROOT)/sw/bootrom \
	$(if $(J2_CLOCK_HZ),-DJ2_CLOCK_HZ=$(J2_CLOCK_HZ)) $(if $(J2_UART_BAUD),-DJ2_UART_BAUD=$(J2_UART_BAUD))
LDFLAGS := -m2 $(ENDIAN) -nostdlib -Wl,--defsym=J2_SRAM_BYTES=$(J2_SRAM_BYTES) -T app.x -Wl,-Map,$(OUT)/main.map
OBJS := $(addprefix $(OUT)/,entry.o main.o intc.o uart.o isa.o isa_asm.o)

all: $(OUT)/main.bin $(OUT)/main.lst

# Command-line clock/baud changes must invalidate reused output directories.
.PHONY: FORCE
FORCE:
$(OUT)/build-config: FORCE
	@mkdir -p $(@D)
	@printf '%s\n' '$(CC)' '$(CFLAGS)' '$(LDFLAGS)' > $@.tmp
	@cmp -s $@.tmp $@ && rm $@.tmp || mv $@.tmp $@
$(OBJS): $(OUT)/build-config

$(OUT)/entry.o: entry.S Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/main.o: main.c Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/intc.o: intc.c Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/isa.o: isa.c Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/isa_asm.o: isa.S Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/uart.o: $(ROOT)/sw/bootrom/uart.c Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/main.elf: $(OBJS) app.x Makefile
	$(CC) $(LDFLAGS) $(filter %.o,$^) -lgcc -o $@
$(OUT)/main.bin: $(OUT)/main.elf
	@$(check_elf_endian)
	$(CROSS)objcopy -O binary $< $@
$(OUT)/main.lst: $(OUT)/main.elf
	$(CROSS)objdump -d $< > $@

clean:
	rm -rf $(OUT)
.PHONY: all clean

$(OBJS): $(ROOT)/fpga/$(BOARD)/board.h $(ROOT)/tools/board_config.py

$(OBJS): $(ROOT)/sw/include/j2_cmt_regs.h $(ROOT)/sw/include/j2_scif.h $(ROOT)/sw/include/j2_scif_regs.h

$(OBJS): $(ROOT)/sw/include/j2_intc.h $(ROOT)/sw/include/j2_intc_regs.h

$(OBJS): $(shell command -v $(CC))

$(OBJS): $(ROOT)/sw/include/j2_mmio.h
$(OUT)/main.o: $(ROOT)/sw/include/j2_i2c_regs.h $(ROOT)/sw/include/j2_xip_cache_regs.h
