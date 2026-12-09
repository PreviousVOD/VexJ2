BOARD_TEST_OUT := $(BOARD_OUT)/board-test
BOARD_TEST_IMAGE := $(BOARD_TEST_OUT)/flash.bin

.PHONY: board-test-app board-test-upload board-sim
board-test-app: $(BOARD_TEST_IMAGE)

$(BOARD_TEST_IMAGE): $(BOARD_TEST_OUT)/main.bin tools/xip_image.py
	python3 tools/xip_image.py pack "$<" "$@"

$(BOARD_TEST_OUT)/main.bin: check-xip-app | $(TOOL_SH_GCC)
	$(MAKE) -C sw/xipapp BOARD="$(BOARD)" OUT="$(BOARD_TEST_OUT)" \
		STANDALONE_APP="$(CURDIR)/fpga/$(BOARD)/board_test.c"

board-test-upload: board-test-app
	tools/xip_image.py upload "$(BOARD_TEST_IMAGE)" --expect "IIC1 EEPROM read passed"

.PHONY: isa-hw
isa-hw: fpga isa-app
	python3 tools/isa_validation.py hardware --board $(BOARD) --memory $(ISA_MEMORY) --output "$(BOARD_OUT)/isa-validation"

board-sim: bootrom microcode-data board-test-app isa-app $(TOOL_SBT) $(TOOL_VERILATOR)
	cd "$(SPINAL_DIR)" && J2_ROM_HEX="$(BOARD_OUT)/rom/boot.hex" J2_SPINAL_OUT="$(BOARD_OUT)/sim" \
		$(SBT) -batch "runMain j2.Generate_AtkS6Pro --sim"
	cd "$(BOARD_OUT)/sim" && $(VERILATOR) --binary --timing -j 4 -Wno-fatal \
		--top-module atk_s6_pro_boot j2_atk_s6_pro.v "$(CURDIR)/verilog/verif/atk_s6_pro_boot.sv" \
		"$(CURDIR)/verilog/verif/spi_nor_boot_model.sv"
	cd "$(BOARD_OUT)/sim" && ./obj_dir/Vatk_s6_pro_boot +image="$(BOARD_TEST_IMAGE)"
	cd "$(BOARD_OUT)/sim" && ./obj_dir/Vatk_s6_pro_boot +isa +image="$(XIP_IMAGE)"

ATK_COREMARK_MEMORY ?= xip
ifeq ($(filter xip ddr,$(ATK_COREMARK_MEMORY)),)
$(error ATK_COREMARK_MEMORY must be xip or ddr)
endif
COREMARK_MEMORY_ARG := MEMORY=$(ATK_COREMARK_MEMORY)
COREMARK_HARDWARE_ARG := --memory $(ATK_COREMARK_MEMORY)

.PHONY: reset-sim
reset-sim:
	mkdir -p "$(BOARD_OUT)/reset_sim"
	cd "$(BOARD_OUT)/reset_sim" && bash "$(CURDIR)/tools/run_ise.sh" "$(CURDIR)/fpga/$(BOARD)/check_reset.tcl"

# Keep the opt-in debug image and its implementation markers separate from the boot image.
.PHONY: fpga-udi fpga-udi-program
fpga-udi:
	J2_ATK_UDI=1 python3 tools/fpga.py --board "$(BOARD)" build --output-dir "$(BOARD_OUT)/udi"

fpga-udi-program:
	python3 tools/fpga.py --board "$(BOARD)" program --output-dir "$(BOARD_OUT)/udi"

UDI_KHZ ?= 500
SH_OPENOCD ?= openocd
.PHONY: udi-test udi-target-test
udi-test: ase-monitor
	openocd -f fpga/$(BOARD)/program.cfg \
		-c "adapter speed $(UDI_KHZ)" -c init -f fpga/$(BOARD)/udi-test.cfg \
		-c "atk_udi_monitor_test {$(CURDIR)/build$(ENDIAN_DIR)/ase/monitor.bin}" -c shutdown

udi-target-test: ase-monitor
	"$(SH_OPENOCD)" -f fpga/$(BOARD)/udi-openocd.cfg -c 'gdb port disabled' \
		-c "adapter speed $(UDI_KHZ)" -c init -f fpga/$(BOARD)/udi-target-test.cfg -c shutdown
