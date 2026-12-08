source [file join [file dirname [info script]] common.tcl]
set bitstream_suffix .fs
if {$action eq "describe"} { fpga_describe gowin bitstream_suffix }

proc gowin_check_timing {path} {
    global timing_clocks
    set stream [open $path r]
    set report [read $stream]
    close $stream
    if {![regexp {<Numbers of Paths Analyzed>:[1-9][0-9]*} $report]} {
        error "No timed paths in $path"
    }
    foreach check {Setup Hold} {
        if {![regexp -line "^<Numbers of $check Violated Endpoints>:0$" $report]} {
            error "Missing or failing $check timing in $path"
        }
    }
    foreach clock $timing_clocks {
        # Require an Fmax entry, which Gowin emits only for a clock with timed paths.
        set row [format {^\s*[0-9]+\s+%s\s+[0-9.]+\(MHz\)\s+[0-9.]+\(MHz\)} $clock]
        if {![regexp -line $row $report]} { error "No timed paths for $clock in $path" }
    }
}

proc fpga_run {} {
    global action work top rtl board_dir device board_part cable_index program_done_mask
    if {$action eq "program"} {
        set programmer [file join $::env(GOWIN_HOME) Programmer bin programmer_cli]
        set result [exec $programmer --cable-index $cable_index --device $device \
            --operation_index 2 --fsFile $::env(J2_FPGA_BITSTREAM) 2>@1]
        puts $result
        if {[string first "Target Device: ${device}(" $result] < 0 ||
            ![regexp {Status Code is: (0x[0-9a-fA-F]+)} $result -> status] ||
            ($status & $program_done_mask) != $program_done_mask} {
            error "Programmer did not confirm SRAM configuration of $device"
        }
        fpga_pass program.pass FPGA_PROGRAM_PASS
        return
    }

    set_device -name $device $board_part
    set_option -top_module $top
    set_option -output_base_name $top
    set_option -gen_text_timing_rpt 1
    set netlist [file join $work impl gwsynthesis ${top}.vg]
    if {$action eq "implement"} {
        add_file $netlist
    } else {
        add_file -type verilog [file join $rtl ${top}.v]
    }
    add_file -type cst [file join $board_dir pins.cst]
    fpga_hook board_prepare
    if {$action eq "synth"} {
        run syn
    } elseif {$action eq "build"} {
        run all
    } else {
        run pnr
    }
    if {$action in {build synth}} {
        if {![file isfile $netlist]} { error "Missing synthesized netlist" }
        fpga_pass synthesis.pass FPGA_SYNTHESIS_PASS
    }
    if {$action in {build implement}} {
        gowin_check_timing [file join impl pnr ${top}.tr]
        file copy -force [file join impl pnr ${top}.fs] [file join $work ${top}.fs]
        fpga_pass implementation.pass FPGA_IMPLEMENTATION_PASS
    }
}
