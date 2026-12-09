include sw/endian.mk
TOOLS_PREFIX := $(CURDIR)/tools/local
TOOLCHAIN_SCRIPT := tools/third_party/build-tools.sh
TOOL_SBT := $(TOOLS_PREFIX)/bin/sbt
TOOL_VERILATOR := $(TOOLS_PREFIX)/bin/verilator
TOOL_SH_GCC := $(TOOLS_PREFIX)/sh-none-elf/bin/sh-none-elf-gcc
SBT ?= $(TOOL_SBT)
VERILATOR ?= $(TOOL_VERILATOR)
SPINAL_DIR := spinal
SPINAL_OUT := build/spinal/verilog
BOARD ?= tang-primer
TD_HOME ?=
BOARD_OUT := $(CURDIR)/build$(ENDIAN_DIR)/$(BOARD)
TESTROM := $(CURDIR)/build$(ENDIAN_DIR)/sw/testrom/main.bin
TESTROM16550 := $(CURDIR)/build$(ENDIAN_DIR)/sw/testrom16550/main.bin
ISA_MEMORY ?= xip
ISA_APP_OUT := $(BOARD_OUT)/app-$(ISA_MEMORY)
XIP_IMAGE := $(ISA_APP_OUT)/flash.bin
# Keep each seed set above CoreMark's 10-second reporting minimum.
COREMARK_ITERATIONS ?= 300
COREMARK_FPGA_TARGET ?= fpga
COREMARK_LABEL ?= refactored
COREMARK_RESULTS ?= build$(ENDIAN_DIR)/coremark/$(BOARD)/$(COREMARK_LABEL)
SIMTESTS := $(CURDIR)/build$(ENDIAN_DIR)/sw/simtests/rte.bin $(CURDIR)/build$(ENDIAN_DIR)/sw/simtests/interrupts.bin
REFSRC := reference/soc_top/components/cpu/cpu2j0_pkg.vhd
REF_BUILD := $(CURDIR)/build/ref_microcode
REF_TESTROM := $(REF_BUILD)/testrom/main.bin
REF_VERILOG := $(REF_BUILD)/j2_cpu_flat.v
REF_SIM := $(REF_BUILD)/Vref_cpu
REF_SIM_SRC := verilog/verif/ref_cpu.cpp
REF_COMMON := verilog/verif/common
MICROCODE_HEX := spinal/src/main/resources/j2_microcode.hex
MICROCODE_PREDECODE := spinal/src/main/resources/j2_predecode.tsv
MICROCODE_MIF := build/microcode/j2_microcode.mif

CROSS ?= sh-none-elf-
export CROSS
export PATH := $(TOOLS_PREFIX)/bin:$(TOOLS_PREFIX)/sh-none-elf/bin:$(PATH)

.PHONY: all toolchain toolchain-sbt toolchain-verilator toolchain-sh \
	spinal-test spinal-generate spinal-clean spinal-microcode-verif \
	reference-verif sw td-vhdl \
	microcode-data microcode-mif board-config bootrom xip-app

all: spinal-test spinal-generate

.PHONY: coremark-build coremark-fpga-build coremark-hw coremark-compare
coremark-build: $(TOOL_SH_GCC)
	$(MAKE) -C sw/coremark BOARD=$(BOARD) $(COREMARK_MEMORY_ARG) ITERATIONS=$(COREMARK_ITERATIONS) RUN=performance
	$(MAKE) -C sw/coremark BOARD=$(BOARD) $(COREMARK_MEMORY_ARG) ITERATIONS=$(COREMARK_ITERATIONS) RUN=validation

coremark-fpga-build: coremark-build
	$(MAKE) BOARD=$(BOARD) $(COREMARK_FPGA_TARGET)

coremark-hw: coremark-build
	python3 tools/coremark.py hardware --board $(BOARD) $(COREMARK_HARDWARE_ARG) --iterations $(COREMARK_ITERATIONS) --output $(COREMARK_RESULTS)/hardware

coremark-compare:
	python3 tools/coremark.py compare $(COREMARK_BASELINE) $(COREMARK_CANDIDATE)

toolchain: toolchain-sbt toolchain-verilator toolchain-sh
toolchain-sbt: $(TOOL_SBT)
toolchain-verilator: $(TOOL_VERILATOR)
toolchain-sh: $(TOOL_SH_GCC)

$(TOOL_SBT): $(TOOLCHAIN_SCRIPT)
	$(TOOLCHAIN_SCRIPT) sbt

$(TOOL_VERILATOR): $(TOOLCHAIN_SCRIPT)
	$(TOOLCHAIN_SCRIPT) verilator

# Check the multilib config even when a legacy compiler already occupies the path.
.PHONY: check-sh-toolchain-config
$(TOOL_SH_GCC): check-sh-toolchain-config
	$(TOOLCHAIN_SCRIPT) sh-toolchain

spinal-test spinal-generate: $(TOOL_SBT)
spinal-microcode-verif reference-verif: $(TOOL_VERILATOR)
$(TESTROM) $(TESTROM16550) $(REF_TESTROM): fpga/$(BOARD)/board.h
$(TESTROM) $(TESTROM16550) $(REF_TESTROM) $(SIMTESTS): $(TOOL_SH_GCC)

spinal-test: microcode-data
	cd $(SPINAL_DIR) && $(SBT) -batch test

spinal-generate: microcode-data
	mkdir -p $(SPINAL_OUT)
	cd $(SPINAL_DIR) && $(SBT) -batch "runMain j2.Generate"

board-config:
	python3 tools/board_config.py "$(BOARD)"

