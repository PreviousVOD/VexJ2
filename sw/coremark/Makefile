ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST)))/../..)
include $(ROOT)/sw/endian.mk
BOARD ?= tang-primer
BOARD_DIR := $(ROOT)/fpga/$(BOARD)
UPSTREAM := $(ROOT)/third_party/coremark
CROSS ?= sh-none-elf-
CC := $(CROSS)gcc
ifndef J2_CLOCK_HZ
J2_CLOCK_HZ := $(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get clockHz)
endif
J2_SRAM_BYTES := $(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get sramBytes)
ITERATIONS ?= 300
RUN ?= performance
QUAD ?= 0
UART_BAUD ?= 19200
MEMORY ?= xip
ifneq ($(filter $(MEMORY),xip ddr sram sdram rom),$(MEMORY))
$(error MEMORY must be xip, ddr, sram, sdram or rom)
endif
ifneq ($(filter $(RUN),performance validation),$(RUN))
$(error RUN must be performance or validation)
endif
OUT := $(ROOT)/build$(ENDIAN_DIR)/sw/coremark/$(BOARD)/$(J2_CLOCK_HZ)/$(RUN)-$(ITERATIONS)
SIM_OUT := $(ROOT)/build$(ENDIAN_DIR)/sw/coremark-sim/$(BOARD)/$(J2_CLOCK_HZ)/$(RUN)-$(ITERATIONS)
ifeq ($(QUAD),1)
OUT := $(OUT)-quad-uart$(UART_BAUD)
SIM_OUT := $(SIM_OUT)-quad-uart$(UART_BAUD)
endif
LINKER := coremark.x
SIM_LINKER := coremark_sim.x
LINKFLAGS := -Wl,--defsym=J2_SRAM_BYTES=$(J2_SRAM_BYTES)
ifeq ($(MEMORY),rom)
OUT := $(OUT)-rom
SIM_OUT := $(SIM_OUT)-rom
LINKER := coremark_sim.x
LINKFLAGS += -Wl,--defsym=J2_STACK_BYTES=4096
endif
ifeq ($(MEMORY),ddr)
OUT := $(OUT)-ddr
SIM_OUT := $(SIM_OUT)-ddr
LINKER := coremark_ddr.x
SIM_LINKER := coremark_ddr.x
LINKFLAGS += -Wl,--defsym=J2_MEMORY_BASE=$(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get memoryBase)
ifeq ($(BOARD),atk-s6-pro)
LINKFLAGS += -Wl,--defsym=J2_BOOT_ROM=1
ROM_VECTOR := $(OUT)/rom_entry.o
else
SIM_LINKFLAGS := -Wl,--defsym=J2_BOOT_ROM=1
endif
endif
ifneq ($(filter sram sdram,$(MEMORY)),)
OUT := $(OUT)-$(MEMORY)
SIM_OUT := $(SIM_OUT)-$(MEMORY)
LINKER := coremark_ram.x
RAM_BASE := $(if $(filter sram,$(MEMORY)),0x8000,$(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get memoryBase))
RAM_BYTES := $(if $(filter sram,$(MEMORY)),$(J2_SRAM_BYTES),$(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get memoryBytes))
LINKFLAGS += -Wl,--defsym=J2_RAM_BASE=$(RAM_BASE),--defsym=J2_RAM_BYTES=$(RAM_BYTES)
endif
ifneq ($(DEBUG_XIP_BASE),)
OUT := $(OUT)-debug-$(DEBUG_XIP_BASE)
SIM_OUT := $(SIM_OUT)-debug-$(DEBUG_XIP_BASE)
LINKFLAGS += -Wl,--defsym=J2_DEBUG_XIP_BASE=$(DEBUG_XIP_BASE)
endif
FLAGS := -m2 $(ENDIAN) -O2 -Wall -Wextra -ffreestanding -fno-builtin -fno-lto -nostdlib
DEFINES := -DJ2_CLOCK_HZ=$(J2_CLOCK_HZ) -DITERATIONS=$(ITERATIONS) \
  -DTOTAL_DATA_SIZE=2000 -D$(shell echo $(RUN) | tr a-z A-Z)_RUN=1
