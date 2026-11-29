source [file join [file dirname [info script]] common.tcl]
if {![info exists use_pll]} { set use_pll 1 }
if {$use_pll ni {0 1}} { error "use_pll must be 0 or 1" }
if {$action eq "describe"} { fpga_describe anlogic project_file adc_file sdc_template use_pll }
set project_file [file join $work [file tail $project_file]]
set pins_file [file join $work [file tail $adc_file]]
set timing_file [file join $work [file rootname [file tail $sdc_template]]]
if {![info exists jtag_cable]} { set jtag_cable 0 }

proc fpga_run {} {
    global action work reports top project_file pins_file timing_file jtag_cable
    if {$action eq "program"} {
        set marker [file join [pwd] program.pass]
        cd $work
        open_project $project_file
        # TD's DONE scan verifies configuration and leaves the TAP in BYPASS/idle.
        svfgen -scan_mode check_status_done -bit $::env(J2_FPGA_BITSTREAM) -level 1 -total 1 -svf check_done.svf
        download -bit $::env(J2_FPGA_BITSTREAM) -mode jtag -spd 4 -sec 64 -cable $jtag_cable
        program_svf -svf check_done.svf -spd 4 -cable $jtag_cable
        fpga_pass $marker "FPGA_PROGRAM_PASS"
        return
    }
    if {$action ne "build"} { error "Anlogic expects build or program" }
    cd $work
    open_project $project_file
    fpga_hook board_prepare
    elaborate -top $top
    read_adc $pins_file
    read_sdc $timing_file
    optimize_rtl
    map_macro
    map
    fpga_hook board_post_synth
    # Preserve mapped usage and cell details for synthesis resource inspection.
    report_area -verbose -file [file join $reports ${top}_area_mapped.txt]
    write_verilog [file join $reports ${top}_mapped.v]
    pack
    place
    route
    report_area -io_info -file [file join $reports ${top}_area.txt]
    set timing_report [file join $reports ${top}_timing.txt]
    report_timing -file $timing_report
    set stream [open $timing_report r]
    set timing [read $stream]
    close $stream
    set summaries [regexp -all -inline {([0-9]+) errors detected} $timing]
    if {![llength $summaries]} { error "No timing summary in $timing_report" }
    foreach {summary errors} $summaries {
        if {$errors != 0} { error "Timing reported $errors errors; refusing bitstream generation" }
    }
    fpga_hook board_post_impl
    bitgen -bit ${top}.bit -version 0X0000 -svf ${top}.svf -svf_comment_on \
        -g ucode:00000000000000000000000000000000
    fpga_pass [file join $work implementation.pass] "FPGA_IMPLEMENTATION_PASS"
}
