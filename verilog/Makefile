ROOT := $(abspath $(CURDIR)/..)
include $(ROOT)/sw/endian.mk
# This C++ harness models the Tang top, SDRAM and SPI flash.
BOARD ?= tang-primer
ifneq ($(BOARD),tang-primer)
$(error Use make -C $(ROOT) BOARD=$(BOARD) board-sim for the selected board)
endif
ifndef J2_CLOCK_HZ
J2_CLOCK_HZ := $(shell python3 $(ROOT)/tools/board_config.py $(BOARD) --get clockHz)
endif
VERILATOR ?= $(ROOT)/tools/local/bin/verilator
BUILD := $(ROOT)/build$(ENDIAN_DIR)/verilog/verif
XIP_BUILD := $(ROOT)/build$(ENDIAN_DIR)/verilog/xip_verif
TOP := $(ROOT)/build$(ENDIAN_DIR)/spinal/verilog/j2_tang_primer.v
TEST_TOP := $(ROOT)/build$(ENDIAN_DIR)/spinal/verilog-test/j2_tang_primer.v
ROM := $(ROOT)/build$(ENDIAN_DIR)/verilog/j2_validation_rom.hex
TESTROM := $(ROOT)/build$(ENDIAN_DIR)/sw/testrom16550/main.bin
BOOTROM := $(ROOT)/build$(ENDIAN_DIR)/$(BOARD)/rom/main.bin
ISA_MEMORY ?= xip
XIP_IMAGE := $(ROOT)/build$(ENDIAN_DIR)/$(BOARD)/app-$(ISA_MEMORY)/flash.bin
XIP_ROM := $(ROOT)/build$(ENDIAN_DIR)/verilog/xip/j2_validation_rom.hex
FLASHSIM_DIR := $(ROOT)/third_party/qspiflash/bench/cpp
SDRAM_SIM := $(ROOT)/verilog/verif/j2_sdram_model.v
GPIO_PAD_SIM := $(ROOT)/verilog/verif/vendor/anlogic/eg4_iobuf_model.v
SCALA_SRC := $(shell find $(ROOT)/spinal/src/main/scala -name '*.scala' -type f)
SPINAL_RESOURCES := $(shell find $(ROOT)/spinal/src/main/resources -type f)
SPINAL_BUILD := $(ROOT)/spinal/build.sbt $(ROOT)/spinal/project/build.properties \
	$(ROOT)/spinal/project/plugins.sbt $(ROOT)/fpga/$(BOARD)/board.h
SOC_SRC := $(TOP) $(SDRAM_SIM) $(GPIO_PAD_SIM)
TEST_SOC_SRC := $(TEST_TOP) $(SDRAM_SIM) $(GPIO_PAD_SIM)

.PHONY: all test xip-test xip-sim-build clean

all: test

xip-sim-build: $(XIP_BUILD)/Vj2_tang_primer

test: $(BUILD)/Vj2_tang_primer
	cd $(BUILD) && ./Vj2_tang_primer
	cd $(BUILD) && ./Vj2_tang_primer --cold-boot

xip-test: $(XIP_BUILD)/Vj2_tang_primer $(XIP_IMAGE)
	cp $(XIP_IMAGE) $(XIP_BUILD)/flash.bin
	cd $(XIP_BUILD) && ./Vj2_tang_primer flash.bin
	cd $(XIP_BUILD) && ./Vj2_tang_primer flash.bin --cold-boot
	cd $(XIP_BUILD) && ./Vj2_tang_primer flash.bin --loader --cold-boot