bootrom: $(TOOL_SH_GCC)
	$(MAKE) -C sw/bootrom BOARD="$(BOARD)"

xip-app: $(XIP_IMAGE)
.PHONY: isa-app isa-upload xip-upload
isa-app: $(XIP_IMAGE)
isa-upload xip-upload: isa-app
	tools/xip_image.py upload "$(XIP_IMAGE)"

$(XIP_IMAGE): $(ISA_APP_OUT)/main.bin tools/xip_image.py
	python3 tools/xip_image.py pack "$<" "$@"

# Let the firmware Makefile check its source, header and compiler-option dependencies.
.PHONY: check-xip-app
$(ISA_APP_OUT)/main.bin: check-xip-app | $(TOOL_SH_GCC)
	$(MAKE) -C sw/xipapp BOARD="$(BOARD)" OUT="$(ISA_APP_OUT)" ISA_MEMORY="$(ISA_MEMORY)" \
		$(if $(J2_CLOCK_HZ),J2_CLOCK_HZ=$(shell python3 tools/board_config.py $(BOARD) --get clockHz))

spinal-microcode-verif:
	$(MAKE) -C spinal/verif test

spinal-clean:
	rm -rf $(SPINAL_OUT) $(SPINAL_DIR)/target $(SPINAL_DIR)/project/target

$(MICROCODE_HEX) $(MICROCODE_PREDECODE) &: $(REFSRC) tools/gen_microcode_data.py
	python3 tools/gen_microcode_data.py

$(MICROCODE_MIF): $(REFSRC) tools/gen_microcode_data.py
	python3 tools/gen_microcode_data.py --mif $@

microcode-data: $(MICROCODE_HEX) $(MICROCODE_PREDECODE)
microcode-mif: $(MICROCODE_MIF)

$(TESTROM) $(REF_TESTROM): $(REFSRC) sw/testrom/Makefile sw/testrom/pio_compat.h sw/include/j2_pio_regs.h \
		$(wildcard sw/testrom/original/*.c sw/testrom/original/*.h sw/testrom/original/tests/*.s sw/testrom/original/startup/*.x)
$(TESTROM):
	$(MAKE) -C sw/testrom
$(REF_TESTROM):
	$(MAKE) -C sw/testrom OUT=$(REF_BUILD)/testrom REFERENCE_MAC=1

$(TESTROM16550): $(REFSRC) sw/testrom/Makefile sw/testrom/pio_compat.h sw/include/j2_pio_regs.h sw/testrom/uart16550.c sw/bootrom/uart.c sw/include/j2_scif.h sw/include/j2_scif_regs.h \
		$(wildcard sw/testrom/original/*.c sw/testrom/original/*.h sw/testrom/original/tests/*.s sw/testrom/original/startup/*.x)
	$(MAKE) -C sw/testrom OUT=$(CURDIR)/build$(ENDIAN_DIR)/sw/testrom16550 UART=uart16550

$(SIMTESTS) &: $(REFSRC) sw/simtests/Makefile sw/endian.mk $(wildcard sw/simtests/original/*.S sw/simtests/original/*.x)
	$(MAKE) -C sw/simtests

sw: $(TESTROM) $(SIMTESTS)

td-vhdl: $(TESTROM) $(REFSRC)
	python3 tools/gen_td_vhdl.py --decode microcode --program $(TESTROM)

$(REF_VERILOG): tools/ref_microcode_synth.sh tools/gen_td_vhdl.py tools/fix_ghdl_verilog.py \
		reference/j2_cpu_flat.vhd $(REFSRC)
	tools/ref_microcode_synth.sh

$(REF_SIM): $(REF_VERILOG) $(REF_SIM_SRC) $(REF_COMMON)/sysmodel.h $(REF_COMMON)/cmt.h $(REF_COMMON)/wbslave.h $(TOOL_VERILATOR)
	mkdir -p $(REF_BUILD)
	$(VERILATOR) --cc --exe --build -j 4 -O2 --x-assign fast --x-initial fast \
		-Wno-fatal -Wno-lint -Wno-style --prefix Vref_cpu --top-module j2_cpu_flat \
		-Mdir $(REF_BUILD)/obj -o ../Vref_cpu -CFLAGS "-O2 -I$(CURDIR)/$(REF_COMMON)" \
		$(REF_VERILOG) $(CURDIR)/$(REF_SIM_SRC)

ifeq ($(J2_ENDIAN),little)
# The original VHDL processor only executes big-endian images.
reference-verif:
	$(MAKE) J2_ENDIAN=big reference-verif
else
reference-verif: $(REF_SIM) $(REF_TESTROM) $(CURDIR)/build/sw/simtests/rte.bin
	$(REF_SIM) $(REF_TESTROM) --quiet --expect "CPU tests passed" --expect "GDB Stub" --max-cycles 3000000
	$(REF_SIM) $(CURDIR)/build/sw/simtests/rte.bin --quiet
endif

include tools/fpga/targets.mk
# Boards can provide additional simulation and validation recipes.
include $(wildcard fpga/$(BOARD)/targets.mk)

.PHONY: peripheral-model-test
peripheral-model-test:
	@mkdir -p build/verilog
	$(CXX) -std=c++17 -O2 -Wall -Wextra verilog/verif/peripheral_models_test.cpp -o build/verilog/peripheral_models_test
	build/verilog/peripheral_models_test

.PHONY: ase-monitor udi-sim
ase-monitor: | $(TOOL_SH_GCC)
	$(MAKE) -C sw/ase
udi-sim: $(TOOL_SBT) ase-monitor
	cd $(SPINAL_DIR) && $(SBT) -batch 'testOnly j2.core.udi.J2UdiSpec'
