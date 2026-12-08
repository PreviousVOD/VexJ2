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

board-sim: fpga-rtl board-test-app isa-app $(TOOL_VERILATOR)
	cd "$(BOARD_OUT)/rtl" && $(VERILATOR) --binary --timing -j 4 -Wno-fatal \
		--top-module atk_s6_pro_boot j2_atk_s6_pro.v "$(CURDIR)/verilog/verif/atk_s6_pro_boot.sv" \
		"$(CURDIR)/verilog/verif/spi_nor_boot_model.sv"
	cd "$(BOARD_OUT)/rtl" && ./obj_dir/Vatk_s6_pro_boot +image="$(BOARD_TEST_IMAGE)"
	cd "$(BOARD_OUT)/rtl" && ./obj_dir/Vatk_s6_pro_boot +isa +image="$(XIP_IMAGE)"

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
