# Build the original J-Core CPU test ROM into build/sw/testrom.
ROOT    := $(abspath $(dir $(lastword $(MAKEFILE_LIST)))/../..)
include $(ROOT)/sw/endian.mk
SRC     := $(ROOT)/sw/testrom/original
OUT     := $(ROOT)/build$(ENDIAN_DIR)/sw/testrom
CROSS   ?= $(if $(shell command -v sh-elf-gcc),sh-elf-,sh-none-elf-)
CC      := $(CROSS)gcc
BOARD ?= tang-primer
BOARD_DIR := $(ROOT)/fpga/$(BOARD)
CFLAGS  := -m2 $(ENDIAN) -g -Os -Wall -Wno-builtin-declaration-mismatch \
           -Wno-implicit-function-declaration -fno-builtin -ffreestanding $(if $(J2_CLOCK_HZ),-DJ2_CLOCK_HZ=$(J2_CLOCK_HZ)) -I$(BOARD_DIR) -include $(BOARD_DIR)/board.h -I$(ROOT)/sw/include -I$(ROOT)/sw/bootrom -I$(ROOT)/sw/testrom
LDFLAGS := -m2 $(ENDIAN) -nostdlib -T $(SRC)/startup/sh32.x -Wl,-Map,$(OUT)/main.map

UART    ?= uartlite
TESTROM_PIO_DATA_ADDRESS := 0xff000004
TESTROM_PIO_BYTES := 0, 0, 0, 0x\2
OBJS  := entry.o gdb.o sh2.o main.o version.o $(UART).o
ifeq ($(UART),uart16550)
CFLAGS += -DJ2_NATIVE_PIO
TESTROM_PIO_DATA_ADDRESS := 0x40000008
TESTROM_PIO_BYTES := 0x\2, 0, 0, 0
OBJS += scif_uart.o
endif
TESTS := testbra testmov testmov2 testalu testshift testmul testmulu testmuls testmull \
         testdmulu testdmuls testmulconf testdiv testmacw testmacl
OBJS  := $(addprefix $(OUT)/,$(OBJS) $(addprefix tests/,$(addsuffix .o,$(TESTS))))

all: $(OUT)/main.bin $(OUT)/main.lst

$(OUT)/version.c:
	@mkdir -p $(@D)
	printf 'char version_string[] = "revision: open\\nbuild: j2 rewrite\\n";\n' > $@
$(OUT)/version.o: $(OUT)/version.c
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/main.o: $(SRC)/main.c Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -fno-inline -c $< -o $@
$(OUT)/scif_uart.o: $(ROOT)/sw/bootrom/uart.c $(ROOT)/sw/include/j2_scif.h $(ROOT)/sw/include/j2_scif_regs.h Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/uart16550.o: $(ROOT)/sw/testrom/uart16550.c Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/%.o: $(SRC)/%.c Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) -c $< -o $@
$(OUT)/tests/%.s: $(SRC)/tests/%.s Makefile
	@mkdir -p $(@D)
	# Preserve the bytes of each PIO indication in either instruction byte order.
	sed -E -e 's/^_ppass_addr: .long 0xFF000004$$/_ppass_addr: .long $(TESTROM_PIO_DATA_ADDRESS)/' \
	    -e 's/^(_ppass[0-9]*_value:) .long 0x000000([0-9a-fA-F]{2})$$/\1 .byte $(TESTROM_PIO_BYTES)/' $< > $@
$(OUT)/tests/%.o: $(OUT)/tests/%.s Makefile
	@mkdir -p $(@D)
	$(CC) $(CFLAGS) $(AS_ENDIAN) $(TEST_ASFLAGS) -Wa,-isa=sh2 -c $< -o $@
ifeq ($(REFERENCE_MAC),1)
$(OUT)/tests/testmacw.o $(OUT)/tests/testmacl.o $(OUT)/tests/testmul.o: TEST_ASFLAGS := -Wa,--defsym,J2_REFERENCE_MAC=1
endif

$(OUT)/main.elf: $(OBJS) Makefile $(SRC)/startup/sh32.x
	$(CC) $(LDFLAGS) $(filter %.o,$^) -lgcc -o $@
$(OUT)/main.bin: $(OUT)/main.elf
	@$(check_elf_endian)
	$(CROSS)objcopy -O binary $< $@
$(OUT)/main.lst: $(OUT)/main.elf
	$(CROSS)objdump -d $< > $@

clean:
	rm -rf $(OUT)
.PHONY: all clean

$(OBJS): $(ROOT)/sw/testrom/pio_compat.h $(ROOT)/sw/include/j2_pio_regs.h

$(OBJS): $(BOARD_DIR)/board.h

$(OBJS): $(shell command -v $(CC))

$(OBJS): $(ROOT)/sw/include/j2_mmio.h

$(OBJS): $(OUT)/.j2-endian
