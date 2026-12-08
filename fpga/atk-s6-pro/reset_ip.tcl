proc atk_reset_sources {board_dir} {
    set lib proc_sys_reset_v3_00_a
    set src [file join $::env(XILINX_EDK) hw XilinxProcessorIPLib pcores $lib hdl vhdl]
    set files {}
    # EDK peripheral analysis order from proc_sys_reset_v2_1_0.pao.
    foreach unit {upcnt_n lpf sequence proc_sys_reset} {
        lappend files [list $lib [file join $src $unit.vhd]]
    }
    lappend files [list work [file join $board_dir atk_system_reset.vhd]]
    return $files
}
