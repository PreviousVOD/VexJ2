ROOT := $(abspath ../..)
OUT ?= $(ROOT)/build/ase
CROSS ?= $(ROOT)/tools/local/sh-none-elf/bin/sh-none-elf-
.PHONY: all
all: $(OUT)/monitor.bin $(OUT)/monitor.lst $(OUT)/monitor.shbin
$(OUT)/monitor.elf: entry.S monitor.c ase.x Makefile $(shell command -v $(CROSS)gcc)
	mkdir -p $(OUT)
	$(CROSS)gcc -m2 -mb -Os -Wall -Wextra -fno-leading-underscore -ffreestanding -fno-builtin -nostdlib -Wl,-Map,$(OUT)/monitor.map -T ase.x entry.S monitor.c -o $@
$(OUT)/monitor.bin: $(OUT)/monitor.elf
	$(CROSS)objcopy -O binary $< $@
$(OUT)/monitor.lst: $(OUT)/monitor.elf
	$(CROSS)objdump -d $< > $@
$(OUT)/monitor.shbin: $(OUT)/monitor.bin
	python3 -c 'import pathlib, struct, sys; image = pathlib.Path(sys.argv[1]).read_bytes(); pathlib.Path(sys.argv[2]).write_bytes(struct.pack(">II", 0, len(image)) + image)' $< $@
