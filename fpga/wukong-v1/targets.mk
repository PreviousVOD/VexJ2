.PHONY: board-sim reset-sim uart-test ddr-sim bridge-sim image-test boot-hw

reset-sim: fpga-synth
	mkdir -p build/$(BOARD)/reset_sim
	rm -f build/$(BOARD)/reset_sim/validation.pass
	cd build/$(BOARD)/reset_sim && J2_FPGA_ACTION=reset-sim J2_FPGA_CONFIG="$(BOARD_OUT)/flow.tcl" \
		J2_FPGA_TOOLS="$(CURDIR)/tools/fpga" bash "$(CURDIR)/tools/run_vivado.sh" \
		-mode batch -notrace -source "$(CURDIR)/fpga/$(BOARD)/build.tcl" -log driver.log -journal driver.jou
	test -s build/$(BOARD)/reset_sim/validation.pass

uart-test:
	VIVADO_HOME="$(VIVADO_HOME)" python3 tools/check_wukong_uart.py

ddr-sim: $(TOOL_SBT) $(TOOL_VERILATOR)
	cd $(SPINAL_DIR) && $(SBT) -batch "testOnly j2.board.WukongDdrBistSpec"

bridge-sim: $(TOOL_SBT) $(TOOL_VERILATOR)
	cd $(SPINAL_DIR) && $(SBT) -batch "testOnly j2.bus.J2AhbDdrBridgeSpec"

board-sim: $(BOARD_OUT)/probe-xip/flash.bin bootrom microcode-data $(TOOL_SBT) $(TOOL_VERILATOR)
	$(MAKE) -C sw/bootrom BOARD=$(BOARD) OUT=$(CURDIR)/build/$(BOARD)/rom-sim J2_UART_BAUD=1125000 EXTRA_CFLAGS='-DBOOT_WAIT_US=1000 -DRECEIVE_WAIT_US=10000'
	$(MAKE) -C sw/xipapp BOARD=$(BOARD) J2_CLOCK_HZ=$(shell python3 tools/board_config.py $(BOARD) --get clockHz) OUT=$(BOARD_OUT)/app-sim-xip J2_UART_BAUD=1125000
	python3 tools/xip_image.py pack build/$(BOARD)/app-sim-xip/main.bin build/$(BOARD)/app-sim-xip/flash.bin
	cd $(SPINAL_DIR) && $(SBT) -batch "Test / runMain j2.board.WukongBootSim"

image-test: bootrom
	python3 tools/test_wukong_image.py

$(BOARD_OUT)/probe-xip/flash.bin: sw/bootrom/test/probe.S sw/include/scif.h sw/xipapp/app.x fpga/$(BOARD)/board.properties tools/board_config.py tools/xip_image.py | $(TOOL_SH_GCC)
	mkdir -p build/$(BOARD)/probe-xip
	$(CROSS)gcc -m2 -mb -nostdlib -Isw/include -DJ2_SCIF_BASE=$(shell python3 tools/board_config.py $(BOARD) --get scifBase) -T sw/xipapp/app.x sw/bootrom/test/probe.S -o build/$(BOARD)/probe-xip/main.elf
	$(CROSS)objcopy -O binary build/$(BOARD)/probe-xip/main.elf build/$(BOARD)/probe-xip/main.bin
	python3 tools/xip_image.py pack build/$(BOARD)/probe-xip/main.bin build/$(BOARD)/probe-xip/flash.bin

# Replaces only SF3 application sectors after saving a read-only sector backup.
boot-hw: fpga xip-app
	VIVADO_HOME="$(VIVADO_HOME)" python3 tools/check_wukong_boot.py --board $(BOARD) --upload --image build/$(BOARD)/app-xip/flash.bin --output build/$(BOARD)/boot/xip-upload
	VIVADO_HOME="$(VIVADO_HOME)" python3 tools/check_wukong_boot.py --board $(BOARD) --image build/$(BOARD)/app-xip/flash.bin --output build/$(BOARD)/boot/xip-warm
