.PHONY: board-sim
board-sim: fpga-rtl $(TOOL_VERILATOR)
	cd "$(BOARD_OUT)/rtl" && $(VERILATOR) --binary --timing -j 4 -Wno-fatal \
		--top-module atk_s6_pro_boot j2_atk_s6_pro.v "$(CURDIR)/verilog/verif/atk_s6_pro_boot.sv"
	cd "$(BOARD_OUT)/rtl" && ./obj_dir/Vatk_s6_pro_boot

ATK_COREMARK_MEMORY ?= rom
ifeq ($(filter rom ddr,$(ATK_COREMARK_MEMORY)),)
$(error ATK_COREMARK_MEMORY must be rom or ddr)
endif
COREMARK_MEMORY_ARG := MEMORY=$(ATK_COREMARK_MEMORY)
COREMARK_HARDWARE_ARG := --rom-memory $(ATK_COREMARK_MEMORY)
COREMARK_FPGA_TARGET := atk-coremark-images
ATK_COREMARK_FW = $(CURDIR)/build$(ENDIAN_DIR)/sw/coremark/$(BOARD)/$(shell python3 tools/board_config.py $(BOARD) --get clockHz)

.PHONY: atk-coremark-images atk-coremark-performance atk-coremark-validation
atk-coremark-images: atk-coremark-performance atk-coremark-validation

atk-coremark-performance atk-coremark-validation: atk-coremark-%:
	python3 tools/fpga.py --board "$(BOARD)" --output-dir "$(COREMARK_RESULTS)/hardware/$*" \
		--rom "$(ATK_COREMARK_FW)/$*-$(COREMARK_ITERATIONS)-$(ATK_COREMARK_MEMORY)/main.bin" build
