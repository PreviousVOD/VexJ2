ROOT := $(abspath $(CURDIR)/../..)
include $(ROOT)/sw/endian.mk
REF_COMMON := $(ROOT)/verilog/verif/common
VERILATOR ?= $(ROOT)/tools/local/bin/verilator
SPINAL_DIR := $(ROOT)/spinal
MICRO_BUILD := $(ROOT)/build/spinal/verif/microcoded
MICRO_VERILOG := $(MICRO_BUILD)/rtl/J2Core.v
SPINAL_GENERATED := $(MICRO_VERILOG)
TESTROM := $(ROOT)/build$(ENDIAN_DIR)/sw/testrom/main.bin
SCALA_SRC := $(shell find $(SPINAL_DIR)/src/main/scala -name '*.scala' -type f)
SPINAL_RESOURCES := $(shell find $(SPINAL_DIR)/src/main/resources -type f)
SPINAL_BUILD := $(SPINAL_DIR)/build.sbt $(SPINAL_DIR)/project/build.properties \
	$(SPINAL_DIR)/project/plugins.sbt
HARNESS_HEADERS := $(REF_COMMON)/sysmodel.h

.PHONY: all generate rom test clean

all: $(MICRO_BUILD)/VJ2Core

rom:
	$(MAKE) -C $(ROOT) sw

test: $(MICRO_BUILD)/VJ2Core rom
	cd $(MICRO_BUILD) && ./VJ2Core $(TESTROM) $(if $(ENDIAN_DIR),--little-endian) --expect "CPU tests passed" --max-cycles 8000000 --quiet
	cd $(MICRO_BUILD) && ./VJ2Core $(ROOT)/build$(ENDIAN_DIR)/sw/simtests/rte.bin $(if $(ENDIAN_DIR),--little-endian) --max-cycles 2000000 --quiet
	cd $(MICRO_BUILD) && ./VJ2Core $(ROOT)/build$(ENDIAN_DIR)/sw/simtests/interrupts.bin $(if $(ENDIAN_DIR),--little-endian) --max-cycles 2000000 --quiet

generate: $(SPINAL_GENERATED)

$(SPINAL_GENERATED) &: $(SCALA_SRC) $(SPINAL_RESOURCES) $(SPINAL_BUILD) $(SPINAL_DIR)/src/test/scala/j2/core/GenerateCoreVerification.scala
	$(MAKE) -C $(ROOT) toolchain-sbt microcode-data
	cd $(SPINAL_DIR) && J2_SPINAL_OUT=$(dir $(MICRO_VERILOG)) $(ROOT)/tools/local/bin/sbt -batch "Test / runMain j2.core.GenerateCoreVerification"

$(MICRO_BUILD)/VJ2Core: cpp/sh2sim.cpp $(MICRO_VERILOG) $(HARNESS_HEADERS)
	mkdir -p $(MICRO_BUILD)
	cp $(dir $(MICRO_VERILOG))J2Core.v_*.bin $(MICRO_BUILD)/
	$(VERILATOR) --cc --exe --build -O2 -Wno-fatal --top-module J2Core \
		-Mdir $(MICRO_BUILD)/obj -o ../VJ2Core \
		-CFLAGS "-O2 -I$(REF_COMMON)" \
		$(MICRO_VERILOG) cpp/sh2sim.cpp

clean:
	rm -rf $(MICRO_BUILD)
