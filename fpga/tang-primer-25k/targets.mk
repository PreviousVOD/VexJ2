BOARD_TEST_OUT := $(BOARD_OUT)/board-test$(if $(filter 1,$(J2_SDRAM_FULL_TEST)),-full)
BOARD_TEST_IMAGE := $(BOARD_TEST_OUT)/flash.bin

.PHONY: board-test-app board-test-upload
board-test-app: $(BOARD_TEST_IMAGE)

$(BOARD_TEST_IMAGE): $(BOARD_TEST_OUT)/main.bin tools/xip_image.py
	python3 tools/xip_image.py pack "$<" "$@"

$(BOARD_TEST_OUT)/main.bin: check-xip-app | $(TOOL_SH_GCC)
	$(MAKE) -C sw/xipapp BOARD="$(BOARD)" OUT="$(BOARD_TEST_OUT)" \
		STANDALONE_APP="$(CURDIR)/fpga/$(BOARD)/board_test.c" \
		EXTRA_CFLAGS="$(if $(filter 1,$(J2_SDRAM_FULL_TEST)),-DJ2_SDRAM_FULL_TEST)"

board-test-upload: board-test-app
	tools/xip_image.py upload "$(BOARD_TEST_IMAGE)" --expect "SDRAM passed: 2 x 32 MiB" --timeout 600

.PHONY: board-sim
board-sim: fpga-rtl xip-app board-test-app $(TOOL_VERILATOR)
	cd "$(BOARD_OUT)/rtl" && $(VERILATOR) --binary --timing -j 4 -Wno-fatal \
		-DPRIMER25K_CLOCK_HZ=$(shell python3 tools/board_config.py $(BOARD) --get clockHz) \
		--top-module tang_primer_25k_boot j2_tang_primer_25k.v "$(CURDIR)/verilog/verif/primer25k_sdram_model.sv" \
		"$(CURDIR)/verilog/verif/primer25k_flash_model.sv" "$(CURDIR)/verilog/verif/tang_primer_25k_boot.sv"
	cd "$(BOARD_OUT)/rtl" && ./obj_dir/Vtang_primer_25k_boot +image="$(XIP_IMAGE)" \
		+entry=`$(CROSS)nm "$(ISA_APP_OUT)/main.elf" | awk '$$3 == "_xip_main" { print $$1 }'`
	cd "$(BOARD_OUT)/rtl" && ./obj_dir/Vtang_primer_25k_boot +board_test $(if $(filter 1,$(J2_SDRAM_FULL_TEST)),+full_sweep) +image="$(BOARD_TEST_IMAGE)" \
		+entry=`$(CROSS)nm "$(BOARD_TEST_OUT)/main.elf" | awk '$$3 == "_xip_main" { print $$1 }'`

.PHONY: isa-hw
isa-hw: fpga xip-app
	python3 tools/isa_validation.py hardware --board $(BOARD) --output "$(BOARD_OUT)/isa-validation"
