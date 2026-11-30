.PHONY: board-sim reset-sim uart-test ddr-sim bridge-sim image-test boot-hw

reset-sim: fpga-synth
	mkdir -p $(BOARD_OUT)/reset_sim
	rm -f $(BOARD_OUT)/reset_sim/validation.pass
	cd $(BOARD_OUT)/reset_sim && J2_FPGA_ACTION=reset-sim J2_FPGA_CONFIG="$(BOARD_OUT)/flow.tcl" \
		J2_FPGA_TOOLS="$(CURDIR)/tools/fpga" bash "$(CURDIR)/tools/run_vivado.sh" \
		-mode batch -notrace -source "$(CURDIR)/fpga/$(BOARD)/build.tcl" -log driver.log -journal driver.jou
	test -s $(BOARD_OUT)/reset_sim/validation.pass

uart-test:
	VIVADO_HOME="$(VIVADO_HOME)" python3 tools/check_wukong_uart.py

ddr-sim: $(TOOL_SBT) $(TOOL_VERILATOR)
	cd $(SPINAL_DIR) && $(SBT) -batch "testOnly j2.board.WukongDdrBistSpec"

bridge-sim: $(TOOL_SBT) $(TOOL_VERILATOR)
	cd $(SPINAL_DIR) && $(SBT) -batch "testOnly j2.bus.J2AhbDdrBridgeSpec"

board-sim: $(BOARD_OUT)/probe-xip/flash.bin bootrom microcode-data $(TOOL_SBT) $(TOOL_VERILATOR)
	$(MAKE) -C sw/bootrom BOARD=$(BOARD) OUT=$(BOARD_OUT)/rom-sim J2_UART_BAUD=1125000 EXTRA_CFLAGS='-DBOOT_WAIT_US=1000 -DRECEIVE_WAIT_US=10000'
	$(MAKE) -C sw/xipapp BOARD=$(BOARD) J2_CLOCK_HZ=$(shell python3 tools/board_config.py $(BOARD) --get clockHz) OUT=$(BOARD_OUT)/app-sim-xip J2_UART_BAUD=1125000
	python3 tools/xip_image.py pack $(BOARD_OUT)/app-sim-xip/main.bin $(BOARD_OUT)/app-sim-xip/flash.bin
	cd $(SPINAL_DIR) && BOARD_OUT="$(BOARD_OUT)" $(SBT) -batch "Test / runMain j2.board.WukongBootSim"

image-test: bootrom
	python3 tools/test_wukong_image.py

$(BOARD_OUT)/probe-xip/flash.bin: sw/bootrom/test/probe.S sw/include/j2_scif_regs.h sw/xipapp/app.x fpga/$(BOARD)/board.h tools/xip_image.py $(TOOL_SH_GCC)
	mkdir -p $(BOARD_OUT)/probe-xip
	$(CROSS)gcc -m2 $(ENDIAN) -nostdlib -Isw/include -include fpga/$(BOARD)/board.h -T sw/xipapp/app.x sw/bootrom/test/probe.S -o $(BOARD_OUT)/probe-xip/main.elf
	$(CROSS)objcopy -O binary $(BOARD_OUT)/probe-xip/main.elf $(BOARD_OUT)/probe-xip/main.bin
	python3 tools/xip_image.py pack $(BOARD_OUT)/probe-xip/main.bin $(BOARD_OUT)/probe-xip/flash.bin

# Replaces only SF3 application sectors after saving a read-only sector backup.
boot-hw: fpga xip-app
	VIVADO_HOME="$(VIVADO_HOME)" python3 tools/check_wukong_boot.py --board $(BOARD) --upload --image $(BOARD_OUT)/app-xip/flash.bin --output $(BOARD_OUT)/boot/xip-upload
	VIVADO_HOME="$(VIVADO_HOME)" python3 tools/check_wukong_boot.py --board $(BOARD) --image $(BOARD_OUT)/app-xip/flash.bin --output $(BOARD_OUT)/boot/xip-warm
