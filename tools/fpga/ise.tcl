source [file join [file dirname [info script]] common.tcl]
if {$action eq "describe"} { fpga_describe ise }

proc ise_tool {args} {
    puts [join $args " "]
    exec {*}$args >@stdout 2>@stderr
}

proc ise_synth {} {
    global top rtl board_part work reports source_files vhdl_sources
    fpga_hook board_prepare
    if {![info exists source_files]} { set source_files [list ${top}.v] }
    # XST resolves Verilog $readmemb paths against its working directory.
    foreach mem [glob -nocomplain -directory $rtl *.bin] {
        file copy -force $mem $work
    }
    set project [open ${top}.prj w]
    if {[info exists vhdl_sources]} {
        foreach entry $vhdl_sources {
            lassign $entry library path
            puts $project "vhdl $library \"$path\""
        }
    }
    foreach name $source_files { puts $project "verilog work \"[file join $rtl $name]\"" }
    close $project
    set script [open ${top}.xst w]
    puts $script "run -ifn ${top}.prj -ifmt mixed -top $top -ofn ${top}.ngc -ofmt NGC -p $board_part -opt_mode Speed -opt_level 1"
    close $script
    ise_tool xst -ifn ${top}.xst -ofn [file join $reports ${top}.syr]
    fpga_hook board_post_synth
    fpga_pass synthesis.pass FPGA_SYNTHESIS_PASS
}

proc ise_implement {} {
    global top board_part board_dir ucf_file reports
    fpga_hook board_pre_impl
    ise_tool ngdbuild -p $board_part -uc [file join $board_dir $ucf_file] ${top}.ngc ${top}.ngd
    ise_tool map -w -p $board_part -o ${top}_map.ncd ${top}.ngd ${top}.pcf
    ise_tool par -w ${top}_map.ncd ${top}.ncd ${top}.pcf
    set timing_file [file join $reports ${top}.twr]
    ise_tool trce -v 3 -o $timing_file ${top}.ncd ${top}.pcf
    set report [open $timing_file r]
    set timing [read $report]
    close $report
    if {![regexp -nocase {All constraints were met} $timing] || ![regexp {[1-9][0-9]* paths analyzed, [1-9][0-9]* endpoints analyzed} $timing]} {
        error "Missing or failing routed clock timing; see $timing_file"
    }
    fpga_hook board_post_impl
    ise_tool bitgen -w ${top}.ncd ${top}.bit ${top}.pcf
    fpga_pass implementation.pass FPGA_IMPLEMENTATION_PASS
}

proc ise_program {} {
    global board_dir
    # iMPACT produces a single-device SVF with an IDCODE check before JPROGRAM.
    file copy -force $::env(J2_FPGA_BITSTREAM) image.bit
    set cmd [open program.cmd w]
    puts $cmd {setMode -bs
setCable -port svf -file program.svf
addDevice -p 1 -file image.bit
program -p 1
closeCable
quit}
    close $cmd
    ise_tool impact -batch program.cmd
    # Spartan-6 IR capture bit 5 samples DONE. Check it after startup.
    set svf [open program.svf a]
    puts $svf {SIR 6 TDI (3f) TDO (21) MASK (23);}
    close $svf
    # Host OpenOCD requires the host libusb, not the version bundled with ISE.
    ise_tool env LD_LIBRARY_PATH=$::env(J2_HOST_LD_LIBRARY_PATH) openocd \
        -f [file join $board_dir program.cfg] -c init -c {svf program.svf quiet} -c shutdown
    fpga_pass program.pass FPGA_PROGRAM_PASS
}

proc fpga_run {} {
    global action
    switch -- $action {
        program { ise_program }
        synth { ise_synth }
        implement { ise_implement }
        build { ise_synth; ise_implement }
        default { error "Unsupported ISE action: $action" }
    }
}
