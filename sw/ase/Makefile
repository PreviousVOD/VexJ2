ROOT := $(abspath ../..)
OUT ?= $(ROOT)/build/ase
CROSS ?= $(ROOT)/tools/local/sh-none-elf/bin/sh-none-elf-
.PHONY: all
all: $(OUT)/monitor.bin $(OUT)/monitor.lst
$(OUT)/monitor.elf: entry.S ase.x
	mkdir -p $(OUT)
	$(CROSS)gcc -m2 -mb -nostdlib -Wl,-Map,$(OUT)/monitor.map -T ase.x entry.S -o $@
$(OUT)/monitor.bin: $(OUT)/monitor.elf
	$(CROSS)objcopy -O binary $< $@
$(OUT)/monitor.lst: $(OUT)/monitor.elf
	$(CROSS)objdump -d $< > $@
