ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST)))/../..)
include $(ROOT)/sw/endian.mk
BOARD ?= tang-primer
OUT ?= $(ROOT)/build$(ENDIAN_DIR)/$(BOARD)/rom
CROSS ?= sh-none-elf-
CC := $(CROSS)gcc
BOARD_DIR := $(ROOT)/fpga/$(BOARD)
J2_SRAM_BYTES := $(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get sramBytes)
EXTRA_CFLAGS ?=
CFLAGS := -m2 $(ENDIAN) -Os -Wall -Wextra -ffreestanding -fno-builtin -nostdlib \
  -I$(ROOT)/sw/include -I$(BOARD_DIR) -include $(BOARD_DIR)/board.h \
  $(if $(J2_CLOCK_HZ),-DJ2_BOARD_CLOCK_OVERRIDE=$(J2_CLOCK_HZ)) $(if $(J2_UART_BAUD),-DJ2_UART_BAUD=$(J2_UART_BAUD)) $(EXTRA_CFLAGS)
ifneq ($(wildcard $(BOARD_DIR)/boot.c),)
OBJS := $(OUT)/entry.o $(OUT)/boot.o $(OUT)/uart.o
else
OBJS := $(addprefix $(OUT)/,entry.o main.o uart.o flash.o image.o loader.o)
endif

.PHONY: all
all: $(OUT)/boot.hex $(OUT)/main.lst

# Rebuild a reused output directory when its board, clock or UART overrides change.
.PHONY: FORCE
$(OUT)/build-config: FORCE
	@mkdir -p $(@D)
	@printf '%s\n' '$(CC)' '$(CFLAGS)' > $@.tmp
	@cmp -s $@.tmp $@ && rm $@.tmp || mv $@.tmp $@
$(OBJS): $(OUT)/build-config

$(OUT)/boot.o: $(BOARD_DIR)/boot.c $(BOARD_DIR)/board.h Makefile
	$(CC) $(CFLAGS) -MMD -MP -c $< -o $@
-include $(OUT)/boot.d

$(OUT)/%.o: %.c $(BOARD_DIR)/board.h $(wildcard *.h) Makefile
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/%.o: %.S $(BOARD_DIR)/board.h Makefile
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/main.elf: $(OBJS) boot.x Makefile
	$(CC) -m2 $(ENDIAN) -nostdlib -Wl,--defsym=J2_SRAM_BYTES=$(J2_SRAM_BYTES) -T boot.x -Wl,-Map,$(OUT)/main.map $(OBJS) -lgcc -o $@
$(OUT)/main.bin: $(OUT)/main.elf
	@$(check_elf_endian)
	$(CROSS)objcopy -O binary $< $@
$(OUT)/boot.hex: $(OUT)/main.bin $(ROOT)/tools/gen_verilog_rom.py
	python3 $(ROOT)/tools/gen_verilog_rom.py $< $@
$(OUT)/main.lst: $(OUT)/main.elf
	$(CROSS)objdump -d $< > $@

$(OBJS): $(ROOT)/sw/include/j2_cmt_regs.h $(ROOT)/sw/include/j2_scif.h $(ROOT)/sw/include/j2_scif_regs.h

$(OBJS): $(shell command -v $(CC))

$(OBJS): $(ROOT)/sw/include/j2_mmio.h
$(OUT)/flash.o $(OUT)/main.o $(OUT)/loader.o: $(ROOT)/sw/include/j2_spi_flash.h $(ROOT)/sw/include/j2_spi_flash_regs.h
$(OUT)/flash.o: $(ROOT)/sw/include/j2_xip_cache_regs.h
