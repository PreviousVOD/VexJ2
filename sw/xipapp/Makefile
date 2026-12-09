ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST)))/../..)
include $(ROOT)/sw/endian.mk
BOARD ?= tang-primer
BOARD_DIR := $(ROOT)/fpga/$(BOARD)
ISA_MEMORY ?= xip
OUT ?= $(ROOT)/build$(ENDIAN_DIR)/$(BOARD)/app-$(ISA_MEMORY)
J2_SRAM_BYTES := $(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get sramBytes)
CROSS ?= $(if $(shell command -v sh-elf-gcc),sh-elf-,sh-none-elf-)
CC := $(CROSS)gcc
CFLAGS := -m2 $(ENDIAN) -Os -Wall -ffreestanding -fno-builtin -nostdlib \
	-I$(BOARD_DIR) -include $(BOARD_DIR)/board.h -I$(ROOT)/sw/include -I$(ROOT)/sw/bootrom \
	$(if $(J2_CLOCK_HZ),-DJ2_CLOCK_HZ=$(J2_CLOCK_HZ)) $(if $(J2_UART_BAUD),-DJ2_UART_BAUD=$(J2_UART_BAUD))
LINKER := app.x
LDFLAGS := -m2 $(ENDIAN) -nostdlib -Wl,--defsym=J2_SRAM_BYTES=$(J2_SRAM_BYTES) -Wl,-Map,$(OUT)/main.map
ifneq ($(STANDALONE_APP),)
ENTRY_SRC := $(ROOT)/sw/bootrom/test/scif_entry.S
MAIN_SRC := $(STANDALONE_APP)
OBJS := $(addprefix $(OUT)/,entry.o main.o uart.o)
CFLAGS += $(EXTRA_CFLAGS)
else
ENTRY_SRC := entry.S
MAIN_SRC := main.c
OBJS := $(addprefix $(OUT)/,entry.o main.o intc.o uart.o isa.o isa_asm.o isa_integer.o isa_address.o isa_forms.o)
ifneq ($(ISA_MEMORY),xip)
LINKER := relocate.x
ifeq ($(ISA_MEMORY),sram)
RUN_BASE := 0x8000
RUN_BYTES := $(J2_SRAM_BYTES)
else ifeq ($(ISA_MEMORY),sdram)
# Leave the low SDRAM address/alias probes and the 7 MiB ISA scratch area free.
RUN_BASE := $(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get memoryBase)+0x100000
RUN_BYTES := 0x600000
else
$(error ISA_MEMORY must be xip, sram or sdram)
endif
LDFLAGS += -Wl,--defsym=J2_RUN_BASE=$(RUN_BASE),--defsym=J2_RUN_BYTES=$(RUN_BYTES) \
	-Wl,--defsym=J2_XIP_BYTES=$(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get xipBytes)
OBJS += $(OUT)/relocate.o
endif
endif

all: $(OUT)/main.bin $(OUT)/main.lst

# Command-line clock/baud changes must invalidate reused output directories.
.PHONY: FORCE
FORCE:
$(OUT)/build-config: FORCE
	@mkdir -p $(@D)
	@printf '%s\n' '$(CC)' '$(CFLAGS)' '$(LDFLAGS)' '$(MAIN_SRC)' > $@.tmp
	@cmp -s $@.tmp $@ && rm $@.tmp || mv $@.tmp $@
$(OBJS): $(OUT)/build-config

$(OUT)/entry.o: $(ENTRY_SRC) Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/main.o: $(MAIN_SRC) Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -MMD -MP -c $< -o $@
-include $(OUT)/main.d
$(OUT)/intc.o: intc.c Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/isa.o $(OUT)/isa_integer.o $(OUT)/isa_address.o: $(OUT)/%.o: %.c isa.h Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/isa_asm.o: isa.S Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/isa_forms.o: isa_forms.S Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/uart.o: $(ROOT)/sw/bootrom/uart.c Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/relocate.o: relocate.S Makefile
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/main.elf: $(OBJS) $(LINKER) Makefile
	$(CC) $(LDFLAGS) -T $(LINKER) $(filter %.o,$^) -lgcc -o $@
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
