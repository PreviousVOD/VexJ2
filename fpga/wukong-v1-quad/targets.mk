.PHONY: board-sim
board-sim: microcode-data $(TOOL_SBT) $(TOOL_VERILATOR) $(TOOL_SH_GCC)
	cd $(SPINAL_DIR) && $(SBT) -batch "testOnly j2.board.WukongQuadSpec"
