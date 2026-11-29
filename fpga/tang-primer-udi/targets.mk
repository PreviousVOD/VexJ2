TANG_UDI_SIM_DIR := $(or $(J2_SPINAL_OUT),$(BOARD_OUT)/sim)

.PHONY: sim-rtl board-sim
sim-rtl: bootrom microcode-data $(TOOL_SBT)
	cd $(SPINAL_DIR) && J2_ROM_HEX="$(or $(J2_ROM_HEX),$(BOARD_OUT)/rom/boot.hex)" J2_SPINAL_OUT="$(TANG_UDI_SIM_DIR)" $(SBT) -batch "runMain j2.Generate_TangPrimerUdi --sim"

board-sim: sim-rtl $(TOOL_VERILATOR)
	cd $(SPINAL_DIR) && cd "$(TANG_UDI_SIM_DIR)" && $(VERILATOR) --binary --timing --language 1364-2005 -j 4 \
		-Wno-fatal -Wno-lint --top-module tang_udi_scan j2_tang_primer_udi.v \
		$(CURDIR)/verilog/verif/j2_sdram_model.v $(CURDIR)/verilog/verif/vendor/anlogic/eg4_iobuf_model.v \
		$(CURDIR)/verilog/verif/tang_udi_scan.v
	cd $(SPINAL_DIR) && cd "$(TANG_UDI_SIM_DIR)" && ./obj_dir/Vtang_udi_scan +idcode=$$(printf '%08x' "$(or $(J2_UDI_IDCODE),0x04a3200f)")
