# Tang simulation uses the inferred-memory top and the Verilator flash/SDRAM models.
.PHONY: sim-rtl board-sim verilog-hw-sim isa-sim isa-hw coremark-sim fpga-clock-test xip-upload
sim-rtl: bootrom microcode-data $(TOOL_SBT)
	cd $(SPINAL_DIR) && J2_SPINAL_OUT="$(or $(J2_SPINAL_OUT),../build$(ENDIAN_DIR)/spinal/verilog)" J2_ROM_HEX="$(or $(J2_ROM_HEX),$(BOARD_OUT)/rom/boot.hex)" $(SBT) -batch "runMain j2.Generate_TangPrimer --sim"

board-sim: $(TOOL_VERILATOR)
	$(MAKE) -C verilog xip-test

verilog-hw-sim: $(TOOL_VERILATOR) $(TESTROM16550)
	$(MAKE) -C verilog test

isa-sim: spinal-test $(TOOL_VERILATOR)
	$(MAKE) spinal-microcode-verif
	$(MAKE) -C verilog xip-sim-build
	python3 tools/isa_validation.py sim

isa-hw: fpga xip-app
	$(MAKE) fpga-clock-test
	python3 tools/isa_validation.py hardware

coremark-sim: coremark-build $(TOOL_VERILATOR)
	$(MAKE) -C verilog xip-sim-build
	python3 tools/coremark.py sim --board $(BOARD) --iterations $(COREMARK_ITERATIONS) --output $(COREMARK_RESULTS)/simulation

fpga-clock-test: $(TOOL_VERILATOR)
	python3 tools/check_fpga_clock.py --rtl build$(ENDIAN_DIR)/spinal/verilog-fpga/j2_tang_primer.v \
		$(if $(TD_HOME),--td-home "$(TD_HOME)") --clock-hz "$(shell python3 tools/board_config.py $(BOARD) --get clockHz)"

xip-upload: xip-app
	tools/xip_image.py upload "$(XIP_IMAGE)"