ifneq ($(filter sram sdram,$(MEMORY)),)
DEFINES += -DJ2_COREMARK_$(shell echo $(MEMORY) | tr a-z A-Z)
endif
ifeq ($(MEMORY),ddr)
DEFINES += -DJ2_COREMARK_DDR
endif
ifeq ($(MEMORY),rom)
DEFINES += -DJ2_COREMARK_ROM
endif
ifeq ($(QUAD),1)
DEFINES += -DJ2_COREMARK_QUAD -DJ2_UART_BAUD=$(UART_BAUD)
endif
CFLAGS := $(FLAGS) $(DEFINES) -I. -I$(UPSTREAM) -I$(BOARD_DIR) -include $(BOARD_DIR)/board.h -I$(ROOT)/sw/include -I$(ROOT)/sw/bootrom \
  '-DJ2_COMPILER_FLAGS="$(FLAGS) $(DEFINES)"'
SOURCES := core_list_join core_main core_matrix core_state core_util
OBJS := $(addprefix $(OUT)/,$(addsuffix .o,$(SOURCES))) $(OUT)/core_portme.o $(OUT)/entry.o $(OUT)/uart.o
ifeq ($(MEMORY),rom)
ROM_VECTOR := $(OUT)/rom_entry.o
endif
ifeq ($(QUAD),1)
OBJS += $(OUT)/quad_port.o
endif

.PHONY: all check-sources sim
all: check-sources $(if $(strip $(filter rom sram sdram,$(MEMORY)) $(ROM_VECTOR) $(DEBUG_XIP_BASE)),$(OUT)/main.bin,$(OUT)/flash.bin) $(OUT)/main.lst

check-sources:
	python3 $(ROOT)/tools/coremark.py check-sources

sim: check-sources $(SIM_OUT)/main.bin $(SIM_OUT)/main.lst

$(OUT)/rom_entry.o $(SIM_OUT)/sim_entry.o: sim_entry.S Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(SIM_OUT)/main.elf: $(OBJS) $(SIM_OUT)/sim_entry.o $(SIM_LINKER) Makefile
	@mkdir -p $(@D)
	$(CC) $(FLAGS) $(LINKFLAGS) $(SIM_LINKFLAGS) -T $(SIM_LINKER) -Wl,-Map,$(SIM_OUT)/main.map \
		$(OBJS) $(SIM_OUT)/sim_entry.o -lgcc -o $@
$(SIM_OUT)/main.bin: $(SIM_OUT)/main.elf
	@$(check_elf_endian)
	$(CROSS)objcopy -O binary $< $@
$(SIM_OUT)/main.lst: $(SIM_OUT)/main.elf
	$(CROSS)objdump -d $< > $@

$(OUT)/%.o: $(UPSTREAM)/%.c $(UPSTREAM)/coremark.h core_portme.h Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/core_portme.o: core_portme.c core_portme.h Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/quad_port.o: quad_port.c core_portme.h Makefile $(ROOT)/sw/include/j2_mailbox.h $(ROOT)/sw/include/j2_core_control.h $(ROOT)/sw/include/j2_system_info.h \
                   $(ROOT)/sw/include/j2_mailbox_regs.h $(ROOT)/sw/include/j2_core_control_regs.h $(ROOT)/sw/include/j2_system_info_regs.h
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/entry.o: entry.S Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/uart.o: $(ROOT)/sw/bootrom/uart.c $(ROOT)/sw/include/j2_scif.h Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/main.elf: $(OBJS) $(ROM_VECTOR) $(LINKER) Makefile
	$(CC) $(FLAGS) $(LINKFLAGS) -T $(LINKER) -Wl,-Map,$(OUT)/main.map $(OBJS) $(ROM_VECTOR) -lgcc -o $@
$(OUT)/main.bin: $(OUT)/main.elf
	@$(check_elf_endian)
	$(CROSS)objcopy -O binary $< $@
$(OUT)/flash.bin: $(OUT)/main.bin $(ROOT)/tools/xip_image.py
	python3 $(ROOT)/tools/xip_image.py pack $< $@
$(OUT)/main.lst: $(OUT)/main.elf
	$(CROSS)objdump -d $< > $@

$(OBJS) $(ROM_VECTOR) $(SIM_OUT)/sim_entry.o: $(ROOT)/fpga/$(BOARD)/board.h $(ROOT)/tools/board_config.py

$(OBJS): $(ROOT)/sw/include/j2_cmt_regs.h $(ROOT)/sw/include/j2_scif.h $(ROOT)/sw/include/j2_scif_regs.h

$(OBJS): $(ROOT)/sw/include/j2_intc.h $(ROOT)/sw/include/j2_intc_regs.h

$(OBJS) $(ROM_VECTOR) $(SIM_OUT)/sim_entry.o: $(shell command -v $(CC))

$(OBJS): $(ROOT)/sw/include/j2_mmio.h

$(OBJS): $(OUT)/.j2-endian
$(SIM_OUT)/sim_entry.o: $(SIM_OUT)/.j2-endian