$(BUILD)/Vj2_tang_primer: Makefile verif/j2_tang_primer_sim.cpp $(TEST_TOP) $(ROM) $(SDRAM_SIM) $(GPIO_PAD_SIM)
	mkdir -p $(BUILD)
	cp $(ROM) $(BUILD)/j2_validation_rom.hex
	cp $(ROOT)/build$(ENDIAN_DIR)/spinal/verilog-test/J2Core.v_*.bin $(ROOT)/build$(ENDIAN_DIR)/spinal/verilog-test/$(notdir $(TEST_TOP))_*.bin $(BUILD)/
	$(VERILATOR) --cc --language 1364-2005 --exe --build -O2 --no-timing -Wno-fatal -Wno-lint -Wno-style \
		--top-module j2_tang_primer -Mdir $(BUILD)/obj \
		-o ../Vj2_tang_primer \
		-CFLAGS "-O2 -DCLKRATE_HZ=$(J2_CLOCK_HZ)" \
		$(TEST_SOC_SRC) $(ROOT)/verilog/verif/j2_tang_primer_sim.cpp

$(XIP_BUILD)/Vj2_tang_primer: Makefile verif/j2_xip_sim.cpp verif/isa_coverage.sv $(TOP) $(XIP_ROM) $(XIP_IMAGE) $(SDRAM_SIM) $(GPIO_PAD_SIM) \
		$(FLASHSIM_DIR)/flashsim.cpp $(FLASHSIM_DIR)/flashsim.h
	mkdir -p $(XIP_BUILD)
	cp $(XIP_ROM) $(XIP_BUILD)/j2_validation_rom.hex
	cp $(XIP_IMAGE) $(XIP_BUILD)/flash.bin
	cp $(ROOT)/build$(ENDIAN_DIR)/spinal/verilog/J2Core.v_*.bin $(ROOT)/build$(ENDIAN_DIR)/spinal/verilog/$(notdir $(TOP))_*.bin $(XIP_BUILD)/
	$(VERILATOR) --cc --language 1364-2005 --exe --build -O2 --no-timing -Wno-fatal -Wno-lint -Wno-style \
		--top-module j2_tang_primer -Mdir $(XIP_BUILD)/obj \
		-o ../Vj2_tang_primer \
		-CFLAGS "-O2 -DCLKRATE_HZ=$(J2_CLOCK_HZ) -I$(FLASHSIM_DIR)" \
		$(SOC_SRC) +1800-2017ext+sv $(ROOT)/verilog/verif/isa_coverage.sv $(ROOT)/verilog/verif/j2_xip_sim.cpp \
		$(FLASHSIM_DIR)/flashsim.cpp

$(TEST_TOP): $(SCALA_SRC) $(SPINAL_RESOURCES) $(SPINAL_BUILD) $(ROM)
	J2_ROM_HEX=$(ROM) J2_SPINAL_OUT=../build$(ENDIAN_DIR)/spinal/verilog-test $(MAKE) -C $(ROOT) sim-rtl

$(TOP): $(SCALA_SRC) $(SPINAL_RESOURCES) $(SPINAL_BUILD) $(XIP_ROM)
	J2_ROM_HEX=$(XIP_ROM) J2_SPINAL_OUT=../build$(ENDIAN_DIR)/spinal/verilog $(MAKE) -C $(ROOT) sim-rtl

$(ROM): $(TESTROM) $(ROOT)/tools/gen_verilog_rom.py
	python3 $(ROOT)/tools/gen_verilog_rom.py $(TESTROM) $@

$(XIP_ROM): $(BOOTROM) $(ROOT)/tools/gen_verilog_rom.py
	python3 $(ROOT)/tools/gen_verilog_rom.py $(BOOTROM) $@

.PHONY: check-firmware
$(XIP_IMAGE): check-firmware
	$(MAKE) -C $(ROOT) BOARD=$(BOARD) xip-app

$(BOOTROM): check-firmware
	$(MAKE) -C $(ROOT) BOARD=$(BOARD) bootrom

$(TESTROM): $(ROOT)/reference/soc_top/components/cpu/cpu2j0_pkg.vhd
	$(MAKE) -C $(ROOT) $(TESTROM)

clean:
	rm -rf $(BUILD) $(XIP_BUILD) $(ROM) $(XIP_ROM)
