# Build the original simulator tests. They report through TEST_RESULT
# (0xBCDE0010) and use the event trigger at 0xBCDE0000.
ROOT   := $(abspath $(dir $(lastword $(MAKEFILE_LIST)))/../..)
include $(ROOT)/sw/endian.mk
SRC    := $(ROOT)/sw/simtests/original
OUT    := $(ROOT)/build$(ENDIAN_DIR)/sw/simtests
CROSS  ?= $(if $(shell command -v sh-elf-gcc),sh-elf-,sh-none-elf-)
CC     := $(CROSS)gcc
TESTS  := interrupts rte

all: $(addprefix $(OUT)/,$(addsuffix .bin,$(TESTS)) $(addsuffix .lst,$(TESTS)))

$(OUT)/%.o: $(SRC)/%.S $(SRC)/sim_instr.h $(OUT)/.j2-endian Makefile $(shell command -v $(CC))
	@mkdir -p $(@D)
	$(CC) -m2 $(ENDIAN) -g -Wall -I$(SRC) -c $< -o $@
$(OUT)/%.elf: $(OUT)/%.o $(SRC)/sh32.x
	$(CC) -m2 $(ENDIAN) -nostdlib -T $(SRC)/sh32.x $< -lgcc -o $@
$(OUT)/%.bin: $(OUT)/%.elf
	@$(check_elf_endian)
	$(CROSS)objcopy -S -O binary $< $@
$(OUT)/%.lst: $(OUT)/%.elf
	$(CROSS)objdump -d $< > $@
clean:
	rm -rf $(OUT)
.PHONY: all clean
.PRECIOUS: $(OUT)/%.o $(OUT)/%.elf
